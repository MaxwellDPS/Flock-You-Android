package com.flockyou.service

import com.flockyou.data.model.*
import com.flockyou.service.CellularMonitor.*
import org.junit.Test
import org.junit.Assert.*
import org.junit.Before

/**
 * Enum and data-class tests of the production CellularMonitor types.
 *
 * The rule tests that used to live here ran against local copies of the rules. The rules are
 * now pure production functions and are tested in CellularScoringTest; whole-monitor behaviour
 * (snapshots in, anomalies out) is tested in CellularMonitorPipelineTest.
 */
class CellularMonitorTest {

    // ==================== AnomalyType Tests ====================

    @Test
    fun `AnomalyType ENCRYPTION_DOWNGRADE has significant base score`() {
        val encryptionDowngrade = AnomalyType.ENCRYPTION_DOWNGRADE
        // Base score of 60 is significant but not highest - additional factors
        // (signal spike, new tower, stationary, impossible movement) can boost it
        assertTrue(
            "Encryption downgrade should have base score >= 50",
            encryptionDowngrade.baseScore >= 50
        )
    }

    @Test
    fun `AnomalyType SUSPICIOUS_NETWORK has highest base score`() {
        val suspicious = AnomalyType.SUSPICIOUS_NETWORK
        assertTrue(
            "Suspicious network should have base score >= 90",
            suspicious.baseScore >= 90
        )
    }

    @Test
    fun `AnomalyType has valid display names and emojis`() {
        AnomalyType.entries.forEach { type ->
            assertTrue(
                "AnomalyType ${type.name} should have display name",
                type.displayName.isNotEmpty()
            )
            assertTrue(
                "AnomalyType ${type.name} should have emoji",
                type.emoji.isNotEmpty()
            )
            assertTrue(
                "AnomalyType ${type.name} should have valid base score",
                type.baseScore in 0..100
            )
        }
    }

    @Test
    fun `AnomalyType requiresMultipleFactors is set correctly`() {
        // High-confidence anomalies don't require multiple factors
        assertFalse(AnomalyType.ENCRYPTION_DOWNGRADE.requiresMultipleFactors)
        assertFalse(AnomalyType.SUSPICIOUS_NETWORK.requiresMultipleFactors)

        // Lower-confidence anomalies require corroboration
        assertTrue(AnomalyType.SIGNAL_SPIKE.requiresMultipleFactors)
        assertTrue(AnomalyType.CELL_TOWER_CHANGE.requiresMultipleFactors)
        assertTrue(AnomalyType.RAPID_CELL_SWITCHING.requiresMultipleFactors)
    }

    // ==================== AnomalyConfidence Tests ====================

    @Test
    fun `AnomalyConfidence levels are ordered correctly`() {
        assertTrue(AnomalyConfidence.LOW.ordinal < AnomalyConfidence.MEDIUM.ordinal)
        assertTrue(AnomalyConfidence.MEDIUM.ordinal < AnomalyConfidence.HIGH.ordinal)
        assertTrue(AnomalyConfidence.HIGH.ordinal < AnomalyConfidence.CRITICAL.ordinal)
    }

    @Test
    fun `AnomalyConfidence minFactors increases with confidence`() {
        assertTrue(AnomalyConfidence.LOW.minFactors < AnomalyConfidence.MEDIUM.minFactors)
        assertTrue(AnomalyConfidence.MEDIUM.minFactors < AnomalyConfidence.HIGH.minFactors)
        assertTrue(AnomalyConfidence.HIGH.minFactors < AnomalyConfidence.CRITICAL.minFactors)
    }

    // ==================== CellStatus Tests ====================

    @Test
    fun `CellStatus stores all required fields`() {
        val status = CellStatus(
            cellId = "12345678",
            lac = 1234,
            tac = 5678,
            mcc = "310",
            mnc = "410",
            operator = "AT&T",
            networkType = "LTE (4G)",
            networkGeneration = "4G",
            signalStrength = -75,
            signalBars = 3,
            isTrustedCell = true,
            trustScore = 80,
            isRoaming = false,
            latitude = 47.6062,
            longitude = -122.3321
        )

        assertEquals("12345678", status.cellId)
        assertEquals(1234, status.lac)
        assertEquals(5678, status.tac)
        assertEquals("310", status.mcc)
        assertEquals("410", status.mnc)
        assertEquals("AT&T", status.operator)
        assertEquals("LTE (4G)", status.networkType)
        assertEquals("4G", status.networkGeneration)
        assertEquals(-75, status.signalStrength)
        assertEquals(3, status.signalBars)
        assertTrue(status.isTrustedCell)
        assertEquals(80, status.trustScore)
        assertFalse(status.isRoaming)
        assertEquals(47.6062, status.latitude!!, 0.0001)
        assertEquals(-122.3321, status.longitude!!, 0.0001)
    }

    @Test
    fun `CellStatus handles null location`() {
        val status = CellStatus(
            cellId = "12345678",
            lac = null,
            tac = 5678,
            mcc = "310",
            mnc = "410",
            operator = "AT&T",
            networkType = "LTE (4G)",
            networkGeneration = "4G",
            signalStrength = -75,
            signalBars = 3,
            isTrustedCell = false,
            trustScore = 0,
            isRoaming = false,
            latitude = null,
            longitude = null
        )

        assertNull(status.lac)
        assertNull(status.latitude)
        assertNull(status.longitude)
    }

    // ==================== CellularAnomaly Tests ====================

    @Test
    fun `CellularAnomaly has unique ID`() {
        val anomaly1 = createTestAnomaly(AnomalyType.SIGNAL_SPIKE)
        val anomaly2 = createTestAnomaly(AnomalyType.SIGNAL_SPIKE)
        assertNotEquals(anomaly1.id, anomaly2.id)
    }

    @Test
    fun `CellularAnomaly timestamp is set automatically`() {
        val before = System.currentTimeMillis()
        val anomaly = createTestAnomaly(AnomalyType.CELL_TOWER_CHANGE)
        val after = System.currentTimeMillis()
        assertTrue(anomaly.timestamp in before..after)
    }

    @Test
    fun `CellularAnomaly stores contributing factors`() {
        val factors = listOf("Factor 1", "Factor 2", "Factor 3")
        val anomaly = CellularAnomaly(
            type = AnomalyType.ENCRYPTION_DOWNGRADE,
            severity = ThreatLevel.HIGH,
            confidence = AnomalyConfidence.HIGH,
            description = "Test",
            technicalDetails = "Details",
            cellId = 123,
            previousCellId = null,
            signalStrength = -60,
            previousSignalStrength = -80,
            networkType = "LTE",
            previousNetworkType = "LTE",
            mccMnc = "310-410",
            latitude = null,
            longitude = null,
            contributingFactors = factors
        )

        assertEquals(3, anomaly.contributingFactors.size)
        assertTrue(anomaly.contributingFactors.contains("Factor 1"))
    }

    // ==================== SeenCellTower Tests ====================

    @Test
    fun `SeenCellTower tracks signal statistics`() {
        val tower = SeenCellTower(
            cellId = "12345",
            lac = 100,
            tac = 200,
            mcc = "310",
            mnc = "410",
            operator = "AT&T",
            networkType = "LTE (4G)",
            networkGeneration = "4G",
            firstSeen = 1000L,
            lastSeen = 2000L,
            seenCount = 5,
            minSignal = -90,
            maxSignal = -60,
            lastSignal = -70,
            latitude = 47.6,
            longitude = -122.3,
            isTrusted = true
        )

        assertEquals("12345", tower.cellId)
        assertEquals(5, tower.seenCount)
        assertEquals(-90, tower.minSignal)
        assertEquals(-60, tower.maxSignal)
        assertEquals(-70, tower.lastSignal)
        assertTrue(tower.isTrusted)
    }

    // ==================== CellularEvent Tests ====================

    @Test
    fun `CellularEventType has all required types`() {
        val types = CellularEventType.entries
        assertTrue(types.any { it == CellularEventType.CELL_HANDOFF })
        assertTrue(types.any { it == CellularEventType.NETWORK_CHANGE })
        assertTrue(types.any { it == CellularEventType.ENCRYPTION_DOWNGRADE })
        assertTrue(types.any { it == CellularEventType.ANOMALY_DETECTED })
        assertTrue(types.any { it == CellularEventType.NEW_CELL_DISCOVERED })
    }

    @Test
    fun `CellularEvent stores all fields`() {
        val event = CellularEvent(
            type = CellularEventType.ANOMALY_DETECTED,
            title = "Test Event",
            description = "Test Description",
            cellId = "12345",
            networkType = "LTE",
            signalStrength = -70,
            isAnomaly = true,
            threatLevel = ThreatLevel.HIGH,
            latitude = 47.6,
            longitude = -122.3
        )

        assertEquals(CellularEventType.ANOMALY_DETECTED, event.type)
        assertEquals("Test Event", event.title)
        assertTrue(event.isAnomaly)
        assertEquals(ThreatLevel.HIGH, event.threatLevel)
    }

    // ==================== Helper Functions ====================

    companion object {
        fun createTestAnomaly(type: AnomalyType): CellularAnomaly {
            return CellularAnomaly(
                type = type,
                severity = ThreatLevel.MEDIUM,
                confidence = AnomalyConfidence.MEDIUM,
                description = "Test anomaly",
                technicalDetails = "Test details",
                cellId = 12345,
                previousCellId = 67890,
                signalStrength = -70,
                previousSignalStrength = -75,
                networkType = "LTE",
                previousNetworkType = "LTE",
                mccMnc = "310-410",
                latitude = null,
                longitude = null
            )
        }

    }
}
