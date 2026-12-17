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
        assertTrue(DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.gnssAnomalyPattern("NOT_A_GNSS_ANOMALY_TYPE"), none))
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

    @Test
    fun `rogue-WiFi findings follow their own toggles`() {
        fun wifi(method: DetectionMethod, type: DeviceType = DeviceType.ROGUE_AP) =
            detection(DetectionProtocol.WIFI, method, type)
        val cases = mapOf(
            wifi(DetectionMethod.WIFI_EVIL_TWIN) to WifiPattern.EVIL_TWIN,
            wifi(DetectionMethod.WIFI_DEAUTH_ATTACK) to WifiPattern.DEAUTH_DISCONNECT,
            wifi(DetectionMethod.WIFI_FORCED_DISCONNECT) to WifiPattern.DEAUTH_DISCONNECT,
            wifi(DetectionMethod.WIFI_KARMA_ATTACK) to WifiPattern.KARMA_ATTACK,
            wifi(DetectionMethod.WIFI_FOLLOWING, DeviceType.TRACKING_DEVICE) to WifiPattern.FOLLOWING_NETWORK,
            wifi(DetectionMethod.WIFI_HIDDEN_CAMERA, DeviceType.HIDDEN_CAMERA) to WifiPattern.HIDDEN_CAMERA_WIFI,
            // A camera found by its SSID or vendor prefix is switched by the same toggle
            wifi(DetectionMethod.SSID_PATTERN, DeviceType.HIDDEN_CAMERA) to WifiPattern.HIDDEN_CAMERA_WIFI
        )
        for ((d, pattern) in cases) {
            assertTrue("${d.detectionMethod}", DetectionSettingsGate.allows(d, all))
            assertFalse(
                "${d.detectionMethod} with $pattern off",
                DetectionSettingsGate.allows(d, all.copy(enabledWifiPatterns = all.enabledWifiPatterns - pattern))
            )
            // Another toggle does not switch it
            val other = if (pattern == WifiPattern.EVIL_TWIN) WifiPattern.KARMA_ATTACK else WifiPattern.EVIL_TWIN
            assertTrue(DetectionSettingsGate.allows(d, all.copy(enabledWifiPatterns = all.enabledWifiPatterns - other)))
        }
    }

    @Test
    fun `every rogue-WiFi anomaly type is switched by a toggle`() {
        val expected = mapOf(
            "EVIL_TWIN" to WifiPattern.EVIL_TWIN,
            "DEAUTH_ATTACK" to WifiPattern.DEAUTH_DISCONNECT,
            "FORCED_DISCONNECTS" to WifiPattern.DEAUTH_DISCONNECT,
            "FORCED_RECONNECT" to WifiPattern.DEAUTH_DISCONNECT,
            "ACCESS_POINT_CHANGE" to WifiPattern.JOINED_NETWORK_MITM,
            "KARMA_ATTACK" to WifiPattern.KARMA_ATTACK,
            "FOLLOWING_NETWORK" to WifiPattern.FOLLOWING_NETWORK,
            "HIDDEN_CAMERA" to WifiPattern.HIDDEN_CAMERA_WIFI,
            "SUSPICIOUS_OPEN_NETWORK" to WifiPattern.GENERIC_SUSPECT,
            "SURVEILLANCE_VAN" to WifiPattern.SURVEILLANCE_VAN
        )
        val none = all.copy(enabledWifiPatterns = emptySet())
        for ((type, pattern) in expected) {
            assertTrue(type, DetectionSettingsGate.wifiAnomalyPattern(type) == pattern)
            assertFalse(type, DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.wifiAnomalyPattern(type), none))
            assertTrue(type, DetectionSettingsGate.isPatternEnabled(DetectionSettingsGate.wifiAnomalyPattern(type), all))
        }
    }
}
