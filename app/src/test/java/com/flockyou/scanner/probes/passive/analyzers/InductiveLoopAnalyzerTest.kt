package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperLoopMeasurement
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperNrf24Device
import com.flockyou.scanner.flipper.Nrf24DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InductiveLoopAnalyzerTest {

    private val analyzer = InductiveLoopAnalyzer()
    private var now = 0L

    private fun feed(hz: Long, stable: Boolean = true, stepMs: Long = 500): List<String> {
        now += stepMs
        val m = FlipperLoopMeasurement(hz, hz / 2, 500, stable)
        return analyzer.onMessage(FlipperMessage.LoopMeasurement(m), now).map { it.title }
    }

    private fun feedHit(hz: Long, stable: Boolean = true) = run {
        now += 500
        analyzer.onMessage(FlipperMessage.LoopMeasurement(FlipperLoopMeasurement(hz, hz / 2, 500, stable)), now).single()
    }

    @Test
    fun `the first stable reading is a hit with frequency, range and no baseline yet`() {
        val hit = feedHit(45_200)
        assertEquals("inductive_loop", hit.probeId)
        assertEquals("Signal at 45.20 kHz", hit.title)
        assertEquals(45_200L, hit.frequencyHz)
        assertTrue(hit.detail.contains("inside the 20-150 kHz range"))
        assertTrue(hit.detail.contains("No baseline yet"))
        assertTrue(hit.detail.contains("over 500 ms"))
    }

    @Test
    fun `range limits are inclusive and readings outside say so`() {
        assertTrue(feedHit(20_000).detail.contains("inside the 20-150 kHz range"))
        analyzer.reset()
        assertTrue(feedHit(150_000).detail.contains("inside the 20-150 kHz range"))
        analyzer.reset()
        assertTrue(feedHit(19_999).detail.contains("outside the 20-150 kHz range"))
        analyzer.reset()
        assertTrue(feedHit(150_001).detail.contains("outside the 20-150 kHz range"))
    }

    @Test
    fun `steady readings are not repeated until the summary interval`() {
        feed(50_000)
        val steps = (InductiveLoopAnalyzer.SUMMARY_INTERVAL_MS / 500).toInt()
        repeat(steps - 1) { assertTrue(feed(50_000L + it % 3).isEmpty()) }
        val summary = feedHit(50_000)
        assertEquals("Steady at 50.00 kHz", summary.title)
        assertTrue(summary.detail, summary.detail.contains("Baseline 50.00 kHz (median of the last 15 stable readings)"))
        assertTrue(summary.detail.contains("deviation -0.00 %") || summary.detail.contains("deviation +0.00 %"))
    }

    @Test
    fun `a shift of the threshold or more is reported once, and so is the return`() {
        repeat(InductiveLoopAnalyzer.BASELINE_MIN_READINGS) { feed(50_000) }
        // 0.9 % is below the 1 % threshold
        assertTrue(feed(50_450).isEmpty())
        val shift = feedHit(50_500)
        assertEquals("Frequency shift to 50.50 kHz", shift.title)
        assertTrue(shift.detail, shift.detail.contains("deviation +1.00 %"))
        assertTrue(feed(50_600).isEmpty())
        assertEquals(listOf("Back at baseline: 50.00 kHz"), feed(50_000))
        assertTrue(feed(50_000).isEmpty())
    }

    @Test
    fun `a downward shift is reported with its sign`() {
        repeat(6) { feed(100_000) }
        assertTrue(feedHit(98_000).detail.contains("deviation -2.00 %"))
    }

    @Test
    fun `no deviation is reported before the baseline has enough readings`() {
        feed(50_000)
        repeat(InductiveLoopAnalyzer.BASELINE_MIN_READINGS - 1) { assertTrue(feed(60_000).isEmpty()) }
    }

    @Test
    fun `a lasting shift becomes the new baseline`() {
        repeat(InductiveLoopAnalyzer.BASELINE_WINDOW) { feed(50_000) }
        assertEquals(listOf("Frequency shift to 52.00 kHz"), feed(52_000))
        // The median follows once more than half the window is at the new value
        val titles = (1..InductiveLoopAnalyzer.BASELINE_WINDOW).flatMap { feed(52_000) }
        assertEquals(listOf("Back at baseline: 52.00 kHz"), titles)
    }

    @Test
    fun `unstable and zero readings are not readings and do not touch the baseline`() {
        repeat(6) { feed(50_000) }
        assertTrue(feed(80_000, stable = false).isEmpty())
        assertTrue(feed(0).isEmpty())
        assertTrue(feed(50_000).isEmpty())
        assertEquals(50_000.0, InductiveLoopAnalyzer.median(listOf(50_000L, 50_000L)))
    }

    @Test
    fun `no signal is said once after three unusable windows, zero or unstable`() {
        assertTrue(feed(0).isEmpty())
        assertTrue(feed(0).isEmpty())
        val none = feedHit(0)
        assertEquals("No signal", none.title)
        assertTrue(none.detail.contains("No edges on the input for 3 measurement windows"))
        assertNull(none.frequencyHz)
        repeat(20) { assertTrue(feed(0).isEmpty()) }

        analyzer.reset()
        feed(33_000, stable = false)
        feed(71_000, stable = false)
        val unstable = feedHit(40_000, stable = false)
        assertEquals("No signal", unstable.title)
        assertTrue(unstable.detail.contains("not stable"))
    }

    @Test
    fun `a signal that returns after no signal is reported and starts a new baseline`() {
        repeat(6) { feed(50_000) }
        repeat(2) { feed(0) }
        assertEquals(listOf("No signal"), feed(0))
        val back = feedHit(70_000)
        assertEquals("Signal at 70.00 kHz", back.title)
        assertTrue(back.detail.contains("No baseline yet"))
        assertTrue(feed(70_000).isEmpty())
        // The loss can be reported again
        feed(0); feed(0)
        assertEquals(listOf("No signal"), feed(0))
    }

    @Test
    fun `a short dropout is not no signal`() {
        repeat(6) { feed(50_000) }
        feed(0); feed(0)
        assertTrue(feed(50_000).isEmpty())
        feed(0); feed(0)
        assertTrue(feed(50_000).isEmpty())
    }

    @Test
    fun `median of odd, even and empty`() {
        assertNull(InductiveLoopAnalyzer.median(emptyList()))
        assertEquals(3.0, InductiveLoopAnalyzer.median(listOf(9L, 1L, 3L)))
        assertEquals(2.5, InductiveLoopAnalyzer.median(listOf(4L, 1L, 2L, 3L)))
    }

    @Test
    fun `other messages are ignored`() {
        val other = FlipperMessage.Nrf24Device(
            FlipperNrf24Device(byteArrayOf(1, 2, 3, 4, 5), 5, 1, 1, Nrf24DeviceType.UNKNOWN, 0)
        )
        assertTrue(analyzer.onMessage(other, 0).isEmpty())
    }

    @Test
    fun `reset forgets signal and baseline`() {
        repeat(8) { feed(50_000) }
        analyzer.reset()
        val hit = feedHit(90_000)
        assertEquals("Signal at 90.00 kHz", hit.title)
        assertTrue(hit.detail.contains("No baseline yet"))
    }
}
