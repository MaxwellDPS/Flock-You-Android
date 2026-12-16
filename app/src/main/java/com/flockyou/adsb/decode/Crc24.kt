package com.flockyou.adsb.decode

/**
 * Mode S parity (CRC-24).
 *
 * Generator polynomial 0x1FFF409 (binary 1111111111111010000001001), as given in
 * J. Sun, "The 1090 Megahertz Riddle", 2nd ed., TU Delft OPEN, 2021, chapter "Error control"
 * (https://mode-s.org/1090mhz/content/ads-b/8-error-control.html); also ICAO Annex 10
 * Vol IV, 3.1.2.3.3.
 *
 * The remainder of a whole frame is 0 for an intact DF 17/18 frame. For address/parity
 * formats (DF 0/4/5/16/20/21) the remainder is the aircraft address.
 */
object Crc24 {

    /** The 24 low bits of the generator; the leading 1 is implied. */
    private const val GENERATOR = 0xFFF409

    private val table = IntArray(256) { byte ->
        var crc = byte shl 16
        repeat(8) {
            crc = if (crc and 0x800000 != 0) (crc shl 1) xor GENERATOR else crc shl 1
        }
        crc and 0xFFFFFF
    }

    /** Remainder of the whole frame (data bits divided, then compared with the parity field). */
    fun remainder(frame: ModeSFrame): Int {
        val bytes = frame.toByteArray()
        val dataBytes = bytes.size - 3
        var crc = 0
        for (i in 0 until dataBytes) {
            val index = ((crc ushr 16) xor (bytes[i].toInt() and 0xFF)) and 0xFF
            crc = ((crc shl 8) xor table[index]) and 0xFFFFFF
        }
        val parity = ((bytes[dataBytes].toInt() and 0xFF) shl 16) or
            ((bytes[dataBytes + 1].toInt() and 0xFF) shl 8) or
            (bytes[dataBytes + 2].toInt() and 0xFF)
        return crc xor parity
    }

    /** Syndrome of a single wrong bit in a 112-bit frame, mapped to that bit's index. */
    private val longSyndromes: Map<Int, Int> by lazy {
        val zero = ByteArray(ModeSFrame.LONG_BITS / 8)
        val base = ModeSFrame.of(zero)
        (0 until ModeSFrame.LONG_BITS).associateBy { bit -> remainder(base.withBitFlipped(bit)) }
    }

    /**
     * Repairs one wrong bit of a long ADS-B frame (DF 17/18) whose remainder is not zero.
     *
     * The downlink format bits (0-4) are never changed: a "repair" there would turn the frame
     * into another format. Returns the repaired frame, or null when no single-bit fix exists.
     */
    fun repairSingleBit(frame: ModeSFrame): ModeSFrame? {
        if (frame.bitLength != ModeSFrame.LONG_BITS) return null
        val syndrome = remainder(frame)
        if (syndrome == 0) return frame
        val bit = longSyndromes[syndrome] ?: return null
        if (bit < 5) return null
        val repaired = frame.withBitFlipped(bit)
        if (repaired.downlinkFormat != 17 && repaired.downlinkFormat != 18) return null
        return repaired.takeIf { remainder(it) == 0 }
    }
}
