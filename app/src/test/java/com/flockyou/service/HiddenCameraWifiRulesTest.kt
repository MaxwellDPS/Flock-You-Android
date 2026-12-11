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
}
