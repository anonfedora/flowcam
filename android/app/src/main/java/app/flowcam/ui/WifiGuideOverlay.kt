package app.flowcam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.ui.theme.FlowCamColors
import kotlin.math.roundToInt

/**
 * A coach-mark, not a modal: dims the whole screen except a cutout around a real on-screen
 * control, with a callout next to it. There's no "Next" button here on purpose — the only way
 * past a step is to actually tap the real, highlighted control (what the control does is
 * completely unaffected by this overlay; it's purely a dimmed decoration drawn on top with no
 * pointer-input handling of its own outside the small "Skip tour" label, so taps on the
 * highlighted area reach the real button underneath exactly as if this overlay weren't there).
 *
 * [bounds] is the target's position in this overlay's own root coordinate space (from
 * `Modifier.onGloballyPositioned { it.boundsInRoot() }` on the real control, where that control
 * and this overlay share the same root — i.e. both inside the same top-level Box). Pass null
 * while the target hasn't been measured yet (first composition) to render nothing rather than a
 * full scrim with no hole.
 */
@Composable
fun SpotlightOverlay(bounds: Rect?, title: String, text: String, onSkip: () -> Unit) {
    if (bounds == null) return
    val density = LocalDensity.current
    val padPx = with(density) { 10.dp.toPx() }
    val cornerPx = with(density) { 16.dp.toPx() }
    val hole = Rect(
        bounds.left - padPx, bounds.top - padPx,
        bounds.right + padPx, bounds.bottom + padPx,
    )

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
            drawRect(Color(0xCC000000))
            drawRoundRect(
                color = Color.Transparent,
                topLeft = Offset(hole.left, hole.top),
                size = Size(hole.width, hole.height),
                cornerRadius = CornerRadius(cornerPx),
                blendMode = BlendMode.Clear,
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                color = FlowCamColors.Accent,
                topLeft = Offset(hole.left, hole.top),
                size = Size(hole.width, hole.height),
                cornerRadius = CornerRadius(cornerPx),
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        // Callout below the hole if there's room, otherwise above it. The card's real height
        // isn't known until after it's laid out, so "above" uses a fixed estimate rather than a
        // second measurement pass — an approximation, not pixel-perfect, but this is decoration.
        val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
        val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
        val cardWidthPx = with(density) { 280.dp.toPx() }
        val marginPx = with(density) { 16.dp.toPx() }
        val estimatedCalloutHeightPx = with(density) { 120.dp.toPx() }
        val below = hole.bottom + padPx + estimatedCalloutHeightPx < screenHeightPx
        val calloutY = if (below) hole.bottom + padPx else hole.top - padPx - estimatedCalloutHeightPx
        // Anchored to the hole's left edge normally, but clamped so a right-aligned target (like
        // a "Pair" link near the screen edge) doesn't push the card off-screen.
        val maxCalloutX = (screenWidthPx - cardWidthPx - marginPx).coerceAtLeast(marginPx)
        val calloutX = hole.left.coerceIn(marginPx, maxCalloutX)
        Box(
            Modifier
                .offset { IntOffset(calloutX.roundToInt(), calloutY.roundToInt()) }
                .widthIn(max = 280.dp)
                .background(FlowCamColors.Surface, RoundedCornerShape(14.dp))
                .padding(14.dp),
        ) {
            Column {
                Text(title, color = FlowCamColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(text, color = FlowCamColors.TextSecondary, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
                Text(
                    "Skip tour",
                    color = FlowCamColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 10.dp).clickable(onClick = onSkip),
                )
            }
        }
    }
}
