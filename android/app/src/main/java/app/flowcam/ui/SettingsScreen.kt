package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.MainActivity
import app.flowcam.settings.AppSettings
import app.flowcam.stream.StreamUiState
import app.flowcam.ui.components.AbrBiasSelector
import app.flowcam.ui.components.BottomNav
import app.flowcam.ui.components.ConnectionModeSelector
import app.flowcam.ui.components.InfoRow
import app.flowcam.ui.components.NavTab
import app.flowcam.ui.components.SectionLabel
import app.flowcam.ui.components.ToggleRow
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

@Composable
fun SettingsScreen(
    activity: MainActivity,
    settings: AppSettings,
    ui: StreamUiState,
    onNavigateTab: (NavTab) -> Unit,
) {
    var mode by remember { mutableStateOf(settings.mode) }
    var abrBias by remember { mutableStateOf(settings.abrBias) }
    var showPreview by remember { mutableStateOf(settings.showPreview) }
    var showStats by remember { mutableStateOf(settings.showStats) }
    var unprocessedMic by remember { mutableStateOf(settings.unprocessedMic) }
    var keepScreenOn by remember { mutableStateOf(settings.keepScreenOn) }
    var autoDimOnHeat by remember { mutableStateOf(settings.autoDimOnHeat) }
    var autoStartOnBoot by remember { mutableStateOf(settings.autoStartOnBoot) }

    Scaffold(
        containerColor = FlowCamColors.Bg,
        bottomBar = { BottomNav(current = NavTab.SETTINGS, onSelect = onNavigateTab) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp, 20.dp, 20.dp, 4.dp)) {
            Text("Settings", color = FlowCamColors.TextPrimary, fontSize = 24.sp, fontWeight = FlowCamType.HeadingWeight)
            Spacer(Modifier.height(16.dp))

            Row(
                Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF101A15), RoundedCornerShape(14.dp)).padding(14.dp),
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = FlowCamColors.Accent, modifier = Modifier.size(18.dp))
                Text(
                    "Resolution, frame rate, codec, bitrate and camera controls are set from the FlowCam source in OBS.",
                    color = androidx.compose.ui.graphics.Color(0xFFC9D0D8),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }

            Section("Connection") {
                ConnectionModeSelector(mode = mode, onSelect = { mode = it; settings.mode = it })
                Text(
                    "Auto tries USB first, then Wi-Fi.",
                    color = FlowCamColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "Stream priority",
                    color = FlowCamColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                )
                AbrBiasSelector(bias = abrBias, onSelect = { abrBias = it; settings.abrBias = it })
                Text(
                    "Quality tolerates a worse network before lowering bitrate; Latency backs off " +
                        "sooner. Takes effect on the next Start streaming.",
                    color = FlowCamColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                ToggleRow(
                    "Start streaming on boot",
                    "Only after a reboot — plugging in USB while the app is already closed can't " +
                        "reliably trigger this on Android, so that case isn't covered",
                    autoStartOnBoot,
                ) { autoStartOnBoot = it; settings.autoStartOnBoot = it }
            }

            Section("Audio") {
                ToggleRow("Raw microphone", "Skip noise suppression and echo cancelling", unprocessedMic) {
                    unprocessedMic = it; settings.unprocessedMic = it
                }
            }

            Section("Display") {
                ToggleRow("Show preview", "Turn off to save battery and heat", showPreview) { showPreview = it; settings.showPreview = it }
                ToggleRow("Stats overlay", checked = showStats, onChange = { showStats = it; settings.showStats = it })
                ToggleRow("Keep screen on", checked = keepScreenOn, onChange = {
                    keepScreenOn = it; settings.keepScreenOn = it
                    activity.applyKeepScreenOn(it)
                })
            }

            Section("Performance") {
                InfoRow("Heat protection", subtitle = "Lowers quality before the phone throttles", value = "On")
                ToggleRow(
                    "Auto-dim on heat",
                    "Engage Stealth automatically once the phone starts throttling",
                    autoDimOnHeat,
                ) { autoDimOnHeat = it; settings.autoDimOnHeat = it }
                InfoRow(
                    "Backup recording",
                    subtitle = "Turn on in the FlowCam source in OBS",
                    value = if (ui.recording) "On" else "Off",
                )
            }

            Text(
                "FlowCam 0.1.0 · protocol v1",
                color = FlowCamColors.TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Spacer(Modifier.height(16.dp))
    SectionLabel(title)
    Column(
        Modifier
            .fillMaxWidth()
            .background(FlowCamColors.Surface, RoundedCornerShape(14.dp))
            .padding(12.dp, 4.dp),
    ) { content() }
}
