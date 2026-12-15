package com.flockyou.scanner.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorReconnectTrackerTest {

    @Test
    fun `a missing daemon is announced once and re-checked rarely`() {
        val t = MonitorReconnectTracker()
        val first = t.onSessionEnd(MonitorSessionEnd.NoDaemon)
        assertEquals(MonitorHealth.NOT_AVAILABLE, first.health)
        assertTrue(first.announce)
        assertEquals(MonitorReconnectTracker.ACCESS_RECHECK_MS, first.delayMs)
        assertFalse(t.onSessionEnd(MonitorSessionEnd.NoDaemon).announce)
        assertEquals(0, t.failures)
    }

    @Test
    fun `daemon refusals map to their states`() {
        val t = MonitorReconnectTracker()
        assertEquals(MonitorHealth.UNSUPPORTED, t.onSessionEnd(MonitorSessionEnd.Refused("unsupported", "")).health)
        val busy = t.onSessionEnd(MonitorSessionEnd.Refused("busy", ""))
        assertEquals(MonitorHealth.BUSY, busy.health)
        assertEquals(MonitorReconnectTracker.BUSY_RECHECK_MS, busy.delayMs)
        assertEquals(MonitorHealth.ACCESS_DENIED, t.onSessionEnd(MonitorSessionEnd.AccessDenied("EACCES")).health)
        assertEquals(MonitorHealth.RECONNECTING, t.onSessionEnd(MonitorSessionEnd.Refused("internal", "x")).health)
    }

    @Test
    fun `faults back off to a ceiling and never stop`() {
        val t = MonitorReconnectTracker()
        val delays = (1..12).map { t.onSessionEnd(MonitorSessionEnd.Ended(0, "reset")).delayMs }
        assertEquals(2_000L, delays[0])
        assertEquals(4_000L, delays[1])
        assertEquals(MonitorReconnectTracker.MAX_DELAY_MS, delays.last())
        assertTrue(delays.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun `a session that delivered frames resets the backoff`() {
        val t = MonitorReconnectTracker()
        repeat(5) { t.onSessionEnd(MonitorSessionEnd.Ended(0, "reset")) }
        t.onFramesReceived()
        assertEquals(2_000L, t.onSessionEnd(MonitorSessionEnd.Ended(120, null)).delayMs)
    }

    @Test
    fun `one silent session reconnects at once, the second hands the chip back to platform scans`() {
        val t = MonitorReconnectTracker()
        val first = t.onSessionEnd(MonitorSessionEnd.Silent(41))
        assertEquals(MonitorHealth.RECONNECTING, first.health)
        assertEquals(MonitorReconnectTracker.BASE_DELAY_MS, first.delayMs)
        val second = t.onSessionEnd(MonitorSessionEnd.Silent(0))
        assertEquals(MonitorHealth.RECONNECTING, second.health)
        assertEquals(MonitorReconnectTracker.FALLBACK_BASE_MS, second.delayMs)
        assertFalse(first.platformScanFallback)
        assertTrue(second.platformScanFallback)
        assertTrue(MonitorReconnectTracker.FALLBACK_CHECK_AFTER_MS < second.delayMs)
        assertFalse(t.onSessionEnd(MonitorSessionEnd.Ended(0, "reset")).platformScanFallback)
        assertTrue(second.reason.contains("normal WiFi scans for 5 minutes"))
    }

    @Test
    fun `the fallback grows to a ceiling while sessions stay silent`() {
        val t = MonitorReconnectTracker()
        val delays = (1..8).map { t.onSessionEnd(MonitorSessionEnd.Silent(0)).delayMs }
        assertEquals(listOf(2_000L, 300_000L, 600_000L, 1_200_000L, 1_800_000L), delays.take(5))
        assertEquals(MonitorReconnectTracker.FALLBACK_MAX_MS, delays.last())
    }

    @Test
    fun `first frames do not clear the silence count, sustained frames do`() {
        val t = MonitorReconnectTracker()
        t.onSessionEnd(MonitorSessionEnd.Silent(41))
        // A capture that delivers a few frames at the start and then goes dead
        t.onFramesReceived()
        assertEquals(1, t.silentSessions)
        assertEquals(MonitorReconnectTracker.FALLBACK_BASE_MS, t.onSessionEnd(MonitorSessionEnd.Silent(41)).delayMs)

        t.onFramesReceived()
        t.onSustainedFrames()
        assertEquals(0, t.silentSessions)
        assertEquals(MonitorReconnectTracker.BASE_DELAY_MS, t.onSessionEnd(MonitorSessionEnd.Silent(9_000)).delayMs)
    }

    @Test
    fun `a fault between silent sessions keeps the silence count and its own backoff`() {
        val t = MonitorReconnectTracker()
        t.onSessionEnd(MonitorSessionEnd.Silent(0))
        assertEquals(2_000L, t.onSessionEnd(MonitorSessionEnd.Ended(0, "reset")).delayMs)
        assertEquals(1, t.silentSessions)
        assertEquals(MonitorReconnectTracker.FALLBACK_BASE_MS, t.onSessionEnd(MonitorSessionEnd.Silent(0)).delayMs)
        // Silence is not a connection fault: the fault backoff starts over
        assertEquals(2_000L, t.onSessionEnd(MonitorSessionEnd.Ended(0, "reset")).delayMs)
    }

    @Test
    fun `only a read error about a minute after the last frame is the silence timeout`() {
        assertFalse(MonitorReconnectTracker.isSilenceTimeout(0))
        assertFalse(MonitorReconnectTracker.isSilenceTimeout(30_000))
        assertTrue(MonitorReconnectTracker.isSilenceTimeout(59_000))
        assertTrue(MonitorReconnectTracker.isSilenceTimeout(60_500))
    }
}
