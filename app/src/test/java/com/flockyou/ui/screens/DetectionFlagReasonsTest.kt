package com.flockyou.ui.screens

import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionFlagReasonsTest {

    private fun cellularDetection(
        matchedPatterns: String? = "Encryption downgrade to 2G, New tower in area",
        seenCount: Int = 3,
        fpScore: Float? = null
    ) = Detection(
        protocol = DetectionProtocol.CELLULAR,
        detectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
        deviceType = DeviceType.STINGRAY_IMSI,
        rssi = -61,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 78,
        manufacturer = "Cell: 48211",
        matchedPatterns = matchedPatterns,
        seenCount = seenCount,
        fpScore = fpScore
    )

    private fun downgradeAnalysis() = CellularMonitor.CellularAnomalyAnalysis(
        encryptionDowngradeChain = listOf("5G", "4G", "2G"),
        downgradeWithSignalSpike = true,
        downgradeWithNewTower = true,
        imsiCatcherScore = 80,
        distanceMeters = 0.0,
        speedKmh = 0.0,
        movementType = CellularMonitor.MovementType.STATIONARY,
        impossibleSpeed = false,
        timeBetweenSamplesMs = 60_000L,
        cellTrustScore = 0,
        cellSeenCount = 0,
        isInFamiliarArea = true,
        nearbyTrustedCells = 4,
        cellAgeSeconds = 60L,
        currentEncryption = CellularMonitor.EncryptionStrength.WEAK,
        previousEncryption = CellularMonitor.EncryptionStrength.STRONG,
        encryptionDowngraded = true,
        vulnerabilityNote = null,
        networkGenerationChange = "5G → 2G",
        lacTacChanged = false,
        operatorChanged = false,
        isRoaming = false,
        signalDeltaDbm = 28,
        signalSpikeDetected = true,
        currentSignalDbm = -61,
        signalQuality = "Good"
    )

    @Test
    fun `cellular downgrade fixture yields the measured reasons first`() {
        val reasons = detectionFlagReasons(
            cellularDetection(),
            EnrichedDetectorData.Cellular(downgradeAnalysis())
        )
        val labels = reasons.map { it.label }
        assertEquals("Moved from 5G to 2G while you were not moving", labels.first())
        assertTrue(labels.contains("Tower your phone had not seen before"))
        assertTrue(labels.contains("Signal jumped 28 dB"))
        assertTrue(labels.contains("Radio generation dropped from 4G/5G to 2G (cipher unknown)"))
        assertTrue(labels.contains(DetectionMethod.CELL_ENCRYPTION_DOWNGRADE.description))
    }

    @Test
    fun `no reason carries points because the scorer produces none`() {
        val reasons = detectionFlagReasons(cellularDetection(), EnrichedDetectorData.Cellular(downgradeAnalysis()))
        reasons.forEach { assertNull("points for ${it.label}", it.points) }
    }

    @Test
    fun `shares are within 0 and 1 and only the score factors have one`() {
        val reasons = detectionFlagReasons(cellularDetection(), EnrichedDetectorData.Cellular(downgradeAnalysis()))
        val withShare = reasons.filter { it.share != null }
        assertEquals(2, withShare.size)
        withShare.forEach { assertTrue(it.share!! in 0f..1f) }
        // The stored score is the fact; no reverse-estimated likelihood or confidence is presented
        assertTrue(withShare.any { it.label.startsWith("Stored score") })
        assertTrue(reasons.none { it.label.contains("likelihood", ignoreCase = true) })
        // Impact of a StingRay is the maximum factor, so its bar is full
        assertEquals(1f, withShare.single { it.label.startsWith("Impact") }.share!!, 0.001f)
    }

    @Test
    fun `shares stay in range for an out of range stored score`() {
        val reasons = detectionFlagReasons(cellularDetection().copy(threatScore = 500), null)
        reasons.mapNotNull { it.share }.forEach { assertTrue(it in 0f..1f) }
    }

    @Test
    fun `empty enriched input still yields method and pattern reasons`() {
        val labels = detectionFlagReasons(cellularDetection(), null).map { it.label }
        assertTrue(labels.contains("Encryption downgrade to 2G"))
        assertTrue(labels.contains("New tower in area"))
        assertTrue(labels.contains(DetectionMethod.CELL_ENCRYPTION_DOWNGRADE.description))
    }

    @Test
    fun `duplicate labels are listed once`() {
        val detection = cellularDetection(
            matchedPatterns = "${DetectionMethod.CELL_ENCRYPTION_DOWNGRADE.description}, Other finding"
        )
        val labels = detectionFlagReasons(detection, null).map { it.label.lowercase() }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun `minimal detection does not crash and has the factor reasons`() {
        val minimal = Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
            rssi = 0,
            signalStrength = SignalStrength.UNKNOWN,
            threatLevel = ThreatLevel.INFO
        )
        val reasons = detectionFlagReasons(minimal, null)
        assertTrue(reasons.size >= 3)
    }

    @Test
    fun `confidence word follows the estimate and the false positive score`() {
        assertEquals(ConfidenceWord.MEDIUM, detectionConfidenceWord(cellularDetection(seenCount = 3)))
        assertEquals(ConfidenceWord.HIGH, detectionConfidenceWord(cellularDetection(seenCount = 12)))
        assertEquals(ConfidenceWord.LOW, detectionConfidenceWord(cellularDetection(seenCount = 12, fpScore = 0.9f)))
    }
}
