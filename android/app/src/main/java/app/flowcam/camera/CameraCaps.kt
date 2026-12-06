package app.flowcam.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaCodec
import android.os.Build
import android.util.Range
import android.util.Size
import app.flowcam.core.DeviceCaps
import app.flowcam.core.Lens
import app.flowcam.encoder.EncoderSelector

/** A selectable lens: a camera id, optionally a physical sub-camera of a logical multi-camera. */
data class LensTarget(val cameraId: String, val physicalId: String?, val label: String) {
    /** Id sent over the wire: "cameraId" or "cameraId:physicalId". */
    val wireId: String get() = if (physicalId != null) "$cameraId:$physicalId" else cameraId
}

object CameraCaps {

    fun lenses(ctx: Context): List<LensTarget> {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val out = mutableListOf<LensTarget>()
        for (id in cm.cameraIdList) {
            val ch = cm.getCameraCharacteristics(id)
            val facing = ch.get(CameraCharacteristics.LENS_FACING)
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            val logical = Build.VERSION.SDK_INT >= 28 &&
                caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
            if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                out += LensTarget(id, null, "front")
                continue
            }
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue
            out += LensTarget(id, null, if (out.none { it.label == "back" }) "back" else "back-$id")
            if (logical && Build.VERSION.SDK_INT >= 28) {
                // Label physical lenses by focal length: shortest = ultrawide, longest = tele.
                val phys = ch.physicalCameraIds.map { pid ->
                    val f = cm.getCameraCharacteristics(pid)
                        .get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: 0f
                    pid to f
                }.sortedBy { it.second }
                phys.forEachIndexed { i, (pid, _) ->
                    val label = when {
                        phys.size == 1 -> "back-wide"
                        i == 0 -> "back-ultrawide"
                        i == phys.lastIndex -> "back-tele"
                        else -> "back-wide"
                    }
                    out += LensTarget(id, pid, label)
                }
            }
        }
        return out
    }

    fun defaultBack(ctx: Context): LensTarget = lenses(ctx).firstOrNull { it.label == "back" } ?: lenses(ctx).first()

    fun find(ctx: Context, wireId: String): LensTarget? = lenses(ctx).firstOrNull { it.wireId == wireId }

    fun characteristics(ctx: Context, lens: LensTarget): CameraCharacteristics {
        val cm = ctx.getSystemService(CameraManager::class.java)
        return cm.getCameraCharacteristics(lens.physicalId ?: lens.cameraId)
    }

    /** Largest encoder-compatible size with the requested aspect, not above the request. */
    fun pickSize(ch: CameraCharacteristics, w: Int, h: Int): Size {
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val sizes = map.getOutputSizes(MediaCodec::class.java) ?: return Size(1280, 720)
        val lw = maxOf(w, h)
        val lh = minOf(w, h) // camera buffers are always landscape (sensor orientation)
        val aspect = lw.toFloat() / lh
        return sizes.filter { it.width <= lw && it.height <= lh && kotlin.math.abs(it.width.toFloat() / it.height - aspect) < 0.02f }
            .maxByOrNull { it.width * it.height }
            ?: sizes.filter { it.width <= lw && it.height <= lh }.maxByOrNull { it.width * it.height }
            ?: sizes.minBy { it.width * it.height }
    }

    fun fpsRanges(ch: CameraCharacteristics): Array<Range<Int>> =
        ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: arrayOf(Range(30, 30))

    /** Prefer a fixed [fps, fps] range: variable frame rate is a major cause of judder in OBS. */
    fun pickFpsRange(ch: CameraCharacteristics, fps: Int): Range<Int> {
        val r = fpsRanges(ch)
        return r.firstOrNull { it.lower == fps && it.upper == fps }
            ?: r.filter { it.upper == fps }.maxByOrNull { it.lower }
            ?: r.filter { it.upper <= fps }.maxByOrNull { it.upper * 100 + it.lower }
            ?: r.first()
    }

    fun highSpeedFps(ch: CameraCharacteristics): List<Int> {
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        return runCatching { map.highSpeedVideoFpsRanges.map { it.upper }.distinct().sorted() }.getOrDefault(emptyList())
    }

    fun probe(ctx: Context): DeviceCaps {
        val all = lenses(ctx)
        val back = defaultBack(ctx)
        val ch = characteristics(ctx, back)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val max = map.getOutputSizes(MediaCodec::class.java).maxBy { it.width * it.height }
        val maxFps = fpsRanges(ch).maxOf { it.upper }
        val zoomMax = if (Build.VERSION.SDK_INT >= 30) {
            ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f
        } else {
            ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        }
        val ois = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        return DeviceCaps(
            maxWidth = max.width.toUInt(),
            maxHeight = max.height.toUInt(),
            maxFps = maxFps.toUInt(),
            hevc = EncoderSelector.hasHardwareEncoder(android.media.MediaFormat.MIMETYPE_VIDEO_HEVC),
            lowLatencyEncoder = EncoderSelector.supportsLowLatency(android.media.MediaFormat.MIMETYPE_VIDEO_AVC),
            highSpeedFps = highSpeedFps(ch).map { it.toUInt() },
            lenses = all.map { Lens(id = it.wireId, label = it.label) },
            zoomMax = zoomMax,
            torch = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            ois = ois,
        )
    }
}
