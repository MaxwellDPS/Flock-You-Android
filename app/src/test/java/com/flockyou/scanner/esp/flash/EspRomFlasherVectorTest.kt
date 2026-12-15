package com.flockyou.scanner.esp.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flasher must send what esptool sends. `src/test/resources/esp_flash/esptool_*.trace`
 * holds every request esptool 5.4.0 made while writing three small images through the ROM
 * loader (`write-flash --no-stub --no-compress`), recorded by
 * `tools/esp_flash_vectors/make_vectors.sh`. esptool also reads registers to print the chip
 * description and probe the flash chip; those requests are not part of writing and are left
 * out of the comparison.
 */
class EspRomFlasherVectorTest {

    /** The same bytes make_vectors.sh writes. */
    private fun pattern(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed) and 0xFF).toByte() }

    private val images get() = listOf(
        EspFlashImage("a", 0x2000, pattern(2500, 7)),
        EspFlashImage("b", 0x8000, pattern(3072, 11)),
        EspFlashImage("c", 0x10000, pattern(5001, 13))
    )

    private val compared = setOf(
        EspRomProtocol.SYNC, EspRomProtocol.SPI_ATTACH, EspRomProtocol.SPI_SET_PARAMS,
        EspRomProtocol.FLASH_BEGIN, EspRomProtocol.FLASH_DATA, EspRomProtocol.SPI_FLASH_MD5,
        EspRomProtocol.GET_SECURITY_INFO
    )

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun recorded(name: String, commands: Set<Int> = compared): List<String> =
        javaClass.getResourceAsStream("/esp_flash/$name")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() && it.substring(2, 4).toInt(16) in commands }

    private fun sent(chipId: Int?, commands: Set<Int> = compared): List<String> {
        val rom = FakeEspRom(chipId = chipId)
        val loader = EspRomLoader(rom, rom::clock, rom::sleep)
        assertTrue(loader.sync())
        val chip = loader.identify()
        EspRomFlasher(loader).flash(chip, 4L * 1024 * 1024, images, skipUnchanged = false)
        return rom.requests.filter { (it[1].toInt() and 0xFF) in commands }.map(::hex)
    }

    @Test
    fun `ESP32-C5 requests equal esptool's`() {
        assertEquals(recorded("esptool_esp32c5.trace"), sent(chipId = 23))
    }

    @Test
    fun `ESP32-C3 requests equal esptool's`() {
        assertEquals(recorded("esptool_esp32c3.trace"), sent(chipId = 5))
    }

    @Test
    fun `ESP32 requests equal esptool's`() {
        // esptool asks an ESP32 for its security info twice (two answer lengths) before it
        // falls back to the magic word; how often is not part of writing
        val commands = compared - EspRomProtocol.GET_SECURITY_INFO
        assertEquals(recorded("esptool_esp32.trace", commands), sent(chipId = null, commands = commands))
    }

    @Test
    fun `the recording is the one this test expects`() {
        val trace = recorded("esptool_esp32c5.trace")
        // 1 sync, 1 security info, attach, set params, 3 x (begin + md5), 3 + 3 + 5 data blocks
        assertEquals(1 + 1 + 1 + 1 + 3 * 2 + 11, trace.size)
    }
}
