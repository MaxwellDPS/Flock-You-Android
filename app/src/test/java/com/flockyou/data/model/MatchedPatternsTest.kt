package com.flockyou.data.model

import com.flockyou.data.repository.DetectionUpsertPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchedPatternsTest {

    @Test
    fun `json array element with a comma stays one pattern`() {
        // Shape written by BleTrackerAnalysis via buildMatchedPatternsJson
        val raw = "[\"Strong consistent signal (-48dBm, low variance) - likely in your possession\",\"Seen 3 times\"]"
        assertEquals(
            listOf("Strong consistent signal (-48dBm, low variance) - likely in your possession", "Seen 3 times"),
            MatchedPatterns.parse(raw)
        )
    }

    @Test
    fun `free text from subsystem monitors splits outside parentheses only`() {
        // Shape of contributingFactors.joinToString(", ")
        val raw = "Modem reported IMSI sent unencrypted in ATTACH_REQUEST, Network 00101, Signal (weak, variable)"
        assertEquals(
            listOf("Modem reported IMSI sent unencrypted in ATTACH_REQUEST", "Network 00101", "Signal (weak, variable)"),
            MatchedPatterns.parse(raw)
        )
        assertEquals(listOf("a", "b", "c"), MatchedPatterns.parse("a; b | c"))
        assertEquals(listOf("one", "two"), MatchedPatterns.parse("one\ntwo"))
    }

    @Test
    fun `bracket lists, escapes and empties`() {
        assertEquals(listOf("TEST_MODE", "EVIL_TWIN"), MatchedPatterns.parse("[TEST_MODE,EVIL_TWIN]"))
        assertEquals(listOf("[TEST_MODE] Flock Safety camera"), MatchedPatterns.parse("[TEST_MODE] Flock Safety camera"))
        assertEquals(listOf("say \"hi\", ok"), MatchedPatterns.parse("[\"say \\\"hi\\\", ok\"]"))
        assertEquals(emptyList<String>(), MatchedPatterns.parse(null))
        assertEquals(emptyList<String>(), MatchedPatterns.parse("[]"))
        assertEquals(emptyList<String>(), MatchedPatterns.parse("  "))
    }

    @Test
    fun `toJson round trips`() {
        val items = listOf("a, b", "quote \" here", "back\\slash")
        assertEquals(items, MatchedPatterns.parse(MatchedPatterns.toJson(items)))
    }

    @Test
    fun `newer line of the same kind replaces the older one`() {
        val stored = MatchedPatterns.toJson(listOf("Tile tracker", "Detected at 3 distinct locations", "Present for extended period"))
        val incoming = MatchedPatterns.toJson(listOf("Detected at 5 distinct locations", "Present for 31 minutes"))
        assertEquals(
            listOf("Tile tracker", "Detected at 5 distinct locations", "Present for 31 minutes"),
            MatchedPatterns.parse(MatchedPatterns.merge(stored, incoming))
        )
        // Label: value lines are keyed by the label
        assertEquals(
            listOf("Signal difference: 12dBm"),
            MatchedPatterns.parse(MatchedPatterns.merge("[\"Signal difference: 88dBm\"]", "[\"Signal difference: 12dBm\"]"))
        )
        // The replacement keeps the stored line's position
        assertEquals(
            listOf("Detected at 5 distinct locations", "Tile tracker", "New line"),
            MatchedPatterns.parse(MatchedPatterns.merge(
                "[\"Detected at 3 distinct locations\",\"Tile tracker\"]",
                "[\"New line\",\"Detected at 5 distinct locations\"]"
            ))
        )
    }

    @Test
    fun `merge keeps the test marker first so test data stays test data`() {
        val merged = MatchedPatterns.merge("[TEST_MODE,EVIL_TWIN]", "[TEST_MODE,EVIL_TWIN,Signal difference: 4dBm]")
        assertTrue(DetectionUpsertPolicy.isTestModePatterns(merged))
        val replay = MatchedPatterns.merge("[\"[TEST_MODE,REPLAY]\",\"Seen 1 time\"]", "[\"[TEST_MODE,REPLAY]\",\"Seen 2 times\"]")
        assertTrue(DetectionUpsertPolicy.isTestModePatterns(replay))
        assertEquals(listOf("[TEST_MODE,REPLAY]", "Seen 2 times"), MatchedPatterns.parse(replay))
        // A real row never gains a marker
        assertFalse(DetectionUpsertPolicy.isTestModePatterns(MatchedPatterns.merge("[\"a\"]", "[\"b\"]")))
    }
}
