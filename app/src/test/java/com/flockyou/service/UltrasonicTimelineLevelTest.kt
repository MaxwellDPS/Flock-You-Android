package com.flockyou.service

import android.content.Context
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The timeline and the stored detection show one level for the same ultrasonic anomaly. */
class UltrasonicTimelineLevelTest {

    @Test
    fun `confidence maps one to one onto the threat level`() {
        assertEquals(ThreatLevel.CRITICAL, AnomalyConfidence.CRITICAL.toThreatLevel())
        assertEquals(ThreatLevel.HIGH, AnomalyConfidence.HIGH.toThreatLevel())
        assertEquals(ThreatLevel.MEDIUM, AnomalyConfidence.MEDIUM.toThreatLevel())
        assertEquals(ThreatLevel.LOW, AnomalyConfidence.LOW.toThreatLevel())
    }

    @Test
    fun `timeline event carries the level of the stored detection`() {
        for (confidence in AnomalyConfidence.values()) {
            val detector = UltrasonicDetector(mockk<Context>(relaxed = true))
            val reported = detector.reportAnomaly(
                type = UltrasonicDetector.UltrasonicAnomalyType.TRACKING_BEACON,
                description = "d",
                technicalDetails = "t",
                frequency = 18_500,
                amplitudeDb = -30.0,
                confidence = confidence,
                contributingFactors = listOf("f")
            )
            assertTrue(reported)
            val anomaly = detector.anomalies.value.single()
            val stored = detector.anomalyToDetection(anomaly)
            val event = detector.events.value.first()
            assertEquals(confidence.toThreatLevel(), stored.threatLevel)
            assertEquals(stored.threatLevel, event.threatLevel)
        }
    }
}
