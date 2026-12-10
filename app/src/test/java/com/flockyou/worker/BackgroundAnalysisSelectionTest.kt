package com.flockyou.worker

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Stale filter of the periodic background analysis (finding 85). */
class BackgroundAnalysisSelectionTest {

    private val now = 10_000_000_000L
    private val stale = BackgroundAnalysisWorker.ANALYSIS_STALE_THRESHOLD_MS

    private fun detection(id: String, analyzedAt: Long?, llmAnalyzed: Boolean = false) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.BODY_CAMERA,
        rssi = -60,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50,
        signalStrength = com.flockyou.data.model.SignalStrength.MEDIUM,
        analyzedAt = analyzedAt,
        llmAnalyzed = llmAnalyzed,
        lastSeenTimestamp = now
    )

    private fun select(list: List<Detection>, force: Boolean = false, llmWanted: Boolean = false) =
        BackgroundAnalysisWorker.Selection.selectDetectionsForAnalysis(
            list, batchSize = 10, forceReanalyze = force,
            priorityMode = BackgroundAnalysisWorker.PRIORITY_NORMAL, llmWanted = llmWanted, now = now
        ).map { it.id }.toSet()

    @Test
    fun `recently analysed detections are skipped, unanalysed and stale ones selected`() {
        val list = listOf(
            detection("never", null),
            detection("fresh", now - 1_000L, llmAnalyzed = true),
            detection("old", now - stale - 1L, llmAnalyzed = true)
        )
        assertEquals(setOf("never", "old"), select(list))
    }

    @Test
    fun `force reanalyze ignores the stale filter`() {
        val list = listOf(detection("fresh", now - 1_000L, llmAnalyzed = true))
        assertEquals(setOf("fresh"), select(list, force = true))
    }

    @Test
    fun `insert-time stamp with only a rule based result is still picked up when an LLM is wanted`() {
        // The scanner stamps analyzedAt at insert with llmAnalyzed = false
        val list = listOf(detection("stampedAtInsert", now - 1_000L, llmAnalyzed = false))
        assertEquals(setOf("stampedAtInsert"), select(list, llmWanted = true))
        assertEquals(emptySet<String>(), select(list, llmWanted = false))
    }
}
