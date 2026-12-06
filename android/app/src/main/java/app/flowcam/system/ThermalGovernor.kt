package app.flowcam.system

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * Prevents the "phone lags after 10 minutes" problem: watches thermal headroom and steps quality
 * down *before* the SoC throttles (throttling = dropped camera frames = choppy feed).
 *
 *  headroom < 0.75, status < MODERATE  -> full quality
 *  headroom >= 0.75 or MODERATE        -> bitrate ceiling 80 %
 *  headroom >= 0.90 or SEVERE          -> ceiling 60 % + ask pipeline to drop one quality step
 *  CRITICAL+                           -> ceiling 40 % + another step
 *
 * Steps (applied by StreamPipeline): 60 fps -> 30 fps, then 1080p -> 720p.
 * Recovers one step after 60 s of cool operation.
 */
class ThermalGovernor(
    ctx: Context,
    private val onCeiling: (fraction: Float) -> Unit,
    private val onStepChange: (level: Int) -> Unit,
) {
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var level = 0
    private var lastFraction = 1f
    private var coolSince = 0L

    @Volatile var status: Int = 0
        private set
    @Volatile var headroom: Float = 0f
        private set

    // Created lazily: the listener type only exists on API 29+.
    private val statusListener by lazy { PowerManager.OnThermalStatusChangedListener { evaluate() } }

    private val poll = object : Runnable {
        override fun run() {
            evaluate()
            main.postDelayed(this, 2000)
        }
    }

    fun start() {
        if (Build.VERSION.SDK_INT >= 29) pm.addThermalStatusListener(statusListener)
        main.post(poll)
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= 29) pm.removeThermalStatusListener(statusListener)
        main.removeCallbacks(poll)
    }

    private fun evaluate() {
        status = if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else 0
        // Forecast 10 s ahead: reacting to the forecast is what avoids throttling.
        headroom = if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(10).takeIf { !it.isNaN() } ?: 0f else 0f

        val (fraction, wantLevel) = when {
            status >= PowerManager.THERMAL_STATUS_CRITICAL -> 0.4f to 2
            status >= PowerManager.THERMAL_STATUS_SEVERE || headroom >= 0.9f -> 0.6f to 1
            status >= PowerManager.THERMAL_STATUS_MODERATE || headroom >= 0.75f -> 0.8f to 0
            else -> 1f to 0
        }
        if (fraction != lastFraction) {
            lastFraction = fraction
            onCeiling(fraction)
        }
        val now = System.currentTimeMillis()
        if (wantLevel > level) {
            level = wantLevel
            coolSince = 0
            onStepChange(level)
        } else if (wantLevel < level && fraction == 1f) {
            if (coolSince == 0L) coolSince = now
            if (now - coolSince > 60_000) {
                level -= 1
                coolSince = now
                onStepChange(level)
            }
        }
    }
}
