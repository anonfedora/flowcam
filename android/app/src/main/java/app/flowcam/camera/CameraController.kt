package app.flowcam.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.view.Surface
import app.flowcam.core.CameraCmd
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor

/**
 * Camera2 capture straight into Surfaces (encoder input / GL rotator / preview).
 * The CPU never touches pixels.
 *
 * Latency/smoothness choices:
 *  - TEMPLATE_RECORD + fixed AE fps range [fps, fps]   -> constant frame cadence
 *  - Video stabilization (EIS) OFF                      -> EIS buffers frames (+latency) and crops
 *  - OIS ON when available                              -> free, no latency
 *  - Constrained high-speed session for >= 120 fps
 *  - Dedicated camera HandlerThread
 */
class CameraController(private val ctx: Context) {
    private val thread = HandlerThread("flowcam-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var lens: LensTarget? = null
    private var chars: CameraCharacteristics? = null
    private var highSpeed = false

    /** Full-resolution JPEG still path, independent of the video/GL pipeline. Included in the
     * session's outputs from the start (not added to the repeating request) so a capture can be
     * requested at any time without reconfiguring — most devices can't add outputs to a running
     * Camera2 session. */
    private var stillReader: ImageReader? = null
    private var pendingPhotoCallback: ((Boolean) -> Unit)? = null

    var onError: ((String) -> Unit)? = null

    /** Camera2 sensor timestamps are CLOCK_BOOTTIME only if the source is REALTIME. */
    fun timestampIsRealtime(): Boolean =
        chars?.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

    fun sensorOrientation(): Int = chars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

    @SuppressLint("MissingPermission")
    fun open(target: LensTarget, surfaces: List<Surface>, fps: Int, ois: Boolean, onReady: () -> Unit) {
        close()
        lens = target
        val cm = ctx.getSystemService(CameraManager::class.java)
        chars = cm.getCameraCharacteristics(target.physicalId ?: target.cameraId)
        val ch = chars!!
        highSpeed = fps >= 120 && CameraCaps.highSpeedFps(ch).contains(fps)

        // close() above already released any previous stillReader.
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val jpegSize = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width * it.height }
        stillReader = jpegSize?.let { sz ->
            ImageReader.newInstance(sz.width, sz.height, ImageFormat.JPEG, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val image = runCatching { reader.acquireLatestImage() }.getOrNull()
                    if (image == null) { pendingPhotoCallback?.invoke(false); pendingPhotoCallback = null; return@setOnImageAvailableListener }
                    val bytes = ByteArray(image.planes[0].buffer.remaining()).also { image.planes[0].buffer.get(it) }
                    image.close()
                    val ok = saveJpeg(bytes)
                    pendingPhotoCallback?.invoke(ok)
                    pendingPhotoCallback = null
                }, handler)
            }
        }

        cm.openCamera(target.cameraId, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                device = d
                createSession(d, target, surfaces, fps, ois, onReady)
            }

            override fun onDisconnected(d: CameraDevice) {
                d.close(); device = null
                onError?.invoke("camera disconnected")
            }

            override fun onError(d: CameraDevice, error: Int) {
                d.close(); device = null
                onError?.invoke("camera error $error")
            }
        })
    }

    private fun createSession(
        d: CameraDevice, target: LensTarget, surfaces: List<Surface>, fps: Int, ois: Boolean, onReady: () -> Unit,
    ) {
        val ch = chars!!
        val rb = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        surfaces.forEach { rb.addTarget(it) }
        rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, if (highSpeed) Range(fps, fps) else CameraCaps.pickFpsRange(ch, fps))
        rb.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        applyOis(rb, ois)
        rb.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        rb.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Some HALs (seen on a real Samsung device) default this to AUTO, which silently
            // rotates+crops the buffer in the HAL to match the device's current display rotation
            // — BEFORE GlRotator's own sensor-orientation-based rotation ever sees it. The two
            // then compound (HAL already corrected it, we rotate it again), producing a wrong,
            // 90°-off image no matter what GlRotator's own rotation math does, which is exactly
            // what made two independently-written rotation implementations agree on being wrong.
            // Forcing NONE makes GlRotator the single source of truth for rotation.
            val modes = ch.get(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES)
            Log.i(TAG, "SCALER_ROTATE_AND_CROP available=${modes?.toList()} default=${rb.get(CaptureRequest.SCALER_ROTATE_AND_CROP)}")
            rb.set(CaptureRequest.SCALER_ROTATE_AND_CROP, CameraMetadata.SCALER_ROTATE_AND_CROP_NONE)
        }
        // Prefer fast noise reduction / edge modes: HIGH_QUALITY modes can drop frame rate.
        rb.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
        rb.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
        request = rb

        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                session = s
                repeat()
                onReady()
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                onError?.invoke("camera session configuration failed")
            }
        }
        // Constrained high-speed sessions only accept a narrow, fixed set of surface types/sizes
        // (no arbitrary JPEG stream) — skip the still reader there rather than fail the session.
        val allSurfaces = surfaces + listOfNotNull(stillReader?.surface.takeUnless { highSpeed })
        val outputs = allSurfaces.map { surf ->
            OutputConfiguration(surf).apply {
                if (target.physicalId != null && Build.VERSION.SDK_INT >= 28) setPhysicalCameraId(target.physicalId)
            }
        }
        val type = if (highSpeed) SessionConfiguration.SESSION_HIGH_SPEED else SessionConfiguration.SESSION_REGULAR
        d.createCaptureSession(SessionConfiguration(type, outputs, executor, callback))
    }

    private fun applyOis(rb: CaptureRequest.Builder, on: Boolean) {
        val avail = chars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: return
        if (avail.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            rb.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (on) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF,
            )
        }
    }

    private fun repeat() {
        val s = session ?: return
        val rb = request ?: return
        try {
            if (s is CameraConstrainedHighSpeedCaptureSession) {
                s.setRepeatingBurst(s.createHighSpeedRequestList(rb.build()), null, handler)
            } else {
                s.setRepeatingRequest(rb.build(), null, handler)
            }
        } catch (e: Exception) {
            Log.w(TAG, "repeat failed", e)
        }
    }

    /** Remote camera control from OBS. Runs on the camera thread. */
    fun apply(cmd: CameraCmd) = handler.post {
        val rb = request ?: return@post
        val ch = chars ?: return@post
        when (cmd) {
            is CameraCmd.Zoom -> setZoom(rb, ch, cmd.ratio)
            is CameraCmd.Torch -> rb.set(
                CaptureRequest.FLASH_MODE,
                if (cmd.on) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF,
            )
            is CameraCmd.ExposureLock -> rb.set(CaptureRequest.CONTROL_AE_LOCK, cmd.locked)
            is CameraCmd.WhiteBalanceLock -> rb.set(CaptureRequest.CONTROL_AWB_LOCK, cmd.locked)
            is CameraCmd.ExposureCompensation -> {
                val r = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
                rb.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, cmd.steps.coerceIn(r.lower, r.upper))
            }
            is CameraCmd.Ois -> applyOis(rb, cmd.on)
            is CameraCmd.FocusLock -> {
                if (cmd.locked) {
                    rb.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                    triggerAf(rb)
                } else {
                    rb.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    rb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                }
            }
            is CameraCmd.AutoFocus -> focusRegion(rb, ch, 0.5f, 0.5f) // center tap-to-focus
            is CameraCmd.Lens -> Unit // lens switches need a new session: handled by StreamPipeline
        }
        repeat()
    }

    /** Tap-to-focus at an arbitrary point on the phone's own preview (not from OBS, so not a
     * CameraCmd — those are the UniFFI-shared remote-control commands; this is purely local).
     * [xNorm]/[yNorm] are fractions (0..1) of the camera's SENSOR-NATIVE, unrotated frame — the
     * caller (StreamPipeline) is responsible for undoing the preview's rotation/crop first. */
    fun focusAt(xNorm: Float, yNorm: Float) = handler.post {
        val rb = request ?: return@post
        val ch = chars ?: return@post
        focusRegion(rb, ch, xNorm, yNorm)
        repeat()
    }

    private fun focusRegion(rb: CaptureRequest.Builder, ch: CameraCharacteristics, xNorm: Float, yNorm: Float) {
        val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 1, 1)
        val w = active.width() / 5
        val h = active.height() / 5
        val cx = active.left + (xNorm.coerceIn(0f, 1f) * active.width()).toInt()
        val cy = active.top + (yNorm.coerceIn(0f, 1f) * active.height()).toInt()
        val region = MeteringRectangle(
            (cx - w / 2).coerceIn(active.left, active.right - w),
            (cy - h / 2).coerceIn(active.top, active.bottom - h),
            w, h, 1000,
        )
        rb.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
        rb.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region)) // meter exposure at the same spot
        rb.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        triggerAf(rb)
        handler.postDelayed({
            rb.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            repeat()
        }, 1500)
    }

    private fun triggerAf(rb: CaptureRequest.Builder) {
        val s = session ?: return
        rb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
        runCatching { s.capture(rb.build(), null, handler) }
        rb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
    }

    private fun setZoom(rb: CaptureRequest.Builder, ch: CameraCharacteristics, ratio: Float) {
        if (Build.VERSION.SDK_INT >= 30) {
            val r = ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 1f)
            rb.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio.coerceIn(r.lower, r.upper))
        } else {
            val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
            val max = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            val z = ratio.coerceIn(1f, max)
            val cw = (active.width() / z).toInt()
            val chh = (active.height() / z).toInt()
            rb.set(CaptureRequest.SCALER_CROP_REGION, Rect(
                active.centerX() - cw / 2, active.centerY() - chh / 2,
                active.centerX() + cw / 2, active.centerY() + chh / 2,
            ))
        }
    }

    /** Full-resolution still capture alongside live streaming, triggered by the phone's own
     * capture button — not an OBS/CameraCmd feature. [rotationDeg] should be the SAME value
     * StreamPipeline computed for video (its manual Rotate override, not re-adding
     * SENSOR_ORIENTATION — see StreamPipeline.restartVideo()'s comment on why not), so the saved
     * photo matches what's on screen. Unlike the video path, JPEG_ORIENTATION is a standard,
     * documented Camera2 key (baked into the JPEG's pixels or EXIF by the HAL) — no GL involved,
     * so none of the uv-table/stMatrix uncertainty from video rotation applies here. */
    fun takePhoto(rotationDeg: Int, onResult: (Boolean) -> Unit) = handler.post {
        val s = session
        val d = device
        val reader = stillReader
        if (s == null || d == null || reader == null) { onResult(false); return@post }
        pendingPhotoCallback = onResult
        runCatching {
            val stillRb = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            stillRb.addTarget(reader.surface)
            stillRb.set(CaptureRequest.JPEG_ORIENTATION, ((rotationDeg % 360) + 360) % 360)
            stillRb.set(CaptureRequest.JPEG_QUALITY, 95)
            s.capture(stillRb.build(), null, handler)
        }.onFailure { pendingPhotoCallback = null; onResult(false) }
    }

    private fun saveJpeg(bytes: ByteArray): Boolean = runCatching {
        val name = "FlowCam_${System.currentTimeMillis()}.jpg"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FlowCam")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return@runCatching false
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "FlowCam")
            dir.mkdirs()
            FileOutputStream(File(dir, name)).use { it.write(bytes) }
        }
        true
    }.getOrDefault(false)

    fun close() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { stillReader?.close() }
        stillReader = null
        session = null
        device = null
        request = null
    }

    fun release() {
        close()
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "FlowCamCamera"
    }
}
