package com.flockyou.scanner.esp

import java.io.ByteArrayOutputStream

/**
 * Packet framing of the ESP32 USB sniffer (`docs/ESP32_SNIFFER_PROTOCOL.md`): each packet is
 * `type | payload | CRC-16` COBS-encoded and terminated by one zero byte, so a reader that
 * lost bytes finds the next packet at the next zero. Pure Kotlin, unit tested.
 */
class EspPacket(val type: Int, val payload: ByteArray)

object EspFraming {
    const val MAX_PAYLOAD = 1024

    /** Largest encoded packet: type + payload + CRC, plus one COBS byte per 254, plus the first. */
    const val MAX_ENCODED = MAX_PAYLOAD + 3 + (MAX_PAYLOAD + 3) / 254 + 2

    /** CRC-16/CCITT-FALSE: polynomial 0x1021, initial value 0xFFFF. "123456789" gives 0x29B1. */
    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    /** One packet as it goes on the wire, including the terminating zero. */
    fun encode(type: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= MAX_PAYLOAD) { "payload too long" }
        val raw = ByteArray(payload.size + 3)
        raw[0] = type.toByte()
        payload.copyInto(raw, 1)
        val crc = crc16(raw, 0, payload.size + 1)
        raw[raw.size - 2] = (crc shr 8).toByte()
        raw[raw.size - 1] = crc.toByte()
        val out = ByteArrayOutputStream(raw.size + 8)
        out.write(cobsEncode(raw))
        out.write(0)
        return out.toByteArray()
    }

    fun cobsEncode(data: ByteArray): ByteArray {
        val out = ByteArray(data.size + data.size / 254 + 1)
        var codeIndex = 0
        var write = 1
        var code = 1
        for (i in data.indices) {
            val b = data[i]
            if (b.toInt() == 0) {
                out[codeIndex] = code.toByte()
                codeIndex = write++
                code = 1
            } else {
                out[write++] = b
                code++
                if (code == 0xFF) {
                    out[codeIndex] = code.toByte()
                    code = 1
                    // A full block at the very end needs no further code byte
                    if (i == data.size - 1) return out.copyOf(write)
                    codeIndex = write++
                }
            }
        }
        out[codeIndex] = code.toByte()
        return out.copyOf(write)
    }

    /** Decodes [length] COBS bytes (without the terminating zero); null if malformed. */
    fun cobsDecode(data: ByteArray, length: Int = data.size): ByteArray? {
        val out = ByteArray(length)
        var read = 0
        var write = 0
        while (read < length) {
            val code = data[read].toInt() and 0xFF
            if (code == 0 || read + code > length) return null
            for (i in 1 until code) out[write++] = data[read + i]
            read += code
            if (code != 0xFF && read < length) out[write++] = 0
        }
        return out.copyOf(write)
    }
}

/**
 * Turns a byte stream into packets. Bytes that do not form a valid packet (bad COBS, bad CRC,
 * too long) are dropped and counted; the stream recovers at the next zero byte.
 */
class EspPacketDecoder {
    private val buffer = ByteArray(EspFraming.MAX_ENCODED)
    private var length = 0
    private var overflow = false

    /** Packets rejected so far. */
    var rejected: Long = 0
        private set

    fun feed(data: ByteArray, count: Int, onPacket: (EspPacket) -> Unit) {
        for (i in 0 until count) {
            val b = data[i]
            if (b.toInt() != 0) {
                if (length < buffer.size) buffer[length++] = b else overflow = true
                continue
            }
            if (overflow) {
                rejected++
            } else if (length > 0) {
                val packet = decode()
                if (packet != null) onPacket(packet) else rejected++
            }
            length = 0
            overflow = false
        }
    }

    private fun decode(): EspPacket? {
        val raw = EspFraming.cobsDecode(buffer, length) ?: return null
        if (raw.size < 3) return null
        val expected = ((raw[raw.size - 2].toInt() and 0xFF) shl 8) or (raw[raw.size - 1].toInt() and 0xFF)
        if (EspFraming.crc16(raw, 0, raw.size - 2) != expected) return null
        return EspPacket(raw[0].toInt() and 0xFF, raw.copyOfRange(1, raw.size - 2))
    }
}
