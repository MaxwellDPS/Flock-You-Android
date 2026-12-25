package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionPatterns.MacPrefix
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.data.model.VendorBleSignature
import java.util.UUID

/**
 * Security-testing tools by the fixed identifiers their software ships with.
 *
 * Flipper Zero: its Bluetooth serial service is 0x3080 plus the case colour (0 not set, 1 black,
 * 2 white, 3 transparent), per flipperzero-firmware serial_profile.c and furi_hal_version.h as cited
 * by OVERWATCH; Wall of Flippers lists 0x3081-0x3083 too. The firmware itself was not read here. It
 * is sent by a Flipper that is merely switched on with Bluetooth, renamed or not, so it shows that
 * one is near and nothing about an attack: LOW. Attack behaviour (pairing pop-up spam, BadUSB
 * names, replays) has its own, higher rules. 0x308A is another product and is not matched.
 *
 * Rogue access points: the address each tool uses unless its user changes it, as cited by
 * OVERWATCH from wifiphisher interfaces.py, eaphammer hostapd.ini and WiFi Pumpkin 3 config.ini
 * (not read here). eaphammer's and WiFi Pumpkin's are matched as whole addresses: 00:11:22 is a
 * common example prefix and BC:F6:85 is D-Link's block. wifiphisher randomises the last three
 * bytes inside 00:00:00 (Xerox); broken drivers also report addresses there, so that block is
 * only a weak hint: LOW, which raises no alert by default. The all-zero "no address" is not
 * matched. A fake network that behaves like one is reported by the evil-twin and rogue-AP checks.
 */
internal object AttackToolSignatures {

    const val FLIPPER_SCORE = 35
    const val EXACT_ADDRESS_SCORE = 65
    const val WIFIPHISHER_SCORE = 30

    private val FLIPPER_SERVICES = 0x3080..0x3083

    fun flipperService(serviceUuids: List<UUID>): Int? =
        serviceUuids.firstNotNullOfOrNull { uuid -> VendorBleSignatures.shortUuid(uuid)?.takeIf { it in FLIPPER_SERVICES } }

    val FLIPPER = VendorBleSignature(
        id = "flipper_serial_service",
        deviceType = DeviceType.FLIPPER_ZERO,
        manufacturer = "Flipper Devices",
        threatScore = FLIPPER_SCORE,
        description = "Flipper Zero serial service (0x3080-0x3083) - a Flipper is near; this alone is not an attack",
        serviceUuids16 = FLIPPER_SERVICES.toSet()
    )

    /** The tool whose default access-point address [bssid] is, or null. */
    fun rogueApDefault(bssid: String): MacPrefix? {
        val mac = bssid.uppercase().replace('-', ':')
        fun hit(score: Int, text: String) = MacPrefix(mac.take(8), DeviceType.ROGUE_AP, "", score, text)
        fun exact(tool: String) =
            hit(EXACT_ADDRESS_SCORE, "Default access-point address of $tool, a tool for fake Wi-Fi networks")
        return when {
            mac == "00:11:22:33:44:00" -> exact("eaphammer")
            mac == "BC:F6:85:03:36:5B" -> exact("WiFi Pumpkin 3")
            mac.length == 17 && mac.startsWith("00:00:00:") && mac != "00:00:00:00:00:00" ->
                hit(
                    WIFIPHISHER_SCORE,
                    "Weak hint: address in the 00:00:00 block, which the wifiphisher tool uses by default - " +
                        "faulty Wi-Fi drivers report such addresses too"
                )
            else -> null
        }
    }
}
