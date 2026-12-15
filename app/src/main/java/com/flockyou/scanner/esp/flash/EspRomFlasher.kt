package com.flockyou.scanner.esp.flash

import java.security.MessageDigest

/** Bytes to put at one flash offset. */
class EspFlashImage(val name: String, val offset: Long, data: ByteArray) {
    /** Padded to a multiple of four bytes with 0xFF, as esptool does before writing. */
    val data: ByteArray = if (data.size % 4 == 0) data else data + ByteArray(4 - data.size % 4) { 0xFF.toByte() }
    val md5: String by lazy { md5Hex(this.data) }
}

enum class EspFlashStep { CHECKING, ERASING, WRITING, VERIFYING }

/** Where a write stands: [doneBytes] of [totalBytes] over all images. */
data class EspFlashProgress(val step: EspFlashStep, val image: String, val doneBytes: Int, val totalBytes: Int)

internal fun md5Hex(data: ByteArray): String =
    MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }

/**
 * Writes a set of images through the ROM loader and proves each one arrived: after writing,
 * the chip computes the MD5 of the flash region and it must equal the image's.
 *
 * The order of commands is esptool's for `write-flash --no-stub --no-compress`: attach the
 * flash, set its size, then per image FLASH_BEGIN (erase), FLASH_DATA blocks, SPI_FLASH_MD5.
 * FLASH_END is not sent: it would make the ROM leave download mode.
 */
class EspRomFlasher(private val loader: EspRomLoader) {

    /**
     * @param skipUnchanged ask the chip for the MD5 of each region first and leave an image
     *   that is already there alone. An update then rewrites only what changed, and the
     *   bootloader, which a board cannot start without, is rarely touched.
     * @param isActive checked between blocks; a write that is stopped leaves the board
     *   without working firmware until it is flashed again.
     */
    fun flash(
        chip: EspChip,
        flashSizeBytes: Long,
        images: List<EspFlashImage>,
        skipUnchanged: Boolean = true,
        isActive: () -> Boolean = { true },
        progress: (EspFlashProgress) -> Unit = {}
    ) {
        val total = images.sumOf { it.data.size }
        for (image in images) {
            if (image.offset + image.data.size > flashSizeBytes) {
                throw EspFlashException("The firmware does not fit the flash size it was built for")
            }
        }
        loader.attachFlash(chip)
        loader.setFlashSize(flashSizeBytes)

        var done = 0
        for (image in images) {
            val size = image.data.size
            if (!isActive()) throw EspFlashException("Stopped")
            if (skipUnchanged) {
                progress(EspFlashProgress(EspFlashStep.CHECKING, image.name, done, total))
                if (loader.flashMd5(image.offset, size) == image.md5) { done += size; continue }
            }
            progress(EspFlashProgress(EspFlashStep.ERASING, image.name, done, total))
            val blocks = loader.flashBegin(chip, size, image.offset)
            val blockSize = EspRomProtocol.FLASH_BLOCK_SIZE
            for (sequence in 0 until blocks) {
                if (!isActive()) throw EspFlashException("Stopped while writing: the board has to be flashed again")
                val from = sequence * blockSize
                val block = ByteArray(blockSize) { 0xFF.toByte() }
                val length = minOf(blockSize, size - from)
                image.data.copyInto(block, 0, from, from + length)
                loader.flashBlock(block, sequence)
                progress(EspFlashProgress(EspFlashStep.WRITING, image.name, done + from + length, total))
            }
            progress(EspFlashProgress(EspFlashStep.VERIFYING, image.name, done + size, total))
            val written = loader.flashMd5(image.offset, size)
            if (written != image.md5) {
                throw EspFlashException("The ${image.name} did not arrive intact: what the board holds differs from what was sent")
            }
            done += size
        }
    }
}
