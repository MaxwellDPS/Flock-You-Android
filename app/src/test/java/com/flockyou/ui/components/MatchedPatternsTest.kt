package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchedPatternsTest {

    // ---- splitting ----

    @Test
    fun `comma inside parentheses does not split a legacy list`() {
        // Test drive: this one pattern was shown as two
        val raw = "AirTag tracker detected, Strong consistent signal (-48dBm, low variance) - likely in your possession, Present for 31 minutes"
        assertEquals(
            listOf(
                "AirTag tracker detected",
                "Strong consistent signal (-48dBm, low variance) - likely in your possession",
                "Present for 31 minutes"
            ),
            splitMatchedPatterns(raw)
        )
    }

    @Test
    fun `json array is read as json, commas and all`() {
        val raw = """["Tile tracker detected","Strong consistent signal (-48dBm, low variance)","Note: a, b and c","He said \"hi, there\""]"""
        assertEquals(
            listOf(
                "Tile tracker detected",
                "Strong consistent signal (-48dBm, low variance)",
                "Note: a, b and c",
                "He said \"hi, there\""
            ),
            splitMatchedPatterns(raw)
        )
    }

    @Test
    fun `hand built array with an invalid escape still splits on its joints`() {
        // The handlers escape only the double quote, so a regex makes the array invalid JSON
        val raw = "[\"SSID_REGEX:(?i)^cam\\d+, lab\",\"MAC_PREFIX:AA:BB:CC\"]"
        assertEquals(listOf("SSID_REGEX:(?i)^cam\\d+, lab", "MAC_PREFIX:AA:BB:CC"), splitMatchedPatterns(raw))
    }

    @Test
    fun `comma inside quotes does not split`() {
        assertEquals(
            listOf("SSID \"Lab, East\" matches fleet pattern", "Seen once"),
            splitMatchedPatterns("SSID \"Lab, East\" matches fleet pattern, Seen once")
        )
        assertEquals(
            listOf("Joke SSIDs like 'Van, FBI' are filtered out", "Manufacturer: Example"),
            splitMatchedPatterns("Joke SSIDs like 'Van, FBI' are filtered out, Manufacturer: Example")
        )
    }

    @Test
    fun `an apostrophe or stray bracket does not swallow the rest of the list`() {
        assertEquals(
            listOf("Device doesn't rotate its address", "Seen at 3 places"),
            splitMatchedPatterns("Device doesn't rotate its address, Seen at 3 places")
        )
        assertEquals(
            listOf("Odd name :-)", "Seen once"),
            splitMatchedPatterns("Odd name :-), Seen once")
        )
    }

    @Test
    fun `a comma that continues a sentence or sits in a number is not a separator`() {
        assertEquals(
            listOf("Tyre sensors of nearby vehicles, each seen at one place only"),
            splitMatchedPatterns("Tyre sensors of nearby vehicles, each seen at one place only")
        )
        assertEquals(listOf("1,000 adverts in 20s", "Rate spike"), splitMatchedPatterns("1,000 adverts in 20s, Rate spike"))
    }

    @Test
    fun `semicolon and pipe lists split on their own separator only`() {
        assertEquals(
            listOf("ASTM F3411 Remote ID broadcast (wifi)", "Operator nearby, within 200 m"),
            splitMatchedPatterns("ASTM F3411 Remote ID broadcast (wifi); Operator nearby, within 200 m")
        )
        assertEquals(
            listOf("Device switched to satellite", "Technical: a: 1, b: 2"),
            splitMatchedPatterns("Device switched to satellite | Technical: a: 1, b: 2")
        )
    }

    @Test
    fun `empty values give no entries`() {
        listOf(null, "", "  ", "[]", "null", "[\"\"]").forEach {
            assertTrue("$it", splitMatchedPatterns(it).isEmpty())
        }
    }

    // ---- display model ----

    @Test
    fun `satellite row reads as a sentence with the raw pairs under technical details`() {
        // Shape of the test drive row, which was shown as
        // "Device switched to satellite connection (generic ntn) | technical: satelliteNetwork: Unknown"
        val raw = "Device switched to satellite connection (GENERIC_NTN) | " +
            "Technical: satelliteNetwork: Unknown, connectionType: GENERIC_NTN, provider: UNKNOWN"
        val display = matchedPatternsDisplay(raw)
        assertEquals(
            listOf(MatchedPatternItem(null, "Device switched to satellite connection (generic NTN)")),
            display.findings
        )
        // Unknown values are left out; the one real value stays, as data
        assertEquals(listOf(MatchedPatternItem("Connection type", "GENERIC_NTN")), display.technical)
        display.findings.forEach {
            assertFalse(it.display, it.display.contains("|") || it.display.contains("technical", ignoreCase = true))
        }
    }

    @Test
    fun `bare key value dump from the satellite monitor is all technical`() {
        val display = matchedPatternsDisplay("satelliteNetwork: Unknown, connectionType: GENERIC_NTN, provider: UNKNOWN")
        assertTrue(display.findings.isEmpty())
        assertEquals(listOf(MatchedPatternItem("Connection type", "GENERIC_NTN")), display.technical)
    }

    @Test
    fun `plain findings carry no invented label and labelled ones keep theirs`() {
        val raw = """["Tile Bluetooth tracker detected","Following: Detected at 3 distinct locations","Manufacturer: Unknown","Note: Joke SSIDs like 'FBI Van' are filtered out"]"""
        val display = matchedPatternsDisplay(raw)
        assertEquals(
            listOf(
                "Tile Bluetooth tracker detected",
                "Following: Detected at 3 distinct locations",
                "Note: Joke SSIDs like 'FBI Van' are filtered out"
            ),
            display.findings.map { it.display }
        )
        assertTrue(display.technical.isEmpty())
    }

    @Test
    fun `machine tags get readable labels`() {
        val display = matchedPatternsDisplay("""["MAC_PREFIX:AA:BB:CC","SSID_REGEX:(?i)^cam.*","SDM:IMSI_DISCLOSURE","[TEST_MODE]"]""")
        assertEquals(
            listOf("MAC OUI: AA:BB:CC", "SSID: (?i)^cam.*", "Modem report: IMSI disclosure", "[test mode]"),
            display.findings.map { it.display }
        )
    }

    @Test
    fun `an address or a time is not mistaken for a label`() {
        val display = matchedPatternsDisplay("AA:BB:CC:DD:EE:FF seen before; Seen at 14:37 near home")
        assertEquals(listOf("AA:BB:CC:DD:EE:FF seen before", "Seen at 14:37 near home"), display.findings.map { it.display })
    }

    @Test
    fun `cellular factors stay sentences and constants read as words`() {
        val display = matchedPatternsDisplay(
            "Modem reported IMSI sent unencrypted in ATTACH_REQUEST, Network 310260, 3 IMSI disclosures in a short period"
        )
        assertEquals(
            listOf(
                "Modem reported IMSI sent unencrypted in attach request",
                "Network 310260",
                "3 IMSI disclosures in a short period"
            ),
            display.findings.map { it.display }
        )
    }

    @Test
    fun `duplicates collapse and nothing gives an empty display`() {
        assertEquals(1, matchedPatternsDisplay("""["Seen once","Seen once"]""").findings.size)
        assertTrue(matchedPatternsDisplay(null).isEmpty)
        assertTrue(matchedPatternsDisplay("Manufacturer: Unknown").isEmpty)
    }

    @Test
    fun `keys are humanised`() {
        assertEquals("Satellite network", humanizeKey("satelliteNetwork"))
        assertEquals("MAC prefix", humanizeKey("MAC_PREFIX"))
        assertEquals("Cell ID", humanizeKey("cellId"))
    }
}
