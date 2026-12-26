package com.flockyou.scanner.flipper

import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RfPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.detection.ThreatScoring
import com.flockyou.service.DetectionSettingsGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A carrier held on one sub-GHz frequency for minutes ([SubGhzSteadyCarrierDetector]). */
class SubGhzSteadyCarrierTest {

    private val bug = 433_920_000L
    private val hopList = listOf(
        315_000_000L, bug, 868_350_000L, 915_000_000L, 300_000_000L,
        390_000_000L, 418_000_000L, 426_000_000L, 445_000_000L, 925_000_000L
    )

    private inner class Feed(private val visitMs: Long = SubGhzHopTiming.DWELL_MS) {
        val detector = SubGhzSteadyCarrierDetector()
        var now = 1_000_000L
        val found = mutableListOf<SteadyCarrier>()

        fun run(ms: Long, floors: Map<Long, Int> = emptyMap(), decodesOn: Long? = null, samples: Int = 19) {
            val end = now + ms
            while (now < end) for (frequency in hopList) {
                now += visitMs
                val reading = SubGhzFloorReading(
                    frequency, floors[frequency] ?: -98, samples, if (frequency == decodesOn) 1 else 0, preset = 0
                )
                detector.onReading(reading, now)?.let { found += it }
            }
        }
    }

    private val minute = 60_000L

    @Test
    fun `a carrier that was on before the link is reported after five minutes`() {
        val feed = Feed()
        feed.run(4 * minute, mapOf(bug to -70))
        assertTrue(feed.found.isEmpty())
        feed.run(2 * minute, mapOf(bug to -70))
        val carrier = feed.found.single()
        assertEquals(bug, carrier.frequency)
        assertEquals(-98, carrier.othersDbm)
        assertTrue(carrier.sustainedMs >= 5 * minute)
        assertEquals(ThreatLevel.LOW, SubGhzSteadyCarrier.toDetection(carrier, feed.now).threatLevel)
    }

    @Test
    fun `the slowest hop cadence reports it too`() {
        val feed = Feed(SubGhzHopTiming.WORST_VISIT_MS)
        feed.run(8 * minute, mapOf(bug to -70))
        assertEquals(1, feed.found.size)
    }

    @Test
    fun `a close carrier is MEDIUM and never more`() {
        val feed = Feed()
        feed.run(60 * minute, mapOf(bug to -35))
        val rows = feed.found.map { SubGhzSteadyCarrier.toDetection(it, feed.now) }
        assertTrue(rows.isNotEmpty())
        for (row in rows) {
            assertEquals(ThreatLevel.MEDIUM, row.threatLevel)
            assertEquals(row.threatLevel, ThreatScoring.scoreToSeverity(row.threatScore))
            assertEquals(DeviceType.HIDDEN_TRANSMITTER, row.deviceType)
            assertEquals(DetectionMethod.RF_STEADY_CARRIER, row.detectionMethod)
        }
    }

    @Test
    fun `one carrier stays one row and is refreshed every ten minutes`() {
        val feed = Feed()
        feed.run(36 * minute, mapOf(bug to -70))
        assertEquals(4, feed.found.size)
        assertEquals(1, feed.found.map { SubGhzSteadyCarrier.rowKey(it) }.toSet().size)
    }

    @Test
    fun `coming closer raises the row`() {
        val feed = Feed()
        feed.run(6 * minute, mapOf(bug to -70))
        feed.run(8 * minute, mapOf(bug to -45))
        assertEquals(listOf(false, true), feed.found.map { it.close })
        assertEquals(1, feed.found.map { SubGhzSteadyCarrier.rowKey(it) }.toSet().size)
    }

    @Test
    fun `quiet bands, short transmissions and weak floors never report`() {
        val feed = Feed()
        feed.run(30 * minute)
        // A radio call of two minutes every five
        repeat(6) {
            feed.run(2 * minute, mapOf(bug to -50))
            feed.run(3 * minute)
        }
        // 19 dB above the rest: below the threshold
        feed.run(30 * minute, mapOf(bug to -79))
        assertTrue(feed.found.isEmpty())
    }

    @Test
    fun `exactly at the threshold reports`() {
        val feed = Feed()
        feed.run(6 * minute, mapOf(bug to -78))
        assertEquals(1, feed.found.size)
    }

    @Test
    fun `a frequency with decoded frames explains itself`() {
        val feed = Feed()
        feed.run(20 * minute, mapOf(bug to -60), decodesOn = bug)
        assertTrue(feed.found.isEmpty())
    }

    @Test
    fun `broadband noise is left to the jamming rule`() {
        val feed = Feed()
        feed.run(20 * minute, hopList.take(3).associateWith { -60 })
        assertTrue(feed.found.isEmpty())
    }

    @Test
    fun `one faded reading does not end the run, two do`() {
        val fade = Feed()
        fade.run(4 * minute, mapOf(bug to -70))
        fade.run(10_000L)
        fade.run(2 * minute, mapOf(bug to -70))
        assertEquals(1, fade.found.size)

        val gone = Feed()
        gone.run(4 * minute, mapOf(bug to -70))
        gone.run(20_000L)
        gone.run(2 * minute, mapOf(bug to -70))
        assertTrue(gone.found.isEmpty())
    }

    @Test
    fun `a pause in the readings starts over, and a later run is a new row`() {
        val feed = Feed()
        feed.run(6 * minute, mapOf(bug to -70))
        feed.now += 10 * minute
        feed.run(4 * minute, mapOf(bug to -70))
        assertEquals(1, feed.found.size)
        feed.run(2 * minute, mapOf(bug to -70))
        assertEquals(2, feed.found.size)
        assertNotEquals(SubGhzSteadyCarrier.rowKey(feed.found[0]), SubGhzSteadyCarrier.rowKey(feed.found[1]))
    }

    @Test
    fun `visits cut short count for nothing`() {
        val feed = Feed()
        feed.run(20 * minute, mapOf(bug to -60), samples = 4)
        assertTrue(feed.found.isEmpty())
    }

    @Test
    fun `its own switch, in every preset`() {
        assertEquals(RfPattern.STEADY_CARRIER, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.RF_STEADY_CARRIER))
        for (preset in ProtectionPreset.values()) assertTrue("$preset", RfPattern.STEADY_CARRIER in preset.getEnabledRfPatterns())
    }

    @Test
    fun `carriers on two frequencies are two rows`() {
        val feed = Feed()
        feed.run(6 * minute, mapOf(bug to -70, 418_000_000L to -70))
        val rows = feed.found.map { SubGhzSteadyCarrier.toDetection(it, feed.now) }
        assertEquals(2, rows.size)
        assertFalse(DetectionUpsertPolicy.canFuzzyMerge(rows[0], rows[1]))
    }
}
