package app.flowcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowcam.core.Pairing
import app.flowcam.settings.AppSettings
import app.flowcam.ui.components.BackHeader
import app.flowcam.ui.components.PrimaryButton
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

/** Fallback when QR and mDNS are unavailable: type the IP and the 6-digit PIN shown in OBS. */
@Composable
fun ManualConnectScreen(onBack: () -> Unit, onSave: (Pairing) -> Unit) {
    var host by remember { mutableStateOf("") }
    val pin = remember { mutableStateListOf("", "", "", "", "", "") }
    var port by remember { mutableStateOf(AppSettings.PORT.toString()) }
    val pinValue = pin.joinToString("")
    val canConnect = host.isNotBlank() && pinValue.length == 6

    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp, 20.dp, 20.dp, 24.dp)) {
            BackHeader("Pair", onBack)

            Text(
                "Connect by IP",
                color = FlowCamColors.TextPrimary,
                fontSize = 26.sp,
                fontWeight = FlowCamType.HeadingWeight,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                "Use this when the QR code or auto-discovery doesn't work. Both values are shown in OBS under Tools › FlowCam Pairing.",
                color = FlowCamColors.TextSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier.padding(top = 8.dp),
            )

            Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                LabeledField("PC IP address") {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it.trim() },
                        placeholder = { Text("192.168.1.20", color = FlowCamColors.TextMuted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FlowCamType.Mono, fontSize = 17.sp, color = FlowCamColors.TextPrimary),
                        colors = fieldColors(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                LabeledField("6-digit PIN") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pin.forEachIndexed { i, digit ->
                            OutlinedTextField(
                                value = digit,
                                onValueChange = { v -> pin[i] = v.filter(Char::isDigit).take(1) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                textStyle = androidx.compose.ui.text.TextStyle(
                                    fontFamily = FlowCamType.Mono, fontSize = 22.sp, color = FlowCamColors.TextPrimary,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                ),
                                colors = fieldColors(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).height(56.dp),
                            )
                        }
                    }
                }

                LabeledField("Port (advanced)") {
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter(Char::isDigit).take(5) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FlowCamType.Mono, fontSize = 16.sp, color = FlowCamColors.TextSecondary),
                        colors = fieldColors(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp)
                    .background(FlowCamColors.Surface, RoundedCornerShape(14.dp))
                    .border(1.dp, FlowCamColors.SurfaceBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                Icon(Icons.Outlined.Lock, contentDescription = null, tint = FlowCamColors.TextSecondary, modifier = Modifier.size(20.dp))
                Text(
                    "The PIN stops other people on the network from sending video to your OBS. The link is encrypted.",
                    color = FlowCamColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }

            Spacer(Modifier.height(28.dp))
            PrimaryButton("Connect", enabled = canConnect) {
                onSave(Pairing(host = host, port = (port.toIntOrNull() ?: AppSettings.PORT).toUShort(), fingerprint = "", token = pinValue))
            }
            if (!canConnect) {
                Text(
                    "Enter all 6 digits to continue",
                    color = FlowCamColors.TextSecondary,
                    fontSize = 12.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun LabeledField(label: String, content: @Composable () -> Unit) {
    Column {
        Text(label, color = FlowCamColors.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
        content()
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = FlowCamColors.Accent,
    unfocusedBorderColor = FlowCamColors.SurfaceBorder,
    focusedContainerColor = FlowCamColors.Surface,
    unfocusedContainerColor = FlowCamColors.Surface,
    cursorColor = FlowCamColors.Accent,
)
