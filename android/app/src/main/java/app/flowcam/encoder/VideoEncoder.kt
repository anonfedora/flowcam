package app.flowcam.encoder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.flowcam.net.NativeBridge
import app.flowcam.record.LocalRecorder
import java.nio.ByteBuffer

data class EncoderParams(
    val mime: String,            // MediaFormat.MIMETYPE_VIDEO_AVC or _HEVC
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val intraRefresh: Boolean,
    /** Added to codec PTS when camera timestamps are not CLOCK_BOOTTIME (timestamp source UNKNOWN). */
    val ptsOffsetUs: Long = 0,
)

/**
 * Hardware H.264/HEVC encoder fed by an input Surface (zero-copy from the camera / GL).
 *
 * Every low-latency knob Android exposes:
 *   KEY_LOW_LATENCY (30+), KEY_PRIORITY = 0 (realtime), KEY_OPERATING_RATE, KEY_LATENCY = 1,
 *   KEY_MAX_B_FRAMES = 0 (29+), BITRATE_MODE_CBR, KEY_PREPEND_HEADER_TO_SYNC_FRAMES (29+),
 *   KEY_INTRA_REFRESH_PERIOD (no IDR size spikes), live bitrate + sync-frame requests,
 *   async callback mode on a dedicated thread.
 *
 * Output buffers are passed to Rust as direct ByteBuffers via NativeBridge (no copies).
 */
class VideoEncoder(
    private val params: EncoderParams,
    private val nativeHandle: Long,
    private val recorder: LocalRecorder?,
) {
    private val thread = HandlerThread("flowcam-encoder", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var codec: MediaCodec
    lateinit var inputSurface: Surface
        private set

    /** Cached SPS/PPS(/VPS) for devices without KEY_PREPEND_HEADER_TO_SYNC_FRAMES (API < 29). */
    private var csd: ByteBuffer? = null
    private var prependSupported = Build.VERSION.SDK_INT >= 29

    @Volatile var currentBitrate = params.bitrate
        private set
    @Volatile var measuredFps = 0f
        private set
    private var fpsWindowStart = SystemClock.elapsedRealtime()
    private var fpsFrames = 0

    var onError: ((String) -> Unit)? = null

    fun start(): Surface {
        val info = EncoderSelector.best(params.mime) ?: error("no encoder for ${params.mime}")
        codec = MediaCodec.createByCodecName(info.name)
        val caps = info.getCapabilitiesForType(params.mime)
        val format = buildFormat(caps)
        codec.setCallback(callback, handler)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Some vendors reject optional keys: retry with the safe subset.
            Log.w(TAG, "configure failed with full low-latency format, retrying minimal", e)
            codec.reset()
            codec.setCallback(callback, handler)
            codec.configure(minimalFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            prependSupported = false
        }
        inputSurface = codec.createInputSurface()
        codec.start()
        Log.i(TAG, "encoder ${info.name} ${params.width}x${params.height}@${params.fps} ${params.bitrate / 1000} kbps")
        return inputSurface
    }

    private fun minimalFormat(): MediaFormat =
        MediaFormat.createVideoFormat(params.mime, params.width, params.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, params.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, params.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }

    private fun buildFormat(caps: CodecCapabilities): MediaFormat = minimalFormat().apply {
        val enc = caps.encoderCapabilities
        if (enc.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)) {
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        setInteger(MediaFormat.KEY_PRIORITY, 0)                // realtime
        setInteger(MediaFormat.KEY_OPERATING_RATE, params.fps)
        setInteger(MediaFormat.KEY_LATENCY, 1)                 // at most 1 frame in flight
        if (Build.VERSION.SDK_INT >= 30 && caps.isFeatureSupported(CodecCapabilities.FEATURE_LowLatency)) {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
        }
        if (params.intraRefresh && caps.isFeatureSupported(CodecCapabilities.FEATURE_IntraRefresh)) {
            // Spread intra coding over ~0.5 s of frames instead of periodic IDR spikes;
            // keyframes are still produced on demand (reconnect, loss).
            setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, maxOf(params.fps / 2, 10))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
        }
        // Profile: High (H.264) / Main (HEVC) without B-frames compresses better than Baseline.
        val wanted = if (params.mime == MediaFormat.MIMETYPE_VIDEO_AVC) CodecProfileLevel.AVCProfileHigh
        else CodecProfileLevel.HEVCProfileMain
        if (caps.profileLevels.any { it.profile == wanted }) setInteger(MediaFormat.KEY_PROFILE, wanted)
        // Explicit SDR BT.709 limited range so OBS converts colours correctly.
        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, index: Int) = Unit // Surface input

        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            val buf = try { c.getOutputBuffer(index) } catch (e: IllegalStateException) { null } ?: return
            if (info.size > 0) {
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val pts = info.presentationTimeUs + params.ptsOffsetUs
                if (isConfig) {
                    csd = ByteBuffer.allocateDirect(info.size).apply {
                        val dup = buf.duplicate(); dup.position(info.offset); dup.limit(info.offset + info.size)
                        put(dup); flip()
                    }
                    NativeBridge.pushVideo(nativeHandle, buf, info.offset, info.size, pts, NativeBridge.FLAG_CONFIG)
                } else {
                    if (isKey && !prependSupported) {
                        csd?.let { NativeBridge.pushVideo(nativeHandle, it, 0, it.limit(), pts, NativeBridge.FLAG_CONFIG) }
                    }
                    NativeBridge.pushVideo(
                        nativeHandle, buf, info.offset, info.size, pts,
                        if (isKey) NativeBridge.FLAG_KEYFRAME else 0,
                    )
                    recorder?.writeVideo(buf, info)
                    countFps()
                }
            }
            runCatching { c.releaseOutputBuffer(index, false) }
        }

        override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
            recorder?.onVideoFormat(format)
        }

        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
            Log.e(TAG, "encoder error", e)
            onError?.invoke(e.diagnosticInfo ?: "encoder error")
        }
    }

    private fun countFps() {
        fpsFrames++
        val now = SystemClock.elapsedRealtime()
        if (now - fpsWindowStart >= 1000) {
            measuredFps = fpsFrames * 1000f / (now - fpsWindowStart)
            fpsFrames = 0
            fpsWindowStart = now
        }
    }

    /** Live bitrate change from the adaptive bitrate controller (no encoder restart). */
    fun setBitrate(bps: Int) = handler.post {
        runCatching {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) })
            currentBitrate = bps
        }
    }

    fun requestKeyframe() = handler.post {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    fun release() {
        handler.post {
            runCatching { codec.signalEndOfInputStream() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { inputSurface.release() }
        }
        thread.quitSafely()
        runCatching { thread.join(500) }
    }

    companion object {
        private const val TAG = "FlowCamEncoder"
    }
}
