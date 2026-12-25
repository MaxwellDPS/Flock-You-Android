package com.flockyou.service

import com.flockyou.scanner.monitor.WifiMonitorAutoPolicy

/**
 * Whether a failed WiFi scan by the phone is explained by monitor-mode capture taking the radio
 * or giving it back. Pure, unit tested in `MonitorRadioHandoverTest`.
 *
 * A scan requested just before the daemon took the chip came back as "WiFi scan failed (not
 * throttling)". It was logged as an error although capture delivered the networks from then on,
 * and it stayed on the health screen, because only a successful scan by the phone clears it and
 * there is none in monitor mode.
 *
 * Bounded, so that WiFi scanning that stays broken is still reported: from the start of a
 * connection attempt until it ends, while capture runs, and [SETTLE_MS] after it ended.
 */
internal class MonitorRadioHandover(
    // Not the wall clock, which can be set back
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    companion object {
        /** Time the daemon may need to bring WiFi back ([WifiMonitorAutoPolicy.SETTLE_MS]). */
        const val SETTLE_MS = WifiMonitorAutoPolicy.SETTLE_MS
    }

    /** Capture is connecting to the daemon, which then takes the chip. */
    @Volatile var connecting: Boolean = false

    /** The daemon is streaming: the chip is in monitor mode. */
    @Volatile var ownsRadio: Boolean = false
        set(value) {
            // Before the flag, so that no reader sees neither
            if (field && !value) releasedAtMs = clock()
            field = value
        }

    @Volatile private var releasedAtMs: Long? = null

    fun explainsScanFailure(): Boolean {
        if (ownsRadio || connecting) return true
        val released = releasedAtMs ?: return false
        return clock() - released in 0..SETTLE_MS
    }
}
