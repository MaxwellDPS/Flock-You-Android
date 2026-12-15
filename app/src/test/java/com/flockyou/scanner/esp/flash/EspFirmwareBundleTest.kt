package com.flockyou.scanner.esp.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException

class EspFirmwareBundleTest {

    /** A minimal ESP image header for [chipId]: magic 0xE9, chip id at byte 12. */
    private fun imageFor(chipId: Int, size: Int = 64) = ByteArray(size).also {
        it[0] = 0xE9.toByte()
        it[12] = chipId.toByte()
    }

    private val boot = imageFor(23)
    private val table = ByteArray(32) { 0xAA.toByte() }
    private val app = imageFor(23, 128)
    private val files = mapOf("esp32c5/bootloader.bin" to boot, "esp32c5/partitions.bin" to table, "esp32c5/firmware.bin" to app)

    private fun open(path: String) = ByteArrayInputStream(files[path] ?: throw FileNotFoundException(path))

    private fun part(name: String, offset: Int, file: String, bytes: ByteArray) =
        """{"name":"$name","offset":$offset,"file":"$file","size":${bytes.size},"md5":"${md5Hex(bytes)}"}"""

    private fun manifest(
        parts: String = listOf(
            part("application", 0x10000, "esp32c5/firmware.bin", app),
            part("bootloader", 0x2000, "esp32c5/bootloader.bin", boot),
            part("partition table", 0x8000, "esp32c5/partitions.bin", table)
        ).joinToString(","),
        format: Int = 1
    ) = """{"format":$format,"version":"0.1.0","sourceCommit":"abc1234",
        "targets":[{"target":"esp32c5","flashSize":4194304,"parts":[$parts]}]}"""

    @Test
    fun `a manifest is read and its parts are ordered by offset`() {
        val m = EspFirmwareBundle.parseManifest(manifest())!!
        assertEquals("0.1.0", m.version)
        assertEquals(listOf(EspChip.ESP32_C5), m.chips)
        val images = EspFirmwareBundle.loadImages(m, EspChip.ESP32_C5, ::open)
        assertEquals(listOf(0x2000L, 0x8000L, 0x10000L), images.map { it.offset })
        assertEquals(listOf("bootloader", "partition table", "application"), images.map { it.name })
    }

    @Test
    fun `a manifest of another format, broken text or a bad part is refused`() {
        assertNull(EspFirmwareBundle.parseManifest(manifest(format = 2)))
        assertNull(EspFirmwareBundle.parseManifest("not json"))
        assertNull(EspFirmwareBundle.parseManifest("""{"format":1,"version":"1","targets":[]}"""))
        // A path that leaves the bundle
        assertNull(EspFirmwareBundle.parseManifest(manifest(part("application", 0x10000, "../secrets.bin", app))))
        assertNull(EspFirmwareBundle.parseManifest(manifest(part("application", 0x10000, "/etc/hosts", app))))
        // Two parts that overlap in flash
        assertNull(
            EspFirmwareBundle.parseManifest(
                manifest(part("bootloader", 0x2000, "esp32c5/bootloader.bin", boot) + "," + part("application", 0x2020, "esp32c5/firmware.bin", app))
            )
        )
    }

    @Test
    fun `no firmware for the chip is said plainly`() {
        val m = EspFirmwareBundle.parseManifest(manifest())!!
        assertThrows(EspFlashException::class.java) { EspFirmwareBundle.loadImages(m, EspChip.ESP32_C6, ::open) }
    }

    @Test
    fun `a file that does not match the manifest is refused`() {
        val wrongHash = manifest(part("application", 0x10000, "esp32c5/firmware.bin", app).replace(md5Hex(app), md5Hex(boot)))
        val m = EspFirmwareBundle.parseManifest(wrongHash)!!
        assertThrows(EspFlashException::class.java) { EspFirmwareBundle.loadImages(m, EspChip.ESP32_C5, ::open) }
        val missing = EspFirmwareBundle.parseManifest(manifest(part("application", 0x10000, "esp32c5/nothing.bin", app)))!!
        assertThrows(EspFlashException::class.java) { EspFirmwareBundle.loadImages(missing, EspChip.ESP32_C5, ::open) }
    }

    @Test
    fun `an image built for another chip is never handed out`() {
        // The manifest claims the C6 folder holds C6 firmware, but the image header says C5
        val json = manifest().replace("\"target\":\"esp32c5\"", "\"target\":\"esp32c6\"")
        val m = EspFirmwareBundle.parseManifest(json)!!
        assertNotNull(m.forChip(EspChip.ESP32_C6))
        assertThrows(EspFlashException::class.java) { EspFirmwareBundle.loadImages(m, EspChip.ESP32_C6, ::open) }
    }

    @Test
    fun `the chip id is read from an image header only`() {
        assertEquals(23, EspFirmwareBundle.imageChipId(boot))
        assertNull(EspFirmwareBundle.imageChipId(table))
        assertNull(EspFirmwareBundle.imageChipId(ByteArray(4)))
    }
}
