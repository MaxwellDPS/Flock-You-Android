package com.flockyou.data.model

import com.flockyou.data.DetectionSettings
import com.flockyou.data.WifiPattern
import com.flockyou.scanner.monitor.ProbeRequestMatcher
import com.flockyou.service.DetectionSettingsGate
import com.flockyou.service.HiddenCameraWifiRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hotspot names of thermal and night-vision optics ([OpticsSignatures]), matched through the whole name table. */
class OpticsSignaturesTest {

    private fun match(ssid: String) = DetectionPatterns.matchSsidPattern(ssid)

    private fun assertOptic(type: DeviceType, score: Int, vararg names: String) {
        for (name in names) {
            val pattern = match(name)
            assertEquals(name, type, pattern?.deviceType)
            assertEquals(name, score, pattern?.threatScore)
        }
    }

    @Test
    fun `product names of thermal optics are MEDIUM`() = assertOptic(
        DeviceType.THERMAL_CAMERA, OpticsSignatures.SPECIFIC_SCORE,
        "HIKMICRO_F12345678", "HIK-IPTS F12345678", "HIK-IPTS_F12345678", "Flir SCION PTM366", "HYBRID_HYH50W_12AB",
        "STORM_S3_A1B2C3", "INFRARE_1A2B", "Thermion_1234", "ThermionDuo_0042", "AXION2_9876"
    )

    @Test
    fun `product names of night-vision optics are MEDIUM`() = assertOptic(
        DeviceType.NIGHT_VISION, OpticsSignatures.SPECIFIC_SCORE,
        "Infiray_12AB34", "Digex_1234", "Digiforce_0063", "SiOnyx-00a1b2", "NWD_CRV8123456789", "Equinox Z2"
    )

    @Test
    fun `names other things use too are LOW`() {
        assertOptic(
            DeviceType.THERMAL_CAMERA, OpticsSignatures.WEAK_SCORE,
            "Trail_1234", "Rico_12345-123456", "Handheld-TI-12AB", "Thermal-1A2B", "SeekShot", "ATN_123"
        )
        assertOptic(DeviceType.NIGHT_VISION, OpticsSignatures.WEAK_SCORE, "NV_0123456789ab", "TenRings_12")
    }

    @Test
    fun `everyday names are not optics`() {
        val optics = setOf(DeviceType.THERMAL_CAMERA, DeviceType.NIGHT_VISION)
        val names = listOf(
            "Trail_House", "Trailhead", "Trail_12345", "Rico", "Rico_5G", "Rico's WiFi", "Thermal Spa", "Thermal-Guest",
            "Equinox", "Equinox Guest", "Equinox Z20", "ATN", "ATN Guest", "NV_Energy", "NV_Home", "Storm", "STORM_5G",
            "Hybrid_Work", "Digex", "Axion", "Flir", "FLIR Office", "Infiray", "Wlan-12345678", "A3_123456", "Hikmicron"
        )
        for (name in names) assertFalse(name, match(name)?.deviceType in optics)
    }

    @Test
    fun `a hunting monocular is not reported as a hidden camera as well`() {
        val verdict = HiddenCameraWifiRules.verdict("HIK-IPTS F12345678", "C8:3A:10:00:00:01")
        assertTrue(verdict == null || verdict.coveredBySignature)
    }

    @Test
    fun `the new entries hide no entry that was there before`() {
        assertEquals(SsidPatterns.entries, DetectionPatterns.ssidPatterns.take(SsidPatterns.entries.size))
        assertEquals(BleNamePatterns.entries, DetectionPatterns.bleNamePatterns.take(BleNamePatterns.entries.size))
        assertEquals(DetectionPatterns.ssidPatterns.size, DetectionPatterns.ssidPatterns.map { it.pattern }.toSet().size)
    }

    @Test
    fun `a phone that once used such a scope is not reported`() {
        assertFalse(DeviceType.THERMAL_CAMERA in ProbeRequestMatcher.DEVICE_TYPES)
        assertFalse(DeviceType.NIGHT_VISION in ProbeRequestMatcher.DEVICE_TYPES)
    }

    @Test
    fun `every entry names its source`() {
        for (entry in OpticsSignatures.ssidEntries + OpticsSignatures.bleNameEntries) {
            assertTrue(entry.pattern, entry.sourceUrl?.startsWith("https://") == true)
        }
    }

    @Test
    fun `Opsin by Bluetooth name`() {
        assertEquals(DeviceType.NIGHT_VISION, DetectionPatterns.matchBleNamePattern("OPSIN_A1B2C3")?.deviceType)
        assertNull(DetectionPatterns.matchBleNamePattern("Opsin"))
    }

    @Test
    fun `maker addresses are LOW and lookalike companies are not matched`() {
        fun prefix(mac: String) = DetectionPatterns.matchMacPrefix("$mac:00:00:01")
        for (mac in listOf("00:40:7F", "00:1B:D8", "64:5E:2C", "90:74:9D")) {
            assertEquals(mac, DeviceType.THERMAL_CAMERA, prefix(mac)?.deviceType)
            assertEquals(mac, 35, prefix(mac)?.threatScore)
        }
        for (mac in listOf("98:14:D2", "E0:F3:79", "DC:E2:AC", "D4:E0:8E", "E4:77:D4")) {
            assertEquals(mac, DeviceType.PTZ_CAMERA, prefix(mac)?.deviceType)
            assertEquals(mac, 35, prefix(mac)?.threatScore)
        }
        // iRay (X-ray detectors, Shanghai), FLIR Radiation
        for (mac in listOf("E0:79:C4", "00:13:56")) assertNull(mac, prefix(mac))
    }

    @Test
    fun `each type follows its Wi-Fi switch`() {
        fun row(type: DeviceType) = Detection(
            protocol = DetectionProtocol.WIFI, detectionMethod = DetectionMethod.SSID_PATTERN, deviceType = type,
            macAddress = "C8:3A:10:00:00:01", ssid = "x", rssi = -60, signalStrength = SignalStrength.GOOD,
            latitude = null, longitude = null, threatLevel = ThreatLevel.LOW, threatScore = 35
        )
        val on = DetectionSettings()
        for ((type, pattern) in mapOf(
            DeviceType.THERMAL_CAMERA to WifiPattern.THERMAL_NIGHT_VISION,
            DeviceType.NIGHT_VISION to WifiPattern.THERMAL_NIGHT_VISION,
            DeviceType.PTZ_CAMERA to WifiPattern.PTZ_CAMERA
        )) {
            assertTrue("$type", DetectionSettingsGate.allows(row(type), on))
            assertFalse("$type", DetectionSettingsGate.allows(row(type), on.copy(enabledWifiPatterns = on.enabledWifiPatterns - pattern)))
        }
    }
}
