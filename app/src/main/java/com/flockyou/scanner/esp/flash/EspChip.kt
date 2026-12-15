package com.flockyou.scanner.esp.flash

/**
 * Watchdog registers that must be quieted while a chip is flashed over its own USB
 * Serial/JTAG port: in that mode the ROM does not feed them and they would reset the chip
 * mid-write (esptool, `disable_watchdogs`).
 */
data class EspWatchdogRegisters(
    val wdtConfig0: Long,
    val wdtWriteProtect: Long,
    val wdtKey: Long,
    val swdConfig: Long,
    val swdWriteProtect: Long,
    val swdKey: Long,
    val swdAutoFeed: Long
)

/**
 * The chips the app can flash. Every number is from esptool 5.4.0, `esptool/targets/<chip>.py`
 * (IMAGE_CHIP_ID, MAGIC_VALUE, RTC_CNTL_* / LP_WDT registers).
 *
 * [target] is the name the firmware build uses (ESP-IDF `CONFIG_IDF_TARGET`) and the name of
 * the chip's folder in the firmware bundle.
 */
enum class EspChip(
    val target: String,
    val displayName: String,
    /** Chip id in the image header and in the ROM's security info. */
    val imageChipId: Int,
    /** FLASH_BEGIN carries a fifth word (encrypted write); the ESP32's ROM does not take it. */
    val extendedFlashBegin: Boolean,
    val watchdogs: EspWatchdogRegisters?,
    /**
     * Register whose bit 0 keeps the chip in download mode across a restart, when download
     * mode was entered through the chip's own USB port. esptool clears it before its hard
     * reset on the ESP32-S3 only (`ESP32S3ROM.hard_reset`, RTC_CNTL_OPTION1_REG).
     */
    val forceDownloadBootRegister: Long? = null,
    /** Whether the bundled firmware talks over the chip's own USB port (not a UART). */
    val firmwareUsesOwnUsbPort: Boolean = true
) {
    ESP32("esp32", "ESP32", 0, false, null, firmwareUsesOwnUsbPort = false),
    ESP32_C3(
        "esp32c3", "ESP32-C3", 5, true,
        // RTCCNTL_BASE_REG 0x60008000: WDTCONFIG0 +0x90, WDTWPROTECT +0xA8, SWD_CONF +0xAC, SWD_WPROTECT +0xB0
        EspWatchdogRegisters(0x60008090, 0x600080A8, 0x50D83AA1, 0x600080AC, 0x600080B0, 0x8F1D312A, 1L shl 31)
    ),
    ESP32_S3(
        "esp32s3", "ESP32-S3", 9, true,
        // RTCCNTL_BASE_REG 0x60008000: WDTCONFIG0 +0x98, WDTWPROTECT +0xB0, SWD_CONF +0xB4, SWD_WPROTECT +0xB8
        EspWatchdogRegisters(0x60008098, 0x600080B0, 0x50D83AA1, 0x600080B4, 0x600080B8, 0x8F1D312A, 1L shl 31),
        forceDownloadBootRegister = 0x6000812C
    ),
    ESP32_C6("esp32c6", "ESP32-C6", 13, true, LP_WDT),
    /** `ESP32C5ROM(ESP32C6ROM)`: the same LP watchdog registers as the C6. */
    ESP32_C5("esp32c5", "ESP32-C5", 23, true, LP_WDT);

    companion object {
        /** Value of the ROM word at [MAGIC_REGISTER] on an ESP32 (`ESP32ROM.MAGIC_VALUE`). */
        const val ESP32_MAGIC = 0x00F01D83L

        /** `CHIP_DETECT_MAGIC_REG_ADDR`: a ROM address whose content differs per chip model. */
        const val MAGIC_REGISTER = 0x40001000L

        fun byImageChipId(id: Int): EspChip? = values().firstOrNull { it.imageChipId == id && it != ESP32 }
        fun byTarget(target: String): EspChip? = values().firstOrNull { it.target == target }
    }
}

// DR_REG_LP_WDT_BASE 0x600B1C00: RWDT_CONFIG0 +0x0, RWDT_WPROTECT +0x18, SWD_CONFIG +0x1C,
// SWD_WPROTECT +0x20; the SWD key equals the WDT key on these chips.
private val LP_WDT = EspWatchdogRegisters(0x600B1C00, 0x600B1C18, 0x50D83AA1, 0x600B1C1C, 0x600B1C20, 0x50D83AA1, 1L shl 18)
