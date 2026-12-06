package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.R
import app.flowcam.core.Pairing
import app.flowcam.settings.AppSettings
import app.flowcam.ui.components.BottomNav
import app.flowcam.ui.components.ConnectionModeSelector
import app.flowcam.ui.components.NavTab
import app.flowcam.ui.components.PrimaryButton
import app.flowcam.ui.components.SectionLabel
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

/** Home / "ready to stream" screen — matches Main.dc.html. Shown whenever not streaming. */
@Composable
fun MainScreen(
    settings: AppSettings,
    onStart: () -> Unit,
    onChangePairing: () -> Unit,
    onNavigateTab: (NavTab) -> Unit,
) {
    var mode by remember { mutableStateOf(settings.mode) }
    val paired = remember { settings.pairing }
    // Separate from the permissions Onboarding screen: a coach-mark tour of Wi-Fi pairing
    // specifically (USB needs none of it) — spotlights the real "Pair"/"Start streaming" controls
    // rather than a self-contained card, so progressing means actually tapping them. Shown once
    // on first launch (settings.wifiGuideSeen), re-openable from Help.
    var showGuide by remember { mutableStateOf(!settings.wifiGuideSeen) }
    var pairBounds by remember { mutableStateOf<Rect?>(null) }
    var startBounds by remember { mutableStateOf<Rect?>(null) }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = FlowCamColors.Bg,
        bottomBar = { BottomNav(current = NavTab.STREAM, onSelect = onNavigateTab) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp, 20.dp, 20.dp, 4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(32.dp).background(FlowCamColors.Accent, RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_flowcam),
                        contentDescription = null,
                        tint = FlowCamColors.AccentOnLight,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    "FlowCam",
                    color = FlowCamColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FlowCamType.HeadingWeight,
                    modifier = Modifier.padding(start = 10.dp).weight(1f),
                )
                IconButton(onClick = {
                    // Not just the local showGuide: Pairing's own spotlight independently checks
                    // the PERSISTED settings.wifiGuideSeen, which needs resetting too, or it'll
                    // show the tour here but go silent the moment you navigate to Pairing.
                    settings.wifiGuideSeen = false
                    showGuide = true
                }) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "Help", tint = FlowCamColors.TextSecondary)
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(FlowCamColors.Surface, RoundedCornerShape(16.dp))
                    .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(16.dp))
                    .padding(16.dp, 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(10.dp).background(FlowCamColors.TextMuted, CircleShape))
                Column(Modifier.padding(start = 12.dp)) {
                    Text("Ready to stream", color = FlowCamColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "OBS connects automatically when you start",
                        color = FlowCamColors.TextSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(390f / 196f)
                    .background(FlowCamColors.Elevated, RoundedCornerShape(16.dp))
                    .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(16.dp)),
            ) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Videocam, contentDescription = null, tint = FlowCamColors.TextMuted, modifier = Modifier.size(40.dp))
                    Text("Camera preview appears here", color = FlowCamColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                }
                Text(
                    "1080p · 30 fps · H.264",
                    color = FlowCamColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FlowCamType.Mono,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .background(FlowCamColors.Bg, RoundedCornerShape(6.dp))
                        .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(6.dp))
                        .padding(7.dp, 3.dp),
                )
            }

            Spacer(Modifier.height(14.dp))
            SectionLabel("Connection")
            ConnectionModeSelector(mode = mode, onSelect = { mode = it; settings.mode = it })
            Text(
                "Auto tries USB first, then Wi-Fi on the same network.",
                color = FlowCamColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(Modifier.height(14.dp))
            PairedDeviceRow(
                paired, onChangePairing,
                onPairTextPositioned = { pairBounds = it },
            )

            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                "Start streaming",
                modifier = Modifier.onGloballyPositioned { startBounds = it.boundsInRoot() },
                onClick = {
                    if (showGuide) { settings.wifiGuideSeen = true; showGuide = false }
                    onStart()
                },
            )
            Spacer(Modifier.height(12.dp))
        }
    }
    if (showGuide) {
        if (paired == null) {
            SpotlightOverlay(
                bounds = pairBounds,
                title = "Pair with OBS",
                text = "Tap here to pair with your computer over Wi-Fi — a QR code or an IP + PIN from OBS.",
                onSkip = { settings.wifiGuideSeen = true; showGuide = false },
            )
        } else {
            SpotlightOverlay(
                bounds = startBounds,
                title = "You're paired — go live",
                text = "Tap Start streaming to connect to OBS.",
                onSkip = { settings.wifiGuideSeen = true; showGuide = false },
            )
        }
    }
    }
}

@Composable
private fun PairedDeviceRow(paired: Pairing?, onChange: () -> Unit, onPairTextPositioned: (Rect) -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(FlowCamColors.Surface, RoundedCornerShape(16.dp))
            .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(16.dp))
            .padding(14.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).background(FlowCamColors.Elevated, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = FlowCamColors.TextSecondary, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                if (paired != null) "OBS on ${paired.host}" else "No PC paired yet",
                color = FlowCamColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (paired != null) "Paired · ${paired.host} · Wi-Fi" else "Pair once with a QR code or IP + PIN",
                color = FlowCamColors.TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            if (paired != null) "Change" else "Pair",
            color = FlowCamColors.Accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .onGloballyPositioned { onPairTextPositioned(it.boundsInRoot()) }
                .clickable { onChange() }
                .padding(4.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun MainScreenPreview() {
    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Text("Main", color = FlowCamColors.TextPrimary, modifier = Modifier.padding(24.dp))
    }
}
