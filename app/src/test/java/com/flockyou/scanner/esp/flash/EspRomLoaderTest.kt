package com.flockyou.scanner.esp.flash

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EspRomLoaderTest {

    private fun loader(rom: FakeEspRom) = EspRomLoader(rom, rom::clock, rom::sleep)

    private fun image(name: String, offset: Long, size: Int, seed: Int = 1) =
        EspFlashImage(name, offset, ByteArray(size) { ((it * 7 + seed) and 0xFF).toByte() })

    @Test
    fun `slip escapes the two special bytes and decodes them back`() {
        val packet = byteArrayOf(0x00, 0xC0.toByte(), 0xDB.toByte(), 0x01, 0xDC.toByte(), 0xDD.toByte())
        val framed = EspRomProtocol.slipEncode(packet)
        assertArrayEquals(
            byteArrayOf(0xC0.toByte(), 0x00, 0xDB.toByte(), 0xDC.toByte(), 0xDB.toByte(), 0xDD.toByte(), 0x01, 0xDC.toByte(), 0xDD.toByte(), 0xC0.toByte()),
            framed
        )
        val decoder = EspRomProtocol.SlipDecoder()
        // Fed one byte at a time, twice in a row
        val out = ArrayList<ByteArray>()
        for (b in framed + framed) out += decoder.feed(byteArrayOf(b), 1)
        assertEquals(2, out.size)
        assertArrayEquals(packet, out[0])
        assertArrayEquals(packet, out[1])
    }

    @Test
    fun `checksum is the xor of the data seeded with 0xEF`() {
        assertEquals(0xEF, EspRomProtocol.checksum(ByteArray(0)))
        assertEquals(0xEF xor 0x01 xor 0x80, EspRomProtocol.checksum(byteArrayOf(0x01, 0x80.toByte())))
    }

    @Test
    fun `sync fails when nothing is in download mode`() {
        val rom = FakeEspRom().apply { listening = false }
        assertFalse(loader(rom).sync(attempts = 3))
    }

    @Test
    fun `sync gets through boot text and leaves no stale answers behind`() {
        val rom = FakeEspRom().apply { noise = "ESP-ROM:esp32c5\r\nwaiting for download\r\n".toByteArray() }
        val l = loader(rom)
        assertTrue(l.sync())
        // The eight sync answers must not be taken for the answer to the next command
        assertEquals(EspChip.ESP32_C5, l.identify())
    }

    @Test
    fun `chips are told apart by the id the ROM reports`() {
        for (chip in listOf(EspChip.ESP32_C3, EspChip.ESP32_S3, EspChip.ESP32_C6, EspChip.ESP32_C5)) {
            val rom = FakeEspRom(chipId = chip.imageChipId)
            assertEquals(chip, loader(rom).identify())
        }
    }

    @Test
    fun `an ESP32 is recognised by its magic word`() {
        val rom = FakeEspRom(chipId = null)
        assertEquals(EspChip.ESP32, loader(rom).identify())
    }

    @Test
    fun `a chip without bundled firmware is refused`() {
        // 16 is the ESP32-H2 (esptool targets/esp32h2.py)
        val e = assertThrows(EspFlashException::class.java) { loader(FakeEspRom(chipId = 16)).identify() }
        assertTrue(e.message!!.contains("16"))
        // An unknown magic word: not an ESP32
        val rom = FakeEspRom(chipId = null).apply { registers[EspChip.MAGIC_REGISTER] = 0x000007C6 }
        assertThrows(EspFlashException::class.java) { loader(rom).identify() }
    }

    @Test
    fun `secure boot, flash encryption and secure download mode are refused`() {
        assertThrows(EspFlashException::class.java) { loader(FakeEspRom(securityFlags = 0x1)).identify() }
        assertThrows(EspFlashException::class.java) { loader(FakeEspRom(securityFlags = 0x4)).identify() }
        assertThrows(EspFlashException::class.java) { loader(FakeEspRom(flashCryptCount = 0x1)).identify() }
        assertThrows(EspFlashException::class.java) { loader(FakeEspRom(flashCryptCount = 0x7)).identify() }
        // An even number of counter bits: encryption was switched off again
        assertEquals(EspChip.ESP32_C5, loader(FakeEspRom(flashCryptCount = 0x3)).identify())
        // ESP32: FLASH_CRYPT_CNT in eFuse word 0 bits 20..26, ABS_DONE in word 6
        val encrypted = FakeEspRom(chipId = null).apply { registers[0x3FF5A000] = 1L shl 20 }
        assertThrows(EspFlashException::class.java) { loader(encrypted).identify() }
        val secureBoot = FakeEspRom(chipId = null).apply { registers[0x3FF5A018] = 1L shl 4 }
        assertThrows(EspFlashException::class.java) { loader(secureBoot).identify() }
    }

    @Test
    fun `watchdogs are unlocked, switched off and locked again`() {
        val rom = FakeEspRom()
        val reg = EspChip.ESP32_C5.watchdogs!!
        rom.registers[reg.swdConfig] = 0x1234
        loader(rom).disableWatchdogs(reg)
        assertEquals(
            listOf(
                reg.wdtWriteProtect to reg.wdtKey, reg.wdtConfig0 to 0L, reg.wdtWriteProtect to 0L,
                reg.swdWriteProtect to reg.swdKey, reg.swdConfig to (0x1234L or (1L shl 18)), reg.swdWriteProtect to 0L
            ),
            rom.registerWrites
        )
    }

    @Test
    fun `images land at their offsets and the last block is padded with 0xFF`() {
        val rom = FakeEspRom()
        val l = loader(rom)
        val images = listOf(image("bootloader", 0x2000, 2500), image("partition table", 0x8000, 3072, 2), image("application", 0x10000, 70_001, 3))
        val steps = ArrayList<EspFlashProgress>()
        EspRomFlasher(l).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, images) { steps += it }
        for (img in images) {
            assertArrayEquals(img.data, rom.flash.copyOfRange(img.offset.toInt(), img.offset.toInt() + img.data.size))
        }
        // 70001 is padded to 70004 bytes; the rest of the last 1 KiB block is 0xFF
        assertEquals(70_004, images[2].data.size)
        assertEquals(0xFF.toByte(), rom.flash[0x10000 + 70_004])
        assertEquals(0xFF.toByte(), rom.flash[0x1FFF])
        val total = images.sumOf { it.data.size }
        assertEquals(total, steps.last().doneBytes)
        assertTrue(steps.all { it.totalBytes == total })
        assertTrue(steps.zipWithNext().all { (a, b) -> a.doneBytes <= b.doneBytes })
        assertTrue(rom.requestsOf(EspRomProtocol.FLASH_END).isEmpty())
    }

    @Test
    fun `what is already in flash is not written again`() {
        val rom = FakeEspRom()
        val l = loader(rom)
        val boot = image("bootloader", 0x2000, 2500)
        EspRomFlasher(l).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(boot, image("application", 0x10000, 9000, 3)))
        rom.requests.clear()
        // An update: same bootloader, new application
        EspRomFlasher(l).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(boot, image("application", 0x10000, 9000, 4)))
        val begins = rom.requestsOf(EspRomProtocol.FLASH_BEGIN)
        assertEquals(1, begins.size)
        assertEquals(0x10000L, EspRomProtocol.u32(begins[0], 8 + 12))
    }

    @Test
    fun `a block the chip rejects is sent again, and a write that keeps failing is reported`() {
        val rom = FakeEspRom().apply { failBlocks = 2 }
        EspRomFlasher(loader(rom)).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(image("application", 0x10000, 3000)))
        assertEquals(3 + 2, rom.requestsOf(EspRomProtocol.FLASH_DATA).size)

        val broken = FakeEspRom().apply { failBlocks = 3 }
        assertThrows(EspFlashException::class.java) {
            EspRomFlasher(loader(broken)).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(image("application", 0x10000, 3000)))
        }
    }

    @Test
    fun `flash content that differs from what was sent fails the verification`() {
        val rom = FakeEspRom().apply { corruptWrites = true }
        val e = assertThrows(EspFlashException::class.java) {
            EspRomFlasher(loader(rom)).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(image("application", 0x10000, 3000)))
        }
        assertTrue(e.message!!.contains("application"))
    }

    @Test
    fun `an image beyond the end of flash is refused before anything is erased`() {
        val rom = FakeEspRom()
        assertThrows(EspFlashException::class.java) {
            EspRomFlasher(loader(rom)).flash(EspChip.ESP32_C5, 2L * 1024 * 1024, listOf(image("application", 0x1FFC00, 2048)))
        }
        assertTrue(rom.requests.isEmpty())
    }

    @Test
    fun `stopping between blocks ends the write`() {
        val rom = FakeEspRom()
        var blocks = 0
        assertThrows(EspFlashException::class.java) {
            EspRomFlasher(loader(rom)).flash(
                EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(image("application", 0x10000, 8000)),
                isActive = { rom.requestsOf(EspRomProtocol.FLASH_DATA).size < 2 }
            ) { if (it.step == EspFlashStep.WRITING) blocks++ }
        }
        assertEquals(2, blocks)
    }

    @Test
    fun `a chip that stops answering is an error, not a hang`() {
        val rom = FakeEspRom()
        val l = loader(rom)
        assertTrue(l.sync())
        rom.listening = false
        assertThrows(EspFlashException::class.java) { l.attachFlash(EspChip.ESP32_C5) }
        assertNull(l.securityInfo())
    }

    @Test
    fun `an ESP32 with its flash on other pins is attached with the pins from its eFuses`() {
        // esptool get_chip_spi_pads: clk, q, d, cs in word 5 (5 bits each), hd in word 3 bits 4..8
        val rom = FakeEspRom(chipId = null).apply {
            registers[0x3FF5A014] = 6L or (17L shl 5) or (8L shl 10) or (16L shl 15)
            registers[0x3FF5A00C] = 11L shl 4
        }
        loader(rom).attachFlash(EspChip.ESP32)
        val request = rom.requestsOf(EspRomProtocol.SPI_ATTACH).single()
        assertEquals(8 + 8, request.size)
        // esptool _define_spi_conn: (hd << 24) | (cs << 18) | (d << 12) | (q << 6) | clk
        assertEquals((11L shl 24) or (16L shl 18) or (8L shl 12) or (17L shl 6) or 6L, EspRomProtocol.u32(request, 8))
        assertEquals(0L, EspRomProtocol.u32(request, 12))
        // Other chips: always the default pins, whatever those addresses hold
        val c5 = FakeEspRom().apply { registers[0x3FF5A014] = 0x1234 }
        loader(c5).attachFlash(EspChip.ESP32_C5)
        assertEquals(0L, EspRomProtocol.u32(c5.requestsOf(EspRomProtocol.SPI_ATTACH).single(), 8))
    }

    @Test
    fun `a register write can be limited to some bits`() {
        val rom = FakeEspRom()
        loader(rom).writeRegister(EspChip.ESP32_S3.forceDownloadBootRegister!!, 0, mask = 0x1)
        val request = rom.requestsOf(EspRomProtocol.WRITE_REG).single()
        assertEquals(0x6000812CL, EspRomProtocol.u32(request, 8))
        assertEquals(0x1L, EspRomProtocol.u32(request, 16))
    }

    @Test
    fun `flushing a port that never falls silent ends`() {
        val rom = object : com.flockyou.scanner.esp.EspTransport {
            var now = 0L
            override fun read(buffer: ByteArray, timeoutMs: Int): Int { now += 10; buffer[0] = 0x55; return 1 }
            override fun write(data: ByteArray) {}
            override fun close() {}
        }
        EspRomLoader(rom, { rom.now }, { rom.now += it }).flushInput()
        assertTrue(rom.now in 1_000..1_100)
    }

    @Test
    fun `the ESP32 gets the short FLASH_BEGIN`() {
        val rom = FakeEspRom(chipId = null)
        EspRomFlasher(loader(rom)).flash(EspChip.ESP32, 4L * 1024 * 1024, listOf(image("application", 0x10000, 100)))
        assertEquals(8 + 16, rom.requestsOf(EspRomProtocol.FLASH_BEGIN).single().size)
        val c5 = FakeEspRom()
        EspRomFlasher(loader(c5)).flash(EspChip.ESP32_C5, 4L * 1024 * 1024, listOf(image("application", 0x10000, 100)))
        assertEquals(8 + 20, c5.requestsOf(EspRomProtocol.FLASH_BEGIN).single().size)
    }
}
