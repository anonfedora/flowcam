package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.MainActivity
import app.flowcam.core.Pairing
import app.flowcam.pairing.QrPairing
import app.flowcam.settings.AppSettings
import app.flowcam.ui.components.BottomNav
import app.flowcam.ui.components.NavTab
import app.flowcam.ui.components.SecondaryButton
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

@Composable
fun PairingScreen(
    activity: MainActivity,
    settings: AppSettings,
    onEnterManually: () -> Unit,
    onNavigateTab: (NavTab) -> Unit,
) {
    var paired by remember { mutableStateOf(settings.pairing) }
    var showGuide by remember { mutableStateOf(!settings.wifiGuideSeen) }
    var qrBounds by remember { mutableStateOf<Rect?>(null) }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = FlowCamColors.Bg,
        bottomBar = { BottomNav(current = NavTab.PAIR, onSelect = onNavigateTab) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp, 20.dp, 20.dp, 4.dp),
        ) {
            Text("Pair with OBS", color = FlowCamColors.TextPrimary, fontSize = 24.sp, fontWeight = FlowCamType.HeadingWeight)

            Spacer(Modifier.height(16.dp))
            Text(
                buildAnnotatedString {
                    append("In OBS, open ")
                    withStyle(SpanStyle(color = FlowCamColors.TextPrimary, fontWeight = FontWeight.SemiBold)) { append("Tools › FlowCam Pairing") }
                    append(" and point your camera at the code.")
                },
                color = FlowCamColors.TextSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )

            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .onGloballyPositioned { qrBounds = it.boundsInRoot() }
                    .background(FlowCamColors.Elevated, RoundedCornerShape(20.dp))
                    .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(20.dp))
                    // Doesn't mark the tour seen here: the final step ("Start streaming") is
                    // back on Main, reached after a successful scan pops back to it.
                    .clickable { QrPairing.scan(activity) { p -> if (p != null) { settings.pairing = p; paired = p } } },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, tint = FlowCamColors.Accent, modifier = Modifier.size(64.dp))
                    Text("Tap to scan", color = Color(0xFFC9D0D8), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                }
            }

            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StepRow(1, "Phone and PC on the same Wi-Fi (5 GHz is best)")
                StepRow(2, "Scan once. FlowCam remembers this PC")
                StepRow(3, "USB needs no pairing: just plug in")
            }

            if (paired != null) {
                Spacer(Modifier.height(16.dp))
                PairedRow(paired!!) { settings.pairing = null; paired = null }
            }

            Spacer(Modifier.height(16.dp))
            SecondaryButton("Enter IP and PIN instead", onClick = onEnterManually)
            Spacer(Modifier.height(12.dp))
        }
    }
    if (showGuide && paired == null) {
        SpotlightOverlay(
            bounds = qrBounds,
            title = "Scan the code",
            text = "In OBS: Tools › FlowCam Pairing shows a QR code. Tap here, then scan it.",
            onSkip = { settings.wifiGuideSeen = true; showGuide = false },
        )
    }
    }
}

@Composable
private fun StepRow(number: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(24.dp).background(FlowCamColors.Elevated, CircleShape).border(1.dp, FlowCamColors.SurfaceBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("$number", color = FlowCamColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        Text(text, color = Color(0xFFC9D0D8), fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun PairedRow(paired: Pairing, onForget: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(FlowCamColors.Surface, RoundedCornerShape(14.dp))
            .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(14.dp))
            .padding(14.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(paired.host, color = FlowCamColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "paired · ${paired.host}",
                color = FlowCamColors.TextSecondary,
                fontSize = 12.sp,
                fontFamily = FlowCamType.Mono,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            "Forget",
            color = Color(0xFFFF8A8A),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clickable(onClick = onForget).padding(4.dp),
        )
    }
}
