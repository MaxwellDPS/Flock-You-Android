package com.flockyou.shannon

import com.flockyou.shannon.ShannonReconnectTracker.Companion.ACCESS_RECHECK_MS
import com.flockyou.shannon.ShannonReconnectTracker.Companion.MAX_DELAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShannonReconnectPolicyTest {

    private val readOnlyEof = DiagSessionEnd.Ended(DiagAccess.READ_ONLY, sessionStarted = false, bytesRead = 0L)
    private val readWriteEof = DiagSessionEnd.Ended(DiagAccess.READ_WRITE, sessionStarted = true, bytesRead = 0L)

    @Test
    fun `read-only node with no session is one stable state, not five failures`() {
        // Device log: write open EACCES, read-only open succeeds, first read is end of stream,
        // on every attempt. Old behaviour: five errors, then the monitor stopped for good.
        val tracker = ShannonReconnectTracker()
        val decisions = (1..20).map { tracker.onSessionEnd(readOnlyEof) }

        assertTrue(decisions.all { it.health == DiagHealth.NO_WRITE_ACCESS })
        assertEquals("reported once", 1, decisions.count { it.announce })
        assertTrue(decisions.first().announce)
        assertTrue(decisions.first().reason.contains("cannot be started: no write access"))
        assertTrue("re-checked rarely", decisions.all { it.delayMs == ACCESS_RECHECK_MS })
        assertEquals("does not use up a failure budget", 0, tracker.failures)
    }

    @Test
    fun `faults back off exponentially to a ceiling and never stop`() {
        val tracker = ShannonReconnectTracker()
        val delays = (1..40).map { tracker.onSessionEnd(readWriteEof).delayMs }
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 320_000L, 640_000L),
            delays.take(8))
        assertTrue(delays.drop(8).all { it == MAX_DELAY_MS })
        assertTrue(delays.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun `backoff is bounded for any failure count`() {
        assertEquals(5_000L, ShannonReconnectTracker.backoffMs(0))
        assertEquals(5_000L, ShannonReconnectTracker.backoffMs(1))
        assertEquals(MAX_DELAY_MS, ShannonReconnectTracker.backoffMs(1_000))
        assertEquals(MAX_DELAY_MS, ShannonReconnectTracker.backoffMs(Int.MAX_VALUE))
    }

    @Test
    fun `end of stream right after open is announced once per run of faults`() {
        val tracker = ShannonReconnectTracker()
        val decisions = (1..6).map { tracker.onSessionEnd(readWriteEof) }
        assertTrue(decisions.all { it.health == DiagHealth.RECONNECTING })
        assertEquals(1, decisions.count { it.announce })
    }

    @Test
    fun `data resets the backoff and the next fault is announced again`() {
        val tracker = ShannonReconnectTracker()
        repeat(6) { tracker.onSessionEnd(readWriteEof) }
        tracker.onDataReceived()
        val next = tracker.onSessionEnd(DiagSessionEnd.Ended(DiagAccess.READ_WRITE, true, 4096L, error = "EIO"))
        assertEquals(5_000L, next.delayMs)
        assertTrue(next.announce)
        assertTrue(next.reason.contains("EIO"))
    }

    @Test
    fun `read-only session that delivered data and ended is retried soon`() {
        val tracker = ShannonReconnectTracker()
        tracker.onDataReceived()
        val d = tracker.onSessionEnd(DiagSessionEnd.Ended(DiagAccess.READ_ONLY, false, 9_000L))
        assertEquals(DiagHealth.RECONNECTING, d.health)
        assertEquals(5_000L, d.delayMs)
        // and once that client is gone for good it settles into the stable state
        val later = tracker.onSessionEnd(readOnlyEof)
        assertEquals(DiagHealth.NO_WRITE_ACCESS, later.health)
        assertTrue(later.announce)
    }

    @Test
    fun `no access at all is a stable state, a missing node is a fault`() {
        val denied = ShannonReconnectTracker().onSessionEnd(DiagSessionEnd.OpenFailed(true, "EACCES"))
        assertEquals(DiagHealth.ACCESS_DENIED, denied.health)
        assertEquals(ACCESS_RECHECK_MS, denied.delayMs)

        val tracker = ShannonReconnectTracker()
        val gone = tracker.onSessionEnd(DiagSessionEnd.OpenFailed(false, "ENOENT"))
        assertEquals(DiagHealth.RECONNECTING, gone.health)
        assertEquals(5_000L, gone.delayMs)
        assertEquals(10_000L, tracker.onSessionEnd(DiagSessionEnd.OpenFailed(false, "ENOENT")).delayMs)
    }

    @Test
    fun `access granted later leaves the stable state`() {
        val tracker = ShannonReconnectTracker()
        tracker.onSessionEnd(readOnlyEof)
        tracker.onDataReceived() // a later attempt opened read-write and data arrived
        val d = tracker.onSessionEnd(DiagSessionEnd.Ended(DiagAccess.READ_WRITE, true, 100L))
        assertEquals(DiagHealth.RECONNECTING, d.health)
        assertEquals(5_000L, d.delayMs)
    }

    @Test
    fun `radio events cannot make the monitor spin`() {
        assertFalse(ShannonReconnectTracker.eventRetryAllowed(DiagHealth.RECONNECTING, 59_000L))
        assertTrue(ShannonReconnectTracker.eventRetryAllowed(DiagHealth.RECONNECTING, 60_000L))
        assertFalse(ShannonReconnectTracker.eventRetryAllowed(DiagHealth.NO_WRITE_ACCESS, 4 * 60_000L))
        assertTrue(ShannonReconnectTracker.eventRetryAllowed(DiagHealth.NO_WRITE_ACCESS, 5 * 60_000L))
        assertFalse(ShannonReconnectTracker.eventRetryAllowed(DiagHealth.ACCESS_DENIED, 60_000L))
    }

    @Test
    fun `silence on an open session is reported once and restarts only after the watch period`() {
        val w = ShannonNoDataWatch
        assertEquals(ShannonNoDataWatch.Action.NONE, w.action(silentForMs = 114L, announced = false))
        assertEquals(ShannonNoDataWatch.Action.NONE, w.action(w.ANNOUNCE_AFTER_MS - 1, announced = false))
        assertEquals(ShannonNoDataWatch.Action.ANNOUNCE, w.action(w.ANNOUNCE_AFTER_MS, announced = false))
        assertEquals(ShannonNoDataWatch.Action.NONE, w.action(w.ANNOUNCE_AFTER_MS + 5_000L, announced = true))
        assertEquals(ShannonNoDataWatch.Action.RESTART, w.action(w.RESTART_AFTER_MS, announced = true))
    }

    @Test
    fun `a session closed for silence is one stable state, not a growing backoff`() {
        val tracker = ShannonReconnectTracker()
        val end = DiagSessionEnd.Ended(DiagAccess.READ_WRITE, sessionStarted = true, bytesRead = 0L, noData = true)
        val first = tracker.onSessionEnd(end)
        val second = tracker.onSessionEnd(end)
        assertEquals(DiagHealth.NO_DATA, first.health)
        assertTrue(first.announce)
        assertFalse(second.announce)
        assertEquals(ShannonReconnectTracker.BASE_DELAY_MS, second.delayMs)
        assertEquals(0, tracker.failures)
        assertTrue(first.reason.contains("no data"))
    }

    @Test
    fun `a state announced while the session is open is not announced again when it ends`() {
        val tracker = ShannonReconnectTracker()
        assertTrue(tracker.announceOnce(DiagHealth.NO_DATA))
        assertFalse(tracker.announceOnce(DiagHealth.NO_DATA))
        val end = DiagSessionEnd.Ended(DiagAccess.READ_WRITE, sessionStarted = true, bytesRead = 0L, noData = true)
        assertFalse(tracker.onSessionEnd(end).announce)
    }

    @Test
    fun `unanswered refreshes without a single byte are no data, after data a fault`() {
        val tracker = ShannonReconnectTracker()
        val silent = silentSessionEnd(DiagAccess.READ_WRITE, sessionStarted = true, bytesRead = 0L, cause = "stopped answering")
        val decisions = (1..5).map { tracker.onSessionEnd(silent) }
        assertTrue(decisions.all { it.health == DiagHealth.NO_DATA && it.delayMs == ShannonReconnectTracker.BASE_DELAY_MS })
        assertEquals(1, decisions.count { it.announce })

        val lost = tracker.onSessionEnd(silentSessionEnd(DiagAccess.READ_WRITE, true, 10L, "stopped answering"))
        assertEquals(DiagHealth.RECONNECTING, lost.health)
        assertTrue(lost.reason.contains("stopped answering"))
    }

    @Test
    fun `a session is active only from its first byte`() {
        val s = ShannonSessionStatus
        assertEquals(ShannonDiagStatus.STARTING, s.onOpen(logging = true, current = ShannonDiagStatus.STARTING))
        assertEquals(ShannonDiagStatus.STARTING, s.onOpen(logging = true, current = ShannonDiagStatus.RECONNECTING))
        assertEquals(ShannonDiagStatus.NO_DATA, s.onOpen(logging = true, current = ShannonDiagStatus.NO_DATA))
        assertEquals(ShannonDiagStatus.READ_ONLY, s.onOpen(logging = false, current = ShannonDiagStatus.STARTING))
        assertEquals(ShannonDiagStatus.ACTIVE, s.onFirstData(logging = true))
        assertEquals(ShannonDiagStatus.READ_ONLY, s.onFirstData(logging = false))
    }

    @Test
    fun `progress lines come every minute at first and then thin out`() {
        assertEquals(ShannonHeartbeat.FAST_INTERVAL_MS, ShannonHeartbeat.intervalMs(0))
        assertEquals(ShannonHeartbeat.FAST_INTERVAL_MS, ShannonHeartbeat.intervalMs(ShannonHeartbeat.FAST_LINES - 1))
        assertEquals(ShannonHeartbeat.SLOW_INTERVAL_MS, ShannonHeartbeat.intervalMs(ShannonHeartbeat.FAST_LINES))
    }

    @Test
    fun `the progress line carries every counter and the data head is at most 16 bytes`() {
        val line = ShannonHeartbeat.line(61_000L, DiagAccess.READ_WRITE, true, 0L, 0L, 0L, 3L)
        assertEquals(
            "SDM session open 61s: access=READ_WRITE sessionStarted=true bytes=0 frames=0 corrupt=0 emptyReads=3 refreshes=0",
            line
        )
        val head = ShannonHeartbeat.hexHead(ByteArray(64) { 0x7F }, 64)
        assertEquals(16, head.split(" ").size)
        assertEquals("7f 00", ShannonHeartbeat.hexHead(byteArrayOf(0x7F, 0x00, 0x11), 2))
        // The rest of a frame begun earlier could be message content
        assertEquals("(not at a frame start)", ShannonHeartbeat.hexHead(byteArrayOf(0x07, 0x55, 0x01), 3))
    }

    @Test
    fun `a silent started session is refreshed every ten seconds and restarted when refreshes go unanswered`() {
        val r = ShannonStreamRefresh
        val t = r.REFRESH_AFTER_MS
        // Data is flowing, or the last refresh was a moment ago: nothing to do
        assertEquals(ShannonStreamRefresh.Action.NONE, r.action(silentForMs = t - 1, sinceRefreshMs = 60_000, unanswered = 0))
        assertEquals(ShannonStreamRefresh.Action.NONE, r.action(silentForMs = 60_000, sinceRefreshMs = t - 1, unanswered = 1))
        // Silent for the period: write the selections again, also when earlier ones got no answer
        assertEquals(ShannonStreamRefresh.Action.REFRESH, r.action(t, t, 0))
        assertEquals(ShannonStreamRefresh.Action.REFRESH, r.action(5 * t, t, r.MAX_UNANSWERED - 1))
        // Every selection is acknowledged, so a row of unanswered ones means the session is gone
        assertEquals(ShannonStreamRefresh.Action.RESTART, r.action(6 * t, t, r.MAX_UNANSWERED))
    }

    @Test
    fun `refresh writes exactly the item selections of the start sequence`() {
        val start = com.flockyou.shannon.sdm.SdmCommands.startSequence()
        val refresh = com.flockyou.shannon.sdm.SdmCommands.refreshSequence()
        assertEquals(5, refresh.size)
        assertEquals(15, start.size)
        refresh.indices.forEach { org.junit.Assert.assertArrayEquals(start[6 + it], refresh[it]) }
    }
}
