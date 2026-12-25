package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Hidden-camera access points: rating of an OUI / SSID match and the content of the OUI table.
 * Fixture addresses are made up; only the vendor prefix is a real registry value.
 */
class HiddenCameraWifiRulesTest {

    private val reolinkMac = "EC:71:DB:5A:6B:7C" // Reolink Innovation Limited (assets/oui.csv)
    private val hikvisionMac = "B4:A3:82:5A:6B:7C" // also in the signature OUI table
    private val otherMac = "C8:3A:10:F7:22:01"

    @Test
    fun `maker only is LOW`() {
        val v = HiddenCameraWifiRules.verdict("", reolinkMac)!!
        assertTrue(v.ouiMatch)
        assertFalse(v.ssidMatch)
        assertEquals(AnomalyConfidence.LOW, v.confidence)
        assertEquals(ThreatLevel.LOW, v.threatLevel)
        assertEquals(ThreatLevel.LOW, ThreatScoring.scoreToSeverity(v.threatScore))
    }

    @Test
    fun `camera name is MEDIUM and never HIGH, with or without the maker`() {
        val nameOnly = HiddenCameraWifiRules.verdict("Reolink_4f2a", otherMac)!!
        val both = HiddenCameraWifiRules.verdict("Reolink_4f2a", reolinkMac)!!
        for (v in listOf(nameOnly, both)) {
            assertTrue(v.ssidMatch)
            assertEquals(AnomalyConfidence.MEDIUM, v.confidence)
            assertEquals(ThreatLevel.MEDIUM, v.threatLevel)
            assertEquals(ThreatLevel.MEDIUM, ThreatScoring.scoreToSeverity(v.threatScore))
        }
        assertTrue(both.threatScore > nameOnly.threatScore)
        // Different rating = different report key, so the upgrade is not held back
        assertTrue(HiddenCameraWifiRules.verdict("", reolinkMac)!!.threatScore < nameOnly.threatScore)
    }

    @Test
    fun `setup hotspots of V380 and LookCam spy cameras are MEDIUM`() {
        for (name in listOf("MV12345678", "DGK-123456-ABCDE", "dgk-a1b2c3-d4e5f")) {
            val v = HiddenCameraWifiRules.verdict(name, otherMac)!!
            assertTrue(name, v.ssidMatch)
            assertFalse(name, v.genericNameOnly)
            assertEquals(name, ThreatLevel.MEDIUM, v.threatLevel)
            assertEquals(name, HiddenCameraWifiRules.SSID_SCORE, v.threatScore)
        }
        // Near misses, and home networks with similar names
        for (name in listOf("MV1234567", "MV123456789", "mv12345678", "MV-Guest", "MVP 2024", "DGK-12345-ABCDE", "DGK-Skateshop", "XDGK-123456-ABCDE")) {
            assertNull(name, HiddenCameraWifiRules.verdict(name, otherMac))
        }
    }

    @Test
    fun `ordinary networks are not cameras`() {
        assertNull(HiddenCameraWifiRules.verdict("Hollis742", otherMac))
        assertNull(HiddenCameraWifiRules.verdict("", otherMac))
        assertNull(HiddenCameraWifiRules.verdict("DHCP-net", otherMac))
        assertNull(HiddenCameraWifiRules.verdict("Ringo", otherMac))
    }

    @Test
    fun `networks the signature database reports are not reported twice`() {
        // SsidPatterns hidden-camera pattern
        assertTrue(HiddenCameraWifiRules.verdict("ipcam-1a2b", otherMac)!!.coveredBySignature)
        // Vendor OUI table (CCTV camera)
        assertTrue(HiddenCameraWifiRules.verdict("", hikvisionMac)!!.coveredBySignature)
        // Only in the monitor's tables: the monitor reports it
        assertFalse(HiddenCameraWifiRules.verdict("Reolink_4f2a", reolinkMac)!!.coveredBySignature)
        assertFalse(HiddenCameraWifiRules.verdict("", reolinkMac)!!.coveredBySignature)
    }

    @Test
    fun `report text says what matched`() {
        val makerOnly = HiddenCameraWifiRules.verdict("", reolinkMac)!!
        assertTrue(HiddenCameraWifiRules.description(makerOnly).contains("maker only"))
        assertTrue(HiddenCameraWifiRules.factors(makerOnly, "Reolink").any { it.contains("Maker only") })
        val named = HiddenCameraWifiRules.verdict("Reolink_4f2a", otherMac)!!
        assertTrue(HiddenCameraWifiRules.technicalDetails(named, "Reolink_4f2a", "Unknown").contains("Reolink_4f2a"))
        assertFalse(HiddenCameraWifiRules.factors(named, "Unknown").any { it.contains("MAC") })
    }

    // ==================== OUI table vs the IEEE registry ====================

    private fun registry(): Map<String, String> {
        val file = listOf("src/main/assets/oui.csv", "app/src/main/assets/oui.csv").map(::File).first { it.exists() }
        return file.readLines().drop(1).mapNotNull { line ->
            val parts = line.split(",", limit = 3)
            if (parts.size < 3) null else parts[1].uppercase() to parts[2]
        }.toMap()
    }

    @Test
    fun `every hidden camera OUI is in the bundled IEEE registry`() {
        val registry = registry()
        for (oui in RogueWifiMonitor.HIDDEN_CAMERA_OUIS) {
            assertNotNull("$oui is not in assets/oui.csv", registry[oui.replace(":", "")])
        }
    }

    @Test
    fun `no general-purpose vendor is in the hidden camera OUI table`() {
        val registry = registry()
        val general = listOf(
            "apple", "netgear", "cisco", "samsung", "espressif", "mediatek", "quantenna",
            "xiaomi", "intel", "nexxt"
        )
        for (oui in RogueWifiMonitor.HIDDEN_CAMERA_OUIS) {
            val org = registry.getValue(oui.replace(":", "")).lowercase()
            assertTrue("$oui is registered to $org", general.none { org.contains(it) })
        }
    }

    @Test
    fun `the Verifone prefix is not a DJI drone signature`() {
        assertTrue(registry().getValue("60C798").contains("Verifone"))
        val source = listOf("src/main/java", "app/src/main/java").map(::File).first { it.exists() }
        for (path in listOf(
            "com/flockyou/data/model/DetectionPatternsRfProfiles.kt",
            "com/flockyou/service/RfSignalAnalyzer.kt"
        )) {
            val uses = File(source, path).readLines().filter { it.contains("60:C7:98") && !it.trim().startsWith("//") }
            assertTrue("$path still uses 60:C7:98: $uses", uses.isEmpty())
        }
    }

    @Test
    fun `a generic setup-mode or smart-home name alone is LOW`() {
        for (name in listOf("setup-1a2b", "tuya_plug", "smartlife-0f3c", "Ring-1a2b", "Nest", "usb-12ab")) {
            val v = HiddenCameraWifiRules.verdict(name, otherMac)!!
            assertTrue(name, v.genericNameOnly)
            assertFalse(name, v.ssidMatch)
            assertEquals(name, com.flockyou.data.model.ThreatLevel.LOW, v.threatLevel)
            assertEquals(name, HiddenCameraWifiRules.OUI_ONLY_SCORE, v.threatScore)
        }
    }

    @Test
    fun `a generic name on a camera maker address counts as a camera name`() {
        val v = HiddenCameraWifiRules.verdict("setup-1a2b", reolinkMac)!!
        assertFalse(v.genericNameOnly)
        assertTrue(v.ssidMatch)
        assertEquals(com.flockyou.data.model.ThreatLevel.MEDIUM, v.threatLevel)
    }

    @Test
    fun `every generic pattern is also in the hidden camera table`() {
        // Samples, one per generic pattern, must match the monitor's table too
        for (name in listOf("ring", "setup-1a", "config-1a", "direct-1a", "iot-setup", "smartlife-1a", "tuya", "hub-1a", "p2p-1a")) {
            assertTrue(name, HiddenCameraWifiRules.isCameraSsid(name))
        }
    }

    // ==================== Drive audit 2026-12-20 ====================

    @Test
    fun `setup names on ISP gateway and Google addresses are not reported`() {
        // Commscope 1C:93:7C, Vantiva 88:9E:68, Google 3C:28:6D (assets/oui.csv); LA derivation too
        for (mac in listOf("1C:93:7C:00:11:22", "88:9E:68:00:11:22", "3C:28:6D:00:11:22", "8A:9E:68:00:11:22")) {
            assertNull(mac, HiddenCameraWifiRules.verdict("SETUP-1A2B", mac))
            assertNull(mac, HiddenCameraWifiRules.verdict("setup1A2B", mac))
        }
        // Elsewhere still recorded at LOW
        val other = HiddenCameraWifiRules.verdict("SETUP-1A2B", otherMac)!!
        assertTrue(other.genericNameOnly)
        // A camera name on a gateway address is still a camera
        assertNotNull(HiddenCameraWifiRules.verdict("spycam_01", "1C:93:7C:00:11:22"))
    }

    @Test
    fun `robot vacuums of camera brands are not cameras`() {
        assertNull(HiddenCameraWifiRules.verdict("eufy RoboVac-1a2b", otherMac))
        assertNull(HiddenCameraWifiRules.verdict("eufy Clean L60", otherMac))
        assertNotNull(HiddenCameraWifiRules.verdict("eufy-cam-1a2b", otherMac))
    }

    @Test
    fun `home camera systems are typed by brand`() {
        val arlo = HiddenCameraWifiRules.verdict("ARLO_VMB_1234", otherMac)!!
        assertTrue(arlo.homeCameraBrand)
        assertEquals(com.flockyou.data.model.DeviceType.ARLO_CAMERA, HiddenCameraWifiRules.homeCameraType("ARLO_VMB_1234"))
        assertEquals(com.flockyou.data.model.DeviceType.BLINK_CAMERA, HiddenCameraWifiRules.homeCameraType("Blink-1a2b"))
        assertFalse(HiddenCameraWifiRules.verdict("spycam_01", otherMac)!!.homeCameraBrand)
        assertNull(HiddenCameraWifiRules.homeCameraType("spycam_01"))
    }

    // ==================== Ordinary networks with camera-like names (2026-12-24) ====================

    @Test
    fun `other words, initials and businesses are not cameras`() {
        for (name in listOf(
            "Hiking", "Hikari_5G", "HikerHome", "DH", "DH Home", "DH-guest", "HomeCampbell", "MiniCampus",
            "PetCamp", "SmartCampus", "HomeCameron", "Blink Fitness", "Blink Charging"
        )) {
            assertNull(name, HiddenCameraWifiRules.verdict(name, otherMac))
        }
    }

    @Test
    fun `home camera base stations are LOW, on the maker's address MEDIUM`() {
        for (name in listOf("ARLO_VMB_1234567890", "Blink-1a2b", "wyze_3f2a", "Yi Family")) {
            val v = HiddenCameraWifiRules.verdict(name, otherMac)!!
            assertEquals(name, ThreatLevel.LOW, v.threatLevel)
            assertEquals(name, HiddenCameraWifiRules.OUI_ONLY_SCORE, v.threatScore)
        }
        assertEquals(ThreatLevel.MEDIUM, HiddenCameraWifiRules.verdict("wyze_3f2a", "2C:AA:8E:01:02:03")!!.threatLevel)
    }

    @Test
    fun `a camera name somebody typed is LOW, a factory name with a serial stays MEDIUM`() {
        for (name in listOf("Camera", "HomeCams", "SecurityCameras", "BabyMonitor", "PetCam")) {
            val v = HiddenCameraWifiRules.verdict(name, otherMac)!!
            assertEquals(name, ThreatLevel.LOW, v.threatLevel)
            assertFalse(name, HiddenCameraWifiRules.factors(v, "Unknown").any { it.contains("Maker only") })
        }
        for (name in listOf(
            "HomeCam-1a2b", "MiniCamPro_88", "cam-4f2a", "camera_00a1b2", "wificam-12ab", "HIK-12345678", "EZVIZ_123456",
            "dahua-ipc", "DH-IPC-1234", "DH_4K02B1D", "Reolink_4f2a", "wansview_1a2b", "MV12345678", "gk-1a2b3c4d5e"
        )) {
            assertEquals(name, ThreatLevel.MEDIUM, HiddenCameraWifiRules.verdict(name, otherMac)!!.threatLevel)
        }
    }

    @Test
    fun `a camera name on two bands is a router, unless the maker says camera`() {
        assertEquals(ThreatLevel.LOW, HiddenCameraWifiRules.verdict("HomeCam-1a2b", otherMac) { true }!!.threatLevel)
        assertEquals(ThreatLevel.MEDIUM, HiddenCameraWifiRules.verdict("Reolink_4f2a", reolinkMac) { true }!!.threatLevel)
    }
}
