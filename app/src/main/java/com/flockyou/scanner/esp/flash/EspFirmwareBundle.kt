package com.flockyou.scanner.esp.flash

import com.google.gson.JsonParser
import java.io.InputStream

/** One file of a firmware build and where in flash it belongs. */
data class EspFirmwarePart(val name: String, val offset: Long, val file: String, val size: Int, val md5: String)

/** The firmware for one chip. */
data class EspFirmwareTarget(val target: String, val flashSizeBytes: Long, val parts: List<EspFirmwarePart>)

/**
 * The board firmware carried inside the APK (`assets/esp_firmware/manifest.json`, written by
 * `esp32_sniffer/tools/make_flash_bundle.py` at build time). It is never downloaded: the app
 * flashes exactly what it was built with.
 */
data class EspFirmwareManifest(
    /** Version the firmware reports in HELLO (`SNIFFER_FW_VERSION`). */
    val version: String,
    /** Commit the firmware was built from, for the user to see; may be empty. */
    val sourceCommit: String,
    val targets: List<EspFirmwareTarget>
) {
    fun forChip(chip: EspChip): EspFirmwareTarget? = targets.firstOrNull { it.target == chip.target }
    val chips: List<EspChip> get() = targets.mapNotNull { EspChip.byTarget(it.target) }
}

object EspFirmwareBundle {
    const val ASSET_DIR = "esp_firmware"
    const val MANIFEST = "manifest.json"
    private const val FORMAT = 1
    private const val MAX_PART_BYTES = 8 * 1024 * 1024
    private const val IMAGE_MAGIC = 0xE9
    private val HEX32 = Regex("[0-9a-f]{32}")
    private val SAFE_PATH = Regex("[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+)*")

    /** Null if the text is not a manifest this app version understands. */
    fun parseManifest(json: String): EspFirmwareManifest? = try {
        val root = JsonParser.parseString(json).asJsonObject
        if (root.get("format").asInt != FORMAT) null
        else {
            val targets = root.getAsJsonArray("targets").map { element ->
                val t = element.asJsonObject
                EspFirmwareTarget(
                    target = t.get("target").asString,
                    flashSizeBytes = t.get("flashSize").asLong,
                    parts = t.getAsJsonArray("parts").map { p ->
                        val part = p.asJsonObject
                        EspFirmwarePart(
                            name = part.get("name").asString,
                            offset = part.get("offset").asLong,
                            file = part.get("file").asString,
                            size = part.get("size").asInt,
                            md5 = part.get("md5").asString
                        )
                    }.sortedBy { it.offset }
                )
            }
            val sound = targets.isNotEmpty() && targets.all { target ->
                target.flashSizeBytes > 0 && target.parts.isNotEmpty() && target.parts.all {
                    it.offset >= 0 && it.size in 1..MAX_PART_BYTES && HEX32.matches(it.md5) &&
                        SAFE_PATH.matches(it.file) && ".." !in it.file
                } && noOverlap(target.parts)
            }
            if (!sound) null
            else EspFirmwareManifest(
                version = root.get("version").asString,
                sourceCommit = root.get("sourceCommit")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                targets = targets
            )
        }
    } catch (e: Exception) {
        null
    }

    private fun noOverlap(sorted: List<EspFirmwarePart>): Boolean =
        sorted.zipWithNext().all { (a, b) -> a.offset + a.size <= b.offset }

    /**
     * Reads the images for [chip], checked against the manifest: size, MD5, and for an
     * application or bootloader image the chip id in its header, so firmware for one chip can
     * never be written to another.
     *
     * @param open opens a file of the bundle by its path relative to [ASSET_DIR]
     */
    fun loadImages(manifest: EspFirmwareManifest, chip: EspChip, open: (String) -> InputStream): List<EspFlashImage> {
        val target = manifest.forChip(chip)
            ?: throw EspFlashException("This app build carries no firmware for the ${chip.displayName}")
        return target.parts.map { part ->
            val bytes = try {
                open(part.file).use { it.readBytes() }
            } catch (e: Exception) {
                throw EspFlashException("The firmware file ${part.file} is missing from the app", e)
            }
            if (bytes.size != part.size || md5Hex(bytes) != part.md5) {
                throw EspFlashException("The firmware file ${part.file} inside the app is damaged")
            }
            imageChipId(bytes)?.let { id ->
                if (id != chip.imageChipId) throw EspFlashException("The firmware file ${part.file} is for another chip")
            }
            EspFlashImage(part.name, part.offset, bytes)
        }
    }

    /**
     * Chip id from an ESP image header (`esp_image_header_t`: magic 0xE9 at byte 0, chip id
     * as u16 at byte 12), or null for a file that is not an image (the partition table).
     */
    fun imageChipId(bytes: ByteArray): Int? {
        if (bytes.size < 24 || (bytes[0].toInt() and 0xFF) != IMAGE_MAGIC) return null
        return (bytes[12].toInt() and 0xFF) or ((bytes[13].toInt() and 0xFF) shl 8)
    }
}
