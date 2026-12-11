package com.flockyou.service

import com.flockyou.data.model.DetectionPatterns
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

    data class Verdict(
        /** The SSID names a camera; a generic name counts only together with the maker. */
        val ssidMatch: Boolean,
        val ouiMatch: Boolean,
        /** The signature database matches this network: `WifiDetectionHandler` reports it. */
        val coveredBySignature: Boolean,
        /** Only a generic setup-mode / smart-home name matched ([GENERIC_SSID_PATTERNS]). */
        val genericNameOnly: Boolean = false
    ) {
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

    /** Null when neither the OUI nor the SSID is in the hidden-camera tables. */
    fun verdict(ssid: String, bssid: String): Verdict? {
        val ouiMatch = isCameraOui(bssid)
        val anySsidMatch = isCameraSsid(ssid)
        if (!ouiMatch && !anySsidMatch) return null
        val generic = anySsidMatch && GENERIC_SSID_PATTERNS.any { it.matches(ssid) }
        // A generic name is believed to be a camera only on a camera maker's address
        val ssidMatch = anySsidMatch && (!generic || ouiMatch)
        val covered = (ssid.isNotEmpty() && DetectionPatterns.matchSsidPattern(ssid) != null) ||
            DetectionPatterns.matchMacPrefix(bssid) != null
        return Verdict(ssidMatch, ouiMatch, covered, genericNameOnly = generic && !ouiMatch)
    }

    fun description(verdict: Verdict): String = when {
        verdict.ssidMatch && verdict.ouiMatch -> "Network name and maker match a WiFi camera"
        verdict.ssidMatch -> "Network name matches a WiFi camera"
        verdict.genericNameOnly -> "Network name used by smart devices in setup mode, cameras among them"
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
        } else if (!verdict.ssidMatch) {
            append("Nothing else supports it: the same maker sells recorders, doorbells and ordinary " +
                "home cameras, so it is recorded at low priority. ")
        }
        append("A camera that runs its own access point is usually in setup mode or streams " +
            "directly to a phone nearby. This does not show that anyone is being recorded.")
    }

    fun factors(verdict: Verdict, manufacturer: String): List<String> = buildList {
        if (verdict.ssidMatch) add("SSID matches camera naming")
        if (verdict.ouiMatch) add("Camera maker MAC ($manufacturer)")
        if (verdict.genericNameOnly) add("Generic setup-mode name: most devices named like this are not cameras")
        else if (!verdict.ssidMatch) add("Maker only: not every device of this maker is a camera")
    }
}
