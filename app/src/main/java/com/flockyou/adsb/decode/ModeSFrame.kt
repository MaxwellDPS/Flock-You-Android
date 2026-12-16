package com.flockyou.adsb.decode

import java.util.Locale

/**
 * One Mode S downlink frame: 56 or 112 bits, most significant bit first.
 *
 * Bit numbers in this package are 0-based from the first transmitted bit of the frame
 * (ICAO Annex 10 Vol IV numbers them from 1). The bytes are copied, so a frame is never
 * changed after it has been built.
 */
class ModeSFrame private constructor(private val data: ByteArray) {

    /** Length in bits: 56 (short) or 112 (long). */
    val bitLength: Int get() = data.size * 8

    /** Downlink format, the first five bits. */
    val downlinkFormat: Int get() = bits(0, 5).toInt()

    /**
     * The 24-bit address carried in clear in DF 11, 17 and 18 (bits 8-31).
     * Other formats overlay the address on the parity field; for those this is null.
     */
    val announcedAddress: Int?
        get() = if (downlinkFormat == 11 || downlinkFormat == 17 || downlinkFormat == 18) {
            bits(8, 24).toInt()
        } else {
            null
        }

    /** Returns [length] bits (at most 63) starting at [start], as an unsigned value. */
    fun bits(start: Int, length: Int): Long {
        require(length in 1..63) { "length $length" }
        require(start >= 0 && start + length <= bitLength) { "bits $start+$length of $bitLength" }
        var value = 0L
        for (i in start until start + length) {
            val bit = (data[i ushr 3].toInt() ushr (7 - (i and 7))) and 1
            value = (value shl 1) or bit.toLong()
        }
        return value
    }

    /** A copy of the frame's bytes. */
    fun toByteArray(): ByteArray = data.copyOf()

    /** Upper-case hex, as frames are written in the literature. */
    fun toHex(): String = data.joinToString("") { String.format(Locale.ROOT, "%02X", it.toInt() and 0xFF) }

    /** A copy of this frame with bit [index] inverted. */
    fun withBitFlipped(index: Int): ModeSFrame {
        require(index in 0 until bitLength) { "bit $index of $bitLength" }
        val copy = data.copyOf()
        copy[index ushr 3] = (copy[index ushr 3].toInt() xor (0x80 ushr (index and 7))).toByte()
        return ModeSFrame(copy)
    }

    override fun equals(other: Any?): Boolean = other is ModeSFrame && data.contentEquals(other.data)

    override fun hashCode(): Int = data.contentHashCode()

    override fun toString(): String = "ModeSFrame(${toHex()})"

    companion object {
        const val SHORT_BITS = 56
        const val LONG_BITS = 112

        /** Frame length in bits for a downlink format: DF 16 and above are long. */
        fun lengthForFormat(downlinkFormat: Int): Int = if (downlinkFormat >= 16) LONG_BITS else SHORT_BITS

        /** Builds a frame from 7 or 14 bytes. */
        fun of(bytes: ByteArray): ModeSFrame {
            require(bytes.size == SHORT_BITS / 8 || bytes.size == LONG_BITS / 8) { "${bytes.size} bytes" }
            return ModeSFrame(bytes.copyOf())
        }

        /** Parses 14 or 28 hex digits; returns null for anything else. */
        fun fromHex(hex: String): ModeSFrame? {
            val clean = hex.trim()
            if (clean.length != 14 && clean.length != 28) return null
            if (!clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            val bytes = ByteArray(clean.length / 2) { i -> clean.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
            return ModeSFrame(bytes)
        }
    }
}
