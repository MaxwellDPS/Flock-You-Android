package com.flockyou.scanner.esp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EspFramingTest {

    private fun decodeAll(bytes: ByteArray, decoder: EspPacketDecoder = EspPacketDecoder()): List<EspPacket> {
        val out = ArrayList<EspPacket>()
        decoder.feed(bytes, bytes.size) { out += it }
        return out
    }

    @Test
    fun `crc matches the published check value`() {
        assertEquals(0x29B1, EspFraming.crc16("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `cobs encodes the standard examples`() {
        assertArrayEquals(byteArrayOf(1, 1), EspFraming.cobsEncode(byteArrayOf(0)))
        assertArrayEquals(byteArrayOf(1, 1, 1), EspFraming.cobsEncode(byteArrayOf(0, 0)))
        assertArrayEquals(byteArrayOf(3, 0x11, 0x22, 2, 0x33), EspFraming.cobsEncode(byteArrayOf(0x11, 0x22, 0, 0x33)))
        assertArrayEquals(byteArrayOf(5, 0x11, 0x22, 0x33, 0x44), EspFraming.cobsEncode(byteArrayOf(0x11, 0x22, 0x33, 0x44)))
    }

    @Test
    fun `cobs round trips every length around the 254 byte block boundary`() {
        for (length in listOf(0, 1, 2, 253, 254, 255, 256, 507, 508, 509, 1027)) {
            for (fill in listOf<(Int) -> Byte>({ 1 }, { 0 }, { (it % 251 + 1).toByte() }, { (it % 7).toByte() })) {
                val data = ByteArray(length) { fill(it) }
                val encoded = EspFraming.cobsEncode(data)
                assertEquals("no zero in encoded output", -1, encoded.indexOf(0))
                assertArrayEquals("length $length", data, EspFraming.cobsDecode(encoded))
            }
        }
    }

    @Test
    fun `malformed cobs is rejected`() {
        assertNull(EspFraming.cobsDecode(byteArrayOf(5, 1, 2)))
        assertNull(EspFraming.cobsDecode(byteArrayOf(2, 1, 0, 1)))
    }

    @Test
    fun `packets round trip, also when the stream arrives in pieces`() {
        val a = EspFraming.encode(EspProtocol.PING)
        val b = EspFraming.encode(EspProtocol.WIFI_FRAME, ByteArray(600) { (it % 3).toByte() })
        val stream = a + b + a
        val decoder = EspPacketDecoder()
        val out = ArrayList<EspPacket>()
        for (byte in stream) decoder.feed(byteArrayOf(byte), 1) { out += it }
        assertEquals(listOf(EspProtocol.PING, EspProtocol.WIFI_FRAME, EspProtocol.PING), out.map { it.type })
        assertEquals(600, out[1].payload.size)
        assertEquals(0L, decoder.rejected)
    }

    @Test
    fun `a corrupted packet is dropped and the next one still decodes`() {
        val good = EspFraming.encode(EspProtocol.STATS, ByteArray(30) { 7 })
        val bad = good.copyOf().also { it[3] = (it[3] + 1).toByte().let { b -> if (b.toInt() == 0) 5 else b } }
        val decoder = EspPacketDecoder()
        val out = decodeAll(byteArrayOf(9, 9, 9) + bad + good, decoder)
        assertEquals(1, out.size)
        assertEquals(EspProtocol.STATS, out[0].type)
        assertEquals(1L, decoder.rejected)
    }

    @Test
    fun `garbage without a terminator cannot grow the buffer and the stream recovers`() {
        val decoder = EspPacketDecoder()
        val junk = ByteArray(10_000) { 0x55 }
        assertEquals(0, decodeAll(junk, decoder).size)
        val out = decodeAll(byteArrayOf(0) + EspFraming.encode(EspProtocol.PING), decoder)
        assertEquals(listOf(EspProtocol.PING), out.map { it.type })
        assertEquals(1L, decoder.rejected)
    }

    @Test
    fun `largest payload fits`() {
        val out = decodeAll(EspFraming.encode(EspProtocol.LOG, ByteArray(EspFraming.MAX_PAYLOAD) { 0 }))
        assertEquals(EspFraming.MAX_PAYLOAD, out.single().payload.size)
    }
}
