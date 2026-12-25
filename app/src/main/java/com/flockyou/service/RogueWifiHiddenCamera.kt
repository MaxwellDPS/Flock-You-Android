package com.flockyou.service

import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.Companion.HIDDEN_CAMERA_OUIS
import com.flockyou.service.RogueWifiMonitor.Companion.HIDDEN_CAMERA_SSID_PATTERNS

/**
 * Turns the hidden-camera match of [RogueWifiMonitor] (camera-maker OUI, camera-style SSID)
 * into a rating, so it can be reported as a detection and not only listed under
 * "suspicious networks".
 *
 * ## Rating
 * - **OUI only**: weak. The maker also sells recorders, doorbells and plain consumer cameras,
 *   and the access point may be any of them. LOW, score [OUI_ONLY_SCORE].
 * - **Camera name**: stronger, the device names itself a camera or carries a camera maker's
 *   default name. MEDIUM, score [SSID_SCORE]; with the OUI, [SSID_AND_OUI_SCORE].
 * - **Generic name only** ([GENERIC_SSID_PATTERNS]: "setup-1a2b", "tuya...", "smartlife-...",
 *   "usb-...", doorbell and thermostat brands): any smart plug, bulb, printer or doorbell in
 *   setup mode is named like this. Weak, rated like a maker-only match: LOW, score
 *   [OUI_ONLY_SCORE]. With a camera-maker OUI it counts as a camera name.
 *
 * - **Name that explains itself otherwise** ([WeakName]): recorded LOW, score [OUI_ONLY_SCORE],
 *   unless the address is a camera maker's:
 *   - a consumer home-camera brand ("ARLO_VMB_1234", "Blink-1a2b"): the base station of the
 *     user's or a neighbour's own camera system, on the air day and night;
 *   - a descriptive name without any digit ("HomeCams", "Camera", "BabyMonitor"): somebody typed
 *     it for their own network. Factory names carry a serial number or address digits, or no two
 *     cameras in a room could be told apart;
 *   - a name heard on both bands from one maker's hardware: a router or mesh. A camera's setup
 *     hotspot is one radio on one band.
 *
 * ## One report per device
 * The cooldown was per BSSID and rating, so one router with a camera-like name gave a report for
 * each band and mesh node in the first scan, and one more when its information elements arrived.
 * It is now per device, and only stronger evidence is reported again ([WifiDeviceReports]).
 *
 * ## Remaining gap
 * A real hidden camera is rated LOW, not MEDIUM, when its hotspot has a renamed or factory name
 * without a digit, carries a consumer brand's name on an unlisted address, or shares its name and
 * maker with an access point on the other band. It is still stored. One whose owner gave it an
 * ordinary name, or that joined a network as a client, is not seen by this rule at all. Two
 * cameras of one maker with the same name count as one device for [REPORT_COOLDOWN_MS]. In the
 * other direction a home camera with a numbered factory name in setup mode is still MEDIUM: it
 * looks exactly like a hidden one.
 *
 * Never HIGH: a camera access point nearby is not evidence that someone is being recorded,
 * and the scanning service only notifies for HIGH and CRITICAL WiFi anomalies. The finding is
 * stored and shown in the history.
 *
 * ## No second row for a signature match
 * The signature database (`DetectionPatterns`) already reports some of these networks through
 * `WifiDetectionHandler` (hidden-camera SSID patterns, Hikvision / Dahua OUIs, consumer camera
 * brands). When the SSID or the BSSID matches there, [Verdict.coveredBySignature] is true and
 * the monitor does not report the network again.
 */
internal object HiddenCameraWifiRules {

    /** Camera-maker OUI and nothing else (LOW band). */
    const val OUI_ONLY_SCORE = 35

    /** Camera-style SSID (MEDIUM band). */
    const val SSID_SCORE = 55

    /** Camera-style SSID on a camera-maker OUI (MEDIUM band). */
    const val SSID_AND_OUI_SCORE = 65

    /**
     * One report per network and rating in this time. The general anomaly cooldown is 2
     * minutes, which suits an attack in progress; a camera access point stays where it is.
     */
    const val REPORT_COOLDOWN_MS = 30 * 60_000L

    /**
     * The entries of the hidden-camera SSID table that do not name a camera: setup-mode and
     * smart-home platform names shared by plugs, bulbs and printers, and consumer brands whose
     * best-known products are doorbells and thermostats. A match on one of these alone is weak.
     */
    internal val GENERIC_SSID_PATTERNS = listOf(
        Regex("(?i)^(ring|nest)([-_ ].*)?$"),
        Regex("(?i)^setup[-_]?[0-9a-f]+$"),
        Regex("(?i)^config[-_]?[0-9a-f]+$"),
        Regex("(?i)^direct[-_]?[0-9a-f]*$"),
        Regex("(?i)^(device|iot)[-_]?setup.*"),
        Regex("(?i)^smartlife[-_]?[0-9a-f]+$"),
        Regex("(?i)^tuya[-_]?.*"),
        Regex("(?i)^(usb|adapter|hub)[-_]?[0-9a-f]+$"),
        Regex("(?i)^p2p[-_]?[0-9a-f]*$")
    )

    /**
     * Address blocks (IEEE assets/oui.csv) of ISP gateways and of Google's home devices. A
     * setup-mode name on one of them ("SETUP-1A2B", "setup1A2B") is the gateway's or the Nest /
     * Google Home device's own setup network: the drive audit of 2026-12-20 stored 100 "hidden
     * camera" rows of that kind, all on these blocks or on locally-administered addresses
     * derived from them (compared with [BssidSiblings.vendorKey]).
     * Commscope, Vantiva (formerly Technicolor), Arcadyan, Google.
     */
    private val GATEWAY_SETUP_OUIS = setOf(
        "10:E1:77", "1C:93:7C", "8C:76:3F", "F8:79:0A", "D4:6C:6D",                     // Commscope
        "08:A7:C0", "3C:B7:4B", "48:4B:D4", "54:A6:5C", "6C:55:E8", "70:03:7E", "98:52:4A", // Vantiva USA
        "A4:56:CC", "E4:BF:FA", "F4:C1:14", "88:9E:68", "A0:FF:70", "7C:9A:54", "F8:5E:42", // Vantiva USA
        "80:D0:4A", "D4:B9:2F",                                                          // Vantiva USA
        "18:60:41",                                                                      // Arcadyan
        "3C:28:6D", "60:B7:6E", "9C:4F:5F", "B0:2A:43", "B0:6A:41"                       // Google
    )

    /** Generic setup names, the only ones excused on a gateway address. */
    private val SETUP_NAME = Regex("(?i)^setup[-_]?[0-9a-f]+$")

    /**
     * Brand names of things that are not cameras: robot vacuums and other appliances of the
     * camera brands ("eufy RoboVac", "eufy Clean"), and businesses that share a brand's word
     * ("Blink Fitness", "Blink Charging"). They match the brand pattern of the table.
     */
    private val NOT_A_CAMERA_NAME = Regex("(?i)(.*(robovac|vacuum|robot|[-_ ]clean).*|blink[-_ ]?(fitness|charging).*)")

    /**
     * Consumer home-camera system names: the owner's own camera or its base station ("ARLO_VMB_...",
     * "Blink-..."), recorded as such, not as a hidden camera. Matched only after the brand pattern did.
     */
    private val HOME_CAMERA_BRAND = Regex("(?i)^(arlo|blink|wyze|eufy|yi)([-_ ].*)?$")

    /** Row name of a home-camera system; "Hidden Camera WiFi" says more than its name shows. */
    const val HOME_CAMERA_ROW_NAME = "📹 Home camera WiFi"

    /** Names that describe a camera without naming a product: with no digit, somebody's own choice. */
    private val DESCRIPTIVE_NAME = Regex(
        "(?i)^((hd|ip|wifi)?[-_]?cam|(spy|nanny|hidden|covert|mini|pinhole|smart|home|security|indoor|outdoor|baby|pet)[-_]?(cam|monitor)).*"
    )

    /** Why a camera-style name is not believed to be a camera without a camera maker's address. */
    enum class WeakName { GENERIC, HOME_BRAND, CHOSEN, BOTH_BANDS }

    data class Verdict(
        /** The SSID names a camera; a generic name counts only together with the maker. */
        val ssidMatch: Boolean,
        val ouiMatch: Boolean,
        /** The signature database matches this network: `WifiDetectionHandler` reports it. */
        val coveredBySignature: Boolean,
        /** The name matched, but something ordinary explains it better; null when it did not or does. */
        val weakName: WeakName? = null,
        /** The name is a consumer home-camera system's ([HOME_CAMERA_BRAND]): typed as a home camera. */
        val homeCameraBrand: Boolean = false
    ) {
        /** Only a generic setup-mode / smart-home name matched ([GENERIC_SSID_PATTERNS]). */
        val genericNameOnly: Boolean get() = weakName == WeakName.GENERIC

        val confidence: AnomalyConfidence
            get() = if (ssidMatch) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW

        /** Same level the anomaly gets from [confidence] in `RogueWifiMonitor.reportAnomaly`. */
        val threatLevel: ThreatLevel
            get() = if (ssidMatch) ThreatLevel.MEDIUM else ThreatLevel.LOW

        val threatScore: Int
            get() = when {
                ssidMatch && ouiMatch -> SSID_AND_OUI_SCORE
                ssidMatch -> SSID_SCORE
                else -> OUI_ONLY_SCORE
            }
    }

    fun isCameraOui(bssid: String): Boolean = bssid.uppercase().take(8) in HIDDEN_CAMERA_OUIS

    fun isCameraSsid(ssid: String): Boolean =
        ssid.isNotEmpty() && HIDDEN_CAMERA_SSID_PATTERNS.any { it.matches(ssid) }

    /**
     * Null when neither the OUI nor the SSID is in the hidden-camera tables.
     * @param onBothBands whether the same maker's hardware sends this name on another band too;
     * asked only for a camera name
     */
    fun verdict(ssid: String, bssid: String, onBothBands: () -> Boolean = { false }): Verdict? {
        val ouiMatch = isCameraOui(bssid)
        // An appliance of a camera brand is not a camera (justification: NOT_A_CAMERA_NAME).
        // On a camera maker's address it is still reported, as a maker-only match.
        val anySsidMatch = isCameraSsid(ssid) && !NOT_A_CAMERA_NAME.matches(ssid)
        if (!ouiMatch && !anySsidMatch) return null
        val generic = anySsidMatch && GENERIC_SSID_PATTERNS.any { it.matches(ssid) }
        // Detection-lowering change (LOW row -> none), justification at GATEWAY_SETUP_OUIS. A
        // camera cannot carry those addresses unless it copies them; a setup name on any other
        // address is still recorded at LOW as before.
        if (generic && !ouiMatch && SETUP_NAME.matches(ssid) &&
            BssidSiblings.vendorKey(bssid) in GATEWAY_SETUP_OUIS
        ) return null
        // Such a name is believed to be a camera only on a camera maker's address
        val homeBrand = anySsidMatch && HOME_CAMERA_BRAND.matches(ssid)
        val weakName = when {
            !anySsidMatch || ouiMatch -> null
            generic -> WeakName.GENERIC
            homeBrand -> WeakName.HOME_BRAND
            ssid.none { it.isDigit() } && DESCRIPTIVE_NAME.matches(ssid) -> WeakName.CHOSEN
            onBothBands() -> WeakName.BOTH_BANDS
            else -> null
        }
        val ssidMatch = anySsidMatch && weakName == null
        val covered = (ssid.isNotEmpty() && DetectionPatterns.matchSsidPattern(ssid) != null) ||
            DetectionPatterns.matchMacPrefix(bssid) != null
        return Verdict(
            ssidMatch, ouiMatch, covered,
            weakName = weakName,
            homeCameraBrand = homeBrand
        )
    }

    /** Device type of a home-camera system name, or null (stays a hidden camera). */
    fun homeCameraType(ssid: String): DeviceType? = when (ssid.lowercase().takeWhile { it.isLetter() }) {
        "arlo" -> DeviceType.ARLO_CAMERA
        "blink" -> DeviceType.BLINK_CAMERA
        "wyze" -> DeviceType.WYZE_CAMERA
        "eufy" -> DeviceType.EUFY_CAMERA
        else -> null
    }

    fun description(verdict: Verdict): String = when {
        verdict.homeCameraBrand -> "Home camera system (camera or base station of a consumer brand)"
        verdict.ssidMatch && verdict.ouiMatch -> "Network name and maker match a WiFi camera"
        verdict.ssidMatch -> "Network name matches a WiFi camera"
        verdict.genericNameOnly -> "Network name used by smart devices in setup mode, cameras among them"
        verdict.weakName == WeakName.CHOSEN -> "Network name mentions a camera, most likely chosen by its owner"
        verdict.weakName == WeakName.BOTH_BANDS -> "Router or mesh network with a camera-like name"
        else -> "Access point made by a camera maker (maker only)"
    }

    fun technicalDetails(verdict: Verdict, ssid: String, manufacturer: String): String = buildString {
        if (verdict.ssidMatch) {
            append("SSID '$ssid' matches the default or setup-mode name of a WiFi camera. ")
        }
        if (verdict.ouiMatch) {
            append("The access point's address is registered to $manufacturer, a maker of cameras. ")
        }
        if (verdict.genericNameOnly) {
            append("SSID '$ssid' is a setup-mode or smart-home name that plugs, bulbs, doorbells and " +
                "printers use as well as cameras, so it is recorded at low priority. ")
        } else if (verdict.weakName != null) {
            append("SSID '$ssid' looks like a camera's, but ${weakNameReason(verdict.weakName)}, so it is " +
                "recorded at low priority. ")
        } else if (!verdict.ssidMatch) {
            append("Nothing else supports it: the same maker sells recorders, doorbells and ordinary " +
                "home cameras, so it is recorded at low priority. ")
        }
        append("A camera that runs its own access point is usually in setup mode or streams " +
            "directly to a phone nearby. This does not show that anyone is being recorded.")
    }

    private fun weakNameReason(weakName: WeakName): String = when (weakName) {
        WeakName.GENERIC -> "most devices named like this are not cameras"
        WeakName.HOME_BRAND -> "it is a consumer brand whose base stations are common in homes"
        WeakName.CHOSEN -> "it has no serial number, as a camera's factory name has"
        WeakName.BOTH_BANDS -> "the network is on two bands like a router's, and a camera's own hotspot uses one"
    }

    fun factors(verdict: Verdict, manufacturer: String): List<String> = buildList {
        if (verdict.homeCameraBrand) add("Name of a consumer home-camera system: most likely someone's own camera or base station")
        if (verdict.ssidMatch) add("SSID matches camera naming")
        if (verdict.ouiMatch) add("Camera maker MAC ($manufacturer)")
        if (verdict.genericNameOnly) add("Generic setup-mode name: most devices named like this are not cameras")
        else if (verdict.weakName != null && !verdict.homeCameraBrand) add("Camera-like name, but ${weakNameReason(verdict.weakName)}")
        else if (!verdict.ssidMatch && verdict.weakName == null) add("Maker only: not every device of this maker is a camera")
    }
}
