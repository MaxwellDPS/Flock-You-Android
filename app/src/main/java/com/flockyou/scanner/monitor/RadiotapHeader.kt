package com.flockyou.scanner.monitor

/**
 * The radiotap fields the app uses. Layout per radiotap.org ("Defined fields"): a version
 * byte, a pad byte, a little-endian u16 header length, then one or more u32 "present" words
 * (bit 31 of a word announces another word), then the fields in bit order, each aligned to
 * its own size from the start of the header.
 *
 * Only the first present word is decoded, and only up to bit 5; everything the app needs
 * (Flags, Channel, dBm Antenna Signal) comes before any field it would have to skip blindly.
 */
data class RadiotapHeader(
    /** Total header length; the 802.11 frame starts here. */
    val length: Int,
    /** Centre frequency in MHz, or null when the daemon did not include the Channel field. */
    val frequencyMhz: Int?,
    /** Signal in dBm, or null when not reported. A missing reading is unknown, never a value. */
    val signalDbm: Int?,
    /** The frame ends with a 4-byte FCS that is not part of the 802.11 body. */
    val hasFcs: Boolean,
    /** The receiver flagged a checksum failure; the frame content cannot be trusted. */
    val badFcs: Boolean
) {
    companion object {
        private const val BIT_TSFT = 0
        private const val BIT_FLAGS = 1
        private const val BIT_RATE = 2
        private const val BIT_CHANNEL = 3
        private const val BIT_FHSS = 4
        private const val BIT_DBM_ANTSIGNAL = 5
        private const val BIT_EXT = 31

        private const val FLAG_FCS_AT_END = 0x10
        private const val FLAG_BAD_FCS = 0x40

        /** Parses the header at the start of [data]; null when it is malformed or cut short. */
        fun parse(data: ByteArray): RadiotapHeader? {
            if (data.size < 8) return null
            if (data[0].toInt() != 0) return null // only version 0 exists
            val length = u16(data, 2)
            if (length < 8 || length > data.size) return null

            val present = u32(data, 4)
            // Skip the chained present words to find where the fields start
            var offset = 8
            var word = present
            while (word and (1L shl BIT_EXT) != 0L) {
                if (offset + 4 > length) return null
                word = u32(data, offset)
                offset += 4
            }

            var flags = 0
            var frequency: Int? = null
            var signal: Int? = null

            fun has(bit: Int) = present and (1L shl bit) != 0L
            fun align(size: Int) { offset = (offset + size - 1) / size * size }
            fun fits(size: Int) = offset + size <= length

            if (has(BIT_TSFT)) { align(8); if (!fits(8)) return null; offset += 8 }
            if (has(BIT_FLAGS)) { if (!fits(1)) return null; flags = data[offset].toInt() and 0xFF; offset += 1 }
            if (has(BIT_RATE)) { if (!fits(1)) return null; offset += 1 }
            if (has(BIT_CHANNEL)) {
                align(2)
                if (!fits(4)) return null
                frequency = u16(data, offset).takeIf { it in 2400..7200 }
                offset += 4
            }
            if (has(BIT_FHSS)) { if (!fits(2)) return null; offset += 2 }
            if (has(BIT_DBM_ANTSIGNAL)) {
                if (!fits(1)) return null
                // Signed byte; 0 and values outside a plausible range mean "no reading"
                signal = data[offset].toInt().takeIf { it in -120..-10 }
            }

            return RadiotapHeader(
                length = length,
                frequencyMhz = frequency,
                signalDbm = signal,
                hasFcs = flags and FLAG_FCS_AT_END != 0,
                badFcs = flags and FLAG_BAD_FCS != 0
            )
        }

        private fun u16(b: ByteArray, at: Int): Int =
            (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

        private fun u32(b: ByteArray, at: Int): Long =
            (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
                ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
    }
}
