package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.core.ConnectMode
import app.flowcam.core.LinkState
import app.flowcam.core.Pairing
import app.flowcam.stream.StreamUiState
import app.flowcam.ui.components.BackHeader
import app.flowcam.ui.components.SecondaryButton
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

/** "Looking for OBS…" — shown while StreamService is starting, before the first connection. */
@Composable
fun ConnectingScreen(
    ui: StreamUiState,
    mode: ConnectMode,
    paired: Pairing?,
    onCancel: () -> Unit,
    onEnterManually: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp, 20.dp, 20.dp, 24.dp)) {
            BackHeader("Connecting", onBack = onCancel)

            Box(Modifier.fillMaxWidth().padding(top = 28.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(140.dp),
                    color = FlowCamColors.Accent,
                    trackColor = FlowCamColors.SurfaceBorder,
                    strokeWidth = 3.dp,
                )
                Box(
                    Modifier.size(56.dp).background(FlowCamColors.Surface, CircleShape).border(1.dp, FlowCamColors.SurfaceBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = FlowCamColors.Accent) }
            }

            Text(
                "Looking for OBS…",
                color = FlowCamColors.TextPrimary,
                fontSize = 26.sp,
                fontWeight = FlowCamType.HeadingWeight,
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Text(
                "Keep OBS open with the FlowCam plugin installed.",
                color = FlowCamColors.TextSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )

            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp)
                    .background(FlowCamColors.Surface, RoundedCornerShape(16.dp))
                    .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(16.dp)),
            ) {
                val usbStatus = when {
                    mode == ConnectMode.WIFI -> "Skipped"
                    ui.link == LinkState.CONNECTED_USB -> "Connected"
                    else -> "Checking…"
                }
                val wifiStatus = when {
                    mode == ConnectMode.USB -> "Skipped"
                    ui.link == LinkState.CONNECTED_WIFI -> "Connected"
                    ui.link == LinkState.SEARCHING || ui.link == LinkState.CONNECTING -> "Active"
                    else -> "Searching"
                }
                TransportRow("USB", usbStatus, isLast = false)
                TransportRow("Wi-Fi", wifiStatus, isLast = true)
            }

            if (paired != null) {
                Text(
                    "FOUND",
                    color = FlowCamColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                    modifier = Modifier.padding(top = 22.dp, bottom = 10.dp),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(FlowCamColors.Surface, RoundedCornerShape(16.dp))
                        .border(1.dp, FlowCamColors.Accent, RoundedCornerShape(16.dp))
                        .padding(14.dp, 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(40.dp).background(FlowCamColors.Elevated, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = FlowCamColors.TextSecondary, modifier = Modifier.size(20.dp)) }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text("OBS on ${paired.host}", color = FlowCamColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${paired.host} · paired",
                            color = FlowCamColors.TextSecondary,
                            fontSize = 12.sp,
                            fontFamily = FlowCamType.Mono,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Text(ui.detail.ifBlank { "Connecting…" }, color = FlowCamColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.weight(1f))

            Text(
                "Can't find it? Enter IP manually",
                color = FlowCamColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onEnterManually).padding(12.dp),
            )
            Spacer(Modifier.height(6.dp))
            SecondaryButton("Cancel", onClick = onCancel)
        }
    }
}

@Composable
private fun TransportRow(label: String, status: String, isLast: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Wifi, contentDescription = null, tint = FlowCamColors.TextSecondary, modifier = Modifier.size(20.dp))
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(label, color = FlowCamColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            status,
            color = if (status == "Active" || status == "Connected") FlowCamColors.Accent else FlowCamColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
