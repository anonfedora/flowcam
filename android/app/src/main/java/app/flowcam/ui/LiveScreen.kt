package app.flowcam.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.flowcam.stream.PreviewTarget
import app.flowcam.stream.StreamState
import app.flowcam.stream.StreamUiState
import app.flowcam.stream.UiStats
import app.flowcam.ui.components.DangerButton
import app.flowcam.ui.components.StatTile
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val thermalWords = listOf("Cool", "Light", "Moderate", "Severe", "Critical", "Emergency", "Shutdown")
private const val THERMAL_AUTO_DIM_THRESHOLD = 2 // index of "Moderate" in thermalWords

@Composable
fun LiveScreen(
    ui: StreamUiState,
    linkLabel: String,
    showPreview: Boolean,
    onTogglePreview: (Boolean) -> Unit,
    autoDimOnHeat: Boolean,
    onStealth: () -> Unit,
    onStop: () -> Unit,
) {
    var elapsedSec by remember(ui.running) { mutableLongStateOf(0L) }
    LaunchedEffect(ui.running) {
        while (ui.running) {
            delay(1000)
            elapsedSec++
        }
    }
    // Fires onStealth() once this screen sees thermalStatus cross into "Moderate" or worse —
    // once, not every recomposition, since onStealth() navigates away (so this composable stops
    // observing anyway) but guards against firing again on whatever brief recomposition happens
    // before that navigation completes.
    var autoStealthFired by remember { mutableStateOf(false) }
    LaunchedEffect(ui.stats.thermalStatus, autoDimOnHeat) {
        if (autoDimOnHeat && !autoStealthFired && ui.stats.thermalStatus >= THERMAL_AUTO_DIM_THRESHOLD) {
            autoStealthFired = true
            onStealth()
        }
    }
    val overrides by StreamState.overrides.collectAsState()
    var fullscreen by remember { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Column(Modifier.fillMaxSize()) {
            // weight(1f), not a fixed height: gives the video as much room as the controls
            // below don't need, instead of a constant that's too big on some screens. In
            // fullscreen mode the controls column below isn't emitted at all, so this grows
            // to the entire screen on its own.
            Box(Modifier.fillMaxWidth().weight(1f).background(FlowCamColors.Elevated)) {
                if (showPreview) {
                    var boxSize by remember { mutableStateOf(IntSize.Zero) }
                    var focusAt by remember { mutableStateOf<Offset?>(null) }
                    var focusNonce by remember { mutableLongStateOf(0L) }
                    PreviewSurface(
                        modifier = Modifier
                            .onSizeChanged { boxSize = it }
                            .pointerInput(Unit) {
                                detectTapGestures { offset ->
                                    if (boxSize.width > 0 && boxSize.height > 0) {
                                        focusAt = offset
                                        focusNonce++
                                        StreamState.requestFocus(offset.x / boxSize.width, offset.y / boxSize.height)
                                    }
                                }
                            }
                            .pointerInput(Unit) {
                                detectTransformGestures { _, _, zoom, _ ->
                                    if (zoom != 1f) {
                                        val current = StreamState.overrides.value.zoomRatio
                                        StreamState.setZoom((current * zoom).coerceIn(1f, 20f))
                                    }
                                }
                            },
                    )
                    focusAt?.let { pos ->
                        LaunchedEffect(focusNonce) { delay(700); focusAt = null }
                        Box(
                            Modifier
                                .offset { IntOffset((pos.x - 28).roundToInt(), (pos.y - 28).roundToInt()) }
                                .size(56.dp)
                                .border(2.dp, Color.White, CircleShape),
                        )
                    }
                } else Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) { Text("Preview off (saves battery)", color = FlowCamColors.TextSecondary, fontSize = 13.sp) }

                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier
                            .background(Color(0xC70B0D10), RoundedCornerShape(999.dp))
                            .border(1.dp, Color(0xFF2A3038), RoundedCornerShape(999.dp))
                            .padding(12.dp, 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).background(Color(0xFFFF6B6B), CircleShape))
                        Text("LIVE", color = FlowCamColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                        Text(" · $linkLabel", color = Color(0xFFC9D0D8), fontSize = 13.sp)
                    }
                    Text(
                        formatElapsed(elapsedSec),
                        color = Color(0xFFC9D0D8),
                        fontSize = 12.sp,
                        fontFamily = FlowCamType.Mono,
                        modifier = Modifier
                            .background(Color(0xC70B0D10), RoundedCornerShape(999.dp))
                            .border(1.dp, Color(0xFF2A3038), RoundedCornerShape(999.dp))
                            .padding(10.dp, 7.dp),
                    )
                }

                Row(
                    Modifier.align(Alignment.BottomStart).padding(16.dp, 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Chip("${ui.stats.resolution.ifBlank { "—" }} · ${ui.stats.codec.ifBlank { "—" }}")
                    if (ui.recording) Chip("● REC backup", color = Color(0xFFFF8A8A))
                }

                // fps/bitrate/buffer live on the feed itself now, not in the controls panel below
                // — glanceable without scrolling, and it frees up real controls-panel space.
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(top = 54.dp, end = 16.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Chip("%.0f fps".format(ui.stats.fps))
                    Chip("%.1f Mb/s".format(ui.stats.bitrateKbps / 1000.0))
                    Chip("%.0fms buf".format(ui.stats.obsBufferMs))
                }

                // Floats over the video rather than taking its own layout space, so toggling it
                // doesn't shrink the preview the way the old fixed controls panel did.
                Column(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(16.dp, 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Stealth lives only here now, not in the controls panel below — it's a
                    // quick feed action, same as swap/photo/fullscreen, not a settings toggle.
                    IconButton(
                        onClick = onStealth,
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0x66000000), CircleShape)
                            .border(1.dp, Color(0x40FFFFFF), CircleShape),
                    ) {
                        Icon(Icons.Outlined.VisibilityOff, contentDescription = "Stealth", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { fullscreen = !fullscreen },
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0x66000000), CircleShape)
                            .border(1.dp, Color(0x40FFFFFF), CircleShape),
                    ) {
                        Icon(
                            if (fullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                            contentDescription = if (fullscreen) "Exit fullscreen" else "Fullscreen",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Zoom slider + swap camera: both on the feed only, nowhere in the controls
                // panel — mirrors a DroidCam-style vertical zoom bar, oriented vertically since
                // the feed itself is portrait.
                Column(
                    Modifier.align(Alignment.CenterEnd).padding(end = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    VerticalSlider(
                        value = overrides.zoomRatio,
                        range = ZOOM_MIN..ZOOM_MAX,
                        label = "%.1fx".format(overrides.zoomRatio),
                    ) { StreamState.setZoom(it) }
                    IconButton(
                        onClick = { StreamState.setUseFrontCamera(!overrides.useFrontCamera) },
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0x66000000), CircleShape)
                            .border(1.dp, Color(0x40FFFFFF), CircleShape),
                    ) {
                        Icon(Icons.Outlined.Cameraswitch, contentDescription = "Swap camera", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }

                // Mic moved here from the controls panel, deliberately with no border/background
                // (unlike the swap/photo/fullscreen buttons) — it's a live status indicator you
                // glance at, not a chrome-y button, so tint alone (brightening with the live mic
                // level) carries the "is it actually picking up sound" cue.
                IconButton(
                    onClick = { StreamState.setMicMuted(!overrides.micMuted) },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(top = 54.dp, start = 16.dp)
                        .size(36.dp),
                ) {
                    val micTint = when {
                        overrides.micMuted -> Color(0xFFFF8A8A)
                        else -> lerp(Color(0xFFC9D0D8), FlowCamColors.Accent, (ui.stats.micLevel * 6f).coerceIn(0f, 1f))
                    }
                    Icon(
                        if (overrides.micMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                        contentDescription = if (overrides.micMuted) "Unmute mic" else "Mute mic",
                        tint = micTint,
                        modifier = Modifier.size(20.dp),
                    )
                }

                // Exposure slider + photo capture: mirrors the zoom+swap group on the opposite
                // edge, same vertical-slider-plus-icon shape. Compensates for the phone's
                // auto-exposure fighting bright/dark rooms without needing OBS-side color
                // correction afterward.
                Column(
                    Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    VerticalSlider(
                        value = overrides.exposureComp.toFloat(),
                        range = -6f..6f,
                        label = "%+d".format(overrides.exposureComp),
                    ) { StreamState.setExposureComp(it.roundToInt()) }
                    // Box, not a plain IconButton, so the result banner below can anchor to the
                    // button's own position — it used to be a fixed offset from the edge, which
                    // broke once the button moved below the new exposure slider.
                    Box {
                        IconButton(
                            onClick = { StreamState.capturePhoto() },
                            modifier = Modifier
                                .size(44.dp)
                                .background(Color(0x66000000), CircleShape)
                                .border(1.dp, Color(0x40FFFFFF), CircleShape),
                        ) {
                            Icon(Icons.Outlined.PhotoCamera, contentDescription = "Take photo", tint = Color.White, modifier = Modifier.size(22.dp))
                        }
                        // Banner keyed on the result's nonce: a fresh capture (even tapping the
                        // button again right away) gets its own nonce, so this re-shows and
                        // restarts its own auto-hide timer instead of silently extending a stale one.
                        ui.lastPhotoResult?.let { result ->
                            var visible by remember(result.nonce) { mutableStateOf(true) }
                            LaunchedEffect(result.nonce) { delay(1800); visible = false }
                            if (visible) {
                                Text(
                                    if (result.ok) "Photo saved" else "Couldn't save photo",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .offset(x = 52.dp)
                                        .background(if (result.ok) Color(0xCC1E7A4F) else Color(0xCC7A1E1E), RoundedCornerShape(999.dp))
                                        .padding(10.dp, 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (!fullscreen) Column(
                Modifier
                    .fillMaxWidth()
                    .background(FlowCamColors.Bg)
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(14.dp, 8.dp, 14.dp, 10.dp),
            ) {
                StatGrid(ui.stats)

                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "Battery ${ui.stats.battery}%${if (ui.stats.charging) " · charging" else ""}",
                        color = FlowCamColors.TextSecondary, fontSize = 10.sp,
                    )
                    Text("Dropped frames ${ui.stats.dropped}", color = FlowCamColors.TextSecondary, fontSize = 10.sp)
                }

                Spacer(Modifier.height(5.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    ActionTile(
                        if (overrides.torchOn) Icons.Outlined.FlashOn else Icons.Outlined.FlashOff,
                        "Torch", active = overrides.torchOn, interactive = true, modifier = Modifier.weight(1f),
                    ) { StreamState.setTorch(!overrides.torchOn) }
                    ActionTile(
                        Icons.Outlined.ScreenRotation,
                        "Rotate ${overrides.rotationAdjustDeg}°", active = overrides.rotationAdjustDeg != 0, interactive = true,
                        modifier = Modifier.weight(1f),
                    ) {
                        // Full 4-way +90 cycle: all four states are legitimate (which one is
                        // "upright" depends on the device's camera HAL, confirmed to vary even
                        // in whether SENSOR_ORIENTATION needs adding at all — see restartVideo()),
                        // so there's no single pair worth hiding.
                        StreamState.setRotationAdjust(overrides.rotationAdjustDeg + 90)
                    }
                    // Preview was previously paired with Stealth here; Stealth moved to a feed
                    // icon (bottom-right), Mic moved to a feed icon (top-left) — neither lives in
                    // the controls panel anymore.
                    ActionTile(
                        if (showPreview) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                        "Preview", active = showPreview, interactive = true, modifier = Modifier.weight(1f),
                    ) { onTogglePreview(!showPreview) }
                }
                Text(
                    "Feed still rotated wrong? Tap Rotate until it looks right — it's remembered for next time.",
                    color = FlowCamColors.TextMuted,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 5.dp),
                )

                Spacer(Modifier.height(8.dp))
                DangerButton("Stop streaming", onClick = onStop)
            }
        }
    }
}

private const val ZOOM_MIN = 1f
private const val ZOOM_MAX = 8f // slider range; pinch-to-zoom on the preview can still go further

/** DroidCam-style slider, oriented vertically (our feed is portrait, unlike DroidCam's
 * landscape-first layout) — a filled track you can tap or drag anywhere on to jump straight to
 * that value, with the current fill height as the only "thumb". Shared by zoom and exposure
 * compensation, which only differ in range and label formatting. */
@Composable
private fun VerticalSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    label: String,
    modifier: Modifier = Modifier,
    onValueChange: (Float) -> Unit,
) {
    var trackHeightPx by remember { mutableFloatStateOf(0f) }
    val fraction = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)

    fun fromY(y: Float) {
        if (trackHeightPx <= 0f) return
        val f = 1f - (y / trackHeightPx).coerceIn(0f, 1f)
        onValueChange(range.start + f * (range.endInclusive - range.start))
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            label,
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FlowCamType.Mono,
            modifier = Modifier
                .background(Color(0x66000000), RoundedCornerShape(999.dp))
                .padding(7.dp, 3.dp),
        )
        Box(
            modifier
                .padding(top = 8.dp)
                .width(30.dp)
                .height(150.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat() }
                .background(Color(0x66000000), RoundedCornerShape(15.dp))
                .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(15.dp))
                // Low-level awaitFirstDown+drag (not detectDragGestures) so the slider reacts to
                // the initial touch immediately — a plain tap-no-movement wouldn't trigger
                // detectDragGestures' onDragStart at all, since that waits for touch-slop.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fromY(down.position.y)
                        drag(down.id) { change ->
                            fromY(change.position.y)
                            change.consume()
                        }
                    }
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(fraction)
                    .background(FlowCamColors.Accent, RoundedCornerShape(15.dp)),
            )
        }
    }
}

// fps/Bitrate/OBS buffer moved to a transparent overlay on the feed itself (see LiveScreen) —
// Round trip/Packet loss/Heat are what's left, and now fit in one row instead of two.
@Composable
private fun StatGrid(stats: UiStats) {
    val heat = thermalWords.getOrElse(stats.thermalStatus) { "?" }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StatTile("Round trip", "%.1f".format(stats.rttMs), "ms", modifier = Modifier.weight(1f))
        StatTile("Packet loss", "%.1f".format(stats.lossPct), "%", valueColor = FlowCamColors.Accent, modifier = Modifier.weight(1f))
        androidx.compose.foundation.layout.Column(
            Modifier
                .weight(1f)
                .background(FlowCamColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, FlowCamColors.ElevatedBorder, RoundedCornerShape(10.dp))
                .padding(10.dp, 7.dp),
        ) {
            Text("Heat", color = FlowCamColors.TextSecondary, fontSize = 10.sp)
            Text(heat, color = FlowCamColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 1.dp))
        }
    }
}

@Composable
private fun ActionTile(
    icon: ImageVector, label: String, active: Boolean, interactive: Boolean, modifier: Modifier = Modifier,
    level: Float? = null, onClick: () -> Unit,
) {
    val tint = when {
        !interactive -> FlowCamColors.TextMuted
        active -> FlowCamColors.Accent
        else -> FlowCamColors.TextSecondary
    }
    val border = when {
        level != null -> lerp(FlowCamColors.SurfaceBorder, FlowCamColors.Accent, level.coerceIn(0f, 1f))
        interactive && active -> FlowCamColors.Accent
        else -> FlowCamColors.SurfaceBorder
    }
    Column(
        modifier
            .height(40.dp)
            .background(FlowCamColors.Surface, RoundedCornerShape(10.dp))
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .let { if (interactive) it.clickable(onClick = onClick) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(14.dp))
        Text(label, color = tint, fontSize = 9.sp, modifier = Modifier.padding(top = 1.dp))
    }
}

@Composable
private fun Chip(text: String, color: Color = Color(0xFFC9D0D8)) {
    Text(
        text,
        color = color,
        fontSize = 11.sp,
        fontFamily = FlowCamType.Mono,
        modifier = Modifier
            .background(Color(0xC70B0D10), RoundedCornerShape(6.dp))
            .border(1.dp, Color(0xFF2A3038), RoundedCornerShape(6.dp))
            .padding(7.dp, 4.dp),
    )
}

private fun formatElapsed(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return "%02d:%02d:%02d".format(h, m, s)
}

/** SurfaceView (not TextureView): composited by the display hardware, no extra GPU copy. */
@Composable
private fun PreviewSurface(modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).apply {
                // Camera2 needs a supported output size for a SurfaceView target; 1280x720 is
                // supported everywhere and the view scales it (preview resolution is irrelevant).
                holder.setFixedSize(1280, 720)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = Unit
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hh: Int) {
                        StreamState.setPreview(PreviewTarget(h.surface, w, hh))
                    }
                    override fun surfaceDestroyed(h: SurfaceHolder) {
                        StreamState.setPreview(null)
                    }
                })
            }
        },
        modifier = modifier.fillMaxSize(),
    )
}
