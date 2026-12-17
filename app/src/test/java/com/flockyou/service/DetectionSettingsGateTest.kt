package com.flockyou.service

import com.flockyou.data.BlePattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.GnssPattern
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionSettingsGateTest {

    private fun detection(
        protocol: DetectionProtocol,
        method: DetectionMethod,
        type: DeviceType,
        matched: String? = null
    ) = Detection(
        protocol = protocol, detectionMethod = method, deviceType = type,
        rssi = -60, signalStrength = rssiToSignalStrength(-60), threatLevel = ThreatLevel.HIGH,
        matchedPatterns = matched
    )

    private val all = DetectionSettings().copy(
        enabledBlePatterns = BlePattern.values().toSet(),
        enabledWifiPatterns = WifiPattern.values().toSet(),
        enabledGnssPatterns = GnssPattern.values().toSet(),
        enabledUltrasonicPatterns = UltrasonicPattern.values().toSet()
    )

    private val flockBle = detection(DetectionProtocol.BLUETOOTH_LE, DetectionMethod.BLE_DEVICE_NAME, DeviceType.FLOCK_SAFETY_CAMERA)

    @Test
    fun `disabled pattern suppresses`() {
        val s = all.copy(enabledBlePatterns = all.enabledBlePatterns - BlePattern.FLOCK_SAFETY_ALPR)
        assertFalse(DetectionSettingsGate.allows(flockBle, s))
        val gnss = detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_SPOOFING, DeviceType.GNSS_SPOOFER)
        assertFalse(DetectionSettingsGate.allows(gnss, all.copy(enabledGnssPatterns = emptySet())))
        assertFalse(DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.gnssAnomalyPattern("SPOOFING_DETECTED"),
            all.copy(enabledGnssPatterns = emptySet())))
    }

    @Test
    fun `enabled pattern passes`() {
        assertTrue(DetectionSettingsGate.allows(flockBle, all))
        val ultra = detection(DetectionProtocol.AUDIO, DetectionMethod.ULTRASONIC_AD_BEACON, DeviceType.ULTRASONIC_BEACON)
        assertTrue(DetectionSettingsGate.allows(ultra, all))
    }

    @Test
    fun `unmapped detection passes even with every pattern off`() {
        val none = all.copy(enabledBlePatterns = emptySet(), enabledWifiPatterns = emptySet(),
            enabledGnssPatterns = emptySet(), enabledUltrasonicPatterns = emptySet())
        // A device type no BLE switch covers (trackers have their own switch now, see
        // BleDetectionSettingsGateTest)
        val unmapped = detection(DetectionProtocol.BLUETOOTH_LE, DetectionMethod.BLE_DEVICE_NAME, DeviceType.TRAFFIC_SENSOR)
        assertNull(DetectionSettingsGate.blePattern(DeviceType.TRAFFIC_SENSOR))
        assertTrue(DetectionSettingsGate.allows(unmapped, none))
        val cell = detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI)
        assertTrue(DetectionSettingsGate.allows(cell, none))
        assertTrue(DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.gnssAnomalyPattern("CONSTELLATION_DROPOUT"), none))
    }

    @Test
    fun `ultrasonic anomalies without a toggle stay reported with every pattern off`() {
        val none = all.copy(enabledUltrasonicPatterns = emptySet())
        for (type in listOf("TRACKING_BEACON", "UNKNOWN_ULTRASONIC")) {
            assertNull(type, DetectionSettingsGate.ultrasonicAnomalyPattern(type))
            assertTrue(type, DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.ultrasonicAnomalyPattern(type), none))
        }
        for (method in listOf(DetectionMethod.ULTRASONIC_TRACKING_BEACON, DetectionMethod.ULTRASONIC_UNKNOWN)) {
            val d = detection(DetectionProtocol.AUDIO, method, DeviceType.ULTRASONIC_BEACON)
            assertTrue(method.name, DetectionSettingsGate.allows(d, none))
        }
        // The mapped categories are still switched off by their toggles
        assertFalse(DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.ultrasonicAnomalyPattern("ADVERTISING_BEACON"), none))
    }

    @Test
    fun `custom rule detections always pass`() {
        val custom = detection(DetectionProtocol.BLUETOOTH_LE, DetectionMethod.BLE_DEVICE_NAME, DeviceType.FLOCK_SAFETY_CAMERA,
            matched = "[\"${DetectionSettingsGate.CUSTOM_RULE_MARKER} mine: ^x\"]")
        assertTrue(DetectionSettingsGate.allows(custom, all.copy(enabledBlePatterns = emptySet()),
            RuleSettingsRepository.RuleSettings(flockSafetyEnabled = false)))
    }

    @Test
    fun `disabled category suppresses signature matches only`() {
        val rules = RuleSettingsRepository.RuleSettings(flockSafetyEnabled = false, policeTechEnabled = false)
        assertFalse(DetectionSettingsGate.allows(flockBle, all, rules))
        // Behavioural cellular IMSI-catcher detection is never affected by the category switch
        val cell = detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI)
        assertTrue(DetectionSettingsGate.allows(cell, all, rules))
        assertTrue(DetectionSettingsGate.allows(flockBle, all, RuleSettingsRepository.RuleSettings()))
    }
}
