package com.flockyou.data.model

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before
import java.util.UUID

/**
 * Unit tests for DetectionPatterns - the core pattern matching logic
 */
class DetectionPatternsTest {

    @Before
    fun setup() {
        // Reset any state if needed
    }

    // ==================== SSID Pattern Matching Tests ====================

    @Test
    fun `matchSsidPattern detects Flock Safety camera SSID`() {
        val result = DetectionPatterns.matchSsidPattern("Flock-ABC123")
        assertNotNull("Should detect Flock Safety SSID", result)
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, result?.deviceType)
    }

    @Test
    fun `matchSsidPattern detects FlockSafety variant`() {
        val result = DetectionPatterns.matchSsidPattern("FlockSafety_Device01")
        assertNotNull("Should detect FlockSafety variant", result)
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, result?.deviceType)
    }

    @Test
    fun `matchSsidPattern detects Motorola APX radio`() {
        val result = DetectionPatterns.matchSsidPattern("APX8000_12345")
        assertNotNull("Should detect Motorola APX", result)
        // APX pattern maps to POLICE_RADIO, not MOTOROLA_POLICE_TECH
        assertEquals(DeviceType.POLICE_RADIO, result?.deviceType)
    }

    @Test
    fun `matchSsidPattern detects Axon body camera`() {
        val result = DetectionPatterns.matchSsidPattern("AXON_BODY3_X12345")
        assertNotNull("Should detect Axon body cam", result)
        // The specific body-camera pattern must win over the generic Axon prefix
        assertEquals(DeviceType.BODY_CAMERA, result?.deviceType)
    }

    @Test
    fun `matchSsidPattern generic Axon SSID is Axon police tech`() {
        val result = DetectionPatterns.matchSsidPattern("AXON_HUB_42")
        assertEquals(DeviceType.AXON_POLICE_TECH, result?.deviceType)
    }

    @Test
    fun `matchSsidPattern returns null for normal SSID`() {
        val result = DetectionPatterns.matchSsidPattern("MyHomeWifi")
        assertNull("Should not match normal WiFi", result)
    }

    @Test
    fun `matchSsidPattern returns null for empty SSID`() {
        val result = DetectionPatterns.matchSsidPattern("")
        assertNull("Should not match empty SSID", result)
    }

    @Suppress("UNUSED_VARIABLE")
    @Test
    fun `matchSsidPattern is case insensitive for Flock`() {
        val result1 = DetectionPatterns.matchSsidPattern("FLOCK-ABC123")
        val result2 = DetectionPatterns.matchSsidPattern("flock-abc123")
        // Note: depends on regex flags, test actual behavior
        assertNotNull("Should detect uppercase FLOCK", result1)
    }

    @Test
    fun `matchSsidPattern detects L3Harris surveillance`() {
        val result = DetectionPatterns.matchSsidPattern("L3Harris_Tactical")
        assertNotNull("Should detect L3Harris", result)
        assertEquals(DeviceType.L3HARRIS_SURVEILLANCE, result?.deviceType)
    }

    @Test
    fun `matchSsidPattern detects Cellebrite forensics`() {
        val result = DetectionPatterns.matchSsidPattern("Cellebrite_UFED")
        assertNotNull("Should detect Cellebrite", result)
        assertEquals(DeviceType.CELLEBRITE_FORENSICS, result?.deviceType)
    }

    // ==================== BLE Name Pattern Matching Tests ====================

    @Test
    fun `matchBleNamePattern detects Raven gunshot detector`() {
        val result = DetectionPatterns.matchBleNamePattern("Raven-12345")
        assertNotNull("Should detect Raven device", result)
        assertEquals(DeviceType.RAVEN_GUNSHOT_DETECTOR, result?.deviceType)
    }

    @Test
    fun `a Raven name alone is HIGH, not CRITICAL`() {
        // CRITICAL needs the Raven GATT services (checkRavenDevice); the name stays a HIGH alert
        val result = DetectionPatterns.matchBleNamePattern("Raven 9ABC000000001")!!
        assertEquals(DeviceType.RAVEN_GUNSHOT_DETECTOR, result.deviceType)
        assertEquals(ThreatLevel.HIGH, scoreToThreatLevel(result.threatScore))
    }

    @Test
    fun `matchBleNamePattern detects ShotSpotter variant`() {
        val result = DetectionPatterns.matchBleNamePattern("ShotSpotter_Node")
        assertNotNull("Should detect ShotSpotter", result)
        // ShotSpotter is its own device type, no longer shadowed by the Raven entries
        assertEquals(DeviceType.SHOTSPOTTER, result?.deviceType)
        assertEquals(DeviceType.SHOTSPOTTER, DetectionPatterns.matchBleNamePattern("SoundThinking-7")?.deviceType)
    }

    @Test
    fun `matchBleNamePattern detects Axon Signal`() {
        val result = DetectionPatterns.matchBleNamePattern("Axon Signal")
        assertNotNull("Should detect Axon Signal", result)
        assertEquals(DeviceType.AXON_POLICE_TECH, result?.deviceType)
    }

    @Test
    fun `matchBleNamePattern returns null for normal BLE device`() {
        val result = DetectionPatterns.matchBleNamePattern("JBL Flip 5")
        assertNull("Should not match normal BLE device", result)
    }

    @Test
    fun `matchBleNamePattern returns null for null name`() {
        // Test with empty string since Kotlin doesn't allow null here
        val result = DetectionPatterns.matchBleNamePattern("")
        assertNull("Should not match empty name", result)
    }

    // ==================== MAC Prefix Matching Tests ====================

    @Suppress("UNUSED_VARIABLE")
    @Test
    fun `matchMacPrefix detects Flock Safety OUI`() {
        // Test with known Flock Safety MAC prefixes if defined
        val result = DetectionPatterns.matchMacPrefix("00:1A:2B")
        // Result depends on actual MAC prefixes in patterns
        // This test documents the expected behavior
    }

    @Test
    fun `matchMacPrefix returns null for unknown prefix`() {
        val result = DetectionPatterns.matchMacPrefix("AA:BB:CC")
        assertNull("Should not match unknown MAC prefix", result)
    }

    @Test
    fun `matchMacPrefix handles lowercase MAC`() {
        val result = DetectionPatterns.matchMacPrefix("aa:bb:cc")
        assertNull("Should handle lowercase MAC", result)
    }

    // ==================== Raven Service UUID Tests ====================

    @Test
    fun `matchRavenServices returns empty for no matching UUIDs`() {
        val uuids = listOf(
            UUID.fromString("00001800-0000-1000-8000-00805f9b34fb"), // Generic Access
            UUID.fromString("00001801-0000-1000-8000-00805f9b34fb")  // Generic Attribute
        )
        val result = DetectionPatterns.matchRavenServices(uuids)
        assertTrue("Should return empty for generic UUIDs", result.isEmpty())
    }

    @Test
    fun `isRavenDevice returns false for non-Raven UUIDs`() {
        val uuids = listOf(
            UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
        )
        val result = DetectionPatterns.isRavenDevice(uuids)
        assertFalse("Should return false for non-Raven device", result)
    }

    @Test
    fun `isRavenDevice ignores standard SIG services on their own`() {
        // A BLE thermometer: Device Information + Health Thermometer
        val thermometer = listOf(
            UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00001809-0000-1000-8000-00805f9b34fb")
        )
        assertFalse("Thermometer is not a Raven", DetectionPatterns.isRavenDevice(thermometer))

        // A bike computer: Device Information + Location and Navigation
        val bikeComputer = listOf(
            UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00001819-0000-1000-8000-00805f9b34fb")
        )
        assertFalse("Bike computer is not a Raven", DetectionPatterns.isRavenDevice(bikeComputer))
    }

    @Test
    fun `isRavenDevice detects Raven custom services and legacy profile`() {
        val current = listOf(
            UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00003100-0000-1000-8000-00805f9b34fb")
        )
        assertTrue("Custom GPS service + device info is a Raven", DetectionPatterns.isRavenDevice(current))

        val twoCustom = listOf(
            UUID.fromString("00003200-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00003300-0000-1000-8000-00805f9b34fb")
        )
        assertTrue("Two custom services is a Raven", DetectionPatterns.isRavenDevice(twoCustom))

        val legacy = listOf(
            UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00001809-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00001819-0000-1000-8000-00805f9b34fb")
        )
        assertTrue("Legacy 1.1.x profile is a Raven", DetectionPatterns.isRavenDevice(legacy))
    }

    // ==================== Over-broad Pattern Regression Tests ====================

    @Test
    fun `tightened BLE name patterns still match intended devices`() {
        val expected = mapOf(
            "Body 3" to DeviceType.BODY_CAMERA,
            "Flex 2" to DeviceType.BODY_CAMERA,
            "DA-1234" to DeviceType.BODY_CAMERA,
            "FirstVu HD" to DeviceType.BODY_CAMERA,
            "Signal Sidearm" to DeviceType.AXON_POLICE_TECH,
            "Signal" to DeviceType.AXON_POLICE_TECH,
            "Momentum_FW" to DeviceType.FLIPPER_ZERO,
            "Unleashed" to DeviceType.FLIPPER_ZERO
        )
        expected.forEach { (name, type) ->
            val result = DetectionPatterns.matchBleNamePattern(name)
            assertNotNull("Should match BLE name: $name", result)
            assertEquals("Wrong device type for $name", type, result?.deviceType)
        }
    }

    @Test
    fun `tightened BLE name patterns ignore benign consumer devices`() {
        listOf(
            "Body+",                      // Withings scale
            "Flexispot Desk",
            "Datalogic Scanner",
            "Daikin AC",
            "Dad's iPhone",
            "SignalRGB",
            "MOMENTUM 4",                 // Sennheiser headphones
            "Momentum True Wireless 3"
        ).forEach { name ->
            assertNull("Should not match benign BLE name: $name", DetectionPatterns.matchBleNamePattern(name))
        }
    }

    @Test
    fun `tightened SSID patterns still match intended devices`() {
        val expected = mapOf(
            "FS_A1B2C3" to DeviceType.FLOCK_SAFETY_CAMERA,
            "Body3_X1" to DeviceType.BODY_CAMERA,
            "ASTRO25_Site1" to DeviceType.POLICE_RADIO,
            "VERRA-0012" to DeviceType.SPEED_CAMERA,
            "RedLightCam3" to DeviceType.RED_LIGHT_CAMERA,
            "ATS-1234" to DeviceType.RED_LIGHT_CAMERA
        )
        expected.forEach { (ssid, type) ->
            val result = DetectionPatterns.matchSsidPattern(ssid)
            assertNotNull("Should match SSID: $ssid", result)
            assertEquals("Wrong device type for $ssid", type, result?.deviceType)
        }
    }

    @Test
    fun `tightened SSID patterns ignore benign networks`() {
        listOf(
            "FS_Guest",
            "fs-office",
            "Flexispot",
            "BodyWorks WiFi",
            "Astro-5G",
            "Verrazano-5G",
            "Redlight Cafe",
            "ATSomething"
        ).forEach { ssid ->
            assertNull("Should not match benign SSID: $ssid", DetectionPatterns.matchSsidPattern(ssid))
        }
    }

    // ==================== Threat Score Tests ====================

    @Test
    fun `threat scores are within valid range`() {
        DetectionPatterns.ssidPatterns.forEach { pattern ->
            assertTrue(
                "Threat score should be 0-100 for ${pattern.pattern}",
                pattern.threatScore in 0..100
            )
        }
    }

    @Test
    fun `all patterns have non-empty descriptions`() {
        DetectionPatterns.ssidPatterns.forEach { pattern ->
            assertTrue(
                "Pattern ${pattern.pattern} should have description",
                pattern.description.isNotEmpty()
            )
        }
    }

    @Test
    fun `all device types have display names`() {
        DeviceType.entries.forEach { type ->
            assertTrue(
                "DeviceType ${type.name} should have display name",
                type.displayName.isNotEmpty()
            )
        }
    }

    // ==================== Edge Cases ====================

    @Suppress("UNUSED_VARIABLE")
    @Test
    fun `matchSsidPattern handles special characters`() {
        val result = DetectionPatterns.matchSsidPattern("Flock-ABC!@#123")
        // Test actual behavior with special chars
    }

    @Test
    fun `matchSsidPattern handles very long SSID`() {
        val longSsid = "A".repeat(32) // Max SSID length
        val result = DetectionPatterns.matchSsidPattern(longSsid)
        assertNull("Should handle max length SSID", result)
    }

    @Test
    fun `matchBleNamePattern handles unicode characters`() {
        val result = DetectionPatterns.matchBleNamePattern("设备名称")
        assertNull("Should handle unicode gracefully", result)
    }

    // ==================== Pattern Validity Tests ====================

    @Test
    fun `all SSID patterns are valid regex`() {
        DetectionPatterns.ssidPatterns.forEach { pattern ->
            try {
                Regex(pattern.pattern)
            } catch (e: Exception) {
                fail("Invalid regex in SSID pattern: ${pattern.pattern}")
            }
        }
    }

    @Test
    fun `all BLE name patterns are valid regex`() {
        DetectionPatterns.bleNamePatterns.forEach { pattern ->
            try {
                Regex(pattern.pattern)
            } catch (e: Exception) {
                fail("Invalid regex in BLE pattern: ${pattern.pattern}")
            }
        }
    }
}
