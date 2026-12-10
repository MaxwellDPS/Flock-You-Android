package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.isMeasuredRssi
import com.flockyou.detection.ThreatScoring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** rssi 0 means "no measurement", never "very close". */
class UnknownRssiProximityTest {

    private fun det(rssi: Int, strength: SignalStrength, protocol: DetectionProtocol = DetectionProtocol.WIFI) = Detection(
        protocol = protocol,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.CCTV_CAMERA,
        ssid = "TestCam-0001",
        rssi = rssi,
        signalStrength = strength,
        threatLevel = ThreatLevel.MEDIUM
    )

    @Test
    fun `measured rssi shape`() {
        assertFalse(isMeasuredRssi(0))
        assertFalse(isMeasuredRssi(35))      // GNSS C/N0 in dB-Hz
        assertFalse(isMeasuredRssi(-127))
        assertTrue(isMeasuredRssi(-45))
        assertTrue(isMeasuredRssi(-95))
    }

    @Test
    fun `threat scoring gives no signal bonus for rssi 0, still does for a real close signal`() {
        fun factors(rssi: Int) = ThreatScoring.calculateThreat(
            ThreatScoring.ThreatInput(baseLikelihood = 60, deviceType = DeviceType.CCTV_CAMERA, rssi = rssi)
        ).confidenceFactors
        assertTrue(factors(0).none { it.contains("signal_strength") })
        assertTrue("+signal_strength_excellent" in factors(-45))
        assertTrue("-signal_strength_very_weak" in factors(-95))
    }

    @Test
    fun `rule based level is not bumped for an unknown signal`() {
        val analyzer = RuleBasedAnalyzer()
        val unknown = analyzer.estimateThreatLevel(det(0, SignalStrength.UNKNOWN))
        val far = analyzer.estimateThreatLevel(det(-75, SignalStrength.WEAK))
        val close = analyzer.estimateThreatLevel(det(-45, SignalStrength.EXCELLENT))
        assertEquals(far, unknown)
        if (far != ThreatLevel.CRITICAL) assertTrue(close.severity == far.severity + 1)
    }

    @Test
    fun `proximity line only for a measured rf rssi`() {
        assertNull(SignalLabels.proximityIndicator(det(0, SignalStrength.UNKNOWN)))
        assertNull(SignalLabels.proximityIndicator(det(0, SignalStrength.UNKNOWN, DetectionProtocol.CELLULAR)))
        assertNotNull(SignalLabels.proximityIndicator(det(-45, SignalStrength.EXCELLENT)))
    }
}
