package app.flowcam.stream

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.flowcam.camera.CameraCaps
import app.flowcam.camera.CameraController
import app.flowcam.camera.LensTarget
import app.flowcam.core.CameraCmd
import app.flowcam.core.EncoderInfo
import app.flowcam.core.FlowSender
import app.flowcam.core.LinkState
import app.flowcam.core.PhoneHealth
import app.flowcam.core.RemoteStreamConfig
import app.flowcam.core.SenderConfig
import app.flowcam.core.SenderListener
import app.flowcam.core.VideoCodec
import app.flowcam.encoder.EncoderParams
import app.flowcam.encoder.VideoEncoder
import app.flowcam.gl.GlRotator
import app.flowcam.record.LocalRecorder
import app.flowcam.settings.AppSettings
import app.flowcam.system.DeviceHealth
import app.flowcam.system.LinkLocks
import app.flowcam.system.ThermalGovernor

/**
 * Wires everything together. All mutations happen on one "pipeline" thread, so Rust callbacks
 * (network threads), thermal events and UI events never race each other.
 */
class StreamPipeline(private val ctx: Context) : SenderListener {
    private val thread = HandlerThread("flowcam-pipeline").apply { start() }
    private val h = Handler(thread.looper)
    private val settings = AppSettings(ctx)
    private val locks = LinkLocks(ctx)

    private var sender: FlowSender? = null
    private var handle = 0L
    private val camera = CameraController(ctx)
    private var encoder: VideoEncoder? = null
    private var gl: GlRotator? = null
    private var recorder: LocalRecorder? = null
    private var thermal: ThermalGovernor? = null

    private var lens: LensTarget = CameraCaps.defaultBack(ctx)
    /** What OBS asked for. */
    private var requested = RemoteStreamConfig(
        width = 1920u, height = 1080u, fps = 30u, codec = VideoCodec.H264,
        maxBitrateBps = 12_000_000u, minBitrateBps = 1_500_000u,
        intraRefresh = true, audio = true, recordOnPhone = false, portrait = false,
    )
    /** What we actually run (after thermal steps). */
    private var active: RemoteStreamConfig? = null
    private var qualityStep = 0
    private var thermalFraction = 1f
    private var lastBitrate = 0
    /** The rotation actually in effect from the last restartVideo(), needed later (outside that
     * function) to invert a tap-to-focus position back to sensor-native coordinates. */
    private var currentRotationDeg = 0

    fun start() = h.post {
        val caps = CameraCaps.probe(ctx)
        val cfg = SenderConfig(
            deviceId = settings.deviceId,
            deviceName = Build.MODEL,
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            mode = settings.mode,
            port = AppSettings.PORT.toUShort(),
            pairing = settings.pairing,
            caps = caps,
            minBitrateBps = requested.minBitrateBps,
            maxBitrateBps = requested.maxBitrateBps,
            startBitrateBps = (requested.maxBitrateBps.toLong() * 7 / 10).toUInt(),
        )
        locks.acquire()
        val s = FlowSender(cfg, this)
        sender = s
        handle = s.nativeHandle().toLong()
        s.start()
        s.setAbrBias(settings.abrBias)
        thermal = ThermalGovernor(
            ctx,
            onCeiling = { f -> h.post { thermalFraction = f; applyCeiling() } },
            onStepChange = { lvl -> h.post { qualityStep = lvl; restartVideo() } },
        ).also { it.start() }
        StreamState.update { it.copy(running = true, wifi24GHz = locks.on24GHz()) }
        // Fresh session: torch/mic/zoom/lens overrides don't carry over from a previous stream,
        // but the rotation correction is a per-device fix, so it comes from the persisted setting.
        StreamState.setTorch(false)
        StreamState.setMicMuted(false)
        StreamState.setZoom(1f)
        StreamState.setExposureComp(0)
        StreamState.setUseFrontCamera(false)
        StreamState.setRotationAdjust(settings.rotationAdjustDeg)
        restartVideo()
        h.post(statsLoop)
        // Re-attach camera when the UI preview appears/disappears.
        previewWatcher.start()
        overridesWatcher.start()
    }

    fun stop() {
        h.post {
            previewWatcher.stop()
            overridesWatcher.stop()
            h.removeCallbacks(statsLoop)
            thermal?.stop(); thermal = null
            stopVideo()
            sender?.stop(); sender?.destroy(); sender = null; handle = 0
            locks.release()
            StreamState.update { it.copy(running = false, link = LinkState.IDLE, recording = false) }
        }
        h.post { camera.release(); thread.quitSafely() }
    }

    // ------------------------------------------------------------------ video graph

    /** Apply thermal steps on top of what OBS requested. */
    private fun effectiveConfig(): RemoteStreamConfig {
        var c = requested
        if (qualityStep >= 1 && c.fps > 30u) c = c.copy(fps = 30u)
        if (qualityStep >= 2 && maxOf(c.width, c.height) > 1280u) {
            c = if (c.portrait) c.copy(width = 720u, height = 1280u) else c.copy(width = 1280u, height = 720u)
        }
        return c
    }

    private fun stopVideo() {
        camera.close()
        gl?.release(); gl = null
        encoder?.release(); encoder = null
        recorder?.stop(); recorder = null
        sender?.stopAudio()
    }

    private fun restartVideo() {
        val s = sender ?: return
        stopVideo()
        val c = effectiveConfig()
        active = c
        val ch = CameraCaps.characteristics(ctx, lens)
        val camSize = CameraCaps.pickSize(ch, c.width.toInt(), c.height.toInt())
        // Whether the output is portrait-shaped is decided by the phone (sensor mounting angle
        // + the manual Rotate correction), NOT by OBS's resolution dropdown: `c.portrait` only
        // reflected whether the user had picked one of the two "portrait 9:16" entries there,
        // so on any setup left at a landscape entry (the default) this whole rotation path was
        // dead code — every previous rotation fix here was correct but never actually ran.
        // OBS displays whatever width/height the phone actually reports (flowcam-source.cpp's
        // cb_stream_info / present() use the decoded frame's own dimensions), so swapping freely
        // here is safe.
        //
        // Deliberately NOT adding CameraCharacteristics.SENSOR_ORIENTATION here, despite that
        // being the textbook Camera2 formula. Confirmed on a real device (Samsung SM-A166P):
        // SENSOR_ORIENTATION reports 90, but the SurfaceTexture-delivered buffer already comes
        // out upright with ZERO rotation applied — some vendor HALs bake the sensor-orientation
        // correction into the texture's own transform (SurfaceTexture.getTransformMatrix) for
        // OES/GPU consumers, unlike the raw-buffer (ImageReader) path the formula assumes. Adding
        // our own SENSOR_ORIENTATION-based rotation on top double-corrected it, rotating an
        // already-upright image by another 90° — which is exactly why three completely different
        // rotation implementations (matrix sign flip, full UV-table rewrite, forcing off HAL
        // auto-rotate) all produced the identical wrong result: none of them touched the actual
        // bug, they were all correctly rotating on top of an already-correct image.
        val rotationDeg = StreamState.overrides.value.rotationAdjustDeg.mod(360)
        currentRotationDeg = rotationDeg
        val swapDims = rotationDeg == 90 || rotationDeg == 270
        val outW = if (swapDims) camSize.height else camSize.width
        val outH = if (swapDims) camSize.width else camSize.height
        val mime = if (c.codec == VideoCodec.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC

        recorder = if (c.recordOnPhone) LocalRecorder(ctx) else null
        // Camera2 timestamps are CLOCK_BOOTTIME only for TIMESTAMP_SOURCE_REALTIME. Otherwise they are
        // CLOCK_MONOTONIC-based: shift them into the BOOTTIME domain shared with Rust + audio.
        val realtime = ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        val ptsOffsetUs = if (realtime) 0L else (SystemClock.elapsedRealtimeNanos() - System.nanoTime()) / 1000
        val bitrate = currentTargetBitrate(c)
        val enc = VideoEncoder(
            EncoderParams(mime, outW, outH, c.fps.toInt(), bitrate, c.intraRefresh, ptsOffsetUs),
            handle, recorder,
        )
        enc.onError = { msg -> h.post { Log.e(TAG, msg); restartVideo() } }
        val encSurface = enc.start()
        encoder = enc
        lastBitrate = bitrate

        val preview = StreamState.preview.value
        // Always through GlRotator, even at rotationDeg=0 (an identity uv table — see quadFor()):
        // it's the only path that aspect-correctly center-crops the preview to whatever shape the
        // on-screen SurfaceView box happens to be. The previous "zero rotation -> skip GL, write
        // the raw camera buffer straight to both surfaces" shortcut fed the SAME undistorted
        // buffer to the encoder (fine, dimensions match exactly) and to the preview SurfaceView
        // (which stretches to fill its view bounds with no aspect handling of its own) — so only
        // the unrotated state showed a stretched preview that didn't match what OBS received.
        val rot = GlRotator(encSurface, outW, outH, camSize.width, camSize.height,
            rotationDeg = rotationDeg, mirror = lens.label == "front")
        val targets = listOf(rot.start())
        if (preview != null) rot.setPreview(preview.surface, preview.width, preview.height)
        gl = rot

        camera.onError = { msg -> h.post { Log.e(TAG, msg); StreamState.update { it.copy(detail = msg) } } }
        camera.open(lens, targets, c.fps.toInt(), ois = true) {
            Log.i(TAG, "camera live: ${lens.label} ${camSize.width}x${camSize.height} -> ${outW}x$outH@${c.fps} " +
                "(adjustDeg=${StreamState.overrides.value.rotationAdjustDeg} rotationDeg=$rotationDeg swapDims=$swapDims)")
            // Re-apply after every restart: a config/rotation restart tears down and recreates
            // the capture request, which forgets any previously-set FLASH_MODE / zoom.
            camera.apply(CameraCmd.Torch(StreamState.overrides.value.torchOn))
            camera.apply(CameraCmd.Zoom(StreamState.overrides.value.zoomRatio))
        }

        s.setStreamInfo(EncoderInfo(c.codec, outW.toUInt(), outH.toUInt(), c.fps, 0u))
        val micMuted = StreamState.overrides.value.micMuted
        if (c.audio && !micMuted) s.startAudio(settings.unprocessedMic) else s.stopAudio()
        StreamState.update {
            it.copy(recording = c.recordOnPhone, lensLabel = lens.label, stats = it.stats.copy(
                resolution = "${outW}x$outH@${c.fps}", codec = if (c.codec == VideoCodec.HEVC) "HEVC" else "H.264",
                qualityStep = qualityStep,
            ))
        }
    }

    private fun currentTargetBitrate(c: RemoteStreamConfig): Int {
        val start = (c.maxBitrateBps.toLong() * 7 / 10).toInt()
        val prev = if (lastBitrate > 0) lastBitrate else start
        return minOf(prev, (c.maxBitrateBps.toFloat() * thermalFraction).toInt()).coerceAtLeast(c.minBitrateBps.toInt())
    }

    private fun applyCeiling() {
        val c = active ?: return
        sender?.setBitrateCeiling((c.maxBitrateBps.toFloat() * thermalFraction).toUInt())
    }

    // ------------------------------------------------------------------ SenderListener (Rust threads)

    override fun onState(state: LinkState, detail: String) {
        StreamState.update { it.copy(link = state, detail = detail) }
    }

    override fun onBitrate(bps: UInt) {
        lastBitrate = bps.toInt()
        encoder?.setBitrate(bps.toInt())
    }

    override fun onKeyframeRequest() {
        encoder?.requestKeyframe()
    }

    override fun onConfigure(config: RemoteStreamConfig) {
        h.post {
            val old = requested
            requested = config
            val needsRestart = old.width != config.width || old.height != config.height || old.fps != config.fps ||
                old.codec != config.codec || old.portrait != config.portrait ||
                old.recordOnPhone != config.recordOnPhone || old.intraRefresh != config.intraRefresh || active == null
            if (needsRestart) restartVideo()
            else if (old.audio != config.audio) {
                if (config.audio) sender?.startAudio(settings.unprocessedMic) else sender?.stopAudio()
            }
            applyCeiling()
        }
    }

    override fun onCameraCommand(cmd: CameraCmd) {
        if (cmd is CameraCmd.Lens) {
            h.post {
                val target = if (cmd.id.isEmpty()) CameraCaps.defaultBack(ctx) else CameraCaps.find(ctx, cmd.id)
                if (target != null) switchLens(target)
            }
        } else {
            camera.apply(cmd)
        }
    }

    /** Shared by OBS-driven lens switches (onCameraCommand) and the phone's own swap button
     * (overridesWatcher) — a lens change needs a new camera session, unlike torch/zoom/mic. */
    private fun switchLens(target: LensTarget) {
        if (target != lens) {
            lens = target
            restartVideo()
        }
    }

    // ------------------------------------------------------------------ health + stats

    private val statsLoop = object : Runnable {
        override fun run() {
            val s = sender ?: return
            val (battery, charging) = DeviceHealth.battery(ctx)
            val t = thermal
            val enc = encoder
            s.reportHealth(PhoneHealth(
                thermalStatus = (t?.status ?: 0).toUByte(),
                thermalHeadroom = t?.headroom ?: 0f,
                batteryPct = battery.toUByte(),
                charging = charging,
                encoderBitrateBps = (enc?.currentBitrate ?: 0).toUInt(),
                fps = enc?.measuredFps ?: 0f,
            ))
            val st = s.stats()
            StreamState.update {
                it.copy(stats = it.stats.copy(
                    fps = enc?.measuredFps ?: 0f,
                    bitrateKbps = (st.bitrateTargetBps.toLong() / 1000).toInt(),
                    rttMs = st.rttMs,
                    lossPct = st.remoteLossPermille.toFloat() / 10f,
                    jitterMs = st.remoteJitterMs,
                    obsBufferMs = st.remoteBufferMs,
                    dropped = st.framesDropped.toLong(),
                    micLevel = st.micLevel,
                    battery = battery, charging = charging,
                    thermalStatus = t?.status ?: 0, thermalHeadroom = t?.headroom ?: 0f,
                    qualityStep = qualityStep,
                ))
            }
            h.postDelayed(this, 1000)
        }
    }

    /** Watches the preview surface coming and going and re-targets GlRotator's preview output. */
    private val previewWatcher = object {
        private var last: PreviewTarget? = null
        private var lastChange = 0L
        private val tick = object : Runnable {
            override fun run() {
                val p = StreamState.preview.value
                if (p != last && SystemClock.elapsedRealtime() - lastChange > 300) {
                    last = p
                    lastChange = SystemClock.elapsedRealtime()
                    gl?.setPreview(p?.surface, p?.width ?: 0, p?.height ?: 0)
                }
                h.postDelayed(this, 250)
            }
        }
        fun start() { last = StreamState.preview.value; h.postDelayed(tick, 250) }
        fun stop() = h.removeCallbacks(tick)
    }

    /** Watches Torch/Mic/rotation overrides set from the Live screen and applies them without
     * waiting for OBS. Torch and mic mute apply in place; rotation needs a full restart since
     * it changes the GL rotator's transform (and, at 90/270, the encoder's output dimensions). */
    private val overridesWatcher = object {
        private var last = LocalOverrides()
        private val tick = object : Runnable {
            override fun run() {
                val cur = StreamState.overrides.value
                if (cur.torchOn != last.torchOn && sender != null) camera.apply(CameraCmd.Torch(cur.torchOn))
                if (cur.micMuted != last.micMuted) {
                    val c = active
                    if (c != null) {
                        if (c.audio && !cur.micMuted) sender?.startAudio(settings.unprocessedMic) else sender?.stopAudio()
                    }
                }
                if (cur.rotationAdjustDeg != last.rotationAdjustDeg) {
                    settings.rotationAdjustDeg = cur.rotationAdjustDeg
                    if (active != null) restartVideo()
                }
                if (cur.zoomRatio != last.zoomRatio && sender != null) camera.apply(CameraCmd.Zoom(cur.zoomRatio))
                if (cur.exposureComp != last.exposureComp && sender != null) camera.apply(CameraCmd.ExposureCompensation(cur.exposureComp))
                if (cur.useFrontCamera != last.useFrontCamera) {
                    val target = if (cur.useFrontCamera) CameraCaps.lenses(ctx).firstOrNull { it.label == "front" }
                        else CameraCaps.defaultBack(ctx)
                    if (target != null) switchLens(target)
                }
                if (cur.focusTap != null && cur.focusTap.nonce != last.focusTap?.nonce) applyFocusTap(cur.focusTap)
                if (cur.photoCaptureNonce != last.photoCaptureNonce && sender != null) {
                    val nonce = cur.photoCaptureNonce
                    // Unlike video (restartVideo()'s rotationDeg, deliberately WITHOUT
                    // SENSOR_ORIENTATION — see the comment there), JPEG capture is a completely
                    // separate HAL path with no SurfaceTexture/stMatrix involved, so the quirk
                    // that let the video path skip it doesn't apply here: JPEG_ORIENTATION needs
                    // the textbook sensorOrientation + manual-adjustment sum. Confirmed needed
                    // after a real capture came out rotated using rotationDeg alone.
                    camera.takePhoto(camera.sensorOrientation() + currentRotationDeg) { ok ->
                        StreamState.update { it.copy(lastPhotoResult = PhotoResult(ok, nonce)) }
                    }
                }
                last = cur
                h.postDelayed(this, 200)
            }
        }
        fun start() { last = StreamState.overrides.value; h.postDelayed(tick, 200) }
        fun stop() = h.removeCallbacks(tick)
    }

    /** Converts a tap on the phone's own preview (view fraction, y-down from the top — standard
     * UI convention) into sensor-native coordinates for CameraController.focusAt(), by inverting
     * GlRotator's preview crop scale and then its rotation uv table.
     *
     * The crop inversion (undoing the center-crop scale) and the rotation inversion (re-derived
     * from, and cross-checked line-by-line against, GlRotator.quadFor's per-case uv table — see
     * the comment there) are both exact. The one unverified step is the final GL-uv -> sensor-
     * pixel conversion: it assumes SurfaceTexture's transform matrix does only the standard,
     * documented vertical flip and nothing else (true for the common case, but not provable
     * without hardware — rotation direction in this same file was wrong twice before a real
     * device confirmed it). If tapping consistently focuses the wrong *area* rather than roughly
     * the right one, this is the line to revisit first.
     */
    private fun applyFocusTap(tap: FocusTap) {
        val rot = gl ?: return
        val (sx, sy) = rot.previewScale
        val screenX = tap.xNorm
        val screenY = 1f - tap.yNorm // UI y-down -> GL y-up
        val quadX = (0.5f + (screenX - 0.5f) / sx).coerceIn(0f, 1f)
        val quadY = (0.5f + (screenY - 0.5f) / sy).coerceIn(0f, 1f)
        val (u, v) = when (((currentRotationDeg % 360) + 360) % 360) {
            90 -> (1f - quadY) to quadX
            180 -> (1f - quadX) to (1f - quadY)
            270 -> quadY to (1f - quadX)
            else -> quadX to quadY
        }
        camera.focusAt(u, 1f - v) // GL y-up uv -> sensor-array y-down, per the doc comment above
    }

    companion object {
        private const val TAG = "FlowCamPipeline"
    }
}
