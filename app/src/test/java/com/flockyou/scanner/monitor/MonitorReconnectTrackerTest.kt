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
}
