package com.flockyou.ai

import android.util.Log
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.BaselineTestData
import com.flockyou.baseline.BaselineTestData.AWAY_LAT
import com.flockyou.baseline.BaselineTestData.AWAY_LON
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.data.PlaceBaselineRepository
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The place baseline as evidence for the false-positive check. */
class FalsePositivePlaceBaselineTest {

    private val placeRepository = mockk<PlaceBaselineRepository>()
    private val detectionRepository = mockk<DetectionRepository>()
    private lateinit var analyzer: FalsePositiveAnalyzer

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        coEvery { detectionRepository.getAllDetectionsSnapshot() } returns emptyList()
        coEvery { placeRepository.currentSnapshot() } returns BaselineSnapshot()
        analyzer = FalsePositiveAnalyzer(
            mediaPipeLlmClient = mockk(relaxed = true),
            llmEngineManager = mockk(relaxed = true),
            detectionRepository = { detectionRepository },
            aiSettingsRepository = { mockk(relaxed = true) },
            placeBaselineRepository = { placeRepository },
            ephemeralRepository = {
                com.flockyou.data.repository.EphemeralDetectionRepository(
                    com.flockyou.data.repository.DetectionDeduplicator()
                )
            }
        )
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    // A device with no other false-positive indicators: strong signal, seen often, medium threat
    private val camera = wifi(type = DeviceType.CCTV_CAMERA, ssid = "IPC-4411", level = ThreatLevel.MEDIUM)
        .copy(rssi = -45, seenCount = 20, threatScore = 55)

    /** A snapshot in which [detection] is baseline at Home as of the real clock (contextFor uses it). */
    private fun currentBaseline(detection: com.flockyou.data.model.Detection): BaselineSnapshot {
        val now = System.currentTimeMillis()
        return BaselineTestData.snapshotWithBaseline(
            detection,
            entry = BaselineTestData.baselineEntry(
                BaselineTestData.keysOf(detection),
                firstSeen = now - 10 * BaselineTestData.DAY,
                lastSeen = now - BaselineTestData.HOUR
            )
        )
    }

    @Test
    fun `baseline is evidence, with its own category`() {
        val without = analyzer.quickRuleBasedCheck(camera, FpContextInfo())
        val with = analyzer.quickRuleBasedCheck(camera, FpContextInfo(baselinePlaceName = "Home"))
        assertEquals(without.confidence + 0.3f, with.confidence, 0.001f)
        assertEquals(FpCategory.PLACE_BASELINE, with.category)
        assertTrue(with.primaryReason!!.contains("Home"))
    }

    @Test
    fun `baseline evidence alone never reaches the alert suppression threshold`() {
        // Pile every device-controlled indicator on top of the baseline evidence
        val weak = wifi(type = DeviceType.RING_DOORBELL, ssid = "xfinitywifi", level = ThreatLevel.INFO)
            .copy(rssi = -95, seenCount = 1, threatScore = 5)
        val result = analyzer.quickRuleBasedCheck(weak, FpContextInfo(baselinePlaceName = "Home"))
        assertTrue(
            "confidence ${result.confidence}",
            result.confidence < FalsePositiveAnalyzer.HIGH_CONFIDENCE_FP_THRESHOLD
        )
    }

    @Test
    fun `surveillance types and high threats are still excluded from the false-positive check`() {
        val forensics = wifi(type = DeviceType.CELLEBRITE_FORENSICS)
        assertEquals(0f, analyzer.quickRuleBasedCheck(forensics, FpContextInfo(baselinePlaceName = "Home")).confidence, 0f)
        val high = camera.copy(threatLevel = ThreatLevel.HIGH)
        assertEquals(0f, analyzer.quickRuleBasedCheck(high, FpContextInfo(baselinePlaceName = "Home")).confidence, 0f)
    }

    @Test
    fun `context is built from the place store for a detection stored inside the place`() = runTest {
        coEvery { placeRepository.currentSnapshot() } returns currentBaseline(camera)
        assertEquals("Home", analyzer.contextFor(camera).baselinePlaceName)
        // The same device seen somewhere else, or stored without coordinates: no evidence
        assertNull(analyzer.contextFor(camera.copy(latitude = AWAY_LAT, longitude = AWAY_LON)).baselinePlaceName)
        assertNull(analyzer.contextFor(camera.copy(latitude = null, longitude = null)).baselinePlaceName)
    }

    @Test
    fun `context carries no evidence for what must always alert`() = runTest {
        val confirmed = camera.copy(confirmedThreat = true)
        coEvery { placeRepository.currentSnapshot() } returns currentBaseline(confirmed)
        assertNull(analyzer.contextFor(confirmed).baselinePlaceName)

        // Sanity: the same store does give evidence for the plain camera
        coEvery { placeRepository.currentSnapshot() } returns currentBaseline(camera)
        assertEquals("Home", analyzer.contextFor(camera).baselinePlaceName)

        val critical = camera.copy(threatLevel = ThreatLevel.CRITICAL)
        coEvery { placeRepository.currentSnapshot() } returns currentBaseline(critical)
        assertNull(analyzer.contextFor(critical).baselinePlaceName)
    }

    @Test
    fun `an unreadable place store gives no evidence and no failure`() = runTest {
        coEvery { placeRepository.currentSnapshot() } throws IllegalStateException("store gone")
        assertNull(analyzer.contextFor(camera).baselinePlaceName)
    }

    @Test
    fun `the service-supplied place name is used when the detection has no coordinates`() = runTest {
        val stripped = camera.copy(latitude = null, longitude = null)
        val plain = analyzer.quickCheckWithContext(stripped)
        val tagged = analyzer.quickCheckWithContext(stripped, baselinePlaceName = "Home")
        assertNotEquals(plain.confidence, tagged.confidence)
        assertEquals(FpCategory.PLACE_BASELINE, tagged.category)
    }
}
