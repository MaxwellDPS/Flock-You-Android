package com.flockyou.ai

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Advice selection, benign-verdict guard, signal units, prompt cap, OOM matching,
 * engine fallback with an explicit Rule-Based choice, and download resume validation.
 */
class AiAdviceAndLabelsTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun detection(
        deviceType: DeviceType = DeviceType.AIRTAG,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        threatLevel: ThreatLevel = ThreatLevel.MEDIUM,
        rssi: Int = -80,
        id: String = "d1"
    ) = Detection(
        id = id,
        protocol = protocol,
        detectionMethod = method,
        deviceType = deviceType,
        rssi = rssi,
        threatLevel = threatLevel,
        threatScore = 50,
        signalStrength = com.flockyou.data.model.SignalStrength.MEDIUM
    )

    // ---- Advice matrix (finding 151) ----

    @Test
    fun `every device type has an advice category and severe levels never get the wrong first step`() {
        val trackers = DeviceType.entries.filter { ThreatAdvice.categoryOf(it) == ThreatAdvice.Category.TRACKER }
        assertTrue(DeviceType.AIRTAG in trackers && DeviceType.TILE_TRACKER in trackers)

        for (type in DeviceType.entries) {
            val category = ThreatAdvice.categoryOf(type)
            for (level in listOf(ThreatLevel.HIGH, ThreatLevel.CRITICAL)) {
                val advice = ThreatAdvice.primaryAdvice(type, DetectionMethod.BLE_DEVICE_NAME, level)
                assertNotNull("$type at $level has no advice", advice)
                val first = ThreatAdvice.recommendations(type, DetectionMethod.BLE_DEVICE_NAME, level).first()
                if (category == ThreatAdvice.Category.TRACKER) {
                    assertFalse("$type: $first", first.contains("encrypted communications", ignoreCase = true))
                    assertFalse("$type: ${advice!!.action}", advice.action.contains("encrypted", ignoreCase = true))
                    assertTrue("$type: ${advice.action}", advice.action.contains(ThreatAdvice.TRACKER_SAFETY))
                }
                if (category == ThreatAdvice.Category.RECORDING) {
                    assertFalse(
                        "$type: ${advice!!.reason}",
                        advice.reason.contains("communications may be monitored", ignoreCase = true)
                    )
                }
            }
        }
    }

    @Test
    fun `tracker following method gets tracker steps even below HIGH and for non-tracker types`() {
        val advice = ThreatAdvice.primaryAdvice(
            DeviceType.UNKNOWN_SURVEILLANCE, DetectionMethod.TRACKER_FOLLOWING, ThreatLevel.MEDIUM
        )
        assertNotNull(advice)
        assertTrue(advice!!.action.contains(ThreatAdvice.TRACKER_SAFETY))
    }

    @Test
    fun `stingray critical keeps airplane mode advice`() {
        val advice = ThreatAdvice.primaryAdvice(
            DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, ThreatLevel.CRITICAL
        )
        assertTrue(advice!!.action.contains("airplane mode"))
    }

    // ---- Benign verdict and FP likelihood (finding 78) ----

    @Test
    fun `high critical and following detections are never allowed a benign verdict`() {
        assertFalse(DescriptionGenerator.isBenignVerdictAllowed(detection(threatLevel = ThreatLevel.HIGH)))
        assertFalse(DescriptionGenerator.isBenignVerdictAllowed(detection(threatLevel = ThreatLevel.CRITICAL)))
        assertFalse(
            DescriptionGenerator.isBenignVerdictAllowed(
                detection(threatLevel = ThreatLevel.LOW, method = DetectionMethod.TRACKER_FOLLOWING)
            )
        )
        assertTrue(DescriptionGenerator.isBenignVerdictAllowed(detection(threatLevel = ThreatLevel.LOW)))
    }

    @Test
    fun `weak signal does not raise tracker false positive likelihood`() {
        val weak = DescriptionGenerator.estimateFalsePositiveLikelihood(detection(rssi = -90), null)
        val strong = DescriptionGenerator.estimateFalsePositiveLikelihood(detection(rssi = -40), null)
        assertEquals(strong, weak)
        assertTrue("tracker FP estimate must stay low: $weak", weak <= 50)
    }

    // ---- Signal units (finding 153) ----

    @Test
    fun `signal values carry the unit of each protocol`() {
        assertEquals("-62 dBm", SignalLabels.value(detection(rssi = -62)))
        assertEquals(
            "35 dB-Hz C/N0",
            SignalLabels.value(detection(protocol = DetectionProtocol.GNSS, deviceType = DeviceType.GNSS_SPOOFER, rssi = 35))
        )
        assertEquals(
            "-30 dB amplitude",
            SignalLabels.value(detection(protocol = DetectionProtocol.AUDIO, deviceType = DeviceType.ULTRASONIC_BEACON, rssi = -30))
        )
        assertFalse(SignalLabels.compactValue(detection(protocol = DetectionProtocol.GNSS, rssi = 35)).contains("dBm"))
    }

    @Test
    fun `proximity is only inferred from RF RSSI`() {
        assertNotNull(SignalLabels.proximityIndicator(detection(rssi = -40)))
        // A GNSS C/N0 of 45 dB-Hz is above -50 numerically but says nothing about distance
        assertEquals(null, SignalLabels.proximityIndicator(detection(protocol = DetectionProtocol.GNSS, rssi = 45)))
        assertEquals(null, SignalLabels.proximityIndicator(detection(protocol = DetectionProtocol.AUDIO, rssi = -20)))
    }

    // ---- Correlation prompt cap (finding 154) ----

    @Test
    fun `correlation prompt lists at most 12 detections`() {
        val many = (1..30).map { detection(id = "d$it") }
        val prompt = BatchPromptTemplates.buildCorrelationAnalysisPrompt(many, "SPATIAL_CLUSTER", emptyList())
        assertTrue(prompt.contains("Detection 12:"))
        assertFalse(prompt.contains("Detection 13:"))
        assertTrue(prompt.contains("+18 more detections not shown"))
    }

    // ---- OOM matching (finding 155) ----

    @Test
    fun `OOM is matched as a word only`() {
        val oom = "Device ran out of memory. Try closing other apps and retry."
        assertEquals(oom, GeminiNanoErrors.userMessage("Native OOM during inference"))
        assertEquals(oom, GeminiNanoErrors.userMessage("OOM_ERROR"))
        assertFalse(GeminiNanoErrors.userMessage("No room left in zoom session") == oom)
    }

    // ---- Rule-Based choice and timeouts (findings 82, 84) ----

    @Test
    fun `explicit rule based choice has no LLM fallback`() {
        for (engine in LlmEngine.entries) {
            assertTrue(LlmEngineManager.fallbackOrder(engine, ruleBasedOnly = true).isEmpty())
        }
        assertEquals(
            listOf(LlmEngine.MEDIAPIPE, LlmEngine.RULE_BASED),
            LlmEngineManager.fallbackOrder(LlmEngine.GEMINI_NANO, ruleBasedOnly = false)
        )
    }

    @Test
    fun `per engine timeout leaves room for a fallback engine within the overall budget`() {
        assertTrue(LlmEngineManager.ENGINE_TIMEOUT_MS * 2 < LlmEngineManager.ANALYSIS_TIMEOUT_MS)
    }

    // ---- Download resume validation (finding 89) ----

    @Test
    fun `resume validator prefers strong etag and rejects weak ones`() {
        assertEquals("\"abc\"", DownloadResumeValidator.fromHeaders("\"abc\"", "Wed, 01 Jan 2026 00:00:00 GMT"))
        assertEquals(
            "Wed, 01 Jan 2026 00:00:00 GMT",
            DownloadResumeValidator.fromHeaders("W/\"abc\"", "Wed, 01 Jan 2026 00:00:00 GMT")
        )
        assertEquals(null, DownloadResumeValidator.fromHeaders("W/\"abc\"", null))
    }

    @Test
    fun `content range start is parsed`() {
        assertEquals(100L, DownloadResumeValidator.contentRangeStart("bytes 100-999/1000"))
        assertEquals(0L, DownloadResumeValidator.contentRangeStart("bytes 0-9/*"))
        assertEquals(null, DownloadResumeValidator.contentRangeStart(null))
        assertEquals(null, DownloadResumeValidator.contentRangeStart("garbage"))
    }

    @Test
    fun `validator sidecar round trips and clears`() {
        val dir = Files.createTempDirectory("dl").toFile()
        try {
            val temp = File(dir, "model.task.tmp")
            assertEquals(null, DownloadResumeValidator.read(temp))
            DownloadResumeValidator.write(temp, "\"etag\"")
            assertEquals("\"etag\"", DownloadResumeValidator.read(temp))
            DownloadResumeValidator.write(temp, null)
            assertEquals(null, DownloadResumeValidator.read(temp))
            DownloadResumeValidator.write(temp, "x")
            DownloadResumeValidator.clear(temp)
            assertFalse(DownloadResumeValidator.sidecarFor(temp).exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
