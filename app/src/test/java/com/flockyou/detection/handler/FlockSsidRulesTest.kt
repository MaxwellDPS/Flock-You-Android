package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.EspressifOuis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Flock Safety network names judged together with the address ([WifiNameOnlyRules]). Addresses are made up. */
class FlockSsidRulesTest {

    private fun verdict(ssid: String, bssid: String): WifiNameOnlyRules.Verdict {
        val pattern = DetectionPatterns.matchSsidPattern(ssid)!!
        assertEquals(ssid, DeviceType.FLOCK_SAFETY_CAMERA, pattern.deviceType)
        return WifiNameOnlyRules.verdict(pattern, ssid, bssid)!!
    }

    @Test
    fun `hex digits that match the end of the address keep 95`() {
        for (name in listOf("Flock-A1B2C3", "flock-a1b2c3")) {
            val v = verdict(name, "d8:f3:bc:a1:b2:c3")
            assertEquals(95, v.threatScore)
            assertEquals("Flock Safety", v.manufacturer)
        }
    }

    @Test
    fun `hex digits that do not match are HIGH, not CRITICAL, unless the address is Flock's own`() {
        assertEquals(75, verdict("Flock-A1B2C3", "D8:F3:BC:A1:B2:C4").threatScore)
        assertNull(verdict("Flock-A1B2C3", "D8:F3:BC:A1:B2:C4").manufacturer)
        assertEquals(90, verdict("Flock-A1B2C3", "B4:1E:52:00:11:22").threatScore)
    }

    @Test
    fun `ordinary names are LOW and name no maker`() {
        // Seven digits, no separator, not hex: near misses of the camera form
        val names = listOf("Flock-A1B2C34", "FlockA1B2C3", "Flock-GUEST1", "Flock of Seagulls", "falcon", "Sparrow Cafe", "condor5G")
        for (name in names) {
            val v = verdict(name, "C8:3A:10:A1:B2:C3")
            assertEquals(name, 40, v.threatScore)
            assertNull(name, v.manufacturer)
            assertEquals(name, 35, verdict(name, "E6:3A:10:F7:22:01").threatScore)
            assertEquals(name, 90, verdict(name, "B4:1E:52:00:11:22").threatScore)
        }
    }

    @Test
    fun `a bare Flock on an Espressif address is the known decoy`() {
        assertEquals(20, verdict("Flock", "A4:CF:12:01:02:03").threatScore)
        // The same chip in access-point mode with the locally-administered bit
        assertEquals(20, verdict("Flock", "A6:CF:12:01:02:03").threatScore)
        assertEquals(40, verdict("Flock", "C8:3A:10:01:02:03").threatScore)
        assertEquals(40, verdict("Flock cafe", "A4:CF:12:01:02:03").threatScore)
    }

    @Test
    fun `the Espressif list equals the bundled IEEE registry`() {
        val csv = listOf("src/main/assets/oui.csv", "app/src/main/assets/oui.csv").map(::File).first { it.exists() }
        val rx = Regex("^MA-L,([0-9A-F]{6}),\"?Espressif", RegexOption.IGNORE_CASE)
        val registry = csv.readLines().mapNotNull { rx.find(it)?.groupValues?.get(1) }.toSet()
        assertEquals(registry, EspressifOuis.PREFIXES)
        assertTrue(EspressifOuis.contains("a4-cf-12-01-02-03"))
        assertFalse(EspressifOuis.contains("48:27:EA:01:02:03"))
        assertFalse(EspressifOuis.contains("A4:CF:12"))
    }
}
