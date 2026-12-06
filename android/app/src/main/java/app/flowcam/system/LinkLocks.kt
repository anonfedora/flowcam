package app.flowcam.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/**
 * System locks held only while streaming:
 *  - Wi-Fi lock WIFI_MODE_FULL_LOW_LATENCY (Android 10+): disables Wi-Fi power save, which otherwise
 *    batches packets every ~100 ms and is the #1 cause of Wi-Fi stutter.
 *  - Multicast lock: needed to receive mDNS replies during discovery.
 *  - Partial wake lock: CPU stays up with the screen off.
 */
class LinkLocks(private val ctx: Context) {
    private val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
    private val power = ctx.getSystemService(PowerManager::class.java)

    @Suppress("DEPRECATION")
    private val wifiLock = wifi.createWifiLock(
        if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
        "flowcam:stream",
    ).apply { setReferenceCounted(false) }
    private val multicast = wifi.createMulticastLock("flowcam:mdns").apply { setReferenceCounted(false) }
    private val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flowcam:stream").apply { setReferenceCounted(false) }

    fun acquire() {
        wifiLock.acquire()
        multicast.acquire()
        wake.acquire(6 * 60 * 60 * 1000L)
    }

    fun release() {
        if (wifiLock.isHeld) wifiLock.release()
        if (multicast.isHeld) multicast.release()
        if (wake.isHeld) wake.release()
    }

    /** True when connected over 2.4 GHz Wi-Fi (UI shows a "use 5 GHz" hint). */
    fun on24GHz(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        val freq = if (Build.VERSION.SDK_INT >= 31) {
            (caps.transportInfo as? WifiInfo)?.frequency ?: 0
        } else {
            @Suppress("DEPRECATION") wifi.connectionInfo?.frequency ?: 0
        }
        return freq in 1..3000
    }
}
