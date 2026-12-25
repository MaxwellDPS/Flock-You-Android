package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.EspressifOuis
import com.flockyou.data.model.SsidPatterns
import com.flockyou.service.BssidSiblings

/**
 * SSID patterns whose name is also an ordinary word, so the name alone does not identify the
 * maker's equipment: "Falcon" (Flock Falcon ALPR), "APX..." (Motorola APX radio), "V300" /
 * "V500" (Motorola body camera). On the drive audit of 2026-12-20 these matched a phone
 * hotspot on a randomized MAC ("falcon", stored as a CRITICAL Flock camera), dash cams and
 * action cams of other makers ("V300..." on CJ Intelligent and Shenzhen Phaten addresses)
 * and a Cisco access point ("apxradio"), all with the maker's name forced into the row.
 *
 * Detection-lowering change, justification above. The match is never dropped: on the maker's
 * own address block (IEEE assets/oui.csv) it keeps the table score; otherwise it is recorded
 * at MEDIUM ([NAME_ONLY_SCORE], still a stored, visible detection) or LOW on a randomized MAC
 * ([NAME_ONLY_RANDOMIZED_SCORE]), without a manufacturer, with the reason in its patterns. What
 * still catches the real device: its maker's address, the other Flock / Motorola patterns
 * (flock-*, FS_*, watchguard, astro, Penguin ...), the OUI table and the BLE patterns.
 * Axon and drone names are not listed here and keep their scores.
 *
 * Flock names (lowered 2026-12-24). In the published drive data (flock-you datasets, WiGLE
 * exports) all 803 Flock networks are named "Flock-" plus six hex digits, and in 780 of them the
 * digits are the end of the BSSID, which is how the camera firmware builds the name. So:
 *  - hex form with that match: [FLOCK_CONFIRMED_SCORE], as before;
 *  - hex form without it (23 of the 803): the table score, 75;
 *  - any other name starting with "flock", and falcon / sparrow / condor: 40, or 35 on a
 *    randomized address. They are ordinary words and nobody has published a camera using them;
 *  - exactly "Flock" on an Espressif address: [FLOCK_DECOY_SCORE]. ESP32 Marauder's wardrive
 *    mode broadcasts that name as a decoy (OVERWATCH SOURCES.md).
 * On Flock's own address block every one of these names keeps [FLOCK_ADDRESS_SCORE]. Cameras that
 * no longer open a setup network are caught by the station, Bluetooth and map checks.
 */
internal object WifiNameOnlyRules {

    /** Name-only match on a burned-in address of another maker (MEDIUM band). */
    const val NAME_ONLY_SCORE = 50

    /** Name-only match on a randomized (locally administered) address: a phone hotspot (LOW band). */
    const val NAME_ONLY_RANDOMIZED_SCORE = 35

    /** Flock hex name whose digits are the end of the BSSID. */
    const val FLOCK_CONFIRMED_SCORE = 95

    /** Any Flock name on Flock's own address block; the same as the block's own score. */
    const val FLOCK_ADDRESS_SCORE = 90

    /** Exactly "Flock" on an Espressif address (INFO band). */
    const val FLOCK_DECOY_SCORE = 20

    // Flock Safety: IEEE MA-L B4:1E:52; 50:29:4D is the field-observed prefix already used
    // by the Flock equipment profile (DetectionPatternsEquipmentProfiles).
    private val FLOCK_OUIS = setOf("B4:1E:52", "50:29:4D")

    // Motorola Solutions and WatchGuard (Motorola's body camera line), IEEE assets/oui.csv
    private val MOTOROLA_OUIS = setOf(
        "00:04:7D", "00:1F:92", "4C:CC:34", "00:18:85", // Motorola Solutions Inc.
        "10:74:6F", "B8:E2:8C", "9C:86:2B",             // Motorola Solutions Malaysia
        "00:1D:96"                                       // WatchGuard Video
    )

    /** SSID table pattern (exact regex string, see SsidPatterns.kt) -> its maker's address blocks. */
    private val RULES = mapOf(
        "(?i)^flock[_-]?.*" to FLOCK_OUIS,
        "(?i)^falcon[_-]?.*" to FLOCK_OUIS,
        "(?i)^sparrow[_-]?.*" to FLOCK_OUIS,
        "(?i)^condor[_-]?.*" to FLOCK_OUIS,
        "(?i)^apx[_-]?.*" to MOTOROLA_OUIS,
        "(?i)^v[_-]?[35]00[_-]?.*" to MOTOROLA_OUIS
    )

    data class Verdict(val threatScore: Int, val manufacturer: String?, val factors: List<String>)

    /** Score, manufacturer and reasons for [pattern] matched by [ssid] on [bssid]; null when the name alone decides. */
    fun verdict(pattern: DetectionPattern, ssid: String, bssid: String): Verdict? {
        if (pattern.pattern == SsidPatterns.FLOCK_HEX_SSID) return flockHexVerdict(pattern, ssid, bssid)
        val makerOuis = RULES[pattern.pattern] ?: return null
        val key = bssid.uppercase().take(8)
        if (key in makerOuis) {
            val score = if (makerOuis === FLOCK_OUIS) maxOf(pattern.threatScore, FLOCK_ADDRESS_SCORE) else pattern.threatScore
            return Verdict(score, pattern.manufacturer, listOf("Name and ${pattern.manufacturer} address agree"))
        }
        if (ssid.trim().equals("flock", ignoreCase = true) && EspressifOuis.contains(bssid)) {
            return Verdict(
                FLOCK_DECOY_SCORE, null,
                listOf("Named exactly \"Flock\" on an Espressif chip: known decoy of the ESP32 Marauder tool, not a camera")
            )
        }
        val randomized = BssidSiblings.octets(bssid)?.let { BssidSiblings.isLocallyAdministered(it[0]) } ?: false
        val factors = mutableListOf("Name only: not on a ${pattern.manufacturer} address, and other devices use this name too")
        if (randomized) factors += "Randomized MAC - typical of a phone hotspot"
        return Verdict(
            threatScore = minOf(pattern.threatScore, if (randomized) NAME_ONLY_RANDOMIZED_SCORE else NAME_ONLY_SCORE),
            manufacturer = null,
            factors = factors
        )
    }

    private fun flockHexVerdict(pattern: DetectionPattern, ssid: String, bssid: String): Verdict {
        val address = bssid.filter { it.isLetterOrDigit() }
        return when {
            address.length == 12 && ssid.takeLast(6).equals(address.takeLast(6), ignoreCase = true) -> Verdict(
                FLOCK_CONFIRMED_SCORE, pattern.manufacturer,
                listOf("The digits in the name are the end of the network's address, as on Flock Safety cameras")
            )
            bssid.uppercase().take(8) in FLOCK_OUIS -> Verdict(
                FLOCK_ADDRESS_SCORE, pattern.manufacturer, listOf("Name and ${pattern.manufacturer} address agree")
            )
            else -> Verdict(
                pattern.threatScore, null,
                listOf("The digits in the name do not match the network's address, as they do on most Flock cameras")
            )
        }
    }
}
