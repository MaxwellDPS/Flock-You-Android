package com.flockyou.ui.components

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityTextTest {

    @Test
    fun `expanded state`() {
        assertEquals("Expanded", expandedStateDescription(true))
        assertEquals("Collapsed", expandedStateDescription(false))
    }

    @Test
    fun `on off state`() {
        assertEquals("On", onOffStateDescription(true))
        assertEquals("Off", onOffStateDescription(false))
    }

    @Test
    fun `signal with value and label`() {
        assertEquals("Signal -72 dBm, Good", signalContentDescription(-72, "Good"))
    }

    @Test
    fun `signal label derived from value when null`() {
        assertEquals("Signal -45 dBm, Excellent", signalContentDescription(-45, null))
        assertEquals("Signal -72 dBm, Weak", signalContentDescription(-72, null))
        assertEquals("Signal -90 dBm, Very Weak", signalContentDescription(-90, null))
    }

    @Test
    fun `blank or unknown label falls back to derived category`() {
        assertEquals("Signal -55 dBm, Good", signalContentDescription(-55, "  "))
        assertEquals("Signal -55 dBm, Good", signalContentDescription(-55, "Unknown"))
    }

    @Test
    fun `signal unknown when there is no measurement`() {
        assertEquals("Signal unknown", signalContentDescription(null, null))
        assertEquals("Signal unknown", signalContentDescription(0, null))
        assertEquals("Signal unknown", signalContentDescription(12, null))
        assertEquals("Signal unknown", signalContentDescription(-500, null))
        assertEquals("Signal unknown", signalContentDescription(null, "Unknown"))
        assertEquals("Signal unknown", signalContentDescription(null, ""))
    }

    @Test
    fun `filler value with a label speaks the label only`() {
        assertEquals("Signal Good", signalContentDescription(null, "Good"))
        assertEquals("Signal Strong", signalContentDescription(0, "Strong"))
    }

    @Test
    fun `signal number uses ascii hyphen minus`() {
        val spoken = signalContentDescription(-72, null)
        assertEquals(true, spoken.contains("-72"))
        assertEquals(false, spoken.contains('−'))
    }

    @Test
    fun `signal reading overload`() {
        assertEquals("Signal unknown", signalContentDescription(SignalReading.UNKNOWN))
        assertEquals(
            "Signal -44 dBm, Excellent",
            signalContentDescription(signalReading(DetectionProtocol.BLUETOOTH_LE, -44))
        )
        assertEquals(
            "Signal 38 dB-Hz",
            signalContentDescription(signalReading(DetectionProtocol.GNSS, 38))
        )
        assertEquals(
            "Signal Good",
            signalContentDescription(SignalReading(valueText = null, strength = SignalStrength.GOOD))
        )
    }

    @Test
    fun `every threat level is spoken with its display name`() {
        assertEquals("Threat level: Critical", threatLevelContentDescription(ThreatLevel.CRITICAL))
        assertEquals("Threat level: High", threatLevelContentDescription(ThreatLevel.HIGH))
        assertEquals("Threat level: Medium", threatLevelContentDescription(ThreatLevel.MEDIUM))
        assertEquals("Threat level: Low", threatLevelContentDescription(ThreatLevel.LOW))
        assertEquals("Threat level: Info", threatLevelContentDescription(ThreatLevel.INFO))
        ThreatLevel.entries.forEach { level ->
            assertEquals("Threat level: ${level.displayName}", threatLevelContentDescription(level))
        }
    }

    @Test
    fun `counts`() {
        assertEquals("0 detections", countContentDescription(0, "detection", "detections"))
        assertEquals("1 detection", countContentDescription(1, "detection", "detections"))
        assertEquals("2 detections", countContentDescription(2, "detection", "detections"))
        assertEquals("3 people", countContentDescription(3, "person", "people"))
        assertEquals("-1 items", countContentDescription(-1, "item", "items"))
    }

    @Test
    fun `detection row tag`() {
        assertEquals("fy_detection_row_abc", UiTestTags.detectionRow("abc"))
        assertEquals(true, UiTestTags.detectionRow("x").startsWith(UiTestTags.DETECTION_ROW_PREFIX))
    }
}
