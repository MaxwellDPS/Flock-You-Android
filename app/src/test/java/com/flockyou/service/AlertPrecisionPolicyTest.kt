package com.flockyou.service

import com.flockyou.data.AlertDecision
import com.flockyou.data.AlertPolicy
import com.flockyou.data.NotificationSettings
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Alert precision (v0.0.5 test drive: a TOLL READER rated 40% likely false positive posted a
 * heads-up alert). High-impact detections must alert exactly as before.
 */
class AlertPrecisionPolicyTest {

    private fun det(
        type: DeviceType,
        level: ThreatLevel,
        method: DetectionMethod = DetectionMethod.SSID_PATTERN,
        protocol: DetectionProtocol = DetectionProtocol.WIFI
    ) = Detection(
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        ssid = "TestNet-0001",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level
    )

    private fun decide(d: Detection): AlertDecision = AlertPolicy.decide(
        settings = NotificationSettings(),
        threatLevel = d.threatLevel,
        deviceTypeName = d.deviceType.name,
        protocolName = d.protocol.name,
        isOwnDevice = false,
        inQuietHours = false,
        dndActive = false,
        canShowPopup = true
    )

    private fun delivered(d: Detection, fp: Float?): AlertDecision =
        AlertPrecisionPolicy.apply(decide(d), AlertPrecisionPolicy.assess(d, fp))

    @Test
    fun `toll reader from the test drive is posted quietly`() {
        val toll = det(DeviceType.TOLL_READER, ThreatLevel.MEDIUM, DetectionMethod.SSID_PATTERN)
        assertFalse("loud before", decide(toll).silent)
        val d = delivered(toll, 0.4f)
        assertTrue(d.notify)
        assertTrue(d.silent)
        assertFalse(d.vibrate)
        assertFalse(d.popup)
        // Quiet even without an FP score: impact 0.6 is infrastructure
        assertTrue(delivered(toll, null).silent)
    }

    @Test
    fun `routine radio signals are quiet with LOW alerts on, serious radio findings are not`() {
        fun rf(type: DeviceType, level: ThreatLevel, method: DetectionMethod) =
            AlertPrecisionPolicy.assess(det(type, level, method, DetectionProtocol.RF), null).quiet
        assertTrue(rf(DeviceType.RF_ANOMALY, ThreatLevel.LOW, DetectionMethod.RF_SUBGHZ_SIGNAL))
        assertFalse(rf(DeviceType.RF_ANOMALY, ThreatLevel.MEDIUM, DetectionMethod.RF_SUBGHZ_REPLAY))
        assertFalse(rf(DeviceType.RF_ANOMALY, ThreatLevel.MEDIUM, DetectionMethod.RF_SUBGHZ_FOLLOWING))
        assertFalse(rf(DeviceType.RF_JAMMER, ThreatLevel.LOW, DetectionMethod.RF_JAMMER))
        assertFalse(rf(DeviceType.RF_JAMMER, ThreatLevel.MEDIUM, DetectionMethod.RF_JAMMER))
    }

    @Test
    fun `fleet router OUI match is quiet even at HIGH`() {
        assertTrue(delivered(det(DeviceType.FLEET_VEHICLE, ThreatLevel.HIGH, DetectionMethod.MAC_PREFIX), null).silent)
    }

    @Test
    fun `mid impact types are quiet only when the app rates them likely false positive`() {
        val cctvMedium = det(DeviceType.CCTV_CAMERA, ThreatLevel.MEDIUM)
        assertFalse(delivered(cctvMedium, null).silent)
        assertFalse(delivered(cctvMedium, 0.3f).silent)
        assertTrue(delivered(cctvMedium, 0.45f).silent)
        // HIGH, seen more than once: only "likely FP" (0.6) makes it quiet
        val cctvHigh = det(DeviceType.CCTV_CAMERA, ThreatLevel.HIGH).copy(seenCount = 3)
        assertFalse(delivered(cctvHigh, 0.45f).silent)
        assertTrue(delivered(cctvHigh, 0.65f).silent)
    }

    @Test
    fun `a lone ssid or oui match with FP 0_4 is quiet even at HIGH, repeated or behavioural is not`() {
        val lone = det(DeviceType.CCTV_CAMERA, ThreatLevel.HIGH, DetectionMethod.SSID_PATTERN)
        assertFalse(delivered(lone, null).silent)
        assertFalse(delivered(lone, 0.3f).silent)
        assertTrue(delivered(lone, 0.4f).silent)
        assertTrue(delivered(det(DeviceType.CCTV_CAMERA, ThreatLevel.HIGH, DetectionMethod.MAC_PREFIX), 0.4f).silent)
        assertFalse(delivered(lone.copy(seenCount = 2), 0.4f).silent)
    }

    @Test
    fun `LOW and INFO mid impact detections are quiet, LOW high impact ones are not`() {
        val lowCctv = det(DeviceType.CCTV_CAMERA, ThreatLevel.LOW)
        val d = AlertPrecisionPolicy.assess(lowCctv, null)
        assertTrue(d.quiet)
        assertTrue(AlertPrecisionPolicy.assess(det(DeviceType.CCTV_CAMERA, ThreatLevel.INFO), null).quiet)
        assertFalse(AlertPrecisionPolicy.assess(det(DeviceType.CELLEBRITE_FORENSICS, ThreatLevel.LOW), null).quiet)
        assertFalse(AlertPrecisionPolicy.assess(
            det(DeviceType.AIRTAG, ThreatLevel.LOW, DetectionMethod.TRACKER_FOLLOWING, DetectionProtocol.BLUETOOTH_LE), null).quiet)
    }

    @Test
    fun `high impact detections alert exactly as before`() {
        val cases = listOf(
            det(DeviceType.STINGRAY_IMSI, ThreatLevel.HIGH, DetectionMethod.CELL_IDENTIFIER_DISCLOSURE, DetectionProtocol.CELLULAR),
            det(DeviceType.STINGRAY_IMSI, ThreatLevel.MEDIUM, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DetectionProtocol.CELLULAR),
            det(DeviceType.CELLEBRITE_FORENSICS, ThreatLevel.HIGH, DetectionMethod.SSID_PATTERN),
            det(DeviceType.GRAYKEY_DEVICE, ThreatLevel.MEDIUM, DetectionMethod.SSID_PATTERN),
            det(DeviceType.AIRTAG, ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, DetectionProtocol.BLUETOOTH_LE),
            det(DeviceType.TILE_TRACKER, ThreatLevel.MEDIUM, DetectionMethod.TRACKER_FOLLOWING, DetectionProtocol.BLUETOOTH_LE),
            det(DeviceType.ROGUE_AP, ThreatLevel.HIGH, DetectionMethod.WIFI_EVIL_TWIN),
            det(DeviceType.TRACKING_DEVICE, ThreatLevel.MEDIUM, DetectionMethod.WIFI_FOLLOWING),
            det(DeviceType.SURVEILLANCE_VAN, ThreatLevel.MEDIUM, DetectionMethod.WIFI_SURVEILLANCE_VAN),
            det(DeviceType.GNSS_SPOOFER, ThreatLevel.MEDIUM, DetectionMethod.GNSS_SPOOFING, DetectionProtocol.GNSS),
            // Low-impact type but CRITICAL: never quiet
            det(DeviceType.TOLL_READER, ThreatLevel.CRITICAL)
        )
        for (c in cases) {
            for (fp in listOf(null, 0.4f, 0.7f)) {
                assertEquals("${c.deviceType}/${c.detectionMethod} fp=$fp", decide(c), delivered(c, fp))
            }
        }
    }

    @Test
    fun `behavioural detections on non wifi protocols are never quiet even for low impact types`() {
        // Ultrasonic / RF have no stable device identity (OwnDeviceMatcher.isBehavioural)
        val rf = det(DeviceType.RF_INTERFERENCE, ThreatLevel.MEDIUM, DetectionMethod.RF_INTERFERENCE, DetectionProtocol.RF)
        assertEquals(decide(rf), delivered(rf, 0.7f))
    }

    @Test
    fun `an already silent or suppressed decision is left alone`() {
        val toll = det(DeviceType.TOLL_READER, ThreatLevel.MEDIUM)
        val none = AlertDecision.none(ThreatLevel.MEDIUM, "x")
        assertEquals(none, AlertPrecisionPolicy.apply(none, AlertPrecisionPolicy.assess(toll, 0.5f)))
    }
}
