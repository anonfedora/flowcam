package app.flowcam.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.ui.theme.FlowCamColors

/** Small back-arrow + label row used by Connecting/ManualConnect-style screens. */
@Composable
fun BackHeader(label: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = FlowCamColors.TextSecondary)
        }
        Text(label, color = FlowCamColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Uppercase section label, e.g. "CONNECTION". */
@Composable
fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        color = FlowCamColors.TextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

/** A card-styled row with a label/subtitle and a real on/off switch (settings-style toggles). */
@Composable
fun ToggleRow(label: String, subtitle: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(label, color = FlowCamColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Text(subtitle, color = FlowCamColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = FlowCamColors.Accent, checkedThumbColor = FlowCamColors.AccentOnLight),
        )
    }
}

/**
 * Static label/subtitle/value row for controls that aren't locally interactive (OBS-driven
 * values, or settings with no on/off state). Never clickable/focusable.
 *
 * TODO: Local overrides: phone-side Torch/Lens/Mic with last-change-wins, state echoed to OBS.
 */
@Composable
fun InfoRow(label: String, subtitle: String? = null, value: String? = null, muted: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(
                label,
                color = if (muted) FlowCamColors.TextSecondary else FlowCamColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            if (subtitle != null) {
                Text(subtitle, color = FlowCamColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (value != null) {
            Text(value, color = FlowCamColors.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** One tile of the Live screen's 3x2 stat grid. */
@Composable
fun StatTile(label: String, value: String, unit: String, valueColor: Color = FlowCamColors.TextPrimary, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Column(
        modifier
            .background(FlowCamColors.Surface, RoundedCornerShape(10.dp))
            .border(1.dp, FlowCamColors.ElevatedBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(label, color = FlowCamColors.TextSecondary, fontSize = 10.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = valueColor, fontSize = 15.sp, fontFamily = app.flowcam.ui.theme.FlowCamType.Mono)
            Text(" $unit", color = FlowCamColors.TextSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = FlowCamColors.Accent, contentColor = FlowCamColors.AccentOnLight),
    ) { Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
}

@Composable
fun DangerButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(54.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = FlowCamColors.DangerBg, contentColor = FlowCamColors.Danger),
        border = androidx.compose.foundation.BorderStroke(1.dp, FlowCamColors.DangerBorder),
    ) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, FlowCamColors.TextMuted),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = FlowCamColors.TextPrimary),
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

enum class NavTab(val route: String, val label: String) {
    STREAM("main", "Stream"),
    PAIR("pairing", "Pair"),
    SETTINGS("settings", "Settings"),
}

/** Bottom nav shown only on Main/Pairing/Settings, matching the mockups. */
@Composable
fun BottomNav(current: NavTab, onSelect: (NavTab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(FlowCamColors.NavBg)
            .border(0.dp, Color.Transparent)
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .padding(bottom = 10.dp),
    ) {
        NavTab.entries.forEach { tab ->
            val selected = tab == current
            val icon = when (tab) {
                NavTab.STREAM -> Icons.Outlined.Videocam
                NavTab.PAIR -> Icons.Outlined.Link
                NavTab.SETTINGS -> Icons.Outlined.Settings
            }
            androidx.compose.foundation.layout.Column(
                Modifier
                    .weight(1f)
                    .clickable { onSelect(tab) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(icon, contentDescription = tab.label, tint = if (selected) FlowCamColors.Accent else FlowCamColors.TextSecondary)
                Spacer(Modifier.height(4.dp))
                Text(
                    tab.label,
                    color = if (selected) FlowCamColors.Accent else FlowCamColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}

/** Small round status dot (used by status cards, LIVE badges, etc). */
@Composable
fun StatusDot(color: Color, size: androidx.compose.ui.unit.Dp = 10.dp) {
    Box(Modifier.size(size).background(color, CircleShape))
}

/** Shared N-way segmented control shape — used for connection mode and ABR quality/latency bias,
 * which only differ in their option list and labels. */
@Composable
fun <T> SegmentedSelector(options: List<T>, selected: T, label: (T) -> String, enabled: Boolean = true, onSelect: (T) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(FlowCamColors.Surface, RoundedCornerShape(14.dp))
            .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(14.dp))
            .padding(4.dp),
    ) {
        for (opt in options) {
            val isSelected = opt == selected
            Box(
                Modifier
                    .weight(1f)
                    .height(44.dp)
                    .background(if (isSelected) Color(0xFF232831) else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable(enabled = enabled) { onSelect(opt) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(opt),
                    color = if (isSelected) FlowCamColors.TextPrimary else FlowCamColors.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}

/** The Auto/USB/Wi-Fi segmented control shown on Main and Settings. */
@Composable
fun ConnectionModeSelector(mode: app.flowcam.core.ConnectMode, enabled: Boolean = true, onSelect: (app.flowcam.core.ConnectMode) -> Unit) {
    SegmentedSelector(
        options = listOf(app.flowcam.core.ConnectMode.AUTO, app.flowcam.core.ConnectMode.USB, app.flowcam.core.ConnectMode.WIFI),
        selected = mode,
        label = {
            when (it) {
                app.flowcam.core.ConnectMode.AUTO -> "Auto"
                app.flowcam.core.ConnectMode.USB -> "USB"
                app.flowcam.core.ConnectMode.WIFI -> "Wi-Fi"
            }
        },
        enabled = enabled,
        onSelect = onSelect,
    )
}

/** Quality/Balanced/Latency segmented control shown in Settings -> Connection. Biases the
 * phone-side ABR's congestion sensitivity (see flowcam_proto::abr::AbrBias) — separate from the
 * OBS-side jitter-buffer latency mode, which is its own control in the OBS plugin's properties. */
@Composable
fun AbrBiasSelector(bias: app.flowcam.core.AbrBias, enabled: Boolean = true, onSelect: (app.flowcam.core.AbrBias) -> Unit) {
    SegmentedSelector(
        options = listOf(app.flowcam.core.AbrBias.QUALITY, app.flowcam.core.AbrBias.BALANCED, app.flowcam.core.AbrBias.LATENCY),
        selected = bias,
        label = {
            when (it) {
                app.flowcam.core.AbrBias.QUALITY -> "Quality"
                app.flowcam.core.AbrBias.BALANCED -> "Balanced"
                app.flowcam.core.AbrBias.LATENCY -> "Latency"
            }
        },
        enabled = enabled,
        onSelect = onSelect,
    )
}
