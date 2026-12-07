package app.flowcam.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.flowcam.settings.AppSettings
import app.flowcam.stream.StreamService

/** Starts streaming automatically after a reboot, if the user opted in (Settings ->
 * Connection -> "Start streaming on boot"). Deliberately BOOT_COMPLETED only: Android's
 * background-execution limits don't let a plain manifest-declared receiver react to a USB
 * cable being plugged in while the app is fully closed (unlike BOOT_COMPLETED, which is
 * explicitly exempted), so that case isn't attempted here rather than silently not working. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val settings = AppSettings(context)
        // onboarded guards against starting the foreground service before Camera/Mic permissions
        // have ever been granted (a fresh install that's never been opened) — same requirement
        // a manual Start streaming tap already has.
        if (settings.autoStartOnBoot && settings.onboarded) {
            StreamService.start(context)
        }
    }
}
