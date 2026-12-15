package com.flockyou.scanner.esp.flash

import java.io.ByteArrayOutputStream

/**
 * Wire format of the serial bootloader in the ROM of every ESP32-family chip: the protocol
 * `esptool` speaks. Written from esptool 5.4.0 (`esptool/loader.py`) and Espressif's
 * "Serial Protocol" page of the esptool documentation.
 *
 * A packet is SLIP-framed: 0xC0, the bytes with 0xC0 sent as 0xDB 0xDC and 0xDB as
 * 0xDB 0xDD, 0xC0. Numbers are little-endian.
 *
 * Request:  0x00, command, data length (u16), checksum (u32, only used by data blocks), data.
 * Response: 0x01, command, data length (u16), value (u32), data. The data ends with status
 * bytes: status (0 = success), error code, and in the ROM two reserved bytes.
 */
object EspRomProtocol {
    // esptool/loader.py, ESP_CMDS
    const val FLASH_BEGIN = 0x02
    const val FLASH_DATA = 0x03
    const val FLASH_END = 0x04
    const val SYNC = 0x08
    const val WRITE_REG = 0x09
    const val READ_REG = 0x0A
    const val SPI_SET_PARAMS = 0x0B
    const val SPI_ATTACH = 0x0D
    const val SPI_FLASH_MD5 = 0x13
    const val GET_SECURITY_INFO = 0x14

    /** Size of one flash data block the ROM accepts (`FLASH_WRITE_SIZE`). */
    const val FLASH_BLOCK_SIZE = 0x400

    /** Start value of the data block checksum (`ESP_CHECKSUM_MAGIC`). */
    private const val CHECKSUM_SEED = 0xEF

    /** Error code of a response to a command the ROM does not know (`ROM_INVALID_RECV_MSG`). */
    const val ERROR_INVALID_MESSAGE = 0x05

    private const val SLIP_END = 0xC0
    private const val SLIP_ESC = 0xDB
    private const val SLIP_ESC_END = 0xDC
    private const val SLIP_ESC_ESC = 0xDD

    /** The payload of SYNC: the ROM measures the baud rate on the 0x55 run. */
    val SYNC_DATA: ByteArray = byteArrayOf(0x07, 0x07, 0x12, 0x20) + ByteArray(32) { 0x55 }

    /** XOR of all bytes, seeded with 0xEF. */
    fun checksum(data: ByteArray): Int {
        var state = CHECKSUM_SEED
        for (b in data) state = state xor (b.toInt() and 0xFF)
        return state
    }

    /** An unframed request packet. */
    fun request(command: Int, data: ByteArray = ByteArray(0), checksum: Int = 0): ByteArray {
        val out = ByteArray(8 + data.size)
        out[0] = 0
        out[1] = command.toByte()
        out[2] = data.size.toByte()
        out[3] = (data.size ushr 8).toByte()
        putU32(out, 4, checksum.toLong())
        data.copyInto(out, 8)
        return out
    }

    fun slipEncode(packet: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(packet.size + 16)
        out.write(SLIP_END)
        for (b in packet) {
            when (b.toInt() and 0xFF) {
                SLIP_END -> { out.write(SLIP_ESC); out.write(SLIP_ESC_END) }
                SLIP_ESC -> { out.write(SLIP_ESC); out.write(SLIP_ESC_ESC) }
                else -> out.write(b.toInt())
            }
        }
        out.write(SLIP_END)
        return out.toByteArray()
    }

    /** Little-endian u32 words, concatenated. */
    fun words(vararg values: Long): ByteArray {
        val out = ByteArray(values.size * 4)
        values.forEachIndexed { i, v -> putU32(out, i * 4, v) }
        return out
    }

    fun putU32(target: ByteArray, at: Int, value: Long) {
        target[at] = value.toByte()
        target[at + 1] = (value ushr 8).toByte()
        target[at + 2] = (value ushr 16).toByte()
        target[at + 3] = (value ushr 24).toByte()
    }

    fun u32(source: ByteArray, at: Int): Long =
        (source[at].toLong() and 0xFF) or
            ((source[at + 1].toLong() and 0xFF) shl 8) or
            ((source[at + 2].toLong() and 0xFF) shl 16) or
            ((source[at + 3].toLong() and 0xFF) shl 24)

    /** A decoded response packet, or null if the bytes are not one. */
    fun parseResponse(packet: ByteArray): EspRomResponse? {
        if (packet.size < 8 || packet[0].toInt() != 1) return null
        return EspRomResponse(
            command = packet[1].toInt() and 0xFF,
            value = u32(packet, 4),
            data = packet.copyOfRange(8, packet.size)
        )
    }

    /**
     * Cuts a byte stream into SLIP packets: whatever stands between two 0xC0. Text the chip
     * prints between packets comes out as a "packet" too; [parseResponse] rejects it.
     */
    class SlipDecoder(private val maxPacket: Int = 4096) {
        private val current = ByteArrayOutputStream()
        private var inPacket = false
        private var escaped = false

        fun reset() { current.reset(); inPacket = false; escaped = false }

        /** Feeds [count] bytes; returns the packets completed by them. */
        fun feed(bytes: ByteArray, count: Int): List<ByteArray> {
            var done: MutableList<ByteArray>? = null
            for (i in 0 until count) {
                val b = bytes[i].toInt() and 0xFF
                if (!inPacket) {
                    if (b == SLIP_END) { inPacket = true; current.reset(); escaped = false }
                    continue
                }
                when {
                    escaped -> {
                        escaped = false
                        when (b) {
                            SLIP_ESC_END -> current.write(SLIP_END)
                            SLIP_ESC_ESC -> current.write(SLIP_ESC)
                            // Not SLIP: drop the packet and wait for the next start
                            else -> { inPacket = b == SLIP_END; current.reset() }
                        }
                    }
                    b == SLIP_ESC -> escaped = true
                    b == SLIP_END -> {
                        // Every 0xC0 ends a packet and may start the next one; an empty one
                        // is the gap between two packets
                        if (current.size() > 0) {
                            (done ?: ArrayList<ByteArray>().also { done = it }).add(current.toByteArray())
                            current.reset()
                        }
                    }
                    else -> {
                        current.write(b)
                        if (current.size() > maxPacket) { current.reset(); inPacket = false }
                    }
                }
            }
            return done ?: emptyList()
        }
    }
}

class EspRomResponse(val command: Int, val value: Long, val data: ByteArray)
