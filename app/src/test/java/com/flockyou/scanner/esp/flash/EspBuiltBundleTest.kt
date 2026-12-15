package com.flockyou.scanner.esp.flash

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The real firmware bundle, when one has been built into the assets
 * (`scripts/build-esp-firmware-bundle.sh`; it is not committed, so this is skipped where no
 * firmware was built): every chip's images load, pass the chip-id check and go through the
 * flasher into a model of that chip's ROM.
 */
class EspBuiltBundleTest {
    private val dir = File("src/main/assets/${EspFirmwareBundle.ASSET_DIR}")

    @Test
    fun `every bundled chip's firmware loads and flashes into a model ROM`() {
        val manifestFile = File(dir, EspFirmwareBundle.MANIFEST)
        assumeTrue("no firmware bundle built", manifestFile.isFile)
        val manifest = EspFirmwareBundle.parseManifest(manifestFile.readText())!!
        assertTrue(manifest.version.isNotBlank())
        assertEquals("every bundled target is a chip the app knows", manifest.targets.size, manifest.chips.size)

        for (chip in manifest.chips) {
            val target = manifest.forChip(chip)!!
            val images = EspFirmwareBundle.loadImages(manifest, chip) { File(dir, it).inputStream() }
            assertEquals(listOf("bootloader", "partition table", "application"), images.map { it.name })

            val rom = FakeEspRom(chipId = chip.imageChipId.takeIf { chip != EspChip.ESP32 })
            val loader = EspRomLoader(rom, rom::clock, rom::sleep)
            assertTrue(loader.sync())
            assertEquals(chip, loader.identify())
            EspRomFlasher(loader).flash(chip, target.flashSizeBytes, images)
            for (image in images) {
                val at = image.offset.toInt()
                assertArrayEquals("${chip.displayName} ${image.name}", image.data, rom.flash.copyOfRange(at, at + image.data.size))
            }
        }
    }
}
