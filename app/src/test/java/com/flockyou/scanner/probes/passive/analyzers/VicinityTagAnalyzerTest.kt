package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperIrScanResult
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperNfcDetection
import com.flockyou.scanner.flipper.FlipperNfcScanResult
import com.flockyou.scanner.flipper.NfcType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VicinityTagAnalyzerTest {

    private val analyzer = VicinityTagAnalyzer()
    private val gap = VicinityTagAnalyzer.ABSENCE_GAP_MS

    private fun tag(last: Int, type: NfcType = NfcType.TYPE_V, length: Int = 8): FlipperNfcDetection {
        val uid = ByteArray(10)
        byteArrayOf(0xE0.toByte(), 0x04, 0x01, 0x00, 0x12, 0x34, (last shr 8).toByte(), last.toByte()).copyInto(uid)
        return FlipperNfcDetection(uid, length, type, 0, ByteArray(2), "ISO15693")
    }

    private fun nfc(vararg tags: FlipperNfcDetection) =
        FlipperMessage.NfcScanResult(FlipperNfcScanResult(0, tags.toList()))

    @Test
    fun `a new NFC-V tag is one hit with its UID`() {
        val hit = analyzer.onMessage(nfc(tag(1)), 500).single()
        assertEquals("vicinity_tracker", hit.probeId)
        assertEquals(500, hit.timestampMs)
        assertEquals("E0:04:01:00:12:34:00:01", hit.identifier)
        assertTrue(hit.title.contains("E0:04:01:00:12:34:00:01"))
        assertTrue(hit.detail.contains("First sighting"))
        assertTrue(hit.detail.contains("few centimetres"))
    }

    @Test
    fun `a tag that stays in the field is not repeated`() {
        analyzer.onMessage(nfc(tag(1)), 0)
        var t = 0L
        repeat(50) {
            t += gap - 1
            assertTrue(analyzer.onMessage(nfc(tag(1)), t).isEmpty())
        }
    }

    @Test
    fun `a tag that left and came back is a new sighting with the count`() {
        analyzer.onMessage(nfc(tag(1)), 0)
        val second = analyzer.onMessage(nfc(tag(1)), gap).single()
        assertTrue(second.detail.contains("Report 2"))
        // The firmware repeats a tag that stays in the field: never called a new sighting
        assertTrue(second.detail.contains("still in the field"))
        assertFalse(second.detail.contains("Sighting"))
        assertTrue(analyzer.onMessage(nfc(tag(1)), gap + 100).isEmpty())
        val third = analyzer.onMessage(nfc(tag(1)), 3 * gap).single()
        assertTrue(third.detail.contains("Report 3"))
    }

    @Test
    fun `distinct UIDs are distinct hits, also in one message`() {
        val hits = analyzer.onMessage(nfc(tag(1), tag(2), tag(1)), 0)
        assertEquals(listOf("E0:04:01:00:12:34:00:01", "E0:04:01:00:12:34:00:02"), hits.map { it.identifier })
    }

    @Test
    fun `other NFC types and other messages are ignored`() {
        assertTrue(analyzer.onMessage(nfc(tag(1, NfcType.TYPE_A), tag(2, NfcType.TYPE_B), tag(3, NfcType.TYPE_F), tag(4, NfcType.UNKNOWN)), 0).isEmpty())
        assertTrue(analyzer.onMessage(FlipperMessage.IrScanResult(FlipperIrScanResult(0, emptyList())), 0).isEmpty())
        assertTrue(analyzer.onMessage(nfc(), 0).isEmpty())
    }

    @Test
    fun `a UID length beyond the buffer is malformed and ignored`() {
        assertTrue(analyzer.onMessage(nfc(tag(1, length = 11)), 0).isEmpty())
        assertTrue(analyzer.onMessage(nfc(tag(1, length = 200)), 0).isEmpty())
    }

    @Test
    fun `an NFC-V entry without UID is one anonymous tag`() {
        val hit = analyzer.onMessage(nfc(tag(1, length = 0)), 0).single()
        assertNull(hit.identifier)
        assertTrue(hit.title.contains("no UID"))
        assertTrue(analyzer.onMessage(nfc(tag(2, length = 0)), 100).isEmpty())
    }

    @Test
    fun `the tag memory is bounded and forgets the oldest`() {
        for (i in 0 until VicinityTagAnalyzer.MAX_TAGS) analyzer.onMessage(nfc(tag(i)), i.toLong())
        // One more evicts tag 0, the one not seen for longest
        assertEquals(1, analyzer.onMessage(nfc(tag(VicinityTagAnalyzer.MAX_TAGS)), 1_000).size)
        val back = analyzer.onMessage(nfc(tag(0)), 1_001).single()
        assertTrue(back.detail.contains("First sighting"))
    }

    @Test
    fun `reset forgets the tags`() {
        analyzer.onMessage(nfc(tag(1)), 0)
        analyzer.reset()
        assertTrue(analyzer.onMessage(nfc(tag(1)), 1).single().detail.contains("First sighting"))
    }
}
