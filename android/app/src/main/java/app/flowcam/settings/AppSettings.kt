package app.flowcam.settings

import android.content.Context
import app.flowcam.core.AbrBias
import app.flowcam.core.ConnectMode
import app.flowcam.core.Pairing
import java.util.UUID

/** Small persisted settings. OBS-side settings (resolution, fps...) override the local defaults. */
class AppSettings(ctx: Context) {
    private val p = ctx.getSharedPreferences("flowcam", Context.MODE_PRIVATE)

    /** Random, app-scoped id (not ANDROID_ID): lets OBS re-bind the same phone after reconnects. */
    val deviceId: String
        get() = p.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_id", it).apply()
        }

    var mode: ConnectMode
        get() = runCatching { ConnectMode.valueOf(p.getString("mode", "AUTO")!!) }.getOrDefault(ConnectMode.AUTO)
        set(v) = p.edit().putString("mode", v.name).apply()

    /** "Prioritize quality vs. latency" — biases the phone-side ABR's congestion sensitivity
     * (see flowcam_proto::abr::AbrBias). Applied once at stream start, like [mode], not a live
     * mid-stream override. */
    var abrBias: AbrBias
        get() = runCatching { AbrBias.valueOf(p.getString("abr_bias", "BALANCED")!!) }.getOrDefault(AbrBias.BALANCED)
        set(v) = p.edit().putString("abr_bias", v.name).apply()

    var pairing: Pairing?
        get() {
            val host = p.getString("pair_host", null) ?: return null
            return Pairing(
                host = host,
                port = p.getInt("pair_port", 47470).toUShort(),
                fingerprint = p.getString("pair_fp", "")!!,
                token = p.getString("pair_token", "")!!,
            )
        }
        set(v) {
            val e = p.edit()
            if (v == null) {
                e.remove("pair_host").remove("pair_port").remove("pair_fp").remove("pair_token")
            } else {
                e.putString("pair_host", v.host).putInt("pair_port", v.port.toInt())
                    .putString("pair_fp", v.fingerprint).putString("pair_token", v.token)
            }
            e.apply()
        }

    var showPreview: Boolean
        get() = p.getBoolean("preview", true)
        set(v) = p.edit().putBoolean("preview", v).apply()

    var showStats: Boolean
        get() = p.getBoolean("stats", true)
        set(v) = p.edit().putBoolean("stats", v).apply()

    var unprocessedMic: Boolean
        get() = p.getBoolean("mic_unprocessed", false)
        set(v) = p.edit().putBoolean("mic_unprocessed", v).apply()

    /** Whether onboarding has been completed; gates the Onboarding screen to first launch only. */
    var onboarded: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit().putBoolean("onboarded", v).apply()

    var keepScreenOn: Boolean
        get() = p.getBoolean("keep_screen_on", true)
        set(v) = p.edit().putBoolean("keep_screen_on", v).apply()

    /** Auto-engage Stealth (near-black screen) once thermal status crosses "Moderate" —
     * extends session length without the user having to notice and react manually. On by
     * default since it's a safety net, not a behavior change the user has to opt into to get a
     * working app; off turns it back into a purely manual Stealth button. */
    var autoDimOnHeat: Boolean
        get() = p.getBoolean("auto_dim_on_heat", true)
        set(v) = p.edit().putBoolean("auto_dim_on_heat", v).apply()

    /** Off by default: starting a foreground service from BOOT_COMPLETED without the user
     * having asked for it is exactly the kind of background behavior Android (and Play Store
     * policy) expects to be opt-in. See [app.flowcam.boot.BootReceiver]. */
    var autoStartOnBoot: Boolean
        get() = p.getBoolean("auto_start_on_boot", false)
        set(v) = p.edit().putBoolean("auto_start_on_boot", v).apply()

    /** Manual correction on top of the camera's reported SENSOR_ORIENTATION, in 0/90/180/270,
     * for when that value doesn't actually produce an upright portrait feed on a given device. */
    var rotationAdjustDeg: Int
        get() = p.getInt("rotation_adjust_deg", 0)
        set(v) = p.edit().putInt("rotation_adjust_deg", ((v % 360) + 360) % 360).apply()

    /** Whether the first-launch Wi-Fi pairing walkthrough has been shown; separate from
     * [onboarded] (permissions) since it covers a different first-run concern and can also be
     * re-opened later from Main's Help button without re-triggering the permissions flow. */
    var wifiGuideSeen: Boolean
        get() = p.getBoolean("wifi_guide_seen", false)
        set(v) = p.edit().putBoolean("wifi_guide_seen", v).apply()

    companion object {
        const val PORT: Int = 47470
    }
}
