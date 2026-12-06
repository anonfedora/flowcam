package app.flowcam.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/** Color tokens lifted verbatim from the "FlowCam App UI — Dark Mode" design export. */
object FlowCamColors {
    val Bg = Color(0xFF0B0D10)
    val Surface = Color(0xFF14171C)
    val SurfaceBorder = Color(0xFF262B33)
    val Elevated = Color(0xFF111418)
    val ElevatedBorder = Color(0xFF232831)
    val Divider = Color(0xFF20252C)

    val TextPrimary = Color(0xFFF2F4F7)
    val TextSecondary = Color(0xFF9AA3AE)
    val TextMuted = Color(0xFF6B7480)

    val Accent = Color(0xFF3DDC97)
    val AccentOnLight = Color(0xFF06130D) // text/icons drawn on top of an Accent fill
    val Warn = Color(0xFFFFB547)
    val WarnBg = Color(0xFF1F1A10)
    val WarnBorder = Color(0xFF4A3A1C)
    val Danger = Color(0xFFFF8A8A)
    val DangerBg = Color(0xFF2A1416)
    val DangerBorder = Color(0xFF5A2428)
    val Info = Color(0xFF6AA8FF)

    val NavBg = Color(0xFF0E1014)
    val NavBorder = Color(0xFF1E232A)
}

/** Design uses Space Grotesk for headings and JetBrains Mono for stats; approximated with
 * system fonts here (no bundled/downloaded font files in this pass). */
object FlowCamType {
    val Heading = FontFamily.Default
    val HeadingWeight = FontWeight.Bold
    val Mono = FontFamily.Monospace
}

@Composable
fun FlowCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = FlowCamColors.Accent,
            background = FlowCamColors.Bg,
            surface = FlowCamColors.Surface,
            onPrimary = FlowCamColors.AccentOnLight,
            onBackground = FlowCamColors.TextPrimary,
            onSurface = FlowCamColors.TextPrimary,
        ),
        content = content,
    )
}
