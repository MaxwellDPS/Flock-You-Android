package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorRestartPolicyTest {

    private val name = DetectorHealthStatus.DETECTOR_GNSS

    @Test
    fun `budget runs out after MAX_RESTART_ATTEMPTS restarts`() {
        var status = DetectorHealthStatus(name = name)
        repeat(DetectorRestartPolicy.MAX_RESTART_ATTEMPTS) { i ->
            assertTrue(DetectorRestartPolicy.canRestart(status))
            status = DetectorRestartPolicy.onRestartAttempt(status, now = 1_000L * i)
        }
        assertFalse(DetectorRestartPolicy.canRestart(status))
        assertEquals(DetectorRestartPolicy.MAX_RESTART_ATTEMPTS, status.restartCount)
    }

    @Test
    fun `success soon after a restart keeps the budget used`() {
        val restarted = DetectorRestartPolicy.onRestartAttempt(DetectorHealthStatus(name = name), now = 0L)
        val ok = DetectorRestartPolicy.onSuccess(restarted, now = 60_000L)
        assertEquals(1, ok.restartCount)
        assertEquals(0, ok.consecutiveFailures)
        assertTrue(ok.isHealthy)
    }

    @Test
    fun `healthy period after the last restart refills the budget`() {
        var status = DetectorHealthStatus(name = name)
        repeat(DetectorRestartPolicy.MAX_RESTART_ATTEMPTS) { status = DetectorRestartPolicy.onRestartAttempt(status, now = 0L) }
        status = status.copy(restartBudgetExhaustedReported = true)

        val later = DetectorRestartPolicy.HEALTHY_PERIOD_RESETS_BUDGET_MS
        val ok = DetectorRestartPolicy.onSuccess(status, now = later)
        assertEquals(0, ok.restartCount)
        assertNull(ok.lastRestartTime)
        assertFalse(ok.restartBudgetExhaustedReported)
        assertTrue(DetectorRestartPolicy.canRestart(ok))
    }

    @Test
    fun `a recent error postpones the budget reset`() {
        val status = DetectorHealthStatus(
            name = name, restartCount = 3, lastRestartTime = 0L,
            lastErrorTime = DetectorRestartPolicy.HEALTHY_PERIOD_RESETS_BUDGET_MS - 1
        )
        val ok = DetectorRestartPolicy.onSuccess(status, now = DetectorRestartPolicy.HEALTHY_PERIOD_RESETS_BUDGET_MS)
        assertEquals(3, ok.restartCount)
    }

    @Test
    fun `exhaustion is reported once`() {
        val exhausted = DetectorHealthStatus(name = name, restartCount = DetectorRestartPolicy.MAX_RESTART_ATTEMPTS)
        assertTrue(DetectorRestartPolicy.shouldReportExhaustion(exhausted))
        assertFalse(DetectorRestartPolicy.shouldReportExhaustion(exhausted.copy(restartBudgetExhaustedReported = true)))
        assertFalse(DetectorRestartPolicy.shouldReportExhaustion(DetectorHealthStatus(name = name, restartCount = 1)))
    }

    @Test
    fun `error backoff doubles and is capped`() {
        assertEquals(1_000L, DetectorRestartPolicy.errorBackoffMs(0))
        assertEquals(2_000L, DetectorRestartPolicy.errorBackoffMs(1))
        assertEquals(16_000L, DetectorRestartPolicy.errorBackoffMs(4))
        assertEquals(16_000L, DetectorRestartPolicy.errorBackoffMs(40))
        assertTrue(DetectorRestartPolicy.errorBackoffMs(100) <= 30_000L)
    }

    @Test
    fun `BLE heartbeat - quiet but cycling scanner is not stalled`() {
        val cycle = 30_000L
        // Scan started 20 s ago: fine, regardless of how many results arrived
        assertFalse(DetectorRestartPolicy.isBleHeartbeatStale(lastScanStartMs = 100_000L, now = 120_000L, cycleMs = cycle))
        // No scan yet at all: not judged
        assertFalse(DetectorRestartPolicy.isBleHeartbeatStale(lastScanStartMs = 0L, now = 10_000_000L, cycleMs = cycle))
    }

    @Test
    fun `BLE heartbeat - no scan start for several cycles is a stall`() {
        val cycle = 60_000L
        val threshold = maxOf(DetectorRestartPolicy.MIN_BLE_HEARTBEAT_STALE_MS, cycle * 3)
        assertFalse(DetectorRestartPolicy.isBleHeartbeatStale(1L, now = 1L + threshold, cycleMs = cycle))
        assertTrue(DetectorRestartPolicy.isBleHeartbeatStale(1L, now = 2L + threshold, cycleMs = cycle))
    }

    // ---------- WiFi restart ----------

    @Test
    fun `a WiFi restart helps only when scans can be expected`() {
        fun canHelp(status: SubsystemStatus, idle: Boolean = false, monitor: Boolean = false) =
            WifiRestartPolicy.canHelp(status, deviceIdle = idle, monitorOwnsRadio = monitor)

        assertTrue(canHelp(SubsystemStatus.Active))
        assertTrue(canHelp(SubsystemStatus.Error(-3, "scan failed")))
        assertFalse(canHelp(SubsystemStatus.Active, idle = true))
        assertFalse(canHelp(SubsystemStatus.Active, monitor = true))
        assertFalse(canHelp(SubsystemStatus.Paused("device idle")))
        assertFalse(canHelp(SubsystemStatus.Disabled))
        assertFalse(canHelp(SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION")))
    }

    @Test
    fun `a WiFi loop restarted a moment ago is not restarted again`() {
        val now = 1_000_000L
        assertFalse(WifiRestartPolicy.settling(null, now))
        assertTrue(WifiRestartPolicy.settling(now - 30_000L, now))
        assertFalse(WifiRestartPolicy.settling(now - WifiRestartPolicy.SETTLE_MS, now))
    }
}
