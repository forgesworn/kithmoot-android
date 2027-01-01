package dev.forgesworn.kithmoot.media

import android.os.PowerManager

/**
 * Apply warmer readings immediately. Only restore quality after sustained
 * relief, so a phone hovering at a threshold does not keep resizing video.
 * LocalMedia samples under its camera lock, including on camera restart.
 */
internal class CameraCooling {
    private val severe = Cap(PowerManager.THERMAL_STATUS_SEVERE)
    private val light = Cap(PowerManager.THERMAL_STATUS_LIGHT)
    private var lastSampleMs = 0L

    fun update(status: Int?, nowMs: Long): Int {
        val gap = nowMs - lastSampleMs !in 0L..MAX_SAMPLE_GAP_MS
        lastSampleMs = nowMs
        // Neither a break in observation nor a missing reading proves cooling.
        val reading = status?.takeIf { it >= PowerManager.THERMAL_STATUS_NONE }
        val hot = severe.update(reading, nowMs, gap)
        val warm = light.update(reading, nowMs, gap)
        return when {
            hot -> PowerManager.THERMAL_STATUS_SEVERE
            warm -> PowerManager.THERMAL_STATUS_LIGHT
            else -> PowerManager.THERMAL_STATUS_NONE
        }
    }

    /** Each threshold has its own recovery period. Severe to cool takes one period. */
    private class Cap(private val threshold: Int) {
        private var held = false
        private var coolSinceMs: Long? = null

        fun update(status: Int?, nowMs: Long, gap: Boolean): Boolean {
            if (gap) coolSinceMs = null
            when {
                status == null -> coolSinceMs = null
                status >= threshold -> {
                    held = true
                    coolSinceMs = null
                }
                held -> {
                    val since = coolSinceMs ?: nowMs.also { coolSinceMs = it }
                    if (nowMs - since >= RECOVERY_MS) held = false
                }
            }
            return held
        }
    }

    private companion object {
        const val RECOVERY_MS = 90_000L
        // The active camera normally receives a sample every two seconds.
        const val MAX_SAMPLE_GAP_MS = 10_000L
    }
}
