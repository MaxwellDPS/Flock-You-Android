package com.flockyou.sweep

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepFindingsTest {

    @Test
    fun `strong magnetic finding is a medium manual detection with location`() {
        val d = SweepFindings.magnetic(85.4f, 47.2f, "  under rear bumper  ", 51.5, -0.12, now = 1000L)
        assertEquals(DetectionMethod.MANUAL_MAGNETIC_SWEEP, d.detectionMethod)
        assertEquals(DetectionSource.MANUAL_SWEEP, d.detectionSource)
        assertEquals(DeviceType.UNKNOWN_SURVEILLANCE, d.deviceType)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertEquals(50, d.threatScore)
        assertEquals(SignalStrength.UNKNOWN, d.signalStrength)
        assertEquals("under rear bumper", d.userNote)
        assertEquals(51.5, d.latitude!!, 0.0)
        assertEquals(-0.12, d.longitude!!, 0.0)
        assertEquals(1000L, d.timestamp)
        assertTrue(d.matchedPatterns!!.contains(SweepFindings.MANUAL_TAG))
        assertTrue(d.matchedPatterns!!.contains("peak deviation 85 uT over a 47 uT baseline"))
        assertNull(d.macAddress)
    }

    @Test
    fun `weak magnetic finding is low and blank notes are dropped`() {
        val d = SweepFindings.magnetic(12f, 50f, "   ", null, null)
        assertEquals(ThreatLevel.LOW, d.threatLevel)
        assertEquals(30, d.threatScore)
        assertNull(d.userNote)
        assertNull(d.latitude)
        assertNull(d.longitude)
    }

    @Test
    fun `infrared finding is a hidden camera candidate`() {
        val d = SweepFindings.infrared(2, frontCamera = true, note = "smoke detector", latitude = null, longitude = null)
        assertEquals(DetectionMethod.MANUAL_IR_SWEEP, d.detectionMethod)
        assertEquals(DeviceType.HIDDEN_CAMERA, d.deviceType)
        assertEquals(DetectionSource.MANUAL_SWEEP, d.detectionSource)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertTrue(d.matchedPatterns!!.contains("2 point source(s)"))
        assertTrue(d.matchedPatterns!!.contains("front camera"))
        assertEquals("smoke detector", d.userNote)
    }

    @Test
    fun `notes are length limited`() {
        assertEquals(500, SweepFindings.cleanNote("x".repeat(2000))!!.length)
        assertNull(SweepFindings.cleanNote(null))
    }
}
