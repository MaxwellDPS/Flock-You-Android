package com.flockyou.scanner.esp.flash

import com.flockyou.scanner.esp.EspTransport
import java.io.ByteArrayOutputStream

/**
 * A model of a chip's ROM bootloader for tests: keeps a flash image, answers the commands
 * the flasher uses and records every request. Time is its own: a read that finds nothing
 * moves the clock forward by the timeout instead of waiting.
 */
class FakeEspRom(
    /** Chip id reported by GET_SECURITY_INFO; null for an ESP32, whose ROM has no such command. */
    private val chipId: Int? = 23,
    private val securityFlags: Long = 0,
    private val flashCryptCount: Int = 0,
    flashBytes: Int = 4 * 1024 * 1024
) : EspTransport {
    val flash = ByteArray(flashBytes) { 0xFF.toByte() }
    /** Every request packet received, unframed. */
    val requests = ArrayList<ByteArray>()
    val registers = HashMap<Long, Long>().apply { if (chipId == null) put(EspChip.MAGIC_REGISTER, EspChip.ESP32_MAGIC) }
    val registerWrites = ArrayList<Pair<Long, Long>>()

    var now = 0L
    /** False: nothing answers, as with a chip that is running its application. */
    var listening = true
    /** Fail this many FLASH_DATA blocks with a checksum error before accepting them. */
    var failBlocks = 0
    /** Flip a bit of what lands in flash, to make verification fail. */
    var corruptWrites = false
    /** Bytes the chip sends before its first answer (boot text). */
    var noise: ByteArray? = null
    var closed = false

    private val decoder = EspRomProtocol.SlipDecoder(maxPacket = 8192)
    private val output = ByteArrayOutputStream()
    private var writeAt = 0
    private var expectedSequence = 0

    fun clock(): Long = now
    fun sleep(ms: Long) { now += ms }

    fun requestsOf(command: Int): List<ByteArray> = requests.filter { (it[1].toInt() and 0xFF) == command }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val available = output.toByteArray()
        if (available.isEmpty()) { now += timeoutMs; return 0 }
        val n = minOf(available.size, buffer.size, 61) // small reads: answers arrive in pieces
        available.copyInto(buffer, 0, 0, n)
        output.reset()
        output.write(available, n, available.size - n)
        return n
    }

    override fun write(data: ByteArray) {
        if (!listening) return
        noise?.let { output.write(it); noise = null }
        for (packet in decoder.feed(data, data.size)) {
            if (packet.size < 8 || packet[0].toInt() != 0) continue
            requests.add(packet)
            handle(packet[1].toInt() and 0xFF, packet.copyOfRange(8, packet.size), EspRomProtocol.u32(packet, 4).toInt())
        }
    }

    override fun close() { closed = true }

    private fun reply(command: Int, value: Long = 0, data: ByteArray = ByteArray(0), status: Int = 0, error: Int = 0) {
        val body = data + byteArrayOf(status.toByte(), error.toByte(), 0, 0)
        val packet = ByteArray(8 + body.size)
        packet[0] = 1
        packet[1] = command.toByte()
        packet[2] = body.size.toByte()
        packet[3] = (body.size ushr 8).toByte()
        EspRomProtocol.putU32(packet, 4, value)
        body.copyInto(packet, 8)
        output.write(EspRomProtocol.slipEncode(packet))
    }

    private fun handle(command: Int, data: ByteArray, checksum: Int) {
        when (command) {
            EspRomProtocol.SYNC -> repeat(8) { reply(command, 0x20120707) }
            EspRomProtocol.GET_SECURITY_INFO -> {
                if (chipId == null) { reply(command, status = 1, error = EspRomProtocol.ERROR_INVALID_MESSAGE); return }
                val info = ByteArray(20)
                EspRomProtocol.putU32(info, 0, securityFlags)
                info[4] = flashCryptCount.toByte()
                EspRomProtocol.putU32(info, 12, chipId.toLong())
                reply(command, data = info)
            }
            EspRomProtocol.READ_REG -> reply(command, value = registers[EspRomProtocol.u32(data, 0)] ?: 0)
            EspRomProtocol.WRITE_REG -> {
                val address = EspRomProtocol.u32(data, 0)
                val value = EspRomProtocol.u32(data, 4)
                registers[address] = value
                registerWrites.add(address to value)
                reply(command)
            }
            EspRomProtocol.FLASH_BEGIN -> {
                val erase = EspRomProtocol.u32(data, 0).toInt()
                writeAt = EspRomProtocol.u32(data, 12).toInt()
                flash.fill(0xFF.toByte(), writeAt, writeAt + erase)
                expectedSequence = 0
                reply(command)
            }
            EspRomProtocol.FLASH_DATA -> {
                val size = EspRomProtocol.u32(data, 0).toInt()
                val sequence = EspRomProtocol.u32(data, 4).toInt()
                val block = data.copyOfRange(16, data.size)
                when {
                    block.size != size || sequence != expectedSequence -> reply(command, status = 1, error = 0x06)
                    EspRomProtocol.checksum(block) != checksum -> reply(command, status = 1, error = 0x07)
                    failBlocks > 0 -> { failBlocks--; reply(command, status = 1, error = 0x07) }
                    else -> {
                        block.copyInto(flash, writeAt)
                        if (corruptWrites) flash[writeAt] = (flash[writeAt].toInt() xor 1).toByte()
                        writeAt += size
                        expectedSequence++
                        reply(command)
                    }
                }
            }
            EspRomProtocol.SPI_FLASH_MD5 -> {
                val address = EspRomProtocol.u32(data, 0).toInt()
                val size = EspRomProtocol.u32(data, 4).toInt()
                reply(command, data = md5Hex(flash.copyOfRange(address, address + size)).toByteArray(Charsets.US_ASCII))
            }
            else -> reply(command)
        }
    }
}
