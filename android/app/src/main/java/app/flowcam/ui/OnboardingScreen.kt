package app.flowcam.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.flowcam.MainActivity
import app.flowcam.R
import app.flowcam.ui.components.PrimaryButton
import app.flowcam.ui.theme.FlowCamColors
import app.flowcam.ui.theme.FlowCamType

@Composable
fun OnboardingScreen(activity: MainActivity, onContinue: () -> Unit) {
    // Re-check permission status whenever the screen resumes (e.g. returning from the system dialog).
    var tick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val cameraGranted = remember(tick) {
        ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    val micGranted = remember(tick) {
        ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val notifGranted = remember(tick) {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp, 40.dp, 24.dp, 28.dp)) {
            Box(
                Modifier.size(56.dp).background(FlowCamColors.Accent, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_flowcam),
                    contentDescription = null,
                    tint = FlowCamColors.AccentOnLight,
                    modifier = Modifier.size(30.dp),
                )
            }

            Text(
                "Your phone,\nlive in OBS.",
                color = FlowCamColors.TextPrimary,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FlowCamType.HeadingWeight,
                modifier = Modifier.padding(top = 24.dp),
            )
            Text(
                "Low-latency camera and mic over USB or Wi-Fi. Smooth even when the network isn't.",
                color = FlowCamColors.TextSecondary,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                modifier = Modifier.padding(top = 12.dp),
            )

            Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FeatureRow("Fast over USB and Wi-Fi.", "Plug in, or join the same network.")
                FeatureRow("Adapts to your connection.", "Quality adjusts instead of freezing.")
                FeatureRow("Phone mic, in sync.", "Audio lines up with video automatically.")
            }

            Text(
                "FLOWCAM NEEDS",
                color = FlowCamColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                modifier = Modifier.padding(top = 28.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .background(FlowCamColors.Surface, RoundedCornerShape(16.dp)),
            ) {
                PermissionRow(Icons.Outlined.PhotoCamera, "Camera", "To send video to OBS", cameraGranted, isLast = false)
                PermissionRow(Icons.Outlined.Mic, "Microphone", "Optional, for phone audio", micGranted, isLast = false)
                PermissionRow(Icons.Outlined.Notifications, "Notifications", "Shows that the camera is live", notifGranted, isLast = true)
            }

            Spacer(Modifier.weight(1f))

            PrimaryButton("Allow and continue") {
                activity.ensurePermissions()
                activity.settings.onboarded = true
                onContinue()
            }
            Text(
                "You'll also need the FlowCam plugin in OBS on your PC.",
                color = FlowCamColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(top = 14.dp),
            )
        }
    }
}

@Composable
private fun FeatureRow(title: String, subtitle: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.Check, contentDescription = null, tint = FlowCamColors.Accent, modifier = Modifier.size(20.dp).padding(top = 1.dp))
        Text(
            buildAnnotatedTitle(title, subtitle),
            color = FlowCamColors.TextPrimary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
    }
}

private fun buildAnnotatedTitle(title: String, subtitle: String) =
    buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(title) }
        append(" ")
        withStyle(SpanStyle(color = FlowCamColors.TextSecondary)) { append(subtitle) }
    }

@Composable
private fun PermissionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, granted: Boolean, isLast: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(12.dp, 12.dp, 12.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = FlowCamColors.TextSecondary, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, color = FlowCamColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = FlowCamColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 1.dp))
        }
        if (granted) {
            Icon(Icons.Outlined.Check, contentDescription = "Allowed", tint = FlowCamColors.Accent, modifier = Modifier.size(22.dp))
        } else {
            Surface(
                color = FlowCamColors.Bg,
                shape = RoundedCornerShape(999.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, FlowCamColors.TextMuted),
            ) {
                Text("Pending", color = FlowCamColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(10.dp, 4.dp))
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingPreview() {
    // Preview can't construct a real MainActivity; screen body above requires one, so this
    // preview intentionally renders only the static shell via a stand-in surface.
    Surface(Modifier.fillMaxSize(), color = FlowCamColors.Bg) {
        Text("Onboarding", color = FlowCamColors.TextPrimary, modifier = Modifier.padding(24.dp))
    }
}
