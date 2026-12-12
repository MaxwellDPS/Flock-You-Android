package com.flockyou.ui.screens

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

/**
 * The default view hides likely false positives at FP score 0.6, and heuristics alone reach
 * 0.75, so a detection could vanish on a heuristic estimate. A HIGH or CRITICAL detection is
 * no longer hidden on its FP score; only the user's own "false positive" mark hides it.
 */
class FalsePositiveVisibilityTest {

    private val now = 1_700_000_000_000L

    private fun d(
        id: String,
        level: ThreatLevel,
        fpScore: Float?,
        fpCategory: String? = null,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE
    ) = Detection(
        id = id,
        timestamp = now - 60_000,
        lastSeenTimestamp = now - 60_000,
        protocol = protocol,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 50,
        fpScore = fpScore,
        fpCategory = fpCategory
    )

    private val defaultThreshold = MainUiState().fpFilterThreshold

    @Test
    fun `the default view hides false positives at 0_6`() {
        assertEquals(0.6f, defaultThreshold)
        assertTrue(MainUiState().effectiveHideFalsePositives)
    }

    @Test
    fun `HIGH and CRITICAL are never hidden on FP score alone`() {
        // 0.75 is the most heuristics alone produce; 1.0 is the most any analysis produces
        for (score in listOf(0.6f, 0.75f, 0.95f, 1.0f)) {
            assertFalse(d("h", ThreatLevel.HIGH, score).isHiddenAsFalsePositive(defaultThreshold))
            assertFalse(d("c", ThreatLevel.CRITICAL, score).isHiddenAsFalsePositive(defaultThreshold))
            assertFalse(d("c", ThreatLevel.CRITICAL, score, "HOME_LOCATION").isHiddenAsFalsePositive(defaultThreshold))
        }
    }

    @Test
    fun `MEDIUM, LOW and INFO at or above the threshold are hidden (unchanged)`() {
        for (level in listOf(ThreatLevel.MEDIUM, ThreatLevel.LOW, ThreatLevel.INFO)) {
            assertTrue(d("x", level, 0.6f).isHiddenAsFalsePositive(defaultThreshold))
            assertTrue(d("x", level, 0.75f).isHiddenAsFalsePositive(defaultThreshold))
            assertFalse(d("x", level, 0.59f).isHiddenAsFalsePositive(defaultThreshold))
            assertFalse(d("x", level, null).isHiddenAsFalsePositive(defaultThreshold))
        }
    }

    @Test
    fun `a detection the user marked as a false positive is hidden at any severity`() {
        val marked = d("m", ThreatLevel.CRITICAL, 0.9f, USER_MARKED_FP_CATEGORY)
        assertTrue(marked.isHiddenAsFalsePositive(defaultThreshold))
        // Other user verdicts are not a false-positive mark
        assertFalse(d("r", ThreatLevel.HIGH, 0.9f, "USER_REVIEWED").isHiddenAsFalsePositive(defaultThreshold))
    }

    @Test
    fun `default list shows a HIGH detection with a heuristic FP score and hides the MEDIUM one`() {
        val state = MainUiState(
            detections = listOf(
                d("critical", ThreatLevel.CRITICAL, 0.75f),
                d("high", ThreatLevel.HIGH, 0.75f),
                d("medium", ThreatLevel.MEDIUM, 0.75f),
                d("marked", ThreatLevel.HIGH, 0.9f, USER_MARKED_FP_CATEGORY),
                d("clean", ThreatLevel.LOW, 0.1f)
            )
        )
        val shown = filterAndSortDetections(state, now).map { it.id }.toSet()
        assertEquals(setOf("critical", "high", "clean"), shown)
        // The "N hidden" count is what the filter hides
        assertEquals(2, countFalsePositives(state.detections, state.fpFilterThreshold))
    }

    @Test
    fun `with the filter off everything is shown (unchanged)`() {
        val state = MainUiState(
            detections = listOf(d("medium", ThreatLevel.MEDIUM, 0.9f), d("high", ThreatLevel.HIGH, 0.9f)),
            hideFalsePositivesOverride = false
        )
        assertEquals(2, filterAndSortDetections(state, now).size)
    }

    @Test
    fun `needs attention keeps a HIGH detection with a heuristic FP score`() {
        val state = MainUiState(
            detections = listOf(d("high", ThreatLevel.HIGH, 0.75f), d("medium", ThreatLevel.MEDIUM, 0.75f))
        )
        assertEquals(listOf("high"), needsAttentionDetections(state, now).map { it.id })
    }

    @Test
    fun `a HIGH cellular detection with an FP score no longer hides its anomaly`() {
        val anomalyIdHigh = "anomaly-high"
        val high = d("high", ThreatLevel.HIGH, 0.75f, protocol = DetectionProtocol.CELLULAR)
            .copy(macAddress = anomalyIdHigh)
        val state = MainUiState(detections = listOf(high))
        // No FP-hidden cellular detection, so the anomaly list is returned untouched
        assertTrue(filteredCellularAnomalies(state) === state.cellularAnomalies)
    }
}
