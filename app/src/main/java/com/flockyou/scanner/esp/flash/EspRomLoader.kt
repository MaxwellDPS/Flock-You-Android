package com.flockyou.scanner.esp.flash

import com.flockyou.scanner.esp.EspTransport
import java.io.IOException

/** A flashing step failed. [message] is plain words for the user. */
class EspFlashException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** What the ROM says about the chip's security settings (GET_SECURITY_INFO). */
data class EspSecurityInfo(
    val flags: Long,
    val flashCryptCount: Int,
    /** Null on ROMs that do not report it. */
    val chipId: Int?
) {
    // esptool/loader.py, SECURITY_INFO_FLAG_MAP
    val secureBoot: Boolean get() = flags and 0x1L != 0L
    val secureDownloadMode: Boolean get() = flags and 0x4L != 0L
    /** Flash encryption is on when an odd number of counter bits is set. */
    val flashEncryption: Boolean get() = Integer.bitCount(flashCryptCount) % 2 == 1
}

/**
 * Talks to the ROM bootloader of a chip that is in download mode: one command, one answer.
 * Blocking; the caller runs it on an I/O thread. Pure Kotlin over [EspTransport], unit
 * tested against a model of the ROM and against bytes recorded from esptool.
 *
 * The flasher stub esptool normally uploads is not used: the ROM alone can erase, write and
 * check flash, which is all an update needs, and nothing has to be loaded into the chip's RAM.
 */
class EspRomLoader(
    private val transport: EspTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) }
) {
    companion object {
        // esptool/loader.py: DEFAULT_TIMEOUT 3 s, SYNC_TIMEOUT 0.1 s, ERASE_REGION_TIMEOUT_PER_MB
        // 40 s, MD5_TIMEOUT_PER_MB 8 s, WRITE_BLOCK_ATTEMPTS 3
        const val DEFAULT_TIMEOUT_MS = 3_000L
        const val SYNC_TIMEOUT_MS = 100L
        private const val ERASE_TIMEOUT_MS_PER_MB = 40_000L
        private const val MD5_TIMEOUT_MS_PER_MB = 8_000L
        private const val WRITE_BLOCK_ATTEMPTS = 3
        private const val READ_SLICE_MS = 200
        /** Longest [flushInput] keeps reading from a port that never falls silent. */
        private const val FLUSH_LIMIT_MS = 1_000L

        // esptool/targets/esp32.py, get_chip_spi_pads: eFuse block 0 words 5 and 3
        private const val ESP32_EFUSE_RDATA5_REG = 0x3FF5A014L
        private const val ESP32_EFUSE_RDATA3_REG = 0x3FF5A00CL

        // esptool/targets/esp32.py: eFuse block 0 read registers
        private const val ESP32_EFUSE_CRYPT_CNT_REG = 0x3FF5A000L
        private const val ESP32_EFUSE_CRYPT_CNT_MASK = 0x7FL shl 20
        private const val ESP32_EFUSE_ABS_DONE_REG = 0x3FF5A018L
        private const val ESP32_EFUSE_ABS_DONE_MASK = (1L shl 4) or (1L shl 5)

        fun sizeTimeout(msPerMb: Long, bytes: Int): Long =
            maxOf(DEFAULT_TIMEOUT_MS, msPerMb * bytes / 1_000_000L)
    }

    private val decoder = EspRomProtocol.SlipDecoder()
    private val pending = ArrayDeque<EspRomResponse>()
    private val buffer = ByteArray(4096)

    /**
     * Drops everything received so far (boot text, late answers). Bounded in time: a board
     * that keeps sending (a boot loop, an application still streaming) must not hold it up.
     */
    fun flushInput() {
        pending.clear()
        decoder.reset()
        val deadline = clock() + FLUSH_LIMIT_MS
        while (transport.read(buffer, 1) > 0 && clock() < deadline) { /* discard */ }
    }

    private fun nextResponse(deadline: Long): EspRomResponse? {
        while (true) {
            pending.removeFirstOrNull()?.let { return it }
            val left = deadline - clock()
            if (left <= 0) return null
            val n = transport.read(buffer, minOf(left, READ_SLICE_MS.toLong()).toInt().coerceAtLeast(1))
            if (n > 0) {
                for (packet in decoder.feed(buffer, n)) EspRomProtocol.parseResponse(packet)?.let { pending.addLast(it) }
            }
        }
    }

    /** Sends one request and returns the answer to it; answers to other commands are skipped. */
    private fun command(
        command: Int, data: ByteArray = ByteArray(0), checksum: Int = 0, timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): EspRomResponse {
        transport.write(EspRomProtocol.slipEncode(EspRomProtocol.request(command, data, checksum)))
        val deadline = clock() + timeoutMs
        while (true) {
            val response = nextResponse(deadline) ?: throw EspFlashException("The board did not answer")
            if (response.command == command) return response
        }
    }

    /**
     * Sends a request and checks the status bytes that follow [responseDataLength] bytes of
     * answer data. Returns the answer.
     */
    private fun checked(
        what: String, command: Int, data: ByteArray = ByteArray(0), checksum: Int = 0,
        responseDataLength: Int = 0, timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): EspRomResponse {
        val response = command(command, data, checksum, timeoutMs)
        val body = response.data
        // A failure answer carries no data, only the status bytes
        val at = if (body.size >= responseDataLength + 2) responseDataLength else 0
        if (body.size < at + 2) throw EspFlashException("The board gave a short answer when asked to $what")
        if (body[at].toInt() != 0) {
            throw EspCommandFailed(what, body[at + 1].toInt() and 0xFF)
        }
        if (at != responseDataLength) throw EspFlashException("The board gave a short answer when asked to $what")
        return response
    }

    private class EspCommandFailed(what: String, val code: Int) :
        IOException("The board refused to $what (error 0x%02x)".format(code))

    private fun <T> userError(block: () -> T): T = try {
        block()
    } catch (e: EspCommandFailed) {
        throw EspFlashException(e.message ?: "The board refused a command", e)
    }

    /**
     * Asks the ROM to synchronise. True once it answered; false if nothing in download mode
     * is listening. The ROM answers a SYNC eight times; all of them are read away.
     */
    fun sync(attempts: Int = 5): Boolean {
        repeat(attempts) {
            flushInput()
            try {
                command(EspRomProtocol.SYNC, EspRomProtocol.SYNC_DATA, timeoutMs = SYNC_TIMEOUT_MS)
                val quiet = clock() + SYNC_TIMEOUT_MS
                var extra = 0
                while (extra < 7 && nextResponse(quiet) != null) extra++
                return true
            } catch (e: EspFlashException) {
                sleep(50)
            }
        }
        return false
    }

    fun readRegister(address: Long): Long =
        userError { checked("read a register", EspRomProtocol.READ_REG, EspRomProtocol.words(address)).value }

    /** Writes the bits of [value] selected by [mask]. */
    fun writeRegister(address: Long, value: Long, mask: Long = 0xFFFFFFFFL) {
        userError {
            checked("write a register", EspRomProtocol.WRITE_REG, EspRomProtocol.words(address, value, mask, 0))
        }
    }

    /** Null if this ROM has no such command (the ESP32). */
    fun securityInfo(): EspSecurityInfo? {
        val response = try {
            command(EspRomProtocol.GET_SECURITY_INFO)
        } catch (e: EspFlashException) {
            // The ESP32's ROM answers an unknown command under another command number, several times
            sleep(200)
            flushInput()
            return null
        }
        val data = response.data
        // 20 bytes of information then the status bytes; older ROMs send 12 without the chip id
        return when {
            data.size >= 22 && data[20].toInt() == 0 ->
                EspSecurityInfo(EspRomProtocol.u32(data, 0), data[4].toInt() and 0xFF, EspRomProtocol.u32(data, 12).toInt())
            data.size >= 14 && data.size < 20 && data[12].toInt() == 0 ->
                EspSecurityInfo(EspRomProtocol.u32(data, 0), data[4].toInt() and 0xFF, null)
            else -> { sleep(200); flushInput(); null }
        }
    }

    /**
     * Finds out which chip this is and refuses one whose security settings make a plain
     * write harmful or impossible.
     */
    fun identify(): EspChip {
        val info = securityInfo()
        if (info != null) {
            if (info.secureDownloadMode) throw EspFlashException("This board is locked (secure download mode) and cannot be flashed by the app")
            if (info.secureBoot || info.flashEncryption) {
                throw EspFlashException("This board has secure boot or flash encryption switched on; the app does not flash such boards")
            }
            val id = info.chipId ?: throw EspFlashException("This chip is not one the app has firmware for")
            return EspChip.byImageChipId(id) ?: throw EspFlashException("This chip (id $id) is not one the app has firmware for")
        }
        val magic = try {
            readRegister(EspChip.MAGIC_REGISTER)
        } catch (e: EspFlashException) {
            throw EspFlashException("Could not find out which chip this is", e)
        }
        if (magic != EspChip.ESP32_MAGIC) {
            throw EspFlashException("This chip (0x%08x) is not one the app has firmware for".format(magic))
        }
        val cryptCount = readRegister(ESP32_EFUSE_CRYPT_CNT_REG) and ESP32_EFUSE_CRYPT_CNT_MASK
        val absDone = readRegister(ESP32_EFUSE_ABS_DONE_REG) and ESP32_EFUSE_ABS_DONE_MASK
        if (java.lang.Long.bitCount(cryptCount) % 2 == 1 || absDone != 0L) {
            throw EspFlashException("This board has secure boot or flash encryption switched on; the app does not flash such boards")
        }
        return EspChip.ESP32
    }

    /** See [EspWatchdogRegisters]. Only needed on the chip's own USB Serial/JTAG port. */
    fun disableWatchdogs(registers: EspWatchdogRegisters) {
        writeRegister(registers.wdtWriteProtect, registers.wdtKey)
        writeRegister(registers.wdtConfig0, 0)
        writeRegister(registers.wdtWriteProtect, 0)
        writeRegister(registers.swdWriteProtect, registers.swdKey)
        writeRegister(registers.swdConfig, readRegister(registers.swdConfig) or registers.swdAutoFeed)
        writeRegister(registers.swdWriteProtect, 0)
    }

    /**
     * Connects the ROM to the SPI flash: the default pins, except on an ESP32 whose eFuses
     * name other pins (modules with the flash inside the chip package), which the ROM does
     * not attach by itself (esptool `attach_flash`: "ROM doesn't attach in-package flash chips").
     */
    fun attachFlash(chip: EspChip) {
        var pins = 0L
        if (chip == EspChip.ESP32) {
            val word5 = readRegister(ESP32_EFUSE_RDATA5_REG)
            val clk = word5 and 0x1F
            val q = (word5 shr 5) and 0x1F
            val d = (word5 shr 10) and 0x1F
            val cs = (word5 shr 15) and 0x1F
            val hd = (readRegister(ESP32_EFUSE_RDATA3_REG) shr 4) and 0x1F
            pins = (hd shl 24) or (cs shl 18) or (d shl 12) or (q shl 6) or clk
        }
        // The pin word, then the ROM's "is legacy" byte and three reserved bytes
        userError { checked("reach its flash chip", EspRomProtocol.SPI_ATTACH, EspRomProtocol.words(pins, 0)) }
    }

    /** Tells the ROM how big the flash is (64 KiB blocks, 4 KiB sectors, 256-byte pages). */
    fun setFlashSize(bytes: Long) {
        userError {
            checked(
                "set the flash size", EspRomProtocol.SPI_SET_PARAMS,
                EspRomProtocol.words(0, bytes, 64 * 1024, 4 * 1024, 256, 0xFFFF)
            )
        }
    }

    /** Erases [size] bytes at [offset] and prepares the write. Returns the number of blocks. */
    fun flashBegin(chip: EspChip, size: Int, offset: Long): Int {
        val blocks = (size + EspRomProtocol.FLASH_BLOCK_SIZE - 1) / EspRomProtocol.FLASH_BLOCK_SIZE
        var data = EspRomProtocol.words(size.toLong(), blocks.toLong(), EspRomProtocol.FLASH_BLOCK_SIZE.toLong(), offset)
        if (chip.extendedFlashBegin) data += EspRomProtocol.words(0)
        userError {
            // The ROM erases before it answers
            checked("erase its flash", EspRomProtocol.FLASH_BEGIN, data, timeoutMs = sizeTimeout(ERASE_TIMEOUT_MS_PER_MB, size))
        }
        return blocks
    }

    /** Writes one block of exactly [EspRomProtocol.FLASH_BLOCK_SIZE] bytes. */
    fun flashBlock(block: ByteArray, sequence: Int) {
        val data = EspRomProtocol.words(block.size.toLong(), sequence.toLong(), 0, 0) + block
        val checksum = EspRomProtocol.checksum(block)
        var last: IOException? = null
        repeat(WRITE_BLOCK_ATTEMPTS) {
            try {
                checked("write block $sequence", EspRomProtocol.FLASH_DATA, data, checksum)
                return
            } catch (e: EspCommandFailed) {
                last = e
            } catch (e: EspFlashException) {
                last = e
            }
        }
        throw EspFlashException(last?.message ?: "Writing failed", last)
    }

    /** MD5 of [size] bytes of flash at [offset], as 32 lower-case hex digits. */
    fun flashMd5(offset: Long, size: Int): String {
        val response = userError {
            checked(
                "check its flash", EspRomProtocol.SPI_FLASH_MD5, EspRomProtocol.words(offset, size.toLong(), 0, 0),
                responseDataLength = 32, timeoutMs = sizeTimeout(MD5_TIMEOUT_MS_PER_MB, size)
            )
        }
        return String(response.data, 0, 32, Charsets.US_ASCII).lowercase()
    }
}
