package com.flockyou.scanner.flipper

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The firmware's held-carrier (JAMMING) reports: episodes ([HeldCarrierEpisodeTracker]), the
 * severity ladder ([HeldCarrierLadder]) and the detection the adapter makes of them.
 */
class SubGhzHeldCarrierTest {

    private val f433 = 433_920_000L
    private val f315 = 315_000_000L
    private val f868 = 868_350_000L

    private fun jamming(frequency: Long) = FlipperSubGhzDetection(
        frequency, -35, SubGhzModulation.UNKNOWN, 1_100, 0L, 0, "JAMMING", SubGhzSignalType.JAMMING
    )

    private fun detect(frequency: Long, episode: HeldCarrierEpisode) =
        FlipperDetectionAdapter().subGhzDetectionToDetection(
            jamming(frequency), timestamp = 1_000L, latitude = null, longitude = null, heldCarrier = episode
        )

    @Test
    fun `one held carrier starts at MEDIUM`() {
        val tracker = HeldCarrierEpisodeTracker()
        val first = tracker.onReport(f433, 1_000L)
        assertEquals(ThreatLevel.MEDIUM, HeldCarrierLadder.level(first))
        val d = detect(f433, first)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertEquals(first.rowKey, d.macAddress)
        assertTrue(d.matchedPatterns!!.contains("handheld radio"))
    }

    @Test
    fun `carriers on three hop frequencies are HIGH within a rotation`() {
        val tracker = HeldCarrierEpisodeTracker()
        tracker.onReport(f315, 1_000L)
        tracker.onReport(f433, 2_100L)
        val third = tracker.onReport(f868, 3_600L)
        assertEquals(3, third.frequencies.size)
        assertEquals(ThreatLevel.HIGH, HeldCarrierLadder.level(third))
        assertEquals(ThreatLevel.HIGH, detect(f868, third).threatLevel)
    }

    @Test
    fun `one frequency held for a minute rises to HIGH`() {
        val tracker = HeldCarrierEpisodeTracker()
        // Reported on each return to 433.92 MHz: every rotation (10 s nominal)
        val reports = (0..6).map { tracker.onReport(f433, 1_000L + it * 10_000L) }
        assertTrue(reports.take(6).all { HeldCarrierLadder.level(it) == ThreatLevel.MEDIUM })
        assertEquals(60_000L, reports.last().spanMs)
        assertEquals(ThreatLevel.HIGH, HeldCarrierLadder.level(reports.last()))
        // All one episode: one row, raised in place
        assertEquals(1, reports.map { it.rowKey }.toSet().size)
    }

    @Test
    fun `three radio calls minutes apart stay MEDIUM on one row`() {
        val tracker = HeldCarrierEpisodeTracker()
        val calls = (0..2).map { tracker.onReport(f433, 1_000L + it * 4 * 60_000L) }
        assertEquals(1, calls.map { it.rowKey }.toSet().size)
        for (call in calls) {
            assertEquals(1, call.reports)
            assertEquals(0L, call.spanMs)
            assertEquals(ThreatLevel.MEDIUM, detect(f433, call).threatLevel)
        }
    }

    @Test
    fun `carriers on three frequencies within an hour stay MEDIUM`() {
        val tracker = HeldCarrierEpisodeTracker()
        // Never silent for ten minutes, so one episode; one carrier at a time
        val reports = (0..7).map { tracker.onReport(listOf(f433, f868, f315)[it % 3], 1_000L + it * 8 * 60_000L) }
        assertEquals(1, reports.map { it.rowKey }.toSet().size)
        assertTrue(reports.all { it.frequencies.size == 1 && HeldCarrierLadder.level(it) == ThreatLevel.MEDIUM })
    }

    /** Gaps between two reports of a steady carrier: a rotation, and the report early or late in its visit. */
    private fun reportTimes(rotationMs: Long, lateFirst: Boolean): List<Long> {
        val slackMs = SubGhzHopTiming.WORST_VISIT_MS
        return (0..15).map { i -> 1_000L + i * rotationMs + if ((i % 2 == 0) == lateFirst) slackMs else 0L }
    }

    @Test
    fun `a steady jammer on one frequency is HIGH at every rotation time`() {
        val nominalMs = SubGhzHopTiming.DWELL_MS * SubGhzHopTiming.FREQUENCY_COUNT
        for (rotationMs in nominalMs..SubGhzHopTiming.WORST_ROTATION_MS step 250L) {
            for (lateFirst in listOf(true, false)) {
                val tracker = HeldCarrierEpisodeTracker()
                val times = reportTimes(rotationMs, lateFirst)
                val high = times.firstOrNull { HeldCarrierLadder.level(tracker.onReport(f433, it)) == ThreatLevel.HIGH }
                assertNotNull("rotation $rotationMs", high)
                assertTrue("rotation $rotationMs", high!! - times.first() <= HeldCarrierLadder.WINDOW_MS)
            }
        }
    }

    @Test
    fun `the counts of a steady jammer keep meeting the rule by themselves`() {
        // Not only by the level the episode already reached. 29 s: two rotations are under a minute
        for (rotationMs in listOf(10_000L, 21_000L, 29_000L, 35_000L, SubGhzHopTiming.WORST_ROTATION_MS)) {
            val tracker = HeldCarrierEpisodeTracker()
            val late = reportTimes(rotationMs, lateFirst = true).map { tracker.onReport(f433, it) }.drop(11)
            for (e in late) {
                assertTrue("rotation $rotationMs", HeldCarrierLadder.isHigh(HeldCarrierCount(e.reports, e.frequencies, e.spanMs)))
            }
        }
    }

    @Test
    fun `a broadband jammer is HIGH within one worst-case rotation`() {
        val tracker = HeldCarrierEpisodeTracker()
        val visit = SubGhzHopTiming.WORST_VISIT_MS
        // The three frequencies as far apart in the hop list as they can be
        tracker.onReport(f315, 1_000L)
        tracker.onReport(f433, 1_000L + 5 * visit)
        val third = tracker.onReport(f868, 1_000L + (SubGhzHopTiming.FREQUENCY_COUNT - 1) * visit)
        assertEquals(ThreatLevel.HIGH, HeldCarrierLadder.level(third))
    }

    @Test
    fun `a level once reached stays on the episode and the text says what was counted`() {
        val tracker = HeldCarrierEpisodeTracker()
        tracker.onReport(f315, 1_000L)
        tracker.onReport(f433, 2_100L)
        val high = tracker.onReport(f868, 3_600L)
        assertTrue(HeldCarrierLadder.reasons(high).any { it.contains("3 reports over 2 s on 3 frequencies") })

        val after = tracker.onReport(f433, 3_600L + 5 * 60_000L)
        assertEquals(high.rowKey, after.rowKey)
        assertEquals(1, after.reports)
        val row = detect(f433, after)
        assertEquals(ThreatLevel.HIGH, row.threatLevel)
        val reasons = HeldCarrierLadder.reasons(after)
        assertTrue(reasons.any { it.startsWith("Counted in the last 104 s: 1 report over 0 s on 1 frequency") })
        assertTrue(reasons.any { it.startsWith("Rated high earlier in this episode: 3 reports") })
        assertTrue(reasons.none { it.contains("handheld radio") })

        // The next episode starts over
        val next = tracker.onReport(f433, 3_600L + 5 * 60_000L + SubGhzHopTiming.EPISODE_GAP_MS + 1)
        assertNull(next.raisedBy)
        assertEquals(ThreatLevel.MEDIUM, HeldCarrierLadder.level(next))
    }

    @Test
    fun `floor rule is never rated below a single carrier of the same duration`() {
        // Floor: SUSPECTED (MEDIUM) after 20 s, CONFIRMED (HIGH) after 60 s
        val floor = SubGhzFloorConfig()
        assertTrue(floor.confirmAfterMs <= HeldCarrierLadder.SUSTAINED_MS)
    }

    @Test
    fun `a later episode gets its own row`() {
        val tracker = HeldCarrierEpisodeTracker()
        val first = tracker.onReport(f433, 1_000L)
        val sameEpisode = tracker.onReport(f433, 1_000L + SubGhzHopTiming.EPISODE_GAP_MS)
        assertEquals(first.rowKey, sameEpisode.rowKey)
        val later = tracker.onReport(f433, 2_000L + 2 * SubGhzHopTiming.EPISODE_GAP_MS)
        assertNotEquals(first.rowKey, later.rowKey)
        assertEquals(1, later.reports)
        assertEquals(ThreatLevel.MEDIUM, HeldCarrierLadder.level(later))
        // Never the row of the older frequency-keyed jamming rows
        assertTrue(later.rowKey.startsWith(HeldCarrierLadder.ROW_KEY_PREFIX))
    }
}
