package com.flockyou.scanner.monitor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiMonitorAutoPolicyTest {

    private val grace = WifiMonitorAutoPolicy.GRACE_MS
    private val settle = WifiMonitorAutoPolicy.SETTLE_MS

    private fun armed(t0: Long = 1_000L) = WifiMonitorAutoPolicy().apply { reset(t0) }

    /** Policy that has entered monitor mode and is streaming at [t]. */
    private fun capturing(t: Long): WifiMonitorAutoPolicy = armed(t - grace).apply {
        assertTrue(wanted(t))
        onCaptureStarted()
        // START switches the WiFi framework off: the daemon's doing
        assertFalse(onWifiSwitch(on = false, nowMs = t + 500))
        onWifiConnected(false, t + 500)
    }

    @Test
    fun `not wanted before the wait is over, wanted after`() {
        val p = armed(1_000L)
        assertFalse(p.wanted(1_000L + grace - 1))
        assertTrue(p.wanted(1_000L + grace))
    }

    @Test
    fun `a connected WiFi is never taken`() {
        val p = armed(1_000L)
        p.onWifiConnected(true, 2_000L)
        assertFalse(p.wanted(1_000L + 10 * grace))
    }

    @Test
    fun `the wait starts over at each disconnect`() {
        val p = armed(1_000L)
        p.onWifiConnected(true, 2_000L)
        p.onWifiConnected(false, 100_000L)
        assertFalse(p.wanted(100_000L + grace - 1))
        // A reconnect during the wait (roam, mid-connect) cancels it
        p.onWifiConnected(true, 100_000L + grace - 1)
        assertFalse(p.wanted(100_000L + grace))
        p.onWifiConnected(false, 200_000L)
        assertTrue(p.wanted(200_000L + grace))
    }

    @Test
    fun `calling reset on every pass does not push the wait out`() {
        val p = WifiMonitorAutoPolicy()
        p.reset(1_000L)
        p.reset(6_000L)
        p.reset(11_000L)
        assertTrue(p.wanted(1_000L + grace))
    }

    @Test
    fun `WiFi going off after START is not the user`() {
        val p = capturing(100_000L)
        assertTrue(p.isEngaged)
        assertTrue(p.wanted(100_000L + 3_600_000L))
    }

    @Test
    fun `switching WiFi on while streaming leaves monitor mode`() {
        val p = capturing(100_000L)
        assertTrue(p.onWifiSwitch(on = true, nowMs = 160_000L))
        assertFalse(p.isEngaged)
        // The ENABLED broadcast that follows ENABLING is not a second exit
        assertFalse(p.onWifiSwitch(on = true, nowMs = 160_500L))
    }

    @Test
    fun `after the user left it does not come back while WiFi stays on`() {
        val p = capturing(100_000L)
        assertTrue(p.onWifiSwitch(on = true, nowMs = 160_000L))
        p.onCaptureEnded(160_100L)
        // WiFi is on but finds no network: still the user's choice
        assertFalse(p.wanted(160_000L + 100 * grace))
    }

    @Test
    fun `the daemon bouncing WiFi after the exit does not arm it again`() {
        val p = capturing(100_000L)
        assertTrue(p.onWifiSwitch(on = true, nowMs = 160_000L))
        assertFalse(p.onWifiSwitch(on = false, nowMs = 160_000L + settle - 1))
        assertFalse(p.wanted(160_000L + 100 * grace))
    }

    @Test
    fun `armed again when WiFi connected and then disconnects`() {
        val p = capturing(100_000L)
        assertTrue(p.onWifiSwitch(on = true, nowMs = 160_000L))
        p.onWifiConnected(true, 170_000L)
        p.onWifiConnected(false, 500_000L)
        assertFalse(p.wanted(500_000L + grace - 1))
        assertTrue(p.wanted(500_000L + grace))
    }

    @Test
    fun `armed again when the user switches WiFi off`() {
        val p = capturing(100_000L)
        assertTrue(p.onWifiSwitch(on = true, nowMs = 160_000L))
        val off = 160_000L + settle + 1
        assertFalse(p.onWifiSwitch(on = false, nowMs = off))
        assertFalse(p.wanted(off + grace - 1))
        assertTrue(p.wanted(off + grace))
    }

    @Test
    fun `the notification button leaves like the WiFi switch does`() {
        val p = capturing(100_000L)
        assertTrue(p.onUserAskedForWifi(160_000L))
        assertFalse(p.isEngaged)
        assertFalse(p.wanted(160_000L + 100 * grace))
        // Nothing to leave a second time
        assertFalse(p.onUserAskedForWifi(161_000L))
    }

    @Test
    fun `WiFi given back between two sessions is not the user`() {
        val p = capturing(100_000L)
        // Session lost; the daemon restores WiFi, which also reconnects
        p.onCaptureEnded(200_000L)
        assertFalse(p.onWifiSwitch(on = true, nowMs = 202_000L))
        p.onWifiConnected(true, 206_000L)
        assertTrue(p.isEngaged)
        assertTrue(p.wanted(210_000L))
    }

    @Test
    fun `switching WiFi on long after a session ended is the user`() {
        val p = capturing(100_000L)
        p.onCaptureEnded(200_000L)
        assertTrue(p.onWifiSwitch(on = true, nowMs = 200_000L + settle))
    }

    @Test
    fun `stands down when WiFi connects before capture ever ran`() {
        val p = armed(1_000L)
        assertTrue(p.wanted(1_000L + grace))
        // No daemon, or it refuses: the chip was never taken and the user joined a network
        p.onWifiConnected(true, 90_000L)
        assertFalse(p.isEngaged)
        assertFalse(p.wanted(900_000L))
        p.onWifiConnected(false, 1_000_000L)
        assertTrue(p.wanted(1_000_000L + grace))
    }

    @Test
    fun `reset forgets that the user left`() {
        val p = capturing(100_000L)
        assertTrue(p.onUserAskedForWifi(160_000L))
        // Switch turned off and on again
        p.reset(300_000L)
        assertFalse(p.wanted(300_000L + grace - 1))
        assertTrue(p.wanted(300_000L + grace))
    }

    @Test
    fun `a clock set backwards restarts the wait`() {
        val p = armed(1_000_000L)
        assertFalse(p.wanted(500_000L))
        assertFalse(p.wanted(500_000L + grace - 1))
        assertTrue(p.wanted(500_000L + grace))
    }
}
