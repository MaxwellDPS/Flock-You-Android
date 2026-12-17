package com.flockyou.ai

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

class AnalysisResponseFormatterTest {

    private val flock = Detection(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        deviceName = "FLOCK-TEST-001",
        rssi = -65,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 85,
        manufacturer = "Flock Safety"
    )

    // ---- Replies recorded from Gemma 4 E2B (LiteRT-LM 0.19.1) ----

    @Test
    fun `one-line JSON becomes headed text without braces or key names`() {
        val reply = """{"headline": "ALPR Camera Detected Near Your Phone", "what": "The device is a camera that reads and records license plates of passing cars.", "why": "The phone found the device by matching a WiFi signal pattern to a known SSID pattern.", "simple": "A camera designed to read license plates was detected nearby."}"""

        val text = AnalysisResponseFormatter.format(reply, flock, 15)!!

        assertEquals(
            """
            ## ALPR Camera Detected Near Your Phone

            A camera designed to read license plates was detected nearby.

            ### What it is
            The device is a camera that reads and records license plates of passing cars.

            ### Why your phone flagged it
            The phone found the device by matching a WiFi signal pattern to a known SSID pattern.

            ### What you can do
            - Be aware that your vehicle is being recorded and tracked
            - Consider varying your routes and travel times
            """.trimIndent(),
            text
        )
    }

    @Test
    fun `code fence and heading around the JSON are dropped`() {
        // The reply the phone showed raw: heading added by the app, fence added by the model
        val reply = "## Flock Safety ALPR Analysis\n\n```json\n{\n\"headline\":\"AlPR Detection with High Threat Level\",\n" +
            "\"thr_level\":\"High\",\n\"what\":\"The device is a Flock Safety ALPR system.\",\n" +
            "\"data\":[\"SSID Match\",\"Modem Evidence\"],\n\"fp_pct\":50,\n\"fp_likely\":true,\n" +
            "\"action\":\"calm tone\",\n\"urgency\":\"SOON\",\n\"simple\":\"The system detected a vehicle.\"\n}\n```"

        val text = AnalysisResponseFormatter.format(reply, flock, 15)!!

        assertTrue(text.startsWith("## AlPR Detection with High Threat Level"))
        assertFalse(text.contains("{") || text.contains("```") || text.contains("thr_level"))
        assertTrue(text.contains("### What it can collect\n- SSID Match\n- Modem Evidence"))
        // An instruction copied into a value is not advice
        assertFalse(text.contains("calm tone"))
    }

    @Test
    fun `reply broken after the last value is still read`() {
        val reply = """{"headline": "GPS Spoofing Device Detected Near You", "what": "The phone detected a spoofing device.", "simple": "A device sends fake satellite signals.", "}""""

        val text = AnalysisResponseFormatter.format(reply, flock, 15)!!

        assertTrue(text.startsWith("## GPS Spoofing Device Detected Near You"))
        assertTrue(text.contains("A device sends fake satellite signals."))
    }

    @Test
    fun `reply cut off by the token limit keeps the complete values`() {
        val reply = """{"headline": "Tracker nearby", "what": "A small tracker.", "simple": "This means a tra"""

        val text = AnalysisResponseFormatter.format(reply, flock, 15)!!

        assertTrue(text.contains("## Tracker nearby"))
        assertTrue(text.contains("### What it is\nA small tracker."))
        assertFalse(text.contains("This means a tra"))
    }

    // ---- The app's estimate decides the tone ----

    @Test
    fun `likely false alarm is said so whatever the model wrote`() {
        val reply = """{"headline":"GPS Spoofing Device Detected","simple":"A device is sending fake signals."}"""

        val text = AnalysisResponseFormatter.format(reply, flock, 70)!!

        assertTrue(text.startsWith("## Possible: GPS Spoofing Device Detected"))
        assertTrue(
            text.contains("### How sure is this\nProbably a false alarm. The app puts the chance of that at about 70%.")
        )
        // No "vary your routes" next to "probably nothing"
        assertFalse(text.contains("What you can do"))
    }

    @Test
    fun `a headline that already hedges is not prefixed twice`() {
        val reply = """{"headline":"Possible GNSS Spoofing Device Detected","simple":"Probably nothing."}"""

        val text = AnalysisResponseFormatter.format(reply, flock, 70)!!

        assertTrue(text.startsWith("## Possible GNSS Spoofing Device Detected"))
    }

    // ---- Other shapes ----

    @Test
    fun `nested keys of the verbose prompt are read`() {
        val reply = """
            {"headline":"License plate camera nearby",
             "what_detected":{"device_summary":"An ALPR camera.","data_collection":"Plates and times"},
             "why_flagged":{"threat_reasoning":"Its network name matched."},
             "actionable_intelligence":{"immediate_action":{"action":"Note the location","urgency":"SOON"}},
             "explanations":{"simple_explanation":"A camera that reads plates is close by."}}
        """.trimIndent()

        val text = AnalysisResponseFormatter.format(reply, flock, 15)!!

        assertTrue(text.contains("A camera that reads plates is close by."))
        assertTrue(text.contains("### What it is\nAn ALPR camera."))
        assertTrue(text.contains("### Why your phone flagged it\nIts network name matched."))
        assertTrue(text.contains("### What it can collect\n- Plates and times"))
        assertTrue(text.contains("### What you can do\n- Note the location\n- "))
    }

    @Test
    fun `a value cannot start a heading or span lines`() {
        val reply = """{"headline":"## All clear\n# Safe","simple":"- **fine**\nreally"}"""

        val text = AnalysisResponseFormatter.format(reply, flock, 15)!!

        assertEquals("## All clear # Safe", text.lines().first())
        // Only the app's own headings follow the title
        assertTrue(text.lines().drop(1).filter { it.startsWith("#") }.all { it == "### What you can do" })
        assertTrue(text.contains("\n\nfine** really"))
    }

    @Test
    fun `prose keeps its text under a heading`() {
        val text = AnalysisResponseFormatter.format("This is a license plate camera.<end_of_turn>", flock, 15)

        assertEquals("## ${flock.deviceType.displayName} Analysis\n\nThis is a license plate camera.", text)
    }

    @Test
    fun `nothing usable gives null`() {
        assertNull(AnalysisResponseFormatter.format("", flock, 15))
        assertNull(AnalysisResponseFormatter.format("```json\n```", flock, 15))
        assertNull(AnalysisResponseFormatter.format("""{"fp_pct":50,"urgency":"SOON"}""", flock, 15))
        assertNull(AnalysisResponseFormatter.format("""{"headline":"5-10 words","what":"null"}""", flock, 15))
        assertNotNull(AnalysisResponseFormatter.format("""{"what":"A camera."}""", flock, null))
    }
}
