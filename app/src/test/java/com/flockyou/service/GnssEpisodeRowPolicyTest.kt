package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One stored row per GNSS interference episode ([GnssEpisodeRowPolicy]). */
class GnssEpisodeRowPolicyTest {

    private fun row(
        method: DetectionMethod,
        level: ThreatLevel,
        score: Int,
        at: Long,
        id: String = "x"
    ) = Detection(
        id = id,
        timestamp = at,
        lastSeenTimestamp = at,
        protocol = DetectionProtocol.GNSS,
        detectionMethod = method,
        deviceType = DeviceType.GNSS_JAMMER,
        macAddress = "episode-1",
        rssi = 0,
        signalStrength = SignalStrength.UNKNOWN,
        threatLevel = level,
        threatScore = score
    )

    @Test
    fun `an escalation raises the first row and keeps its first-seen time`() {
        val stored = row(DetectionMethod.GNSS_JAMMING, ThreatLevel.MEDIUM, 50, at = 1_000L, id = "first")
        val later = row(DetectionMethod.GNSS_JAMMING, ThreatLevel.HIGH, 75, at = 21_000L, id = "second")

        assertTrue(GnssEpisodeRowPolicy.escalates(stored, later))
        val raised = GnssEpisodeRowPolicy.escalated(stored, later)
        assertEquals("first", raised.id)
        assertEquals("episode-1", raised.macAddress)
        assertEquals(1_000L, raised.timestamp)
        assertEquals(21_000L, raised.lastSeenTimestamp)
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertEquals(75, raised.threatScore)
        assertEquals(2, raised.seenCount)
        // Assessed now, so a linked pattern counts it at its new level
        assertEquals(21_000L, raised.levelAssessedAt)
        assertTrue(GnssEpisodeRowPolicy.alerts(raised.threatLevel))
    }

    @Test
    fun `a signal loss later graded as jamming takes the jamming method`() {
        val loss = row(DetectionMethod.GNSS_SIGNAL_LOSS, ThreatLevel.MEDIUM, 50, at = 1_000L)
        val jam = row(DetectionMethod.GNSS_JAMMING, ThreatLevel.MEDIUM, 50, at = 9_000L)
        assertTrue(GnssEpisodeRowPolicy.escalates(loss, jam))
        assertEquals(DetectionMethod.GNSS_JAMMING, GnssEpisodeRowPolicy.escalated(loss, jam).detectionMethod)
    }

    @Test
    fun `an equal or weaker report is not an escalation`() {
        val jam = row(DetectionMethod.GNSS_JAMMING, ThreatLevel.HIGH, 75, at = 1_000L)
        assertFalse(GnssEpisodeRowPolicy.escalates(jam, row(DetectionMethod.GNSS_JAMMING, ThreatLevel.HIGH, 75, at = 2_000L)))
        assertFalse(GnssEpisodeRowPolicy.escalates(jam, row(DetectionMethod.GNSS_SIGNAL_LOSS, ThreatLevel.MEDIUM, 50, at = 2_000L)))
        assertFalse(GnssEpisodeRowPolicy.alerts(ThreatLevel.MEDIUM))
    }
}
