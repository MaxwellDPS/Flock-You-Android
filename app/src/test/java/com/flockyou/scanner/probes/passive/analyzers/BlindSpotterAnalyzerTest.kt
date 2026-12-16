package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.activity
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.decoded
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.scanResult
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.unrelated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlindSpotterAnalyzerTest {

    private val gap = BlindSpotterAnalyzer.TRIP_GAP_MS

    private fun sensor(text: String, frequency: Long = 345_000_000L, name: String = "Honeywell") =
        decoded(text, name = name, frequency = frequency, rssi = -55)

    @Test
    fun `counts trips per sensor and shows the time since the previous trip`() {
        val analyzer = BlindSpotterAnalyzer()
        val first = analyzer.onMessage(sensor("Honeywell\nSn:0x0A1B2C Ch:1"), 10_000).single()
        assertEquals("blind_spotter", first.probeId)
        assertEquals("Honeywell sensor Sn A1B2C", first.title)
        assertEquals("first transmission heard", first.detail)
        assertEquals(345_000_000L, first.frequencyHz)
        assertEquals(-55, first.rssi)

        val second = analyzer.onMessage(sensor("Honeywell\nSn:0x0A1B2C Ch:1"), 52_000).single()
        assertEquals("transmission 2, previous one 42 s earlier", second.detail)
        assertEquals(first.identifier, second.identifier)

        val third = analyzer.onMessage(sensor("Honeywell\nSn:0x0A1B2C Ch:1"), 52_000 + 185_000).single()
        assertEquals("transmission 3, previous one 3 min 05 s earlier", third.detail)

        // another sensor has its own counter
        val other = analyzer.onMessage(sensor("Honeywell\nSn:0x0A1B2D Ch:1"), 52_001).single()
        assertEquals("first transmission heard", other.detail)
        assertNotEquals(first.identifier, other.identifier)
    }

    @Test
    fun `repeated frames of one transmission are one trip`() {
        val analyzer = BlindSpotterAnalyzer()
        val frame = sensor("Honeywell\nSn:AA01")
        assertEquals(1, analyzer.onMessage(frame, 0).size)
        // each repeat extends the trip: the gap is measured from the last frame
        assertTrue(analyzer.onMessage(frame, gap - 1).isEmpty())
        assertTrue(analyzer.onMessage(frame, 2 * gap - 2).isEmpty())
        assertTrue(analyzer.onMessage(frame, 3 * gap - 3).isEmpty())
        val next = analyzer.onMessage(frame, 4 * gap - 3).single()
        // the time is from the start of the previous trip
        assertEquals("transmission 2, previous one 12 s earlier", next.detail)
    }

    @Test
    fun `identifier prefers serial then id then key and falls back to a checksum`() {
        val analyzer = BlindSpotterAnalyzer()
        assertEquals("X sensor Sn 22", analyzer.onMessage(sensor("X\nKey:0x11 Id:33\nSn:0022", name = "X"), 0).single().title)
        assertEquals("X sensor Id 33", analyzer.onMessage(sensor("X\nKey:0x11\nID: 33", name = "X"), 0).single().title)
        assertEquals("X sensor Key 11F", analyzer.onMessage(sensor("X\nkey = 0x0000011f\nYek:0xF88", name = "X"), 0).single().title)
        // "Yek" and "Btn" are not identifiers; neither is a word that merely ends in "id"
        val hashed = analyzer.onMessage(sensor("X\nYek:0xF88 Btn:2 Valid:1", name = "X"), 0).single()
        assertTrue(hashed.title, Regex("X sensor # [0-9A-F]{8}").matches(hashed.title))
        assertTrue(hashed.detail, hashed.detail.contains("identified by a checksum of its text"))
        // same text, same checksum: counted as the same sensor
        val again = analyzer.onMessage(sensor("X\nYek:0xF88 Btn:2 Valid:1", name = "X"), 10 * gap).single()
        assertEquals(hashed.identifier, again.identifier)
        assertTrue(again.detail, again.detail.startsWith("transmission 2"))
        // other text, other entry
        val different = analyzer.onMessage(sensor("X\nYek:0xF89 Btn:2 Valid:1", name = "X"), 0).single()
        assertNotEquals(hashed.identifier, different.identifier)
        // empty text still gives an entry
        assertEquals(1, analyzer.onMessage(sensor("", name = "X"), 0).size)
    }

    @Test
    fun `same serial under another protocol is another sensor`() {
        val analyzer = BlindSpotterAnalyzer()
        val a = analyzer.onMessage(sensor("A\nSn:1", name = "A"), 0).single()
        val b = analyzer.onMessage(sensor("B\nSn:1", name = "B"), 0).single()
        assertNotEquals(a.identifier, b.identifier)
    }

    @Test
    fun `only the profile frequencies count`() {
        val analyzer = BlindSpotterAnalyzer()
        for (frequency in BlindSpotterAnalyzer.PROFILE_FREQUENCIES_HZ) {
            assertEquals(1, analyzer.onMessage(sensor("S\nSn:$frequency", frequency = frequency), 0).size)
        }
        val edge = 433_920_000L + BlindSpotterAnalyzer.FREQUENCY_TOLERANCE_HZ
        assertEquals(1, analyzer.onMessage(sensor("S\nSn:E1", frequency = edge), 0).size)
        assertTrue(analyzer.onMessage(sensor("S\nSn:E2", frequency = edge + 1), 0).isEmpty())
        assertTrue(analyzer.onMessage(sensor("S\nSn:E3", frequency = 868_350_000L), 0).isEmpty())
        assertTrue(analyzer.onMessage(sensor("S\nSn:E4", frequency = 0), 0).isEmpty())
        // scan results are filtered the same way
        assertTrue(analyzer.onMessage(scanResult("Princeton", frequency = 868_350_000L), 0).isEmpty())
        assertTrue(analyzer.onMessage(unrelated[0], 1).isEmpty())

        // an empty list switches the filter off
        val open = BlindSpotterAnalyzer(profileFrequenciesHz = emptyList())
        assertEquals(1, open.onMessage(sensor("S\nSn:E3", frequency = 868_350_000L), 0).size)
    }

    @Test
    fun `scan result followed by its decoded text is one transmission with the id`() {
        val analyzer = BlindSpotterAnalyzer()
        assertTrue(analyzer.onMessage(scanResult("Honeywell", frequency = 345_000_000L), 1_000).isEmpty())
        val hits = analyzer.onMessage(sensor("Honeywell\nSn:AA01"), 1_010)
        assertEquals(listOf("Honeywell sensor Sn AA01"), hits.map { it.title })
        // nothing is left over to be flushed later
        assertTrue(analyzer.onMessage(unrelated[0], 1_020).isEmpty())
    }

    @Test
    fun `scan result without decoded text is counted without an id when the next message arrives`() {
        val analyzer = BlindSpotterAnalyzer()
        assertTrue(analyzer.onMessage(scanResult("Princeton", frequency = 433_920_000L, rssi = -48), 1_000).isEmpty())
        val hit = analyzer.onMessage(unrelated[0], 1_700).single()
        assertEquals("Princeton transmission, sender not identified", hit.title)
        assertEquals(1_000L, hit.timestampMs)
        assertEquals(433_920_000L, hit.frequencyHz)
        assertEquals(-48, hit.rssi)
        assertEquals("princeton@433920000", hit.identifier)
        assertTrue(hit.detail, hit.detail.startsWith("first transmission heard"))
        assertTrue(hit.detail, hit.detail.contains("counted together"))

        // repeats within the gap are the same trip; a later one is trip 2, listed on the next message
        assertTrue(analyzer.onMessage(scanResult("Princeton"), 1_800).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("Princeton"), 2_000).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("Princeton"), 31_000).isEmpty())
        val second = analyzer.onMessage(scanResult("Princeton"), 31_200).single()
        assertEquals(31_000L, second.timestampMs)
        assertTrue(second.detail, second.detail.startsWith("transmission 2, previous one 30 s earlier"))
        // same protocol on another profile frequency is counted apart
        analyzer.onMessage(scanResult("Princeton", frequency = 315_000_000L), 60_000)
        val elsewhere = analyzer.onMessage(unrelated[1], 60_001).single()
        assertEquals("princeton@315000000", elsewhere.identifier)
    }

    @Test
    fun `decoded text of another frame does not swallow a held scan result`() {
        val analyzer = BlindSpotterAnalyzer()
        analyzer.onMessage(scanResult("Princeton", frequency = 433_920_000L), 1_000)
        // other protocol
        val hits = analyzer.onMessage(sensor("Honeywell\nSn:AA01", frequency = 433_920_000L), 1_010)
        assertEquals(
            listOf("Princeton transmission, sender not identified", "Honeywell sensor Sn AA01"),
            hits.map { it.title }
        )
        // same protocol, other frequency
        analyzer.onMessage(scanResult("Honeywell", frequency = 345_000_000L), 20_000)
        assertEquals(2, analyzer.onMessage(sensor("Honeywell\nSn:AA02", frequency = 319_500_000L), 20_010).size)
        // same protocol and frequency, but too late to be the same frame
        analyzer.onMessage(scanResult("Honeywell", frequency = 345_000_000L), 40_000)
        val late = analyzer.onMessage(sensor("Honeywell\nSn:AA03"), 40_001 + BlindSpotterAnalyzer.PAIR_WINDOW_MS)
        assertEquals(2, late.size)
    }

    @Test
    fun `ignores activity windows and forgets on reset`() {
        val analyzer = BlindSpotterAnalyzer()
        assertTrue(analyzer.onMessage(activity(SubGhzProbeType.BLIND_SPOTTER, 345_000_000L, bursts = 3), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }

        analyzer.onMessage(sensor("Honeywell\nSn:AA01"), 0)
        analyzer.onMessage(scanResult("Princeton"), 1)
        analyzer.reset()
        // the held scan result is gone, and the sensor counts from one again
        assertTrue(analyzer.onMessage(unrelated[0], 2).isEmpty())
        assertEquals("first transmission heard", analyzer.onMessage(sensor("Honeywell\nSn:AA01"), 3).single().detail)
    }
}
