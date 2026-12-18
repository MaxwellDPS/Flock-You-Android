package com.flockyou.scanner.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Counters of raw frame capture ([MonitorCaptureStats]) and the dwell choices. */
class MonitorCaptureStatsTest {
    private val t0 = 1_800_000_000_000L
    private fun header(mhz: Int?, bad: Boolean = false) = RadiotapHeader(36, mhz, -60, hasFcs = true, badFcs = bad)

    @Test
    fun `counts frames per session, per frequency and as a rate`() {
        val stats = MonitorCaptureStats()
        stats.onSessionStart(MonitorCaptureRequest(dwellMs = 500), "wondertap0", t0)
        // 10 frames a second for 30 s on two channels, one in ten unusable
        for (i in 0 until 300) {
            stats.onRecord(if (i % 10 == 0) null else header(if (i % 2 == 0) 2412 else 5180), t0 + i * 100L)
        }
        val s = stats.snapshot(t0 + 30_000L)
        assertTrue(s.streaming)
        assertEquals(500, s.dwellMs)
        assertEquals(300L, s.sessionFrames)
        assertEquals(30L, s.sessionUnusable)
        assertEquals(10.0, s.framesPerSecond, 0.5)
        assertEquals(setOf(0, 2412, 5180), s.framesByFrequency.keys)
        assertEquals(300L, s.framesByFrequency.values.sum())
    }

    @Test
    fun `rate covers the last minute only and is zero when not streaming`() {
        val stats = MonitorCaptureStats()
        stats.onSessionStart(MonitorCaptureRequest(), null, t0)
        for (i in 0 until 600) stats.onRecord(header(2437), t0 + i * 100L) // first minute: 10/s
        // then two minutes of one frame a second
        for (i in 0 until 120) stats.onRecord(header(2437), t0 + 60_000L + i * 1000L)
        assertEquals(1.0, stats.snapshot(t0 + 180_000L).framesPerSecond, 0.1)
        stats.onSessionEnd("Silent frames=720")
        val ended = stats.snapshot(t0 + 181_000L)
        assertFalse(ended.streaming)
        assertEquals(0.0, ended.framesPerSecond, 0.0)
        assertEquals("Silent frames=720", ended.lastEnd)
        assertEquals(720L, ended.totalFrames)
    }

    @Test
    fun `a new session starts its own counts and keeps the total`() {
        val stats = MonitorCaptureStats()
        stats.onSessionStart(MonitorCaptureRequest(), null, t0)
        repeat(5) { stats.onRecord(header(2412), t0 + it) }
        stats.onSessionEnd("Ended frames=5")
        stats.onSessionStart(MonitorCaptureRequest(dwellMs = 2000), null, t0 + 10_000L)
        stats.onRecord(header(5745), t0 + 10_001L)
        val s = stats.snapshot(t0 + 11_000L)
        assertEquals(2, s.sessions)
        assertEquals(1L, s.sessionFrames)
        assertEquals(6L, s.totalFrames)
        assertEquals(mapOf(5745 to 1L), s.framesByFrequency)
    }

    @Test
    fun `dwell choices`() {
        assertTrue(MonitorCaptureRequest.DEFAULT_DWELL_MS in MonitorCaptureDwell.CHOICES_MS)
        assertEquals(250, MonitorCaptureDwell.nearestChoice(100))
        assertEquals(1000, MonitorCaptureDwell.nearestChoice(900))
        assertEquals(2000, MonitorCaptureDwell.nearestChoice(60_000))
        assertEquals("500 ms", MonitorCaptureDwell.label(500))
        assertEquals("2 s", MonitorCaptureDwell.label(2000))
    }

    @Test
    fun `channel choices`() {
        assertEquals(MonitorHopPlan.schedule(), MonitorCaptureChannels.frequencies(MonitorCaptureChannels.ALL))
        assertEquals(listOf(2437), MonitorCaptureChannels.frequencies(2437))
        assertEquals(listOf(5180), MonitorCaptureChannels.frequencies(5180))
        // a value that is not offered means all channels, never an arbitrary frequency
        assertEquals(MonitorHopPlan.schedule(), MonitorCaptureChannels.frequencies(5500))
        assertEquals("All", MonitorCaptureChannels.label(0))
        assertEquals("Channel 6", MonitorCaptureChannels.label(2437))
    }

    @Test
    fun `hop plan visits every channel, the busy ones more often, within the daemon's limit`() {
        val plan = MonitorHopPlan.schedule()
        assertTrue(plan.size <= MonitorHopPlan.MAX_ENTRIES)
        assertEquals(MonitorHopPlan.ALL_MHZ.toSet(), plan.toSet())
        assertEquals(20, MonitorHopPlan.ALL_MHZ.size)
        for (f in MonitorHopPlan.BUSY_MHZ) assertEquals(MonitorHopPlan.BUSY_ROUNDS + 1, plan.count { it == f })
        for (f in MonitorHopPlan.REST_MHZ) assertEquals(1, plan.count { it == f })
        // channels the chip refuses in monitor mode are not asked for
        assertTrue(plan.none { it in 5260..5720 || it == 2467 || it == 2472 || it > 5825 })
        // the request keeps the repeats
        assertEquals(plan, MonitorCaptureRequest(frequenciesMhz = plan).clamped().frequenciesMhz)
    }
}
