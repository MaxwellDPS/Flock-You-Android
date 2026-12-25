package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.WifiNameOnlyRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WiFi rules changed after the drive audit of 2026-12-20: vendor prefixes with the
 * locally-administered bit, name-only SSID matches, monitor-mode stations, Flock station rows.
 * All addresses and names are synthetic.
 */
class WifiDriveAuditRulesTest {

    // ==================== Evil twin vendor prefix ====================

    @Test
    fun `a locally administered derivation is the same vendor`() {
        assertEquals("38:94:ED", BssidSiblings.vendorKey("3A:94:ED:11:22:33"))
        assertEquals(BssidSiblings.vendorKey("38:94:ED:11:22:33"), BssidSiblings.vendorKey("3A:94:ED:44:55:66"))
        assertFalse(BssidSiblings.isNewVendor("3A:94:ED:44:55:66", listOf("38:94:ED:11:22:33")))
        // Virtual BSSID of an established radio with a rewritten first octet
        assertFalse(BssidSiblings.isNewVendor("7E:11:22:33:44:56", listOf("70:11:22:33:44:55")))
    }

    @Test
    fun `another vendor prefix is still a new vendor`() {
        assertTrue(BssidSiblings.isNewVendor("00:13:37:44:55:66", listOf("38:94:ED:11:22:33")))
        assertTrue(BssidSiblings.isNewVendor("02:13:37:44:55:66", listOf("38:94:ED:11:22:33")))
    }

    // ==================== Name-only SSID matches ====================

    private val randomizedMac = "E6:3A:10:F7:22:01"
    private val globalMac = "C8:3A:10:F7:22:01"

    @Test
    fun `falcon on a randomized MAC is LOW without a manufacturer, on Flock's OUI it keeps its score`() {
        val pattern = DetectionPatterns.matchSsidPattern("falcon")!!
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, pattern.deviceType)
        val phone = WifiNameOnlyRules.verdict(pattern, "falcon", randomizedMac)!!
        assertEquals(WifiNameOnlyRules.NAME_ONLY_RANDOMIZED_SCORE, phone.threatScore)
        assertNull(phone.manufacturer)
        val flock = WifiNameOnlyRules.verdict(pattern, "falcon", "B4:1E:52:00:11:22")!!
        assertEquals(WifiNameOnlyRules.FLOCK_ADDRESS_SCORE, flock.threatScore)
        assertEquals("Flock Safety", flock.manufacturer)
    }

    @Test
    fun `V300 and APX names on other makers are MEDIUM, on Motorola they keep their score`() {
        for (name in listOf("V300_1a2b", "apxradio")) {
            val pattern = DetectionPatterns.matchSsidPattern(name)!!
            val other = WifiNameOnlyRules.verdict(pattern, name, globalMac)!!
            assertEquals(name, WifiNameOnlyRules.NAME_ONLY_SCORE, other.threatScore)
            assertNull(other.manufacturer)
            val moto = WifiNameOnlyRules.verdict(pattern, name, "00:04:7D:00:11:22")!!
            assertEquals(name, pattern.threatScore, moto.threatScore)
        }
    }

    @Test
    fun `patterns that are not name-only are left alone`() {
        val axon = DetectionPatterns.ssidPatterns.firstOrNull { it.deviceType == DeviceType.BODY_CAMERA && it.pattern.contains("axon", ignoreCase = true) }
        if (axon != null) assertNull(WifiNameOnlyRules.verdict(axon, "axon", globalMac))
        for (name in listOf("L3Harris_Tactical", "taser_1", "Cellebrite_UFED")) {
            assertNull(name, WifiNameOnlyRules.verdict(DetectionPatterns.matchSsidPattern(name)!!, name, globalMac))
        }
    }

    // ==================== Monitor-mode stations ====================

    private fun station(type: DeviceType, score: Int, method: DetectionMethod = DetectionMethod.MAC_PREFIX) = Detection(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = method,
        deviceType = type,
        macAddress = "00:11:22:33:44:55",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = score,
        matchedPatterns = MatchedPatterns.toJson(listOf("module vendor"))
    )

    @Test
    fun `vendor-only station is LOW and keeps its patterns`() {
        val rated = WifiStationRules.rate(station(DeviceType.UNKNOWN_SURVEILLANCE, 60))
        assertEquals(WifiStationRules.VENDOR_ONLY_SCORE, rated.threatScore)
        assertEquals(ThreatLevel.LOW, rated.threatLevel)
        assertTrue(MatchedPatterns.parse(rated.matchedPatterns).contains("module vendor"))
    }

    @Test
    fun `single purpose makers and non-prefix matches keep their score`() {
        assertEquals(90, WifiStationRules.rate(station(DeviceType.FLOCK_SAFETY_CAMERA, 90)).threatScore)
        assertEquals(85, WifiStationRules.rate(station(DeviceType.WIFI_PINEAPPLE, 85)).threatScore)
        assertEquals(70, WifiStationRules.rate(station(DeviceType.UNKNOWN_SURVEILLANCE, 70, DetectionMethod.SSID_PATTERN)).threatScore)
    }

    // ==================== Flock station rows ====================

    @Test
    fun `Flock station rows are kept per area and never carry an address`() {
        val a = WifiRawFrameReports.flockStationArea(35.001, -119.002)
        val b = WifiRawFrameReports.flockStationArea(35.101, -119.002)
        assertNotEquals(a, b)
        assertEquals(a, WifiRawFrameReports.flockStationArea(35.0012, -119.0021))
        assertEquals("", WifiRawFrameReports.flockStationArea(null, null))
        assertNotNull(a)
        assertFalse(a.contains(":"))
    }

    // ==================== Anomaly rows ====================

    @Test
    fun `factors with commas survive as one pattern`() {
        val json = MatchedPatterns.toJson(listOf("Strong signal (-48dBm, low variance)", "b"))
        assertEquals(listOf("Strong signal (-48dBm, low variance)", "b"), MatchedPatterns.parse(json))
    }
}
