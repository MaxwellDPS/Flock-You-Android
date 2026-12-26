package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionPatterns.MacPrefix
import com.flockyou.data.model.DeviceType

/**
 * Hikvision door terminals in setup mode. A new terminal opens the hotspot "AP_<serial number>"
 * until it is activated (quick start guide of the DS-K1T321 face recognition terminals, document
 * UD31158B-D). "AP_..." is a common name for any access point, so it counts only on an address of
 * Hikvision; there it is more exact than the address alone, which says "camera".
 *
 * MEDIUM at most and worded as possible: at least one card reader of the maker (DS-K1T805) uses the
 * same name. An installed terminal is usually wired and has the hotspot off, so it is not seen.
 */
internal object AccessTerminalRules {

    const val SCORE = 50
    const val DESCRIPTION = "Hikvision door terminal in setup mode: many of these recognise faces, some only read cards"

    private const val MAKER = "Hikvision"
    private val SETUP_NAME = Regex("(?i)^AP_[0-9a-z-]{6,}$")

    /** The better match for [ssid] on an address that matched [byAddress], or null. */
    fun refine(ssid: String, byAddress: MacPrefix): MacPrefix? =
        if (byAddress.manufacturer == MAKER && SETUP_NAME.matches(ssid.trim())) {
            MacPrefix(byAddress.prefix, DeviceType.FACIAL_RECOGNITION, MAKER, SCORE, DESCRIPTION)
        } else null
}
