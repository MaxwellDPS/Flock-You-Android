package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactAnalysisPromptTest {

    private fun detection(level: ThreatLevel, score: Int, type: DeviceType = DeviceType.FLOCK_SAFETY_CAMERA) = Detection(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = type,
        deviceName = "FLOCK-TEST-001",
        rssi = -65,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        threatScore = score,
        manufacturer = "Flock Safety"
    )

    @Test
    fun `prompt describes the device and asks for the four keys`() {
        val prompt = CompactPromptTemplates.compactAnalysisPrompt(detection(ThreatLevel.HIGH, 85))

        assertTrue(prompt.contains("found_by=${DetectionMethod.SSID_PATTERN.displayName}"))
        assertTrue(prompt.contains("threat=High(85/100)"))
        assertTrue(prompt.contains("is=A camera that reads and records license plates of passing cars"))
        listOf("headline:", "what:", "why:", "simple:").forEach { assertTrue(it, prompt.contains("\n$it")) }
    }

    @Test
    fun `prompt holds no placeholder values the model could copy`() {
        val prompt = CompactPromptTemplates.compactAnalysisPrompt(detection(ThreatLevel.HIGH, 85))

        // These came back as answers from Gemma 4 E2B
        listOf("calm tone", "what to do or null", "0-100", "true/false", "IMMEDIATE|SOON|NONE", "thr_level")
            .forEach { assertFalse(it, prompt.contains(it)) }
    }

    @Test
    fun `device detail is the first sentence only`() {
        val prompt = CompactPromptTemplates.compactAnalysisPrompt(
            detection(ThreatLevel.CRITICAL, 93, DeviceType.STINGRAY_IMSI)
        )

        // The rest of that profile text describes the app's analysis; Gemma 4 E2B reported it as evidence
        assertTrue(prompt.contains("detail=Cell-site simulator (IMSI catcher/Stingray) that mimics a cell tower to force phones to connect.\n"))
        assertFalse(prompt.contains("Detection analysis includes"))
    }

    @Test
    fun `what the build can do in general is not given to the model as evidence`() {
        val prompt = CompactPromptTemplates.compactAnalysisPrompt(
            detection(ThreatLevel.HIGH, 85), null, com.flockyou.privilege.PrivilegeMode.OEM(platformSigned = true)
        )

        // On an OEM phone Gemma 4 E2B wrote "the evidence is definitive modem proof" for a WiFi camera
        assertFalse(prompt.contains("DEFINITIVE"))
        assertFalse(prompt.contains("MODE:OEM"))
    }

    @Test
    fun `calm wording is asked for only when the threat is low`() {
        val high = CompactPromptTemplates.compactAnalysisPrompt(detection(ThreatLevel.HIGH, 85))
        val low = CompactPromptTemplates.compactAnalysisPrompt(detection(ThreatLevel.LOW, 30))

        assertFalse(high.contains("calm wording"))
        assertTrue(low.contains("calm wording"))
    }

    @Test
    fun `prompt fits the default prompt budget with its instructions intact`() {
        val prompt = CompactPromptTemplates.compactAnalysisPrompt(detection(ThreatLevel.HIGH, 85))
        // MediaPipeLlmClient cuts a prompt body over 1536 characters at the default 1024 tokens
        val body = GemmaPromptFraming.sanitizeUnframed(prompt, 1536)

        assertTrue("length ${body.length}", body.length < 1536)
        assertTrue(body.endsWith("JSON:"))
    }
}
