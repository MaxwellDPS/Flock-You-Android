package com.flockyou.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Address blocks and names of makers that sell mainly to police. Address suffixes are made up. */
class PoliceMakerSignaturesTest {

    @Test
    fun `the maker blocks are matched and registered to the named maker`() {
        val csv = listOf("src/main/assets/oui.csv", "app/src/main/assets/oui.csv").map(::File).first { it.exists() }.readLines()
        val expected = mapOf(
            "D4:11:D6" to (DeviceType.SHOTSPOTTER to "ShotSpotter"),
            "00:23:BD" to (DeviceType.BODY_CAMERA to "Digital Ally"),
            "00:09:BC" to (DeviceType.BODY_CAMERA to "Utility, Inc"),
            "00:16:ED" to (DeviceType.BODY_CAMERA to "Utility, Inc")
        )
        for ((prefix, want) in expected) {
            assertEquals(prefix, want.first, DetectionPatterns.matchMacPrefix("$prefix:01:02:03")?.deviceType)
            val row = csv.first { it.startsWith("MA-L," + prefix.replace(":", "")) }
            assertTrue(row, row.contains(want.second))
        }
        // Next block over: another maker
        assertNull(DetectionPatterns.matchMacPrefix("00:23:BE:01:02:03"))
        assertNull(DetectionPatterns.matchMacPrefix("D4:11:D7:01:02:03"))
    }

    @Test
    fun `Kustom Signals needs all 28 bits`() {
        assertEquals("Kustom Signals", DetectionPatterns.matchMacPrefix("58:E8:76:C1:02:03")?.manufacturer)
        assertEquals("Kustom Signals", DetectionPatterns.matchMacPrefix("58-e8-76-cf-02-03")?.manufacturer)
        // The false alarm a 24-bit match would give: the other 15 parts belong to other companies
        for (nibble in "0123456789ABDEF") {
            assertNull("$nibble", DetectionPatterns.matchMacPrefix("58:E8:76:${nibble}1:02:03"))
        }
    }

    @Test
    fun `the BodyWorn remote name is matched, look-alikes are not`() {
        for (name in listOf("BodyWorn Remote 1A2B", "BodyWorn Remote")) {
            val p = DetectionPatterns.matchBleNamePattern(name)!!
            assertEquals(DeviceType.BODY_CAMERA, p.deviceType)
            assertEquals("Utility, Inc.", p.manufacturer)
        }
        for (name in listOf("BodyWorn Remotes", "Body Remote", "My BodyWorn Remote", "Bodyworn")) {
            assertTrue(name, DetectionPatterns.matchBleNamePattern(name)?.manufacturer != "Utility, Inc.")
        }
    }
}
