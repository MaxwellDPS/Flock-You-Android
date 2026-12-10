package com.flockyou.locate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocateSignalTest {

    // ---- RssiSmoother ----

    @Test
    fun `first sample is returned as is`() {
        val smoother = RssiSmoother()
        assertNull(smoother.value)
        assertEquals(-70.0, smoother.add(-70)!!, 0.001)
    }

    @Test
    fun `median rejects a single outlier`() {
        val smoother = RssiSmoother(medianWindow = 5, alpha = 1.0)
        listOf(-70, -71, -70, -69).forEach { smoother.add(it) }
        // One deep fade: the median of the window stays at -70
        assertEquals(-70.0, smoother.add(-98)!!, 0.001)
    }

    @Test
    fun `median of an even window is the mean of the middle pair`() {
        assertEquals(-65.0, RssiSmoother.median(listOf(-60, -70, -80, -50)), 0.001)
        assertEquals(-70.0, RssiSmoother.median(listOf(-80, -70, -60)), 0.001)
    }

    @Test
    fun `ema moves towards a sustained change without jumping`() {
        val smoother = RssiSmoother(medianWindow = 1, alpha = 0.5)
        smoother.add(-80)
        assertEquals(-70.0, smoother.add(-60)!!, 0.001)
        assertEquals(-65.0, smoother.add(-60)!!, 0.001)
        repeat(20) { smoother.add(-60) }
        assertEquals(-60.0, smoother.value!!, 0.01)
    }

    @Test
    fun `invalid rssi values are ignored`() {
        val smoother = RssiSmoother()
        assertNull(smoother.add(127))
        assertNull(smoother.add(0))
        smoother.add(-60)
        assertEquals(-60.0, smoother.add(127)!!, 0.001)
        assertEquals(-60.0, smoother.add(-200)!!, 0.001)
    }

    @Test
    fun `reset clears the filter`() {
        val smoother = RssiSmoother()
        smoother.add(-50)
        smoother.reset()
        assertNull(smoother.value)
        assertEquals(-90.0, smoother.add(-90)!!, 0.001)
    }

    // ---- TrendDetector ----

    private fun trendOf(levels: List<Double>, stepMs: Long = 500): ProximityTrend {
        val detector = TrendDetector()
        var result = ProximityTrend.UNKNOWN
        levels.forEachIndexed { i, level -> result = detector.add(i * stepMs, level) }
        return result
    }

    @Test
    fun `rising level is closer`() {
        assertEquals(ProximityTrend.CLOSER, trendOf(listOf(-80.0, -79.0, -77.0, -75.0, -73.0, -71.0, -69.0)))
    }

    @Test
    fun `falling level is farther`() {
        assertEquals(ProximityTrend.FARTHER, trendOf(listOf(-60.0, -62.0, -64.0, -66.0, -68.0, -70.0)))
    }

    @Test
    fun `jitter below the threshold is steady`() {
        assertEquals(ProximityTrend.STEADY, trendOf(listOf(-70.0, -71.0, -69.5, -70.5, -70.0, -71.0, -69.0)))
    }

    @Test
    fun `too few samples or too short a span is unknown`() {
        assertEquals(ProximityTrend.UNKNOWN, trendOf(listOf(-80.0, -60.0, -40.0)))
        assertEquals(ProximityTrend.UNKNOWN, trendOf(listOf(-80.0, -70.0, -60.0, -50.0, -40.0), stepMs = 100))
    }

    @Test
    fun `old samples fall out of the window`() {
        val detector = TrendDetector()
        // A rise long ago, then a flat stretch: the rise must not count any more
        listOf(-90.0, -85.0, -80.0, -75.0, -70.0).forEachIndexed { i, l -> detector.add(i * 500L, l) }
        var result = ProximityTrend.UNKNOWN
        repeat(12) { i -> result = detector.add(10_000L + i * 500L, -70.0) }
        assertEquals(ProximityTrend.STEADY, result)
    }

    // ---- ProximityBands ----

    @Test
    fun `band edges`() {
        assertEquals(ProximityBand.ARMS_REACH, ProximityBands.bandFor(-45.0))
        assertEquals(ProximityBand.ARMS_REACH, ProximityBands.bandFor(-60.0))
        assertEquals(ProximityBand.SAME_ROOM, ProximityBands.bandFor(-60.1))
        assertEquals(ProximityBand.SAME_ROOM, ProximityBands.bandFor(-80.0))
        assertEquals(ProximityBand.FARTHER, ProximityBands.bandFor(-80.1))
        assertEquals(ProximityBand.FARTHER, ProximityBands.bandFor(-99.0))
    }

    @Test
    fun `hysteresis keeps the band near an edge`() {
        // In SAME_ROOM, a level just over the arm's-reach edge does not switch
        assertEquals(ProximityBand.SAME_ROOM, ProximityBands.bandFor(-58.5, ProximityBand.SAME_ROOM))
        assertEquals(ProximityBand.ARMS_REACH, ProximityBands.bandFor(-56.5, ProximityBand.SAME_ROOM))
        // In ARMS_REACH, a level just under the edge does not switch back
        assertEquals(ProximityBand.ARMS_REACH, ProximityBands.bandFor(-62.0, ProximityBand.ARMS_REACH))
        assertEquals(ProximityBand.SAME_ROOM, ProximityBands.bandFor(-63.5, ProximityBand.ARMS_REACH))
        // Same at the lower edge
        assertEquals(ProximityBand.SAME_ROOM, ProximityBands.bandFor(-82.0, ProximityBand.SAME_ROOM))
        assertEquals(ProximityBand.FARTHER, ProximityBands.bandFor(-83.5, ProximityBand.SAME_ROOM))
        assertEquals(ProximityBand.FARTHER, ProximityBands.bandFor(-78.0, ProximityBand.FARTHER))
        assertEquals(ProximityBand.SAME_ROOM, ProximityBands.bandFor(-76.5, ProximityBand.FARTHER))
    }

    @Test
    fun `a large jump crosses two bands at once`() {
        assertEquals(ProximityBand.ARMS_REACH, ProximityBands.bandFor(-50.0, ProximityBand.FARTHER))
        assertEquals(ProximityBand.FARTHER, ProximityBands.bandFor(-95.0, ProximityBand.ARMS_REACH))
    }

    @Test
    fun `gauge fraction is clamped and monotonic`() {
        assertEquals(0f, ProximityBands.gaugeFraction(-120.0), 0.0001f)
        assertEquals(0f, ProximityBands.gaugeFraction(-100.0), 0.0001f)
        assertEquals(0.5f, ProximityBands.gaugeFraction(-70.0), 0.0001f)
        assertEquals(1f, ProximityBands.gaugeFraction(-40.0), 0.0001f)
        assertEquals(1f, ProximityBands.gaugeFraction(-20.0), 0.0001f)
    }

    @Test
    fun `ticks speed up with proximity`() {
        assertEquals(ProximityBands.TICK_SLOWEST_MS, ProximityBands.tickIntervalMs(-110.0))
        assertEquals(ProximityBands.TICK_FASTEST_MS, ProximityBands.tickIntervalMs(-30.0))
        val far = ProximityBands.tickIntervalMs(-90.0)
        val mid = ProximityBands.tickIntervalMs(-70.0)
        val near = ProximityBands.tickIntervalMs(-50.0)
        assertTrue("far=$far mid=$mid near=$near", far > mid && mid > near)
    }

    // ---- LocateSignalTracker ----

    @Test
    fun `waiting until the first sample`() {
        val tracker = LocateSignalTracker()
        val reading = tracker.reading(1_000)
        assertEquals(SignalState.WAITING, reading.state)
        assertNull(reading.smoothedRssi)
        assertNull(reading.tickIntervalMs)
    }

    @Test
    fun `live reading has level band and tick interval`() {
        val tracker = LocateSignalTracker()
        repeat(6) { tracker.onSample(it * 500L, -55) }
        val reading = tracker.reading(2_600)
        assertEquals(SignalState.LIVE, reading.state)
        assertEquals(-55.0, reading.smoothedRssi!!, 0.001)
        assertEquals(-55, reading.rawRssi)
        assertEquals(ProximityBand.ARMS_REACH, reading.band)
        assertEquals(ProximityTrend.STEADY, reading.trend)
        assertNotNull(reading.tickIntervalMs)
        assertEquals(2_500L, reading.lastSeenMs)
    }

    @Test
    fun `stale then lost as the signal ages`() {
        val tracker = LocateSignalTracker(staleAfterMs = 6_000, lostAfterMs = 15_000)
        tracker.onSample(0, -70)
        assertEquals(SignalState.LIVE, tracker.reading(6_000).state)

        val stale = tracker.reading(6_001)
        assertEquals(SignalState.STALE, stale.state)
        // Last level is still shown, but no ticks and no trend on old data
        assertEquals(-70.0, stale.smoothedRssi!!, 0.001)
        assertNull(stale.tickIntervalMs)
        assertEquals(ProximityTrend.UNKNOWN, stale.trend)

        val lost = tracker.reading(15_001)
        assertEquals(SignalState.LOST, lost.state)
        assertNull(lost.smoothedRssi)
        assertNull(lost.band)
        assertEquals(0f, lost.gaugeFraction, 0.0001f)
    }

    @Test
    fun `signal returning after a loss starts from the new level`() {
        val tracker = LocateSignalTracker()
        repeat(5) { tracker.onSample(it * 500L, -50) }
        // Heard again a minute later, much weaker: must not be averaged with the old -50
        tracker.onSample(60_000, -90)
        val reading = tracker.reading(60_100)
        assertEquals(SignalState.LIVE, reading.state)
        assertEquals(-90.0, reading.smoothedRssi!!, 0.001)
        assertEquals(ProximityBand.FARTHER, reading.band)
    }

    @Test
    fun `touch bridges a gap without a reading`() {
        val tracker = LocateSignalTracker()
        tracker.onSample(0, -60)
        tracker.touch(20_000)
        assertEquals(SignalState.LIVE, tracker.reading(21_000).state)
        // touch before any sample does not invent a signal
        val fresh = LocateSignalTracker()
        fresh.touch(5_000)
        assertEquals(SignalState.WAITING, fresh.reading(5_100).state)
    }

    @Test
    fun `invalid samples do not count as a sighting`() {
        val tracker = LocateSignalTracker()
        tracker.onSample(0, 127)
        assertEquals(SignalState.WAITING, tracker.reading(100).state)
    }

    @Test
    fun `reset returns to waiting`() {
        val tracker = LocateSignalTracker()
        tracker.onSample(0, -60)
        tracker.reset()
        assertEquals(SignalState.WAITING, tracker.reading(100).state)
    }
}
