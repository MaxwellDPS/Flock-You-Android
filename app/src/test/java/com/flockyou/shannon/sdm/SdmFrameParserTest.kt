package com.flockyou.shannon.sdm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SDM framing, record unwrapping and session commands, checked against the packet builder
 * and the test vectors of SCAT (https://github.com/fgsect/scat): sdmcmd.py
 * `generate_sdm_packet`, tests/test_sdmcommonparser.py.
 */
class SdmFrameParserTest {

    private val parser = SdmFrameParser()

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun packet(group: Int, command: Int, payload: ByteArray) =
        SdmCommands.packet(group, command, payload)

    private fun lteNas(direction: Int, pdu: ByteArray): ByteArray {
        val header = byteArrayOf(direction.toByte(), pdu.size.toByte(), (pdu.size ushr 8).toByte(), 0)
        return packet(SdmFrameParser.GROUP_LTE, SdmFrameParser.LTE_NAS_EMM_MESSAGE, header + pdu)
    }

    // ==================== Framing ====================

    @Test
    fun `packet layout matches SCAT generate_sdm_packet`() {
        // generate_sdm_packet(0xa0, 0x00, 0x00, b'AAAA'): pkt_len = 2+3+4+4+2 = 15, header
        // struct '<HBHHBBBL' = (18, 0, 15, 0, 0xa0, 0, 0, 0)
        val expected = hex("7f" + "1200" + "00" + "0f00" + "0000" + "a0" + "00" + "00" + "00000000" + "41414141" + "7e")
        assertArrayEquals(expected, packet(0x00, 0x00, hex("41414141")))
    }

    @Test
    fun `single frame is decoded`() {
        val frames = parser.feed(packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("0003000007555501")))
        assertEquals(1, frames.size)
        assertEquals(SdmFrameParser.GROUP_LTE, frames[0].group)
        assertEquals(0x5A, frames[0].command)
        assertEquals(0, frames[0].radioId)
        assertArrayEquals(hex("0003000007555501"), frames[0].payload)
        assertEquals(1L, parser.framesDecoded)
        assertEquals(0L, parser.framesCorrupt)
    }

    @Test
    fun `payload containing marker bytes is not split`() {
        val payload = hex("7f7e7d5e7f7e")
        val frames = parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x00, payload))
        assertEquals(1, frames.size)
        assertArrayEquals(payload, frames[0].payload)
    }

    @Test
    fun `frames refused by the header hook are counted but not returned`() {
        val parser = SdmFrameParser()
        val seen = mutableListOf<Pair<Int, Int>>()
        val stream = packet(0x05, 0x90, ByteArray(700) { 0x7F }) +
            packet(0x02, 0x5A, hex("0102")) +
            packet(0x01, 0xF2, ByteArray(300))
        // Fed in two pieces, split inside the first (skipped) frame
        val hook = { g: Int, c: Int -> seen.add(g to c); SdmFrame.isSignaling(g, c) }
        val frames = parser.feed(stream, 0, 100, hook) + parser.feed(stream, 100, stream.size - 100, hook)

        assertEquals(listOf(0x05 to 0x90, 0x02 to 0x5A, 0x01 to 0xF2), seen)
        assertEquals(1, frames.size)
        assertEquals(0x5A, frames[0].command)
        assertArrayEquals(hex("0102"), frames[0].payload)
        assertEquals(3L, parser.framesDecoded)
        assertEquals(0L, parser.framesCorrupt)
    }

    @Test
    fun `frame with empty payload is decoded`() {
        val frames = parser.feed(packet(SdmFrameParser.GROUP_CONTROL, 0x01, ByteArray(0)))
        assertEquals(1, frames.size)
        assertEquals(0, frames[0].payload.size)
    }

    @Test
    fun `back to back frames are all decoded`() {
        val a = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("01"))
        val b = packet(SdmFrameParser.GROUP_COMMON, 0x09, hex("0203"))
        val frames = parser.feed(a + b + a)
        assertEquals(listOf(0x5A, 0x09, 0x5A), frames.map { it.command })
    }

    @Test
    fun `frame split across reads is reassembled`() {
        val full = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("000300000755017f7e"))
        for (cut in 1 until full.size) {
            val p = SdmFrameParser()
            val first = p.feed(full, 0, cut)
            val second = p.feed(full, cut, full.size - cut)
            assertEquals("cut at $cut", 1, first.size + second.size)
        }
    }

    @Test
    fun `byte by byte feed decodes the frame`() {
        val full = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("0102030405"))
        val frames = full.flatMap { parser.feed(byteArrayOf(it)) }
        assertEquals(1, frames.size)
    }

    @Test
    fun `garbage before a frame is skipped`() {
        val frames = parser.feed(hex("00ff7f0102037e7f") + packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("aa")))
        assertEquals(1, frames.size)
        assertArrayEquals(hex("aa"), frames[0].payload)
        assertTrue(parser.framesCorrupt >= 1)
    }

    @Test
    fun `frame with wrong end marker is dropped and parsing resumes`() {
        val bad = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("aabb"))
        bad[bad.size - 1] = 0x00
        val frames = parser.feed(bad + packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("cc")))
        assertEquals(1, frames.size)
        assertArrayEquals(hex("cc"), frames[0].payload)
    }

    @Test
    fun `frame with mismatched lengths is dropped`() {
        val bad = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("aabb"))
        bad[4] = (bad[4] + 1).toByte() // length2
        assertTrue(parser.feed(bad).isEmpty())
    }

    @Test
    fun `frame with unexpected IPC type is not delivered`() {
        val bad = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("aabb"))
        bad[8] = 0x55
        assertTrue(parser.feed(bad).isEmpty())
    }

    @Test
    fun `radio index is taken from the top bits of the group octet`() {
        // SCAT parse_sdm_header: raw 0 -> 0, 1 -> 0, 2 -> 1
        val second = packet((2 shl 5) or SdmFrameParser.GROUP_LTE, 0x5A, hex("aa"))
        val frame = parser.feed(second).single()
        assertEquals(SdmFrameParser.GROUP_LTE, frame.group)
        assertEquals(1, frame.radioId)
        assertTrue(frame.isSignalingFrame)
    }

    @Test
    fun `timestamp is read as unsigned 32 bit`() {
        val p = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("aa"))
        p[11] = 0xFF.toByte(); p[12] = 0xFF.toByte(); p[13] = 0xFF.toByte(); p[14] = 0xFF.toByte()
        assertEquals(0xFFFFFFFFL, parser.feed(p).single().timestamp)
    }

    @Test
    fun `reset discards a partial frame`() {
        val full = packet(SdmFrameParser.GROUP_LTE, 0x5A, hex("aabbcc"))
        parser.feed(full, 0, 10)
        parser.reset()
        assertTrue(parser.feed(full, 10, full.size - 10).isEmpty())
        assertEquals(1, parser.feed(full).size)
    }

    @Test
    fun `only signalling records are flagged as signalling`() {
        fun frame(group: Int, command: Int) = parser.feed(packet(group, command, hex("00"))).single()
        assertTrue(frame(SdmFrameParser.GROUP_LTE, 0x5A).isSignalingFrame)
        assertTrue(frame(SdmFrameParser.GROUP_COMMON, 0x03).isSignalingFrame)
        assertTrue(frame(SdmFrameParser.GROUP_COMMON, 0x06).isSignalingFrame)
        assertTrue(frame(SdmFrameParser.GROUP_COMMON, 0x09).isSignalingFrame)
        assertFalse(frame(SdmFrameParser.GROUP_LTE, 0x5F).isSignalingFrame) // ESM
        assertTrue(frame(SdmFrameParser.GROUP_LTE, 0x52).isSignalingFrame) // RRC OTA
        assertFalse(frame(SdmFrameParser.GROUP_LTE, 0x54).isSignalingFrame) // chunked RRC: never seen on the 5400
        assertFalse(frame(SdmFrameParser.GROUP_COMMON, 0x00).isSignalingFrame)
        assertFalse(frame(SdmFrameParser.GROUP_CONTROL, 0x01).isSignalingFrame)
    }

    // ==================== Record unwrapping ====================

    @Test
    fun `SCAT 5G NAS vector - uplink Identity response`() {
        val payload = hex("013a00005c7e005c00350162f220f1ff010a9bcaad7bb82d608ab0038dd8b4b739b313b8971311efc6107487d798a30e774304b22ea59c58014a6a040d27c0")
        val frame = parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x09, payload)).single()
        val msg = SdmSignalingExtractor().extract(frame)!!
        assertEquals(NasPduLocator.Layout.FIVEG_MM, msg.layout)
        assertFalse(msg.isDownlink)
        assertArrayEquals(payload.copyOfRange(5, payload.size), msg.pdu)
        assertNull(NasMessageParser().parse(frame))
    }

    @Test
    fun `SCAT 5G NAS vector - downlink Registration reject`() {
        val frame = parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x09, hex("00070000447e00441b16012c"))).single()
        val msg = SdmSignalingExtractor().extract(frame)!!
        assertTrue(msg.isDownlink)
        assertArrayEquals(hex("7e00441b16012c"), msg.pdu)

        val event = NasMessageParser().parse(frame)
        assertTrue(event is NasSignalingEvent.RegistrationReject)
        assertEquals(0x1B, (event as NasSignalingEvent.RegistrationReject).causeCode)
    }

    @Test
    fun `SCAT common signalling vector - uplink layer 3 message`() {
        val payload = hex("01ff0225000512015abc10a19d3a136b8240e4b9795537c82010d2fea6dac1e87fff23883f052940131d")
        val frame = parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x03, payload)).single()
        val msg = SdmSignalingExtractor().extract(frame)!!
        assertEquals(NasPduLocator.Layout.GSM_MM, msg.layout)
        // SCAT: direction 1 = uplink, 2 = downlink. This record carries direction 2 with an
        // MM Authentication request (05 12): network to mobile.
        assertTrue(msg.isDownlink)
        assertArrayEquals(payload.copyOfRange(5, payload.size), msg.pdu)
    }

    @Test
    fun `LTE NAS record with IMSI identity request is decoded end to end`() {
        val frame = parser.feed(lteNas(direction = 0, pdu = hex("075501"))).single()
        val event = NasMessageParser().parse(frame)
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        assertEquals(IdentityType.IMSI, (event as NasSignalingEvent.IdentityRequest).identityType)
        assertEquals(AuthType.LTE, event.authType)
    }

    @Test
    fun `LTE NAS record sent uplink is ignored`() {
        val frame = parser.feed(lteNas(direction = 1, pdu = hex("075501"))).single()
        assertNull(NasMessageParser().parse(frame))
    }

    @Test
    fun `LTE NAS record with wrong inner length is rejected`() {
        val p = hex("00090000075501")
        val frame = parser.feed(packet(SdmFrameParser.GROUP_LTE, 0x5A, p)).single()
        assertNull(SdmSignalingExtractor().extract(frame))
    }

    @Test
    fun `GSM RR ciphering mode command without ciphering is a null cipher`() {
        // type 0x20 (GSM RR), subtype, direction 2 (DL), length, then 06 35 <cipher mode setting>
        val frame = parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x03, hex("2000020300063500"))).single()
        val event = NasMessageParser().parse(frame)
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        assertEquals(CipherAlgorithm.A5_0, (event as NasSignalingEvent.SecurityModeCommand).cipherAlgorithm)
    }

    @Test
    fun `SIP and UMTS RRC records are not unwrapped`() {
        val extractor = SdmSignalingExtractor()
        for (type in listOf("40", "30", "21")) {
            val frame = parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x03, hex(type + "0002030005180100"))).single()
            assertNull(extractor.extract(frame))
        }
    }

    @Test
    fun `chunked signalling is reassembled in order`() {
        val extractor = SdmSignalingExtractor()
        // total_chunks, num_chunk, msgid, type 0x01, subtype, direction 2, length, chunk
        fun chunk(n: Int, body: String) =
            parser.feed(packet(SdmFrameParser.GROUP_COMMON, 0x06, hex("02" + "0$n" + "07" + "01" + "ff" + "02" + "0000" + body))).single()

        assertNull(extractor.extract(chunk(2, "01")))
        val msg = extractor.extract(chunk(1, "0518"))
        assertNotNull(msg)
        assertArrayEquals(hex("051801"), msg!!.pdu)
        assertTrue(msg.isDownlink)

        val event = NasMessageParser().parse(msg)
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        assertEquals(IdentityType.IMSI, (event as NasSignalingEvent.IdentityRequest).identityType)
    }

    @Test
    fun `too short records are ignored`() {
        val extractor = SdmSignalingExtractor()
        for ((group, command) in listOf(0x02 to 0x5A, 0x01 to 0x03, 0x01 to 0x06, 0x01 to 0x09)) {
            for (len in 0..5) {
                val frame = parser.feed(packet(group, command, ByteArray(len))).single()
                assertNull(extractor.extract(frame))
            }
        }
    }

    // ==================== Session commands ====================

    @Test
    fun `start sequence opens the way the vendor daemon does`() {
        // Octet for octet what an Exynos Modem 5400 is sent before it starts to answer
        val start = SdmCommands.startSequence()
        assertArrayEquals(hex("7f0a000007000000a000027e"), start[0])
        assertArrayEquals(hex("7f0f00000c000000a0000e00000000007e"), start[1])
        assertArrayEquals(hex("7f1200000f000000a0000000000000006f6f477e"), start[2])
        assertArrayEquals(hex("7f0f00000c000000a0000e00000000007e"), start[3])
        assertArrayEquals(hex("7f0e00000b000000a00056000000007e"), start[4])
        assertArrayEquals(hex("7f1000000d000000a000060000000005007e"), start[5])
    }

    @Test
    fun `item selection lists every item as a pair and is sent at full length`() {
        val selection = SdmCommands.selectItems(SdmCommands.COMMON_ITEMS, 0x03, 0x06, 0x09)
        assertEquals(1 + 512, selection.size)
        assertArrayEquals(
            hex("0a" + "0000" + "0100" + "0200" + "0301" + "0400" + "0500" + "0601" + "0800" + "0901" + "0a00"),
            selection.copyOf(21)
        )
        assertTrue(selection.drop(21).all { it == 0.toByte() })
        assertEquals(529, SdmCommands.packet(SdmFrameParser.GROUP_CONTROL, 0x10, selection).size)
        assertEquals(92, SdmCommands.LTE_ITEMS.size)
        assertEquals(52, SdmCommands.HSPA_ITEMS.size)
        assertEquals(19, SdmCommands.EDGE_ITEMS.size)
    }

    @Test
    fun `start sequence parses as valid frames and selects only signalling items`() {
        // The leading bare stop has no timestamp field, so it is shorter than a frame this
        // parser accepts; it is checked octet for octet in the test above.
        val packets = SdmCommands.startSequence().drop(1)
        val frames = packets.flatMap { parser.feed(it) }
        assertEquals(packets.size, frames.size)
        assertTrue(frames.all { it.group == SdmFrameParser.GROUP_CONTROL })

        // COMMON select (0x10): deselect all, then signalling (3), multi signalling (6), NR RRC (8), NR NAS (9)
        fun enabled(payload: ByteArray) =
            (0 until (payload[0].toInt() and 0xFF)).filter { payload[2 + it * 2].toInt() == 1 }
                .map { payload[1 + it * 2].toInt() and 0xFF }
        val common = frames.single { it.command == 0x10 }.payload
        assertEquals(listOf(0x03, 0x06, 0x08, 0x09), enabled(common))

        // LTE select (0x20): deselect all, then RRC messages (0x52) and EMM messages (0x5A) only
        assertEquals(listOf(0x52, 0x5A), enabled(frames.single { it.command == 0x20 }.payload))
        for (other in listOf(0x30, 0x40, 0x44)) {
            assertTrue(enabled(frames.single { it.command == other }.payload).isEmpty())
        }

        // TCP/IP dump (0x90) is switched off
        assertArrayEquals(hex("00000000"), frames.single { it.command == 0x90 }.payload)
    }

    @Test
    fun `stop sequence sends CONTROL_STOP`() {
        val frames = SdmCommands.stopSequence().flatMap { parser.feed(it) }
        assertEquals(0x90, frames.first().command)
        assertArrayEquals(hex("7f0a000007000000a000027e"), SdmCommands.stopSequence().last())
    }
}
