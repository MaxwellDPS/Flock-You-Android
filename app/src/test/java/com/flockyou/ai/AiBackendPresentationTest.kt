package com.flockyou.ai

import com.flockyou.data.LlmEnginePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiBackendPresentationTest {

    // ---- geminiNanoUnavailableMessage ----

    @Test
    fun `no AICore and no Play services says nothing`() {
        for (supported in listOf(true, false)) {
            assertNull(geminiNanoUnavailableMessage(aiCoreInstalled = false, playServicesInstalled = false, deviceSupported = supported))
        }
    }

    @Test
    fun `Play services installed on supported phone suggests updating it`() {
        for (aiCore in listOf(true, false)) {
            val message = geminiNanoUnavailableMessage(aiCoreInstalled = aiCore, playServicesInstalled = true, deviceSupported = true)
            assertNotNull(message)
            assertTrue(message!!.contains("Updating Google Play services"))
        }
    }

    @Test
    fun `Play services is never mentioned when it is not installed`() {
        for (aiCore in listOf(true, false)) {
            for (supported in listOf(true, false)) {
                val message = geminiNanoUnavailableMessage(aiCoreInstalled = aiCore, playServicesInstalled = false, deviceSupported = supported)
                if (message != null) {
                    assertFalse(message, message.contains("Play", ignoreCase = true))
                }
            }
        }
    }

    @Test
    fun `AICore without Play services uses plain wording naming Gemma`() {
        for (supported in listOf(true, false)) {
            val message = geminiNanoUnavailableMessage(aiCoreInstalled = true, playServicesInstalled = false, deviceSupported = supported)
            assertEquals(
                "Gemini Nano is not available on this phone. The on-device Gemma model is used instead.",
                message
            )
        }
    }

    @Test
    fun `unsupported phone with Play services does not suggest an update`() {
        for (aiCore in listOf(true, false)) {
            val message = geminiNanoUnavailableMessage(aiCoreInstalled = aiCore, playServicesInstalled = true, deviceSupported = false)
            assertNotNull(message)
            assertFalse(message!!.contains("Play", ignoreCase = true))
            assertTrue(message.contains("Gemma"))
        }
    }

    @Test
    fun `no message presents AICore as missing or broken`() {
        for (aiCore in listOf(true, false)) for (play in listOf(true, false)) for (supported in listOf(true, false)) {
            val message = geminiNanoUnavailableMessage(aiCore, play, supported) ?: continue
            assertFalse(message, message.contains("AICore", ignoreCase = true))
            assertFalse(message, message.contains("broken", ignoreCase = true))
            assertFalse(message, message.contains("missing", ignoreCase = true))
        }
    }

    // ---- aiBackendLabel ----

    private val nano = LlmEngine.GEMINI_NANO.displayName
    private val mediaPipe = LlmEngine.MEDIAPIPE.displayName
    private val rules = LlmEngine.RULE_BASED.displayName

    @Test
    fun `AUTO names the engine in use`() {
        assertEquals("Automatic: Gemma (on-device, MediaPipe)", aiBackendLabel(LlmEnginePreference.AUTO, mediaPipe, false))
        assertEquals("Automatic: Gemma (on-device, MediaPipe)", aiBackendLabel(LlmEnginePreference.AUTO, mediaPipe, true))
        assertEquals("Automatic: Gemini Nano", aiBackendLabel(LlmEnginePreference.AUTO, nano, true))
        assertEquals("Automatic: rule-based", aiBackendLabel(LlmEnginePreference.AUTO, rules, true))
        assertEquals("Automatic: rule-based", aiBackendLabel(LlmEnginePreference.AUTO, rules, false))
    }

    @Test
    fun `AUTO while the engine is unknown is just Automatic`() {
        for (aiCore in listOf(true, false)) {
            assertEquals("Automatic", aiBackendLabel(LlmEnginePreference.AUTO, null, aiCore))
            assertEquals("Automatic", aiBackendLabel(LlmEnginePreference.AUTO, "", aiCore))
            assertEquals("Automatic", aiBackendLabel(LlmEnginePreference.AUTO, "something else", aiCore))
        }
    }

    @Test
    fun `AUTO never names Gemini Nano without AICore`() {
        val label = aiBackendLabel(LlmEnginePreference.AUTO, nano, hasAiCore = false)
        assertFalse(label, label.contains("Gemini", ignoreCase = true))
        assertEquals("Automatic", label)
    }

    @Test
    fun `no label names Gemini Nano without AICore`() {
        for (preference in LlmEnginePreference.entries) {
            for (engine in listOf(null, nano, mediaPipe, rules)) {
                val label = aiBackendLabel(preference, engine, hasAiCore = false)
                assertFalse("$preference/$engine -> $label", label.contains("Gemini", ignoreCase = true))
                assertFalse("$preference/$engine -> $label", label.contains("Nano", ignoreCase = true))
            }
        }
    }

    @Test
    fun `explicit preferences have fixed labels`() {
        assertEquals("Gemini Nano", aiBackendLabel(LlmEnginePreference.GEMINI_NANO, nano, true))
        assertEquals("Gemma (on-device, MediaPipe)", aiBackendLabel(LlmEnginePreference.MEDIAPIPE, mediaPipe, false))
        assertEquals("Gemma (on-device, MediaPipe)", aiBackendLabel(LlmEnginePreference.MEDIAPIPE, null, true))
        assertEquals("Rule-based", aiBackendLabel(LlmEnginePreference.RULE_BASED, rules, false))
    }

    @Test
    fun `Gemini Nano preference without AICore names the engine actually used`() {
        assertEquals("Gemma (on-device, MediaPipe)", aiBackendLabel(LlmEnginePreference.GEMINI_NANO, mediaPipe, false))
        assertEquals("Rule-based", aiBackendLabel(LlmEnginePreference.GEMINI_NANO, rules, false))
        assertEquals("Gemma (on-device, MediaPipe)", aiBackendLabel(LlmEnginePreference.GEMINI_NANO, null, false))
    }

    // ---- engine picker helpers ----

    @Test
    fun `Gemini Nano is offered only with AICore`() {
        assertFalse(LlmEnginePreference.GEMINI_NANO in offeredEnginePreferences(hasAiCore = false))
        assertTrue(LlmEnginePreference.GEMINI_NANO in offeredEnginePreferences(hasAiCore = true))
        assertEquals(LlmEnginePreference.entries.size - 1, offeredEnginePreferences(false).size)
    }

    @Test
    fun `AUTO order text mentions Gemini Nano only with AICore`() {
        assertFalse(autoEngineOrderText(false).contains("Gemini"))
        assertTrue(autoEngineOrderText(true).contains("Gemini Nano"))
    }
}
