package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionPattern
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
 */
internal object WifiNameOnlyRules {

    /** Name-only match on a burned-in address of another maker (MEDIUM band). */
    const val NAME_ONLY_SCORE = 50

    /** Name-only match on a randomized (locally administered) address: a phone hotspot (LOW band). */
    const val NAME_ONLY_RANDOMIZED_SCORE = 35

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
        "(?i)^falcon[_-]?.*" to FLOCK_OUIS,
        "(?i)^apx[_-]?.*" to MOTOROLA_OUIS,
        "(?i)^v[_-]?[35]00[_-]?.*" to MOTOROLA_OUIS
    )

    data class Verdict(val threatScore: Int, val manufacturer: String?, val factors: List<String>)

    /** Score, manufacturer and reasons for [pattern] matched on [bssid]; null when the pattern is not name-only. */
    fun verdict(pattern: DetectionPattern, bssid: String): Verdict? {
        val makerOuis = RULES[pattern.pattern] ?: return null
        val key = bssid.uppercase().take(8)
        if (key in makerOuis) {
            return Verdict(pattern.threatScore, pattern.manufacturer, listOf("Name and ${pattern.manufacturer} address agree"))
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
}
