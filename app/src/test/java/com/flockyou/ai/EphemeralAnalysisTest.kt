package com.flockyou.ai

import android.util.Log
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.BaselineTestData
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.data.PlaceBaselineRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionDeduplicator
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.service.stampQuickAnalysis
import com.flockyou.ui.screens.prioritizeResultMessage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Analysis in ephemeral mode works on the in-memory list instead of the (by design empty)
 * database: quick analysis stamp of subsystem detections, the user's false-positive marks,
 * the "Analyze" context.
 */
class EphemeralAnalysisTest {

    private val room = mockk<DetectionRepository>()
    private val places = mockk<PlaceBaselineRepository>()
    private val memory = EphemeralDetectionRepository(DetectionDeduplicator())

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        coEvery { room.getAllDetectionsSnapshot() } returns emptyList()
        coEvery { places.currentSnapshot() } returns BaselineSnapshot()
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun analyzer() = FalsePositiveAnalyzer(
        mediaPipeLlmClient = mockk(relaxed = true),
        llmEngineManager = mockk(relaxed = true),
        detectionRepository = { room },
        aiSettingsRepository = { mockk(relaxed = true) },
        placeBaselineRepository = { places },
        ephemeralRepository = { memory }
    )

    private fun mark(id: String) = wifi(id = id, bssid = null, ssid = "net-$id").copy(
        fpCategory = FalsePositiveAnalyzer.USER_MARKED_FP_CATEGORY
    )

    // ---------------- False-positive marks (14d) ----------------

    @Test
    fun `marks held in memory count as safe-area evidence when the database is empty`() = runTest {
        repeat(FalsePositiveAnalyzer.SAFE_AREA_MIN_MARKS) { memory.insertDetection(mark("m$it")) }
        val seen = wifi(id = "new", type = DeviceType.CCTV_CAMERA, level = ThreatLevel.MEDIUM)

        assertTrue(analyzer().contextFor(seen).isKnownSafeArea)
    }

    @Test
    fun `without marks in either store there is no safe-area evidence`() = runTest {
        memory.insertDetection(wifi(id = "unmarked"))
        val seen = wifi(id = "new", type = DeviceType.CCTV_CAMERA, level = ThreatLevel.MEDIUM)

        assertFalse(analyzer().contextFor(seen).isKnownSafeArea)
    }

    @Test
    fun `marks in memory are still used when the database cannot be read`() = runTest {
        coEvery { room.getAllDetectionsSnapshot() } throws IllegalStateException("database closed")
        repeat(FalsePositiveAnalyzer.SAFE_AREA_MIN_MARKS) { memory.insertDetection(mark("m$it")) }

        assertTrue(analyzer().contextFor(wifi(id = "new")).isKnownSafeArea)
    }

    @Test
    fun `safe-area marks are located user marks, one per detection`() {
        val located = mark("a")
        val unlocated = mark("b").copy(latitude = null, longitude = null)
        val automatic = wifi(id = "c").copy(fpCategory = "BENIGN_DEVICE")

        val marks = FalsePositiveAnalyzer.safeAreaMarksOf(
            stored = listOf(located, unlocated),
            inMemory = listOf(located, automatic, mark("d"))
        )

        assertEquals(listOf("a", "d"), marks.map { it.id })
    }

    // ---------------- "Analyze" context (14c) ----------------

    @Test
    fun `the analysis context is built from the given history, not the database`() = runTest {
        val day = BaselineTestData.DAY
        val now = System.currentTimeMillis()
        val device = wifi(id = "x")
        val history = listOf(
            device.copy(timestamp = now - 3 * day),
            wifi(id = "y", bssid = device.macAddress, ssid = device.ssid).copy(timestamp = now - 2 * day),
            wifi(id = "z", bssid = device.macAddress, ssid = device.ssid).copy(timestamp = now - day)
        )

        val insights = gatherContextualInsights(device, room, history)

        assertNotNull(insights.historicalContext)
        assertTrue(insights.historicalContext!!.contains("detected 3 times"))
        coVerify(exactly = 0) { room.getAllDetectionsSnapshot() }
    }

    @Test
    fun `without a history the context comes from the database as before`() = runTest {
        val insights = gatherContextualInsights(wifi(id = "x"), room)

        assertNull(insights.historicalContext)
        coVerify(exactly = 1) { room.getAllDetectionsSnapshot() }
    }

    // ---------------- Subsystem detections kept in memory (14a) ----------------

    @Test
    fun `a subsystem detection kept in memory carries the quick check as its analysis`() {
        val detection = wifi(id = "cell").copy(threatLevel = ThreatLevel.HIGH, threatScore = 80)
        assertEquals(EnrichmentState.PENDING, EnrichmentStatus.stateOf(detection.analyzedAt, detection.llmAnalyzed))

        val stamped = stampQuickAnalysis(
            detection,
            QuickFpResult(confidence = 0f, isFalsePositive = false, primaryReason = "Known surveillance device", category = null),
            now = 5_000L
        )

        assertEquals(EnrichmentState.RULE_BASED, EnrichmentStatus.stateOf(stamped.analyzedAt, stamped.llmAnalyzed))
        assertEquals(5_000L, stamped.analyzedAt)
        assertEquals(0f, stamped.fpScore)
        // Only the analysis fields change
        assertEquals(ThreatLevel.HIGH, stamped.threatLevel)
        assertEquals(80, stamped.threatScore)
        assertEquals(detection.id, stamped.id)
    }

    // ---------------- Prioritize (14b) ----------------

    @Test
    fun `prioritize says it is unavailable in ephemeral mode instead of queueing`() {
        assertEquals("Queued for enrichment", prioritizeResultMessage(queued = true))
        assertTrue(prioritizeResultMessage(queued = false).contains("not available in ephemeral mode"))
    }
}
