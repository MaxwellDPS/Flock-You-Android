package com.flockyou.ai

import com.flockyou.data.LlmEnginePreference
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic tests for "the AI feature tells the truth about its state":
 * enrichment labels, Gemini Nano error mapping, engine fallback notes, model download
 * error handling, and false-positive context.
 */
class AiStateTruthTest {

    private fun detection(
        id: String = "d1",
        latitude: Double? = null,
        longitude: Double? = null,
        fpCategory: String? = null
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.LOW,
        latitude = latitude,
        longitude = longitude,
        fpCategory = fpCategory
    )

    // ---------- Enrichment label state ----------

    @Test
    fun `nothing analysed is pending`() {
        assertEquals(EnrichmentState.PENDING, EnrichmentStatus.stateOf(analyzedAt = null, llmAnalyzed = false))
    }

    @Test
    fun `finished rule-based analysis is not pending`() {
        val state = EnrichmentStatus.stateOf(analyzedAt = 1_000L, llmAnalyzed = false)
        assertEquals(EnrichmentState.RULE_BASED, state)
        assertEquals("Rule-based analysis", EnrichmentStatus.label(state))
    }

    @Test
    fun `llm analysed wins`() {
        assertEquals(EnrichmentState.LLM, EnrichmentStatus.stateOf(analyzedAt = 1_000L, llmAnalyzed = true))
        assertEquals(EnrichmentState.LLM, EnrichmentStatus.stateOf(analyzedAt = null, llmAnalyzed = true))
    }

    @Test
    fun `llm pass is only offered when an llm engine is active`() {
        assertFalse(EnrichmentStatus.canPrioritize(EnrichmentState.RULE_BASED, llmEngineActive = false))
        assertTrue(EnrichmentStatus.canPrioritize(EnrichmentState.RULE_BASED, llmEngineActive = true))
        assertTrue(EnrichmentStatus.canPrioritize(EnrichmentState.PENDING, llmEngineActive = false))
        assertFalse(EnrichmentStatus.canPrioritize(EnrichmentState.LLM, llmEngineActive = true))
    }

    @Test
    fun `nothing is queued for a detection the user already judged`() {
        assertTrue(EnrichmentStatus.hasUserVerdict("USER_MARKED_FP"))
        assertTrue(EnrichmentStatus.hasUserVerdict("USER_REVIEWED"))
        assertTrue(EnrichmentStatus.hasUserVerdict("USER_CONFIRMED_THREAT"))
        assertFalse(EnrichmentStatus.hasUserVerdict(null))
        assertFalse(
            EnrichmentStatus.canPrioritize(EnrichmentState.RULE_BASED, llmEngineActive = true, userVerdict = true)
        )
    }

    @Test
    fun `no automatic fp category looks like a user verdict`() {
        // The worker stores FpCategory names in the same column as the USER_ verdicts
        FpCategory.entries.forEach { assertFalse(it.name, EnrichmentStatus.hasUserVerdict(it.name)) }
    }

    @Test
    fun `fp score is worded as false-positive likelihood`() {
        assertEquals("False-positive likelihood: 0%", EnrichmentStatus.fpLikelihoodText(0f))
        assertEquals("False-positive likelihood: 75%", EnrichmentStatus.fpLikelihoodText(0.75f))
        assertFalse(EnrichmentStatus.fpLikelihoodText(0f).contains("confidence"))
    }

    // ---------- Gemini Nano error mapping ----------

    @Test
    fun `aicore 606 means not available on this device`() {
        val raw = "AICore failed with error type 2-INFERENCE_ERROR and error code 606-FEATURE_NOT_FOUND: Feature 636 not found"
        assertTrue(GeminiNanoErrors.isFeatureUnavailable(raw))
        assertEquals(GeminiNanoErrors.FEATURE_UNAVAILABLE_MESSAGE, GeminiNanoErrors.userMessage(raw))
        assertTrue(GeminiNanoErrors.isFeatureUnavailable("ErrorCode: 606"))
        assertTrue(GeminiNanoErrors.isFeatureUnavailable("FEATURE_NOT_FOUND"))
    }

    @Test
    fun `606 is not told to wait for a sync`() {
        val message = GeminiNanoErrors.userMessage("error code 606")
        assertFalse(message.contains("wait", ignoreCase = true))
        assertTrue(message.contains("not available on this device"))
    }

    @Test
    fun `other errors are not treated as unavailable`() {
        assertFalse(GeminiNanoErrors.isFeatureUnavailable(null))
        assertFalse(GeminiNanoErrors.isFeatureUnavailable("error code 601-CONNECTION_ERROR"))
        assertFalse(GeminiNanoErrors.isFeatureUnavailable("downloaded 6060 bytes"))
        assertTrue(GeminiNanoErrors.userMessage("error code 601").contains("AICore"))
        assertTrue(GeminiNanoErrors.userMessage("PREPARATION_ERROR").contains("not ready"))
        assertEquals("Unknown inference error", GeminiNanoErrors.userMessage(null))
    }

    // ---------- Engine fallback note ----------

    @Test
    fun `no note when the requested engine is active`() {
        assertNull(LlmEngineManager.describeFallback(LlmEnginePreference.AUTO, LlmEngine.MEDIAPIPE, emptyMap()))
        assertNull(LlmEngineManager.describeFallback(LlmEnginePreference.GEMINI_NANO, LlmEngine.GEMINI_NANO, emptyMap()))
        assertNull(LlmEngineManager.describeFallback(LlmEnginePreference.RULE_BASED, LlmEngine.RULE_BASED, emptyMap()))
    }

    @Test
    fun `auto falling back to rule-based explains every llm engine`() {
        val note = LlmEngineManager.describeFallback(
            LlmEnginePreference.AUTO,
            LlmEngine.RULE_BASED,
            mapOf(
                LlmEngine.GEMINI_NANO to "not available on this device",
                LlmEngine.MEDIAPIPE to "no model downloaded"
            )
        )
        assertNotNull(note)
        assertTrue(note!!.startsWith("Using Rule-Based."))
        assertTrue(note.contains("not available on this device"))
        assertTrue(note.contains("no model downloaded"))
    }

    @Test
    fun `requested gemini but running mediapipe says why`() {
        val note = LlmEngineManager.describeFallback(
            LlmEnginePreference.GEMINI_NANO,
            LlmEngine.MEDIAPIPE,
            mapOf(LlmEngine.GEMINI_NANO to "not available on this device")
        )
        assertNotNull(note)
        assertTrue(note!!.contains("Using MediaPipe LLM"))
        assertTrue(note.contains("Gemini Nano"))
    }

    // ---------- Model download errors ----------

    @Test
    fun `auth failures are not retried`() {
        assertFalse(ModelDownloadErrors.isRetryable(401))
        assertFalse(ModelDownloadErrors.isRetryable(403))
        assertFalse(ModelDownloadErrors.isRetryable(404))
        assertTrue(ModelDownloadErrors.isRetryable(500))
        assertTrue(ModelDownloadErrors.isRetryable(503))
        assertTrue(ModelDownloadErrors.isRetryable(429))
    }

    @Test
    fun `401 without token explains the gated model and the token field`() {
        val message = ModelDownloadErrors.messageFor(401, "Gemma 3 1B", hasToken = false)
        assertTrue(message.contains("gated"))
        assertTrue(message.contains("licence"))
        assertTrue(message.contains("token"))
        assertTrue(message.contains("AI settings"))
    }

    @Test
    fun `403 with token blames the token or licence`() {
        val message = ModelDownloadErrors.messageFor(403, "Gemma 3 1B", hasToken = true)
        assertTrue(message.contains("refused the token"))
        assertTrue(message.contains("licence"))
    }

    @Test
    fun `size check catches truncated and bogus files`() {
        val full = 500L * 1024 * 1024
        assertNull(ModelDownloadErrors.verifySize(full, full))
        assertNull(ModelDownloadErrors.verifySize(full, -1))
        assertNotNull(ModelDownloadErrors.verifySize(full - 1, full))
        // An HTML error page saved as the model
        assertNotNull(ModelDownloadErrors.verifySize(2_048, 2_048))
        assertNotNull(ModelDownloadErrors.verifySize(2_048, -1))
    }

    // ---------- False-positive context ----------

    private val here = 37.7749 to -122.4194

    private fun marksAt(count: Int, lat: Double, lon: Double, category: String? = "USER_MARKED_FP") =
        (1..count).map { detection(id = "m$it", latitude = lat, longitude = lon, fpCategory = category) }

    @Test
    fun `three user-marked false positives nearby make a known safe area`() {
        val info = FalsePositiveAnalyzer.buildContextInfo(
            detection(latitude = here.first, longitude = here.second),
            marksAt(3, here.first + 0.0001, here.second), // ~11 m away
            hourOfDay = 12
        )
        assertTrue(info.isKnownSafeArea)
        assertFalse(info.isAtHome)
        assertFalse(info.isAtWork)
        assertFalse(info.isNightTime)
    }

    @Test
    fun `two marks are not enough`() {
        val info = FalsePositiveAnalyzer.buildContextInfo(
            detection(latitude = here.first, longitude = here.second),
            marksAt(2, here.first, here.second),
            hourOfDay = 12
        )
        assertFalse(info.isKnownSafeArea)
    }

    @Test
    fun `marks far away do not count`() {
        val info = FalsePositiveAnalyzer.buildContextInfo(
            detection(latitude = here.first, longitude = here.second),
            marksAt(5, here.first + 0.01, here.second), // ~1.1 km away
            hourOfDay = 12
        )
        assertFalse(info.isKnownSafeArea)
    }

    @Test
    fun `detections that are merely nearby do not make an area safe`() {
        // Density is what a surveillance hotspot looks like: only the user's marks count
        val info = FalsePositiveAnalyzer.buildContextInfo(
            detection(latitude = here.first, longitude = here.second),
            marksAt(10, here.first, here.second, category = "BENIGN_DEVICE"),
            hourOfDay = 12
        )
        assertFalse(info.isKnownSafeArea)
    }

    @Test
    fun `a detection does not corroborate itself`() {
        val self = detection(id = "same", latitude = here.first, longitude = here.second, fpCategory = "USER_MARKED_FP")
        val info = FalsePositiveAnalyzer.buildContextInfo(
            self,
            listOf(self) + marksAt(2, here.first, here.second),
            hourOfDay = 12
        )
        assertFalse(info.isKnownSafeArea)
    }

    @Test
    fun `no location means no location corroboration`() {
        val info = FalsePositiveAnalyzer.buildContextInfo(
            detection(latitude = null, longitude = null),
            marksAt(5, here.first, here.second),
            hourOfDay = 23
        )
        assertFalse(info.isKnownSafeArea)
        assertTrue(info.isNightTime)
    }
}
