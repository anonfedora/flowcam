package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeviceThermostat
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.core.Pairing
import app.flowcam.stream.StreamUiState
import app.flowcam.ui.components.DangerButton
import app.flowcam.ui.components.SecondaryButton
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

/** Shown when the link drops after streaming was already live. Matches Reconnecting.dc.html. */
@Composable
fun ReconnectingScreen(
    ui: StreamUiState,
    paired: Pairing?,
    onRetry: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(300.dp).background(FlowCamColors.Elevated)) {
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(16.dp)
                        .background(Color(0xD90B0D10), RoundedCornerShape(999.dp))
                        .border(1.dp, FlowCamColors.WarnBorder, RoundedCornerShape(999.dp))
                        .padding(12.dp, 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).background(FlowCamColors.Warn, CircleShape))
                    Text("RECONNECTING", color = FlowCamColors.Warn, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                }

                Column(
                    Modifier.align(Alignment.Center).padding(24.dp, 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(44.dp), color = FlowCamColors.Warn, trackColor = FlowCamColors.SurfaceBorder, strokeWidth = 4.dp)
                    Text(
                        "Link lost. Reconnecting…",
                        color = FlowCamColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FlowCamType.HeadingWeight,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        "OBS keeps your last frame on screen. The picture comes back as soon as the link does.",
                        color = Color(0xFFC9D0D8),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        ui.detail.ifBlank { "Reconnecting…" },
                        color = FlowCamColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FlowCamType.Mono,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }

            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(20.dp, 14.dp, 20.dp, 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (ui.stats.qualityStep > 0) {
                    NoticeCard(
                        icon = Icons.Outlined.DeviceThermostat,
                        title = "Phone is getting warm",
                        body = "Switched to ${ui.stats.resolution.ifBlank { "a lower setting" }} so the feed stays smooth. Full quality returns after it cools.",
                        accent = FlowCamColors.Warn,
                        bg = FlowCamColors.WarnBg,
                        border = FlowCamColors.WarnBorder,
                    )
                }
                if (ui.wifi24GHz) {
                    NoticeCard(
                        icon = Icons.Outlined.Wifi,
                        title = "You're on 2.4 GHz Wi-Fi",
                        body = "Switch to a 5 GHz network or plug in a USB cable for a steadier picture.",
                        accent = FlowCamColors.Info,
                        bg = FlowCamColors.Surface,
                        border = FlowCamColors.SurfaceBorder,
                    )
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(FlowCamColors.Surface, RoundedCornerShape(14.dp))
                        .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        "QUICK CHECKS",
                        color = FlowCamColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp,
                    )
                    val host = paired?.host ?: "your PC"
                    listOf(
                        "Is OBS still open on $host?",
                        "Did the USB cable come loose?",
                        "Are both devices on the same Wi-Fi?",
                    ).forEach { line ->
                        Text("•  $line", color = Color(0xFFC9D0D8), fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                }

                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Retry now", modifier = Modifier.weight(1f), onClick = onRetry)
                    DangerButton("Stop", modifier = Modifier.weight(1f), onClick = onStop)
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, accent: Color, bg: Color, border: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(14.dp))
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(body, color = Color(0xFFC9D0D8), fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 3.dp))
        }
    }
}
