package app.flowcam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import app.flowcam.core.parsePairing
import app.flowcam.settings.AppSettings
import app.flowcam.ui.FlowCamNavHost

class MainActivity : ComponentActivity() {
    val settings by lazy { AppSettings(this) }

    private val permissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private val requestPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Explicit everywhere (API 26-34 default to the old inset-reserving behavior; API 35+
        // forces edge-to-edge regardless of what we do) so every screen's insets handling only
        // has one real case to deal with, not two.
        enableEdgeToEdge()
        handlePairingLink(intent)
        ensurePermissions()
        // Stable CPU/GPU clocks while the app is in front (avoids clock ramping -> frame pacing jitter).
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isSustainedPerformanceModeSupported) window.setSustainedPerformanceMode(true)
        applyKeepScreenOn(settings.keepScreenOn)

        setContent { FlowCamNavHost(activity = this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePairingLink(intent)
    }

    /** flowcam://pair?... opened from the system camera / a link. */
    private fun handlePairingLink(intent: Intent?) {
        val data = intent?.data?.toString() ?: return
        parsePairing(data)?.let { AppSettings(this).pairing = it }
    }

    fun ensurePermissions() {
        if (permissions.any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }) {
            requestPerms.launch(permissions)
        }
    }

    fun applyKeepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** "Stealth" mode: near-black screen while streaming from the foreground (saves power and heat). */
    fun setStealth(on: Boolean) {
        window.attributes = window.attributes.apply { screenBrightness = if (on) 0.01f else -1f }
    }
}
