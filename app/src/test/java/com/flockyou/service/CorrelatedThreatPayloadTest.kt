package com.flockyou.service

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrelatedThreatPayloadTest {

    private fun detection(lastSeen: Long) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.BODY_CAMERA,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        lastSeenTimestamp = lastSeen
    )

    private fun threat(id: String, level: ThreatLevel, score: Float, detections: Int) = CorrelatedThreat(
        id = id,
        detections = (1..detections).map { detection(it.toLong()) },
        correlationType = CorrelationType.COORDINATED_SURVEILLANCE,
        correlationScore = score,
        timeWindow = 0L,
        spatialProximity = null,
        analysis = "",
        combinedThreatLevel = level,
        recommendations = emptyList(),
        timestamp = 0L
    )

    /** Stand-in for Gson: one character per detection, plus the ids, so sizes are predictable. */
    private var sent: List<CorrelatedThreat> = emptyList()
    private fun toJson(list: List<CorrelatedThreat>): String {
        sent = list
        return list.joinToString("") { "x".repeat(it.detections.size) }
    }

    @Test
    fun `a small list is sent whole, most severe first`() {
        val threats = listOf(
            threat("low", ThreatLevel.LOW, 0.9f, 2),
            threat("critical", ThreatLevel.CRITICAL, 0.1f, 2),
            threat("high-b", ThreatLevel.HIGH, 0.2f, 2),
            threat("high-a", ThreatLevel.HIGH, 0.8f, 2)
        )
        CorrelatedThreatPayload.json(threats, truncated = false, maxChars = 1000, toJson = ::toJson)
        assertEquals(listOf("critical", "high-a", "high-b", "low"), sent.map { it.id })
    }

    @Test
    fun `no more than the cap is sent, fewer when truncated`() {
        val threats = (1..50).map { threat("t$it", ThreatLevel.HIGH, it / 100f, 1) }
        CorrelatedThreatPayload.json(threats, truncated = false, maxChars = 1000, toJson = ::toJson)
        assertEquals(CorrelatedThreatPayload.MAX_THREATS, sent.size)
        assertEquals("t50", sent.first().id)
        CorrelatedThreatPayload.json(threats, truncated = true, maxChars = 1000, toJson = ::toJson)
        assertEquals(CorrelatedThreatPayload.TRUNCATED_THREATS, sent.size)
    }

    @Test
    fun `an oversized list loses its least severe threats, not the detections`() {
        val threats = listOf(
            threat("critical", ThreatLevel.CRITICAL, 0.5f, 40),
            threat("high", ThreatLevel.HIGH, 0.5f, 40),
            threat("medium", ThreatLevel.MEDIUM, 0.5f, 40),
            threat("low", ThreatLevel.LOW, 0.5f, 40)
        )
        val json = CorrelatedThreatPayload.json(threats, truncated = false, maxChars = 100, toJson = ::toJson)
        assertTrue(json.length <= 100)
        assertEquals(listOf("critical", "high"), sent.map { it.id })
        assertEquals(40, sent.first().detections.size)
    }

    @Test
    fun `a single threat too large by itself keeps its newest detections`() {
        val threats = listOf(threat("huge", ThreatLevel.CRITICAL, 0.5f, 500), threat("small", ThreatLevel.LOW, 0.5f, 3))
        val json = CorrelatedThreatPayload.json(threats, truncated = false, maxChars = 100, toJson = ::toJson)
        assertTrue(json.length <= 100)
        assertEquals("huge", sent.first().id)
        val kept = sent.first().detections
        assertEquals(CorrelatedThreatPayload.TRIMMED_DETECTIONS, kept.size)
        assertEquals((500L downTo 491L).toList(), kept.map { it.lastSeenTimestamp })
    }

    @Test
    fun `an empty list is sent as empty`() {
        CorrelatedThreatPayload.json(emptyList(), truncated = false, toJson = ::toJson)
        assertTrue(sent.isEmpty())
    }
}
