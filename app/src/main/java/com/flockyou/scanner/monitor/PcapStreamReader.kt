package com.flockyou.scanner.monitor

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** One captured frame: radiotap header followed by the 802.11 frame, as the daemon sent it. */
class PcapRecord(
    /** Capture time in microseconds since the epoch (converted when the stream is in ns). */
    val timestampMicros: Long,
    val data: ByteArray,
    /** Length of the frame on air; larger than `data.size` when the daemon truncated it. */
    val originalLength: Int
)

class PcapFormatException(message: String) : IOException(message)

/**
 * Reader for a classic pcap stream (not pcapng) with radiotap link type, the format of the
 * monitor daemon (`docs/WIFI_MONITOR_DAEMON.md`) and of `tcpdump -w`. Pure Kotlin, unit
 * tested in `PcapStreamReaderTest`.
 *
 * The stream has no end: [next] blocks until a whole record arrived and returns null only
 * when the stream closed exactly on a record boundary.
 */
class PcapStreamReader(private val input: InputStream) {

    companion object {
        const val LINKTYPE_IEEE802_11_RADIOTAP = 127
        private const val MAGIC_MICROS = 0xa1b2c3d4L
        private const val MAGIC_NANOS = 0xa1b23c4dL
        private const val GLOBAL_HEADER_BYTES = 24
        private const val RECORD_HEADER_BYTES = 16

        /**
         * Upper bound for one record. The app asks for a snap length of a few hundred bytes;
         * a larger value means the stream is out of sync, and reading on would allocate
         * whatever a corrupt length field says.
         */
        const val MAX_RECORD_BYTES = 8192
    }

    private var bigEndian = false
    private var nanos = false
    private var headerRead = false
    private val recordHeader = ByteArray(RECORD_HEADER_BYTES)

    /** Reads and checks the global header. Called by [next] when the caller did not. */
    fun readHeader() {
        if (headerRead) return
        val header = ByteArray(GLOBAL_HEADER_BYTES)
        if (!readFully(header, allowEofAtStart = false)) throw EOFException("pcap header missing")
        val magicLe = u32(header, 0, bigEndian = false)
        val magicBe = u32(header, 0, bigEndian = true)
        when {
            magicLe == MAGIC_MICROS -> { bigEndian = false; nanos = false }
            magicLe == MAGIC_NANOS -> { bigEndian = false; nanos = true }
            magicBe == MAGIC_MICROS -> { bigEndian = true; nanos = false }
            magicBe == MAGIC_NANOS -> { bigEndian = true; nanos = true }
            else -> throw PcapFormatException("Not a pcap stream (magic 0x${magicLe.toString(16)})")
        }
        // The upper bits of the link type word carry the FCS length in some writers
        val linkType = (u32(header, 20, bigEndian) and 0x0FFFFFFFL).toInt()
        if (linkType != LINKTYPE_IEEE802_11_RADIOTAP) {
            throw PcapFormatException("Unsupported pcap link type $linkType (need radiotap, 127)")
        }
        headerRead = true
    }

    /** The next record, or null at a clean end of stream. */
    fun next(): PcapRecord? {
        readHeader()
        if (!readFully(recordHeader, allowEofAtStart = true)) return null
        val seconds = u32(recordHeader, 0, bigEndian)
        val fraction = u32(recordHeader, 4, bigEndian)
        val capturedLength = u32(recordHeader, 8, bigEndian)
        val originalLength = u32(recordHeader, 12, bigEndian)
        if (capturedLength > MAX_RECORD_BYTES) {
            throw PcapFormatException("pcap record of $capturedLength bytes; stream out of sync")
        }
        val data = ByteArray(capturedLength.toInt())
        if (!readFully(data, allowEofAtStart = false)) throw EOFException("pcap record cut short")
        val micros = seconds * 1_000_000L + if (nanos) fraction / 1000L else fraction
        return PcapRecord(micros, data, originalLength.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    /** False only for end of stream before the first byte when [allowEofAtStart] is set. */
    private fun readFully(buffer: ByteArray, allowEofAtStart: Boolean): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val n = input.read(buffer, offset, buffer.size - offset)
            if (n < 0) {
                if (offset == 0 && allowEofAtStart) return false
                throw EOFException("pcap stream ended inside a record")
            }
            offset += n
        }
        return true
    }

    private fun u32(b: ByteArray, at: Int, bigEndian: Boolean): Long {
        val b0 = b[at].toLong() and 0xFF
        val b1 = b[at + 1].toLong() and 0xFF
        val b2 = b[at + 2].toLong() and 0xFF
        val b3 = b[at + 3].toLong() and 0xFF
        return if (bigEndian) (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        else (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
    }
}
