package com.flockyou.scanner.flipper

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
