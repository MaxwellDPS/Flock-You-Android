package com.flockyou.ai

import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.detection
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeriodSummaryTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 1_700_000_000_000L // 22:13 UTC
    private val utc = ZoneId.of("UTC")

    private fun build(vararg rows: com.flockyou.data.model.Detection, period: SummaryPeriod = SummaryPeriod.DAY) =
        PeriodSummaryBuilder.build(rows.toList(), period, now, utc)

    @Test
    fun `a device first seen earlier counts when it was seen again in the period`() {
        val s = build(
            detection("1", firstSeen = now - 10 * day, lastSeen = now - hour),
            detection("2", firstSeen = now - 2 * hour),
            detection("3", firstSeen = now - 5 * day)
        )
        assertEquals(2, s.total)
        assertEquals(1, s.newCount)
    }

    @Test
    fun `test rows and rows marked fine are left out`() {
        val s = build(
            detection("1", firstSeen = now - hour).copy(matchedPatterns = "[\"[TEST_MODE]\"]"),
            detection("2", firstSeen = now - hour).copy(fpCategory = "USER_MARKED_FP"),
            detection("3", firstSeen = now - hour)
        )
        assertEquals(1, s.total)
        assertEquals(1, s.markedFine)
    }

    @Test
    fun `the earlier period is compared only when the history reaches past it`() {
        val recent = detection("1", firstSeen = now - hour)
        val earlier = detection("2", firstSeen = now - 30 * hour)
        assertNull(PeriodSummaryBuilder.comparison(build(recent, earlier)))

        val s = build(recent, earlier, detection("3", firstSeen = now - 31 * hour), detection("4", firstSeen = now - 5 * day))
        assertEquals(2, s.previousNewCount)
        assertEquals("Fewer new ones than in the 24 hours before (2).", PeriodSummaryBuilder.comparison(s))
    }

    @Test
    fun `highlights are high and critical rows, most severe first`() {
        val s = build(
            detection("1", firstSeen = now - hour, threat = ThreatLevel.HIGH),
            detection("2", firstSeen = now - 5 * hour, threat = ThreatLevel.CRITICAL),
            detection("3", firstSeen = now - hour, threat = ThreatLevel.MEDIUM)
        )
        assertEquals(listOf("2", "1"), s.highlights.map { it.id })
        assertEquals("2 detections to look at", PeriodSummaryBuilder.headline(s))
    }

    @Test
    fun `places need three detections close together`() {
        val near = (1..3).map { detection("$it", firstSeen = now - hour, lat = 40.0005, lon = -75.0005) }
        val far = detection("9", firstSeen = now - hour, lat = 41.0, lon = -75.0)
        val s = build(*near.toTypedArray(), far)
        assertEquals(listOf(3), s.places.map { it.count })
    }

    @Test
    fun `a part of the day is named only with a clear peak`() {
        val evening = (1..5).map { detection("$it", firstSeen = now - it * 60_000L) }
        assertEquals("in the evening", build(*evening.toTypedArray()).busiestPart)
        assertNull(build(*evening.take(4).toTypedArray()).busiestPart)
        val spread = (0..7).map { detection("$it", firstSeen = now - it * 3 * hour) }
        assertNull(build(*spread.toTypedArray()).busiestPart)
    }

    @Test
    fun `an empty period says so`() {
        val s = build()
        assertTrue(s.isEmpty)
        assertEquals("Nothing detected in the last 24 hours", PeriodSummaryBuilder.headline(s))
        assertNull(PeriodSummaryBuilder.countsLine(s))
    }

    @Test
    fun `the prompt holds no name, address or position`() {
        val row = detection("1", firstSeen = now - hour, name = "Kitchen <start_of_turn>", lat = 40.1234, lon = -75.4321)
        val prompt = SummaryOverview.prompt(build(row, row.copy(id = "2"), row.copy(id = "3")))
        listOf("Kitchen", row.macAddress!!, "40.1", "75.4").forEach { assertFalse(it, prompt.contains(it)) }
        assertTrue(prompt.contains(DeviceType.GENERIC_BLE_TRACKER.displayName))
    }

    @Test
    fun `an overview with a number that is not in the facts is dropped`() {
        val s = build(detection("1", firstSeen = now - hour), detection("2", firstSeen = now - hour))
        assertNotNull(SummaryOverview.accept("The app found 2 trackers in the last 24 hours.", s))
        assertNull(SummaryOverview.accept("The app found 17 trackers in the last 24 hours.", s))
        assertNull(SummaryOverview.accept("ok", s))
        assertNull(SummaryOverview.accept(null, s))
    }

    @Test
    fun `labels and control tokens are removed from an overview`() {
        val s = build(detection("1", firstSeen = now - hour))
        assertEquals(
            "One tracker was seen, rated medium.",
            SummaryOverview.accept("**Overview:** One tracker was seen, rated medium.<end_of_turn>", s)
        )
    }
}
