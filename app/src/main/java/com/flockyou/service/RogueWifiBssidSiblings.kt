package com.flockyou.service

import kotlin.math.abs

/**
 * Tells the virtual BSSIDs of one access-point radio apart from an evil twin that copies a
 * near-identical BSSID. Pure logic, used by [checkForEvilTwins]; unit tested on its own.
 *
 * ## Why same-radio BSSIDs are not an evil twin
 * One router serves several networks or bands from one base address. The extra BSSIDs are
 * derived from the base by setting the locally-administered bit (0x02 of the first octet,
 * often together with an index in the other bits of that octet) and/or adding a small offset
 * to the last octet. A real drive flagged `X0:..:..:..:..:80` and `X6:..:..:..:..:83` (same
 * octets 2-5, first octet with the LA bit set, last octet +3) as an evil twin. The first
 * octets differ, so the old "same OUI = same household" rule did not see them as one device.
 *
 * ## Why the address alone must not clear a pair
 * An attacker can copy the target's BSSID, or a sibling of it, so a matching address is not
 * proof. A pair that looks like one radio is still kept apart (and checked as a possible twin)
 * when the radios behave like two devices:
 * - **Security downgrade**: one BSSID open or WEP while its sibling is WPA/RSN. One radio's
 *   BSSIDs for one SSID carry that SSID's security; an open copy of a protected network is the
 *   classic credential-capture twin. (WPA2 vs WPA3 between bands is normal and not counted.)
 * - **Signal gap with real measurements**: one radio transmits every BSSID from the same
 *   antennas, so on one band their RSSI is close. A gap above [SAME_BAND_SIGNAL_GAP_DB]
 *   (above [CROSS_BAND_SIGNAL_GAP_DB] across bands, where propagation differs) means two
 *   transmitters in different places. A missing reading ([WifiRssi]) never counts.
 * - **Different channel on the same band**: one radio is on one channel at a time. Tri-band
 *   routers run two radios on 5 GHz, so this is weak on its own and only counts as spoofing
 *   together with a late appearance.
 * - **Late appearance**: virtual BSSIDs come up together with the radio. A sibling first seen
 *   more than [RogueWifiMonitor.EVIL_TWIN_NEW_AP_AGE_MS] after the other, and still new, was
 *   switched on later. Weak alone (a guest network can be enabled later).
 *
 * Any indicator keeps the pair apart, so it goes through the existing evil-twin checks exactly
 * as it did before this rule existed. A security downgrade, or a channel mismatch together
 * with a late appearance, is reported directly ([SiblingAssessment.reportAsSpoof]): those are
 * twins the signal-difference check cannot see.
 */
internal object BssidSiblings {

    /** Largest last-octet offset between virtual BSSIDs of one radio. */
    const val MAX_LAST_OCTET_OFFSET = 16

    /** RSSI gap between same-band BSSIDs above which they are two transmitters. */
    const val SAME_BAND_SIGNAL_GAP_DB = RogueWifiMonitor.EVIL_TWIN_SIGNAL_DIFF_THRESHOLD + 5 // 20 dB

    /** Cross-band gap threshold; 2.4 / 5 / 6 GHz attenuate differently through walls. */
    const val CROSS_BAND_SIGNAL_GAP_DB = 35

    /** One access point as seen in one scan, plus when the monitor first saw it. */
    data class Observation(
        val bssid: String,
        /** Measured RSSI, or null when the scan carried no valid reading. */
        val rssi: Int?,
        val frequency: Int,
        val capabilities: String,
        /** First sighting time; null when the monitor has no history for it. */
        val firstSeen: Long?
    )

    data class SiblingAssessment(
        /** The two addresses fit the virtual-BSSID scheme of one radio. */
        val sameRadioAddress: Boolean,
        val securityDowngrade: Boolean,
        val signalGap: Boolean,
        val channelMismatch: Boolean,
        val lateAppearance: Boolean,
        /** Human-readable reasons, for the anomaly's contributing factors. */
        val indicators: List<String>
    ) {
        /** Treat the pair as one physical radio: the address fits and nothing contradicts it. */
        val collapse: Boolean get() = sameRadioAddress && indicators.isEmpty()

        /** A copied BSSID with behaviour the signal-difference check would not catch. */
        val reportAsSpoof: Boolean
            get() = sameRadioAddress && (securityDowngrade || (channelMismatch && lateAppearance))
    }

    enum class SecurityClass { UNKNOWN, OPEN, WEP, PROTECTED }

    fun securityClass(capabilities: String): SecurityClass {
        if (capabilities.isBlank()) return SecurityClass.UNKNOWN
        val c = capabilities.uppercase()
        return when {
            // OWE ("enhanced open") is encrypted and reported under RSN
            c.contains("WPA") || c.contains("RSN") || c.contains("SAE") ||
                c.contains("OWE") || c.contains("EAP") -> SecurityClass.PROTECTED
            c.contains("WEP") -> SecurityClass.WEP
            else -> SecurityClass.OPEN
        }
    }

    /** Six octets, or null when [bssid] is not a MAC address. */
    fun octets(bssid: String): IntArray? {
        val parts = bssid.trim().split(':', '-')
        if (parts.size != 6) return null
        val out = IntArray(6)
        for (i in 0 until 6) {
            out[i] = parts[i].toIntOrNull(16)?.takeIf { it in 0..255 } ?: return null
        }
        return out
    }

    fun isLocallyAdministered(firstOctet: Int): Boolean = firstOctet and 0x02 != 0

    /**
     * The vendor prefix of [bssid] with the locally-administered bit cleared, upper case:
     * "3E:94:ED:.." and "3C:94:ED:.." give the same key. Routers derive extra BSSIDs from
     * their base address by setting that bit. Not a MAC address: its first 8 characters.
     */
    fun vendorKey(bssid: String): String {
        val o = octets(bssid) ?: return bssid.take(8).uppercase()
        return String.format(java.util.Locale.ROOT, "%02X:%02X:%02X", o[0] and 0x02.inv(), o[1], o[2])
    }

    /**
     * Whether [bssid] is of a vendor none of [established] belongs to: its [vendorKey] is not
     * theirs and it is not a virtual BSSID of one of them ([looksLikeSameRadio]).
     */
    fun isNewVendor(bssid: String, established: Collection<String>): Boolean {
        val key = vendorKey(bssid)
        return established.none { vendorKey(it) == key || looksLikeSameRadio(it, bssid) }
    }

    /**
     * True when [a] and [b] fit the virtual-BSSID scheme of one radio: octets 2-5 equal, the
     * first octets equal or differing where a locally-administered derivation writes (never in
     * the multicast bit, and at least one of them has the LA bit set), and the last octets
     * within [MAX_LAST_OCTET_OFFSET].
     */
    fun looksLikeSameRadio(a: String, b: String): Boolean {
        val x = octets(a) ?: return false
        val y = octets(b) ?: return false
        if (x.contentEquals(y)) return false
        for (i in 1..4) if (x[i] != y[i]) return false
        val firstDiff = x[0] xor y[0]
        if (firstDiff != 0) {
            if (firstDiff and 0x01 != 0) return false
            if (!isLocallyAdministered(x[0]) && !isLocallyAdministered(y[0])) return false
        }
        return abs(x[5] - y[5]) <= MAX_LAST_OCTET_OFFSET
    }

    private fun band(frequency: Int): Int = when (frequency) {
        in 2400..2500 -> 2
        in 5150..5900 -> 5
        in 5925..7125 -> 6
        else -> 0
    }

    fun assess(a: Observation, b: Observation, now: Long): SiblingAssessment {
        val sameRadio = looksLikeSameRadio(a.bssid, b.bssid)
        val indicators = mutableListOf<String>()

        val secA = securityClass(a.capabilities)
        val secB = securityClass(b.capabilities)
        val weak = setOf(SecurityClass.OPEN, SecurityClass.WEP)
        val downgrade = (secA == SecurityClass.PROTECTED && secB in weak) ||
            (secB == SecurityClass.PROTECTED && secA in weak)
        if (downgrade) {
            val weakOne = if (secA in weak) a else b
            indicators += "Security downgrade: ${weakOne.bssid} is ${if (securityClass(weakOne.capabilities) == SecurityClass.WEP) "WEP" else "open"} " +
                "while its sibling is protected"
        }

        val bandA = band(a.frequency)
        val bandB = band(b.frequency)
        val sameBand = bandA != 0 && bandA == bandB

        val rssiA = WifiRssi.measuredOrNull(a.rssi)
        val rssiB = WifiRssi.measuredOrNull(b.rssi)
        val gap = if (rssiA != null && rssiB != null) abs(rssiA - rssiB) else null
        val signalGap = gap != null &&
            gap > if (sameBand) SAME_BAND_SIGNAL_GAP_DB else CROSS_BAND_SIGNAL_GAP_DB
        if (signalGap) indicators += "Measured signal gap of ${gap}dB between sibling BSSIDs"

        val channelMismatch = sameBand && a.frequency != b.frequency
        if (channelMismatch) {
            indicators += "Same band on different channels (${a.frequency} vs ${b.frequency} MHz)"
        }

        val lateAppearance = if (a.firstSeen != null && b.firstSeen != null) {
            val later = maxOf(a.firstSeen, b.firstSeen)
            val earlier = minOf(a.firstSeen, b.firstSeen)
            later - earlier > RogueWifiMonitor.EVIL_TWIN_NEW_AP_AGE_MS &&
                now - later < RogueWifiMonitor.EVIL_TWIN_NEW_AP_AGE_MS
        } else {
            false
        }
        if (lateAppearance) indicators += "One BSSID appeared well after its sibling"

        return SiblingAssessment(
            sameRadioAddress = sameRadio,
            securityDowngrade = downgrade,
            signalGap = signalGap,
            channelMismatch = channelMismatch,
            lateAppearance = lateAppearance,
            indicators = indicators
        )
    }
}
