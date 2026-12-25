package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionInsightsTest {

    private fun detection(
        level: ThreatLevel,
        type: DeviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        rssi: Int = -70,
        strength: SignalStrength = SignalStrength.WEAK,
        score: Int = 50,
        seenCount: Int = 1,
        fpScore: Float? = null,
        fpReason: String? = null,
        fpCategory: String? = null
    ) = Detection(
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        rssi = rssi,
        signalStrength = strength,
        threatLevel = level,
        threatScore = score,
        seenCount = seenCount,
        fpScore = fpScore,
        fpReason = fpReason,
        fpCategory = fpCategory
    )

    @Test
    fun `critical detection is active surveillance`() {
        val insight = generateDetectionInsight(
            detection(ThreatLevel.CRITICAL, type = DeviceType.STINGRAY_IMSI, score = 95, rssi = -48, strength = SignalStrength.EXCELLENT)
        )
        assertEquals("Active Surveillance", insight.headline)
        assertEquals(InsightTone.CRITICAL, insight.tone)
        assertEquals("Cell site simulator detected - can intercept calls and track phones.", insight.summary)
        assertEquals(
            com.flockyou.ai.ThreatAdvice.plainSteps(
                DeviceType.STINGRAY_IMSI, DetectionMethod.BLE_DEVICE_NAME, ThreatLevel.CRITICAL
            ),
            insight.actions
        )
        assertTrue(insight.actions.first().contains("airplane mode"))
        assertEquals("Threat: 95/100 • Signal: -48 dBm (Excellent)", insight.technicalDetails)
    }

    @Test
    fun `high detection describes the device and its actions`() {
        val insight = generateDetectionInsight(detection(ThreatLevel.HIGH, score = 80))
        assertEquals("Surveillance Device", insight.headline)
        assertEquals(InsightTone.HIGH, insight.tone)
        assertEquals("License plate reader capturing all passing vehicles. Your plate is being logged.", insight.summary)
        assertEquals("Your license plate is being recorded", insight.actions.first())
        assertEquals(
            "Threat: 80/100 • ${DetectionProtocol.BLUETOOTH_LE.displayName} • ${SignalStrength.WEAK.description}",
            insight.technicalDetails
        )
    }

    @Test
    fun `high detection without a measured signal says distance unknown`() {
        val insight = generateDetectionInsight(
            detection(ThreatLevel.HIGH, type = DeviceType.BODY_CAMERA, rssi = 0, strength = SignalStrength.UNKNOWN)
        )
        assertEquals("Distance unknown (no signal measurement)", insight.actions.last())
    }

    @Test
    fun `medium detection reports pattern by sighting count`() {
        val first = generateDetectionInsight(
            detection(ThreatLevel.MEDIUM, method = DetectionMethod.TRACKER_FOLLOWING, score = 60)
        )
        assertEquals("Possible Surveillance", first.headline)
        assertEquals(InsightTone.MEDIUM, first.tone)
        assertEquals("Bluetooth tracker detected multiple times - may be following you.", first.summary)
        assertEquals("First sighting - may be transient", first.actions.last())

        val repeated = generateDetectionInsight(
            detection(ThreatLevel.MEDIUM, method = DetectionMethod.TRACKER_FOLLOWING, seenCount = 4)
        )
        assertEquals("Seen 4x - pattern emerging", repeated.actions.last())
    }

    @Test
    fun `low detection is a device of interest`() {
        val insight = generateDetectionInsight(
            detection(ThreatLevel.LOW, type = DeviceType.BLUETOOTH_BEACON)
        )
        assertEquals("Device of Interest", insight.headline)
        assertEquals(InsightTone.NEUTRAL, insight.tone)
        assertEquals("Retail tracking beacon - stores use these for analytics and targeted ads.", insight.summary)
        assertEquals("Single detection - probably passing device", insight.actions.last())
    }

    @Test
    fun `info wifi detection says the name may be legitimate`() {
        val insight = generateDetectionInsight(
            detection(
                ThreatLevel.INFO,
                type = DeviceType.FLOCK_SAFETY_CAMERA,
                protocol = DetectionProtocol.WIFI,
                seenCount = 3
            )
        )
        assertEquals("Device of Interest", insight.headline)
        assertEquals(InsightTone.NEUTRAL, insight.tone)
        assertEquals("WiFi network with surveillance-like name but may be legitimate.", insight.summary)
        assertEquals("Seen 3x at this location", insight.actions.last())
    }

    @Test
    fun `high confidence false positive is likely safe regardless of threat level`() {
        val insight = generateDetectionInsight(
            detection(
                ThreatLevel.CRITICAL,
                fpScore = 0.85f,
                fpReason = "Seen at home every day",
                fpCategory = "HOME_LOCATION"
            )
        )
        assertEquals("Likely Safe", insight.headline)
        assertEquals(InsightTone.SAFE, insight.tone)
        assertEquals("Detected near your home - likely your own device or a neighbor's.", insight.summary)
        assertEquals("Seen at home every day", insight.fpReason)
        assertTrue(insight.technicalDetails.startsWith("FP Score: 85%"))
    }

    @Test
    fun `false positive with unknown category uses generic summary`() {
        val insight = generateDetectionInsight(detection(ThreatLevel.HIGH, fpScore = 0.7f))
        assertEquals("Likely Safe", insight.headline)
        assertEquals("Analysis suggests this is a common device, not targeted surveillance.", insight.summary)
        assertNull(insight.fpReason)
    }

    @Test
    fun `moderate false positive score keeps the threat insight`() {
        val insight = generateDetectionInsight(
            detection(ThreatLevel.HIGH, fpScore = 0.5f, fpReason = "Weak signal")
        )
        assertEquals("Surveillance Device", insight.headline)
        assertEquals("Weak signal", insight.fpReason)
    }
}
