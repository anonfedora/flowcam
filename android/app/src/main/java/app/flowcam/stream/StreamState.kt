package app.flowcam.stream

import android.view.Surface
import app.flowcam.core.LinkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class UiStats(
    val fps: Float = 0f,
    val bitrateKbps: Int = 0,
    val rttMs: Float = 0f,
    val lossPct: Float = 0f,
    val jitterMs: Float = 0f,
    val obsBufferMs: Float = 0f,
    val dropped: Long = 0,
    val battery: Int = 0,
    val charging: Boolean = false,
    val thermalStatus: Int = 0,
    val thermalHeadroom: Float = 0f,
    val qualityStep: Int = 0,
    val resolution: String = "",
    val codec: String = "",
    /** RMS of the live mic signal (roughly 0..1, uncalibrated) — 0 whenever muted/stopped. */
    val micLevel: Float = 0f,
)

data class StreamUiState(
    val running: Boolean = false,
    val link: LinkState = LinkState.IDLE,
    val detail: String = "",
    val stats: UiStats = UiStats(),
    val wifi24GHz: Boolean = false,
    val recording: Boolean = false,
    // Published by StreamPipeline on every lens change (local swap or OBS-driven), so this is a
    // live value now, not a placeholder.
    val lensLabel: String = "—",
    /** Result of the most recent capturePhoto() request, published by StreamPipeline once the
     * save finishes — the UI diffs on [PhotoResult.nonce] to show a transient result banner. */
    val lastPhotoResult: PhotoResult? = null,
)

data class PhotoResult(val ok: Boolean, val nonce: Long)

/**
 * Phone-side requests the Live screen can make directly, applied by StreamPipeline without
 * waiting on OBS: torch, mic mute, zoom and lens take effect immediately, last-change-wins;
 * rotation is a manual correction on top of the camera's reported SENSOR_ORIENTATION for devices
 * where that value alone doesn't produce an upright portrait feed.
 */
data class LocalOverrides(
    val torchOn: Boolean = false,
    val micMuted: Boolean = false,
    val rotationAdjustDeg: Int = 0,
    val zoomRatio: Float = 1f,
    /** Raw CONTROL_AE_EXPOSURE_COMPENSATION steps (device-specific step size, typically 1/3 or
     * 1/2 EV) — CameraController.apply() clamps to the device's real CONTROL_AE_COMPENSATION_RANGE
     * regardless of what's sent, so this doesn't need to match it exactly. */
    val exposureComp: Int = 0,
    val useFrontCamera: Boolean = false,
    val focusTap: FocusTap? = null,
    val photoCaptureNonce: Long = 0,
)

/** A one-shot tap-to-focus request. [nonce] (not equality of x/y) is what the watcher diffs on,
 * so tapping the same spot twice in a row still re-triggers a focus pass. */
data class FocusTap(val xNorm: Float, val yNorm: Float, val nonce: Long)

/** Process-wide state shared by StreamService (writer) and the Compose UI (reader). */
object StreamState {
    private val _ui = MutableStateFlow(StreamUiState())
    val ui: StateFlow<StreamUiState> = _ui.asStateFlow()

    fun update(f: (StreamUiState) -> StreamUiState) = _ui.update(f)

    /** Preview surface from the UI (null when hidden / app in background). */
    private val _preview = MutableStateFlow<PreviewTarget?>(null)
    val preview: StateFlow<PreviewTarget?> = _preview.asStateFlow()
    fun setPreview(p: PreviewTarget?) { _preview.value = p }

    private val _overrides = MutableStateFlow(LocalOverrides())
    val overrides: StateFlow<LocalOverrides> = _overrides.asStateFlow()
    fun setTorch(on: Boolean) = _overrides.update { it.copy(torchOn = on) }
    fun setMicMuted(muted: Boolean) = _overrides.update { it.copy(micMuted = muted) }
    fun setRotationAdjust(deg: Int) = _overrides.update { it.copy(rotationAdjustDeg = ((deg % 360) + 360) % 360) }
    fun setZoom(ratio: Float) = _overrides.update { it.copy(zoomRatio = ratio) }
    fun setExposureComp(steps: Int) = _overrides.update { it.copy(exposureComp = steps) }
    fun setUseFrontCamera(front: Boolean) = _overrides.update { it.copy(useFrontCamera = front) }
    fun requestFocus(xNorm: Float, yNorm: Float) =
        _overrides.update { it.copy(focusTap = FocusTap(xNorm, yNorm, System.nanoTime())) }
    fun capturePhoto() = _overrides.update { it.copy(photoCaptureNonce = System.nanoTime()) }
}

data class PreviewTarget(val surface: Surface, val width: Int, val height: Int)
