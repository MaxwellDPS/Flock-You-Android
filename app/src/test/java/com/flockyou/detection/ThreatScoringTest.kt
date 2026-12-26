package com.flockyou.detection

import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreatScoringTest {

    // ============================================================================
    // 1. Severity Boundary Tests - scoreToSeverity()
    // ============================================================================

    @Test
    fun `scoreToSeverity returns INFO for score 0`() {
        assertEquals(ThreatLevel.INFO, ThreatScoring.scoreToSeverity(0))
    }

    @Test
    fun `scoreToSeverity returns INFO for score 29`() {
        assertEquals(ThreatLevel.INFO, ThreatScoring.scoreToSeverity(29))
    }

    @Test
    fun `scoreToSeverity returns LOW for score 30`() {
        assertEquals(ThreatLevel.LOW, ThreatScoring.scoreToSeverity(30))
    }

    @Test
    fun `scoreToSeverity returns LOW for score 49`() {
        assertEquals(ThreatLevel.LOW, ThreatScoring.scoreToSeverity(49))
    }

    @Test
    fun `scoreToSeverity returns MEDIUM for score 50`() {
        assertEquals(ThreatLevel.MEDIUM, ThreatScoring.scoreToSeverity(50))
    }

    @Test
    fun `scoreToSeverity returns MEDIUM for score 69`() {
        assertEquals(ThreatLevel.MEDIUM, ThreatScoring.scoreToSeverity(69))
    }

    @Test
    fun `scoreToSeverity returns HIGH for score 70`() {
        assertEquals(ThreatLevel.HIGH, ThreatScoring.scoreToSeverity(70))
    }

    @Test
    fun `scoreToSeverity returns HIGH for score 89`() {
        assertEquals(ThreatLevel.HIGH, ThreatScoring.scoreToSeverity(89))
    }

    @Test
    fun `scoreToSeverity returns CRITICAL for score 90`() {
        assertEquals(ThreatLevel.CRITICAL, ThreatScoring.scoreToSeverity(90))
    }

    @Test
    fun `scoreToSeverity returns CRITICAL for score 100`() {
        assertEquals(ThreatLevel.CRITICAL, ThreatScoring.scoreToSeverity(100))
    }

    @Test
    fun `scoreToSeverity returns INFO for negative score`() {
        // Negative scores should still map to INFO (lowest tier)
        assertEquals(ThreatLevel.INFO, ThreatScoring.scoreToSeverity(-10))
    }

    @Test
    fun `scoreToSeverity returns CRITICAL for score above 100`() {
        // Scores above 100 should still map to CRITICAL (highest tier)
        assertEquals(ThreatLevel.CRITICAL, ThreatScoring.scoreToSeverity(150))
    }

    // ============================================================================
    // 3. Impact Factor Delegation Tests
    // ============================================================================

    @Test
    fun `getImpactFactor delegates to ImpactFactors for maximum impact devices`() {
        val maxImpactDevices = listOf(
            DeviceType.STINGRAY_IMSI,
            DeviceType.CELLEBRITE_FORENSICS,
            DeviceType.GRAYKEY_DEVICE,
            DeviceType.MAN_IN_MIDDLE
        )
        for (type in maxImpactDevices) {
            assertEquals(
                "${type.name}: ThreatScoring should delegate to ImpactFactors",
                ImpactFactors.get(type),
                ThreatScoring.getImpactFactor(type),
                0.001
            )
        }
    }

    @Test
    fun `getImpactFactor delegates to ImpactFactors for consumer devices`() {
        val consumerDevices = listOf(
            DeviceType.RING_DOORBELL,
            DeviceType.NEST_CAMERA,
            DeviceType.WYZE_CAMERA,
            DeviceType.ARLO_CAMERA
        )
        for (type in consumerDevices) {
            assertEquals(
                "${type.name}: ThreatScoring should delegate to ImpactFactors",
                ImpactFactors.get(type),
                ThreatScoring.getImpactFactor(type),
                0.001
            )
        }
    }

    @Test
    fun `getImpactFactor delegates to ImpactFactors for trackers`() {
        val trackers = listOf(
            DeviceType.AIRTAG,
            DeviceType.TILE_TRACKER,
            DeviceType.SAMSUNG_SMARTTAG,
            DeviceType.GENERIC_BLE_TRACKER
        )
        for (type in trackers) {
            assertEquals(
                "${type.name}: ThreatScoring should delegate to ImpactFactors",
                ImpactFactors.get(type),
                ThreatScoring.getImpactFactor(type),
                0.001
            )
        }
    }

    @Test
    fun `getImpactFactor delegates to ImpactFactors for infrastructure devices`() {
        val infrastructure = listOf(
            DeviceType.TRAFFIC_SENSOR,
            DeviceType.TOLL_READER,
            DeviceType.SPEED_CAMERA
        )
        for (type in infrastructure) {
            assertEquals(
                "${type.name}: ThreatScoring should delegate to ImpactFactors",
                ImpactFactors.get(type),
                ThreatScoring.getImpactFactor(type),
                0.001
            )
        }
    }

    // ============================================================================
    // 4. Confidence Adjustment Tests
    // ============================================================================

    @Test
    fun `multiple indicators adds 0_2 confidence`() {
        assertEquals(0.2, ThreatScoring.ConfidenceAdjustments.MULTIPLE_CONFIRMING_INDICATORS, 0.001)
    }

// ============================================================================
    // 11. ThreatLevel Display Names
    // ============================================================================

    @Test
    fun `ThreatLevel CRITICAL has correct display name`() {
        assertEquals("Critical", ThreatLevel.CRITICAL.displayName)
    }

    @Test
    fun `ThreatLevel HIGH has correct display name`() {
        assertEquals("High", ThreatLevel.HIGH.displayName)
    }

    @Test
    fun `ThreatLevel MEDIUM has correct display name`() {
        assertEquals("Medium", ThreatLevel.MEDIUM.displayName)
    }

    @Test
    fun `ThreatLevel LOW has correct display name`() {
        assertEquals("Low", ThreatLevel.LOW.displayName)
    }

    @Test
    fun `ThreatLevel INFO has correct display name`() {
        assertEquals("Info", ThreatLevel.INFO.displayName)
    }

    @Test
    fun `all ThreatLevel values have non-empty display names`() {
        for (level in ThreatLevel.entries) {
            assertTrue(
                "${level.name} should have a non-empty display name",
                level.displayName.isNotEmpty()
            )
        }
    }

    @Test
    fun `all ThreatLevel values have non-empty descriptions`() {
        for (level in ThreatLevel.entries) {
            assertTrue(
                "${level.name} should have a non-empty description",
                level.description.isNotEmpty()
            )
        }
    }

}
