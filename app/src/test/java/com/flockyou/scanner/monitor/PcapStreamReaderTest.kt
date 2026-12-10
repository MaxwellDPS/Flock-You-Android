package com.flockyou.scanner.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException

class PcapStreamReaderTest {

    private val a = byteArrayOf(1, 2, 3)
    private val b = byteArrayOf(4, 5, 6, 7)

    private fun reader(bytes: ByteArray) = PcapStreamReader(ByteArrayInputStream(bytes))

    @Test
    fun `reads records in every header variant`() {
        for (bigEndian in listOf(false, true)) for (nanos in listOf(false, true)) {
            val r = reader(MonitorTestFrames.pcap(listOf(a, b), bigEndian, nanos))
            val first = r.next()!!
            assertArrayEquals(a, first.data)
            assertEquals(3, first.originalLength)
            // 0.5 s fraction in both the microsecond and the nanosecond form
            assertEquals(1_700_000_000L * 1_000_000L + 500_000L, first.timestampMicros)
            assertArrayEquals(b, r.next()!!.data)
            assertNull(r.next())
        }
    }

    @Test
    fun `rejects a stream that is not radiotap pcap`() {
        assertThrows(PcapFormatException::class.java) { reader(ByteArray(24) { 0x55 }).next() }
        // Ethernet link type
        assertThrows(PcapFormatException::class.java) {
            reader(MonitorTestFrames.pcap(listOf(a), linkType = 1)).next()
        }
    }

    @Test
    fun `a stream cut inside a record is an error, not a clean end`() {
        val bytes = MonitorTestFrames.pcap(listOf(a, b))
        val r = reader(bytes.copyOf(bytes.size - 2))
        r.next()
        assertThrows(EOFException::class.java) { r.next() }
    }

    @Test
    fun `an absurd record length stops the reader instead of allocating`() {
        val bytes = MonitorTestFrames.pcap(listOf(a))
        // captured length field of the first record: global header (24) + ts (8)
        bytes[32] = 0xFF.toByte(); bytes[33] = 0xFF.toByte(); bytes[34] = 0xFF.toByte(); bytes[35] = 0x7F
        assertThrows(PcapFormatException::class.java) { reader(bytes).next() }
    }
}
