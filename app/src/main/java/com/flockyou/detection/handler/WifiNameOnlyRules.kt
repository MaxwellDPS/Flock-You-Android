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
 * (flock-*, astro, moto-body ...), the OUI table and the BLE patterns.
 * Drone names are not listed here and keep their scores.
 *
 * More ordinary words (lowered 2026-12-25). "FS_5G", "Stingray Marina", "HailstormRoofing",
 * "Pineapple Cafe", "Penguins Fan", "Vigilant Security", "Axon Dental", "EvidenceBased", "Harris5G"
 * and "WatchGuard-Guest" were HIGH or CRITICAL on the name alone. They are now MEDIUM, on a
 * randomized address too, so they are still stored and still alert. What keeps the old score:
 *  - the maker's own address block, also with the locally-administered bit an extra network of
 *    the same radio has;
 *  - name forms ordinary networks do not use: [PINEAPPLE_FACTORY], [PENGUIN_SERIAL], [VIGILANT_PRODUCT].
 * Remaining gap: real equipment that uses such a name on an address of another maker (a cellular
 * router, a USB adapter, a randomized address) is MEDIUM instead of HIGH or CRITICAL. A stronger
 * match of the address itself still wins (WifiDetectionHandler.checkSsidPattern), and cell-site
 * simulators are found by the cellular checks, not by a network name.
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
        // WatchGuard Video. Not 00:01:21 / 00:90:7F: WatchGuard Technologies makes office firewalls.
        "00:1D:96"
    )

    // Axon Enterprise, Inc. (IEEE assets/oui.csv); D8:1F:65 is the block seen on Axon body cameras
    // (DetectionPatternsIdentityTables). Not "Axon Networks Inc.", a maker of home routers.
    private val AXON_OUIS = setOf("00:25:DF", "D8:1F:65")

    // Harris Corporation and Harris Government Communications (now L3Harris), IEEE assets/oui.csv.
    // Not Harris Adacom, another company.
    private val HARRIS_OUIS = setOf("00:17:F3", "00:06:EC", "00:00:C3", "00:02:68")

    /**
     * Factory name of a WiFi Pineapple: "Pineapple_" and four hex digits. "Pineapple_Cafe" is
     * left out: it is hex by chance and a likely name of a real cafe.
     */
    private val PINEAPPLE_FACTORY = Regex("(?i)^pineapple_(?!cafe$)[0-9a-f]{4}$")

    /** Flock's Penguin battery pack: "Penguin-" and ten digits, the form its Bluetooth name has. */
    private val PENGUIN_SERIAL = Regex("(?i)^penguin-[0-9]{10}$")

    /** Vigilant with a plate-reader product word, the same words as in the Bluetooth name table. */
    private val VIGILANT_PRODUCT = Regex("(?i)^vigilant[ _-]?(alpr|lpr|l5|reaper)([ _-].*)?$")

    /**
     * @property makerOuis address blocks of the maker; empty when none is registered
     * @property specificName name form that keeps the table score on any address
     * @property randomizedScore score of the name alone on a randomized address
     */
    private class Rule(
        val makerOuis: Set<String>,
        val specificName: Regex? = null,
        val randomizedScore: Int = NAME_ONLY_SCORE
    )

    /** SSID table pattern (exact regex string, see SsidPatterns.kt) -> how its name is judged. */
    private val RULES = mapOf(
        "(?i)^flock[_-]?.*" to Rule(FLOCK_OUIS, randomizedScore = NAME_ONLY_RANDOMIZED_SCORE),
        "(?i)^falcon[_-]?.*" to Rule(FLOCK_OUIS, randomizedScore = NAME_ONLY_RANDOMIZED_SCORE),
        "(?i)^sparrow[_-]?.*" to Rule(FLOCK_OUIS, randomizedScore = NAME_ONLY_RANDOMIZED_SCORE),
        "(?i)^condor[_-]?.*" to Rule(FLOCK_OUIS, randomizedScore = NAME_ONLY_RANDOMIZED_SCORE),
        "(?i)^apx[_-]?.*" to Rule(MOTOROLA_OUIS, randomizedScore = NAME_ONLY_RANDOMIZED_SCORE),
        "(?i)^v[_-]?[35]00[_-]?.*" to Rule(MOTOROLA_OUIS, randomizedScore = NAME_ONLY_RANDOMIZED_SCORE),
        "(?i)^fs[_-](?=.*\\d).+" to Rule(FLOCK_OUIS),
        "(?i)^penguin[_-]?.*" to Rule(FLOCK_OUIS, specificName = PENGUIN_SERIAL),
        "(?i)^vigilant[_-]?.*" to Rule(MOTOROLA_OUIS, specificName = VIGILANT_PRODUCT),
        "(?i)^watchguard[_-]?.*" to Rule(MOTOROLA_OUIS),
        "(?i)^axon[_-]?.*" to Rule(AXON_OUIS),
        "(?i)^evidence[_-]?.*" to Rule(AXON_OUIS),
        "(?i)^stingray[_-]?.*" to Rule(HARRIS_OUIS),
        "(?i)^(hail|king|queen)storm[_-]?.*" to Rule(HARRIS_OUIS),
        "(?i)^(harris|xg)[_-]?[0-9]+.*" to Rule(HARRIS_OUIS),
        // Hak5 has no address block of its own in the registry
        "(?i)^(pineapple|hak5|wifi[_-]?pineapple).*" to Rule(emptySet(), specificName = PINEAPPLE_FACTORY)
    )

    /** The table patterns judged here; a test checks that each is still in the table word for word. */
    internal val rulePatterns: Set<String> get() = RULES.keys

    /** @property nameOnly nothing but an ordinary word matched, so any stronger match should win */
    data class Verdict(
        val threatScore: Int,
        val manufacturer: String?,
        val factors: List<String>,
        val nameOnly: Boolean = false
    )

    /** Score, manufacturer and reasons for [pattern] matched by [ssid] on [bssid]; null when the name alone decides. */
    fun verdict(pattern: DetectionPattern, ssid: String, bssid: String): Verdict? {
        if (pattern.pattern == SsidPatterns.FLOCK_HEX_SSID) return flockHexVerdict(pattern, ssid, bssid)
        val rule = RULES[pattern.pattern] ?: return null
        // The vendor prefix without the locally-administered bit: an extra network of the same radio counts
        if (BssidSiblings.vendorKey(bssid) in rule.makerOuis) {
            val score = if (rule.makerOuis === FLOCK_OUIS) maxOf(pattern.threatScore, FLOCK_ADDRESS_SCORE) else pattern.threatScore
            return Verdict(score, pattern.manufacturer, listOf("Name and ${pattern.manufacturer} address agree"))
        }
        if (rule.specificName?.matches(ssid.trim()) == true) return null
        if (ssid.trim().equals("flock", ignoreCase = true) && EspressifOuis.contains(bssid)) {
            return Verdict(
                FLOCK_DECOY_SCORE, null,
                listOf("Named exactly \"Flock\" on an Espressif chip: known decoy of the ESP32 Marauder tool, not a camera")
            )
        }
        val randomized = BssidSiblings.octets(bssid)?.let { BssidSiblings.isLocallyAdministered(it[0]) } ?: false
        val factors = mutableListOf(
            if (rule.makerOuis.isEmpty()) "Name only: nothing else points to ${pattern.manufacturer}, and other devices use this name too"
            else "Name only: not on a ${pattern.manufacturer} address, and other devices use this name too"
        )
        if (randomized) factors += "Randomized MAC - typical of a phone hotspot"
        return Verdict(
            threatScore = minOf(pattern.threatScore, if (randomized) rule.randomizedScore else NAME_ONLY_SCORE),
            manufacturer = null,
            factors = factors,
            nameOnly = true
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
