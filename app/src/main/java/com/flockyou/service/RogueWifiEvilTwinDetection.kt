package com.flockyou.service

import android.net.wifi.ScanResult
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.ApDetails
import com.flockyou.service.RogueWifiMonitor.Companion.COMMON_LEGITIMATE_SSIDS
import com.flockyou.service.RogueWifiMonitor.Companion.EVIL_TWIN_LATE_AP_WATCH_MS
import com.flockyou.service.RogueWifiMonitor.Companion.EVIL_TWIN_NEW_AP_AGE_MS
import com.flockyou.service.RogueWifiMonitor.Companion.EVIL_TWIN_SIGNAL_DIFF_THRESHOLD
import com.flockyou.service.RogueWifiMonitor.Companion.NEIGHBORHOOD_COMMON_SSID_PATTERNS
import com.flockyou.service.RogueWifiMonitor.FrequencyBand
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType

/**
 * Evil-twin detection of [RogueWifiMonitor]: same-SSID / different-BSSID analysis and the mesh,
 * OUI and BSSID grouping helpers that keep multi-AP and multi-radio networks from being flagged.
 * Extracted for file-size management.
 */

private const val TAG = "RogueWifiMonitor"

@Suppress("DEPRECATION")
internal fun RogueWifiMonitor.checkForEvilTwins(results: List<ScanResult>) {
    val now = System.currentTimeMillis()
    // All APs of each SSID in this scan. A result without a valid RSSI is still present, but
    // its signal is unknown (null), never 0 dBm: see WifiRssi.
    val bySsid = HashMap<String, MutableList<ApDetails>>()
    for (result in results) {
        val ssid = result.SSID?.takeIf { it.isNotEmpty() } ?: continue
        val bssid = result.BSSID?.uppercase() ?: continue
        bySsid.getOrPut(ssid) { mutableListOf() }.add(
            ApDetails(
                bssid = bssid,
                rssi = WifiRssi.measuredOrNull(result.level),
                frequency = result.frequency,
                capabilities = result.capabilities ?: ""
            )
        )
    }
    for ((ssid, aps) in bySsid) {
        val apDetails = aps.distinctBy { it.bssid }
        if (apDetails.size < 2) continue
        val known = ssidToBssids[ssid]?.toList() ?: apDetails.map { it.bssid }
        evaluateEvilTwin(ssid, apDetails, known, now)
    }
}

/**
 * True for SSIDs that unrelated access points share by design: public and carrier hotspots
 * ([COMMON_LEGITIMATE_SSIDS]) and factory-default or very common home names
 * ([NEIGHBORHOOD_COMMON_SSID_PATTERNS]). Several BSSIDs with such a name are not, on their
 * own, one network being copied.
 */
internal fun RogueWifiMonitor.isSharedByDesignSsid(ssid: String): Boolean {
    val lower = ssid.lowercase()
    return COMMON_LEGITIMATE_SSIDS.any { lower.contains(it) } ||
        NEIGHBORHOOD_COMMON_SSID_PATTERNS.any { it.matches(ssid) }
}

/**
 * Access points of one SSID that turned up after the SSID's other access points were already
 * there: first seen more than [EVIL_TWIN_NEW_AP_AGE_MS] after the oldest one, and not longer
 * ago than [EVIL_TWIN_LATE_AP_WATCH_MS]. An AP with no history at all, next to one that has
 * been known for that long, counts too.
 *
 * Arrival order is the evidence. The earlier rule also called every AP seen fewer than five
 * times a newcomer, which made every multi-vendor network a suspect for the first scans after
 * the service started (all of its APs were "new" together).
 */
internal fun RogueWifiMonitor.lateArrivals(apDetails: List<ApDetails>, now: Long): List<ApDetails> {
    val firstSeen = apDetails.associateWith { networkHistory[it.bssid]?.firstSeen }
    val oldest = firstSeen.values.filterNotNull().minOrNull() ?: return emptyList()
    return apDetails.filter { ap ->
        val seen = firstSeen[ap]
        if (seen == null) {
            now - oldest > EVIL_TWIN_NEW_AP_AGE_MS
        } else {
            seen - oldest > EVIL_TWIN_NEW_AP_AGE_MS && now - seen < EVIL_TWIN_LATE_AP_WATCH_MS
        }
    }
}

/**
 * An open or WEP access point that shares its SSID with a protected one: the credential-capture
 * twin (clients that know the protected network are offered the same name without a
 * passphrase). Checked before every exemption, because none of them (public name, common
 * default name, same vendor, mesh) explains two security levels under one name.
 *
 * - HIGH when the weak AP arrived after the protected one, or is received stronger than every
 *   protected AP of the name (it is placed to win the client).
 * - MEDIUM otherwise, and always for names shared by design ([isSharedByDesignSsid]): an open
 *   "NETGEAR" next to somebody else's protected "NETGEAR" is two households' routers far more
 *   often than an attack, so there the downgrade is shown but does not alert.
 *
 * @return true when reported (or held back by the cooldown): nothing more to check for [ssid]
 */
internal fun RogueWifiMonitor.reportSecurityDowngradeTwin(
    ssid: String,
    apDetails: List<ApDetails>,
    bssids: Collection<String>,
    now: Long,
    sharedByDesign: Boolean
): Boolean {
    val classes = apDetails.associateWith { BssidSiblings.securityClass(it.capabilities) }
    val protectedAps = apDetails.filter { classes[it] == BssidSiblings.SecurityClass.PROTECTED }
    val weakAps = apDetails.filter {
        classes[it] == BssidSiblings.SecurityClass.OPEN || classes[it] == BssidSiblings.SecurityClass.WEP
    }
    if (protectedAps.isEmpty() || weakAps.isEmpty()) return false

    val oldestProtected = protectedAps.mapNotNull { networkHistory[it.bssid]?.firstSeen }.minOrNull()
    val strongestProtected = protectedAps.mapNotNull { WifiRssi.measuredOrNull(it.rssi) }.maxOrNull()

    fun arrivedLater(ap: ApDetails): Boolean {
        val seen = networkHistory[ap.bssid]?.firstSeen ?: now
        return oldestProtected != null && seen - oldestProtected > EVIL_TWIN_NEW_AP_AGE_MS
    }
    fun stronger(ap: ApDetails): Boolean {
        val rssi = WifiRssi.measuredOrNull(ap.rssi)
        return rssi != null && strongestProtected != null && rssi > strongestProtected
    }

    // The most telling weak AP: one that arrived later, else one that is stronger, else the
    // strongest of them
    val suspect = weakAps.firstOrNull { arrivedLater(it) }
        ?: weakAps.firstOrNull { stronger(it) }
        ?: weakAps.maxByOrNull { WifiRssi.measuredOrNull(it.rssi) ?: Int.MIN_VALUE }
        ?: return false
    val late = arrivedLater(suspect)
    val overpowering = stronger(suspect)
    val high = !sharedByDesign && (late || overpowering)
    val weakName = if (classes[suspect] == BssidSiblings.SecurityClass.WEP) "WEP" else "open"

    val factors = mutableListOf(
        "Security downgrade: ${suspect.bssid} is $weakName while ${protectedAps.size} access point(s) " +
            "with the same name are protected"
    )
    if (late) factors += "The $weakName access point appeared after the protected one"
    if (overpowering) factors += "The $weakName access point is received stronger than every protected one"
    if (sharedByDesign) factors += "Network name is one that unrelated access points commonly share"

    reportAnomaly(
        type = WifiAnomalyType.EVIL_TWIN,
        description = "${if (weakName == "WEP") "WEP" else "Open"} access point using the name of a protected network",
        technicalDetails = "SSID '$ssid' is advertised by ${protectedAps.size} protected access point(s) and by " +
            "${suspect.bssid} with ${if (weakName == "WEP") "WEP" else "no encryption"}. A device that knows the " +
            "protected network is not asked for a passphrase by the weaker one. " +
            if (sharedByDesign) {
                "The name is a common default or public name, so this can also be an unrelated access point."
            } else {
                "One network does not normally use two security levels under one name."
            },
        ssid = ssid,
        bssid = suspect.bssid,
        rssi = suspect.rssi,
        confidence = if (high) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
        contributingFactors = factors,
        relatedNetworks = bssids.toList(),
        threatScore = if (high) 85 else 65
    )
    return true
}

/**
 * Evil-twin analysis of one SSID's access points in the current scan.
 * Separate from [checkForEvilTwins] so it can be tested without Android scan results.
 *
 * Order of the checks:
 * 1. a copied sibling BSSID ([collapseSameRadioSiblings]), unless the name is shared by design;
 * 2. a security downgrade under one name ([reportSecurityDowngradeTwin]), for every name;
 * 3. names shared by design stop here: with equal security, several BSSIDs are expected;
 * 4. an access point that arrived late next to an established one ([lateArrivals]) with a
 *    measured signal gap, whatever its vendor prefix says (a prefix is trivially copied);
 * 5. with no arrival order known (all first seen together): only quiet reports, see below.
 */
internal fun RogueWifiMonitor.evaluateEvilTwin(
    ssid: String,
    allApDetails: List<ApDetails>,
    bssids: Collection<String>,
    now: Long = System.currentTimeMillis()
) {
    if (allApDetails.size < 2) return

    // Public hotspot names, ISP and router default names, popular home names: walking past
    // "xfinitywifi" from ten routers or "NETGEAR" from five homes is not an attack. The
    // exemption only holds while every AP of the name has the same security (step 2).
    val sharedByDesign = isSharedByDesignSsid(ssid)

    // ==================== SAME-RADIO VIRTUAL BSSIDS ====================
    // Merge the virtual BSSIDs of one radio into one entry, unless their behaviour says
    // they are two devices; a copied BSSID with a security downgrade (or channel mismatch
    // plus late appearance) is reported here. Reasoning: see BssidSiblings.
    val apDetails = if (sharedByDesign) {
        allApDetails
    } else {
        collapseSameRadioSiblings(ssid, allApDetails, bssids, now) ?: return
    }

    if (reportSecurityDowngradeTwin(ssid, apDetails, bssids, now, sharedByDesign)) return
    if (sharedByDesign) return
    if (apDetails.size < 2) return

    val uniqueOuis = apDetails.map { it.bssid.take(8) }.toSet()
    val ouiDiversity = uniqueOuis.size.toFloat() / apDetails.size
    val late = lateArrivals(apDetails, now)
    val establishedOuis = apDetails.filter { it !in late }.map { it.bssid.take(8) }.toSet()
    // A late AP whose vendor prefix the established APs do not use
    val lateOtherVendor = late.any { it.bssid.take(8) !in establishedOuis }

    // Group BSSIDs that likely belong to the same physical device
    // (dual-band/tri-band routers broadcasting on 2.4GHz, 5GHz, and/or 6GHz)
    val deviceGroups = groupBssidsByDevice(apDetails)

    // All BSSIDs from one device group: a dual/tri-band router
    if (deviceGroups.size <= 1) {
        Log.d(TAG, "SSID has ${apDetails.size} BSSIDs but they appear to be from same dual/tri-band device")
        return
    }

    if (late.isEmpty()) {
        // ==================== NO ARRIVAL ORDER KNOWN ====================
        // One vendor prefix, all seen together: a mesh or a multi-AP household.
        if (uniqueOuis.size == 1) {
            Log.d(TAG, "SSID has ${apDetails.size} APs of one vendor seen together - not evil twin")
            return
        }
        // Many vendors seen together: different homes or a large venue.
        if (ouiDiversity > 0.7f && uniqueOuis.size >= 3) {
            Log.d(TAG, "SSID has high OUI diversity (${uniqueOuis.size} different vendors) - likely different homes, not evil twin")
            return
        }
    }

    // Mesh networks (several nodes of one ecosystem, all established). An AP that does not
    // fit the set it joined is never excused: see findMeshOutsider.
    if (isLikelyMeshNetwork(ssid, apDetails)) {
        Log.d(TAG, "SSID appears to be a mesh network with ${apDetails.size} nodes - not flagging as evil twin")
        return
    }

    // All of 3+ APs seen once or twice: walking past them
    val allBriefSightings = apDetails.all { ap -> (networkHistory[ap.bssid]?.seenCount ?: 0) <= 2 }
    if (allBriefSightings && apDetails.size >= 3) {
        Log.d(TAG, "SSID - all ${apDetails.size} APs seen briefly (<=2 times) - likely walking past different homes")
        return
    }

    // Only real measurements take part: an AP without a valid reading has an unknown
    // signal, not 0 dBm (0 against -88 used to read as an 88 dB difference).
    val signals = apDetails.mapNotNull { WifiRssi.measuredOrNull(it.rssi) }
    val maxDiff = if (signals.size >= 2) signals.max() - signals.min() else 0

    // Several legitimate APs in a building differ by 15-20 dB; a twin placed elsewhere to
    // overpower (or one that is further away than) the real AP differs by more.
    val adjustedThreshold = if (deviceGroups.size >= 3) {
        EVIL_TWIN_SIGNAL_DIFF_THRESHOLD + 15 // 30 dB: 3+ devices is likely a larger deployment
    } else {
        EVIL_TWIN_SIGNAL_DIFF_THRESHOLD + 5 // 20 dB
    }
    if (maxDiff <= adjustedThreshold) return

    val baseFactors = listOf(
        "${deviceGroups.size} distinct devices with same SSID",
        "Signal difference: ${maxDiff}dBm",
        "BSSIDs: ${bssids.take(3).joinToString(", ")}"
    )

    if (late.isNotEmpty()) {
        // ==================== LATE ARRIVAL NEXT TO AN ESTABLISHED AP ====================
        // The suspect is the newcomer, not necessarily the strongest AP: a rogue twin that is
        // weaker than the real AP must still be reported.
        val suspect = late.maxByOrNull { networkHistory[it.bssid]?.firstSeen ?: Long.MAX_VALUE } ?: return
        val suspectRssi = WifiRssi.measuredOrNull(suspect.rssi)
        val establishedMax = apDetails.filter { it !in late }
            .mapNotNull { WifiRssi.measuredOrNull(it.rssi) }.maxOrNull()
        val overpowering = suspectRssi != null && establishedMax != null && suspectRssi > establishedMax
        // The user's "strong signal" slider: default -50 dBm
        val close = suspectRssi != null && suspectRssi >= effectiveThresholds.strongSignalRssi
        // What the access points broadcast about their hardware (Android 11+): a late access
        // point that carries the network's vendor prefix but not its hardware profile has
        // copied the prefix. Only compared within one band; nothing known = no difference.
        val hardware = hardwareComparison(suspect, apDetails.filter { it !in late })
        // HIGH (alerts): other hardware arrived late and now out-shouts the network it copies
        // from close by. Same vendor prefix stays MEDIUM: a prefix can be copied, but a node
        // of the same make added later is the far more common reason. When the two name
        // different manufacturers in their WPS elements, that reason is gone. Other
        // differences (model, chipset, radio generation) are listed but do not raise it: a
        // newer node of the same make has them too.
        val high = (lateOtherVendor || hardware.manufacturerDiffers) && overpowering && close
        val factors = baseFactors.toMutableList()
        factors += "Access point ${suspect.bssid} appeared after the network's other access point(s)"
        if (suspect.bssid.take(8) !in establishedOuis) factors += "Vendor prefix not used by the established access points"
        if (overpowering) factors += "The late access point is received stronger than the established one(s)"
        if (hardware.differentHardware) {
            factors += "Hardware profile differs from the established access point: ${hardware.differences.first()}"
        } else if (hardware.sameHardware) {
            factors += "Information elements match an established access point (same hardware profile)"
        }
        reportAnomaly(
            type = WifiAnomalyType.EVIL_TWIN,
            description = "Access point that appeared later is advertising the name of an established network",
            technicalDetails = "SSID '$ssid' seen from ${deviceGroups.size} different devices " +
                "(${apDetails.size} BSSIDs in this scan). ${suspect.bssid} was first seen well after the " +
                "network's other access point(s); the measured signals differ by ${maxDiff}dBm, so they are " +
                "not one device. Dual-band routers and mesh sets seen together were excluded.",
            ssid = ssid,
            bssid = suspect.bssid,
            rssi = suspect.rssi,
            confidence = if (high) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
            contributingFactors = factors,
            relatedNetworks = bssids.toList(),
            threatScore = if (high) 85 else 65
        )
        return
    }

    // ==================== NO ARRIVAL ORDER KNOWN, DIFFERENT VENDORS ====================
    // Reported only while an AP is still new to the monitor (fewer than 5 sightings): after
    // that, two APs that have always been seen together are one installation.
    val someNew = apDetails.any { (networkHistory[it.bssid]?.seenCount ?: 0) < 5 }
    if (!someNew) return

    val suspect = apDetails.maxByOrNull { networkHistory[it.bssid]?.firstSeen ?: Long.MAX_VALUE } ?: return
    // A near copy of another AP's address that is received at a very different level is two
    // transmitters using one radio's address scheme: that stays MEDIUM.
    val addressCopy = apDetails.any { a ->
        apDetails.any { b -> a !== b && BssidSiblings.looksLikeSameRadio(a.bssid, b.bssid) }
    }
    // Detection-lowering change (MEDIUM -> LOW for the remaining case), justification: both
    // APs were first seen together (typically the first scans after the service started or
    // after arriving somewhere), so nothing says which one, if any, is the copy; a router
    // plus another vendor's extender produces exactly this picture. It used to be reported
    // at MEDIUM because "seen fewer than 5 times" counted as "newcomer", which is true of
    // every AP at that moment. Neither level notifies; the finding is still stored, and it
    // becomes MEDIUM/HIGH as soon as an arrival order, a security difference or a copied
    // address is observed.
    val confidence = if (addressCopy) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW
    val hardware = hardwareComparison(suspect, apDetails.filter { it !== suspect })
    reportAnomaly(
        type = WifiAnomalyType.EVIL_TWIN,
        description = if (addressCopy) {
            "Multiple APs advertising same SSID with different signal strengths"
        } else {
            "Same network name from different vendors' access points at very different signal levels"
        },
        technicalDetails = "SSID '$ssid' seen from ${deviceGroups.size} different devices " +
            "(${apDetails.size} BSSIDs in this scan). Signal difference: ${maxDiff}dBm, so they are in " +
            "different places. All of them were first seen at about the same time, so it is not known " +
            "which was there first." +
            if (addressCopy) " Two of the addresses are near copies of each other." else
                " This is also what a router with another vendor's extender looks like.",
        ssid = ssid,
        bssid = suspect.bssid,
        rssi = suspect.rssi,
        confidence = confidence,
        contributingFactors = baseFactors +
            (if (addressCopy) listOf("Near-identical BSSIDs received at different levels") else
                listOf("Arrival order unknown: all access points first seen together")) +
            when {
                hardware.differentHardware -> listOf("Hardware profiles differ: ${hardware.differences.first()}")
                hardware.sameHardware -> listOf("Information elements match (same hardware profile)")
                else -> emptyList()
            },
        relatedNetworks = bssids.toList(),
        threatScore = if (addressCopy) 60 else 35
    )
}

/**
 * [suspect]'s information elements against those of [others] on the same band
 * ([WifiIeTwinRules]). "Same hardware" as soon as it matches one of them (a network may mix
 * models); "different" only when it matches none it could be compared with.
 */
internal fun RogueWifiMonitor.hardwareComparison(suspect: ApDetails, others: List<ApDetails>): WifiIeTwinRules.Comparison {
    val own = ieProfiles[suspect.bssid] ?: return WifiIeTwinRules.Comparison(false, emptyList())
    val band = getFrequencyBand(suspect.frequency)
    val results = others
        .filter { band != FrequencyBand.UNKNOWN && getFrequencyBand(it.frequency) == band }
        .map { WifiIeTwinRules.compare(own, ieProfiles[it.bssid]) }
        .filter { it.comparable }
    return results.firstOrNull { it.sameHardware } ?: results.firstOrNull { !it.manufacturerDiffers }
        ?: results.firstOrNull() ?: WifiIeTwinRules.Comparison(false, emptyList())
}

/**
 * Merge the virtual BSSIDs of one radio ([BssidSiblings]) into one entry per radio.
 *
 * A pair whose addresses fit one radio but whose behaviour does not (security downgrade,
 * measured signal gap, different channel, late appearance) is kept apart, so the evil-twin
 * checks below see it exactly as before this merge existed. A security downgrade, or a
 * channel mismatch together with a late appearance, is reported here directly as a copied
 * BSSID, because the signal-difference check further down cannot see those twins.
 *
 * @return the APs with same-radio siblings merged, or null when a copied-BSSID twin was
 * reported (nothing more to check for this SSID in this scan).
 */
internal fun RogueWifiMonitor.collapseSameRadioSiblings(
    ssid: String,
    apDetails: List<ApDetails>,
    bssids: Collection<String>,
    now: Long
): List<ApDetails>? {
    val observations = apDetails.map { ap ->
        BssidSiblings.Observation(
            bssid = ap.bssid,
            rssi = ap.rssi,
            frequency = ap.frequency,
            capabilities = ap.capabilities,
            firstSeen = networkHistory[ap.bssid]?.firstSeen
        )
    }

    // Union-find over pairs that are one radio
    val parent = IntArray(apDetails.size) { it }
    fun root(i: Int): Int {
        var r = i
        while (parent[r] != r) r = parent[r]
        return r
    }

    for (i in observations.indices) {
        for (j in i + 1 until observations.size) {
            val a = observations[i]
            val b = observations[j]
            val assessment = BssidSiblings.assess(a, b, now)
            if (assessment.reportAsSpoof) {
                // The suspect is the weaker-security copy, else the one that appeared later
                val suspect = when {
                    assessment.securityDowngrade ->
                        if (BssidSiblings.securityClass(a.capabilities) == BssidSiblings.SecurityClass.PROTECTED) b else a
                    else -> if ((a.firstSeen ?: Long.MAX_VALUE) >= (b.firstSeen ?: Long.MAX_VALUE)) a else b
                }
                val original = if (suspect === a) b else a
                // An open copy of a protected network is the credential-capture twin: HIGH.
                // Channel + late appearance without a downgrade: MEDIUM.
                val high = assessment.securityDowngrade
                reportAnomaly(
                    type = WifiAnomalyType.EVIL_TWIN,
                    description = "Access point copying the address of a sibling BSSID of '$ssid'",
                    technicalDetails = "BSSID ${suspect.bssid} is a near copy of ${original.bssid} " +
                        "(same address apart from the locally-administered bits and a small offset), " +
                        "which is normal for one router's virtual networks, but the two do not behave " +
                        "like one radio: ${assessment.indicators.joinToString("; ")}.",
                    ssid = ssid,
                    bssid = suspect.bssid,
                    rssi = suspect.rssi,
                    confidence = if (high) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
                    contributingFactors = listOf(
                        "BSSID ${suspect.bssid} nearly identical to ${original.bssid}"
                    ) + assessment.indicators,
                    relatedNetworks = bssids.toList(),
                    threatScore = if (high) 85 else 65
                )
                return null
            }
            if (assessment.collapse) {
                val ri = root(i)
                val rj = root(j)
                if (ri != rj) parent[rj] = ri
            }
        }
    }

    val merged = apDetails.indices.groupBy { root(it) }.values.map { members ->
        // Keep the member with a real reading (strongest), so the radio's signal stays known
        members.map { apDetails[it] }
            .maxByOrNull { WifiRssi.measuredOrNull(it.rssi) ?: Int.MIN_VALUE }!!
    }
    if (merged.size < apDetails.size) {
        Log.d(TAG, "SSID: ${apDetails.size - merged.size} virtual BSSID(s) of the same radio merged")
    }
    return merged
}

/**
 * Determine if an SSID with multiple BSSIDs is likely a mesh network.
 *
 * Mesh networks are characterized by:
 * 1. Multiple APs with the same SSID (by design)
 * 2. APs that have been seen consistently over time (not new/suspicious)
 * 3. OUIs that are similar or from known mesh router manufacturers
 * 4. Presence on multiple frequency bands
 */
internal fun RogueWifiMonitor.isLikelyMeshNetwork(ssid: String, apDetails: List<ApDetails>): Boolean {
    if (apDetails.size < 3) return false  // Mesh typically has 3+ nodes

    // The heuristics below (seen 3+ times, at most two OUIs, two bands) are also true of a
    // dual-band home AP plus one rogue AP, and of a rogue that simply stays for three scans.
    // An AP that does not fit the network it joined is never excused as a mesh node.
    val outsider = findMeshOutsider(apDetails)
    if (outsider != null) {
        Log.d(TAG, "SSID has an AP that does not fit its established AP set - not treating as mesh")
        return false
    }

    // Check if most APs have been seen multiple times (established network)
    val allEstablished = apDetails.all { ap ->
        val history = networkHistory[ap.bssid]
        (history?.seenCount ?: 0) >= 3
    }

    // Check OUI similarity - mesh networks often have similar OUIs
    val ouis = apDetails.map { it.bssid.take(8) }.toSet()
    val uniqueOuiCount = ouis.size

    // Check if OUIs are "related" (differ in specific ways that suggest same manufacturer line)
    val hasRelatedOuis = areOuisRelated(ouis.toList())

    // Check frequency band coverage - mesh networks typically cover multiple bands
    val bands = apDetails.map { getFrequencyBand(it.frequency) }.toSet()
    val hasMultipleBands = bands.size >= 2

    // Heuristic: Likely mesh if:
    // - All APs established (seen 3+ times each) OR
    // - OUIs are related (from same manufacturer family) OR
    // - Has multiple bands AND 3+ APs with related OUIs
    return allEstablished ||
           (hasRelatedOuis && apDetails.size >= 3) ||
           (hasMultipleBands && uniqueOuiCount <= 2)
}

/**
 * The AP that rules out the mesh explanation for a same-SSID AP set, or null.
 *
 * A real mesh is one vendor's hardware (or was all there from the first sightings) and every
 * node has the same security. An evil twin is somebody else's hardware turning up next to a
 * network that was already there, often open so that clients join without the passphrase. So
 * an AP is an outsider when either:
 * - it is open or WEP while another AP of the SSID is protected, or
 * - it was first seen more than [EVIL_TWIN_NEW_AP_AGE_MS] after the SSID's oldest AP (or has
 *   no history at all while others do) and its OUI is not one the earlier APs use.
 *
 * A node of the same OUI added later, and a mixed-vendor set seen together from the start,
 * are not outsiders, so those stay quiet as before. An outsider is not reported from here:
 * the SSID just goes on to the signal and newcomer checks of [evaluateEvilTwin].
 */
internal fun RogueWifiMonitor.findMeshOutsider(apDetails: List<ApDetails>): ApDetails? {
    val weak = setOf(BssidSiblings.SecurityClass.OPEN, BssidSiblings.SecurityClass.WEP)
    val classes = apDetails.associateWith { BssidSiblings.securityClass(it.capabilities) }
    if (classes.values.any { it == BssidSiblings.SecurityClass.PROTECTED }) {
        classes.entries.firstOrNull { it.value in weak }?.let { return it.key }
    }

    val firstSeen = apDetails.associateWith { networkHistory[it.bssid]?.firstSeen }
    val oldest = firstSeen.values.filterNotNull().minOrNull() ?: return null
    val (established, late) = apDetails.partition { ap ->
        val seen = firstSeen[ap]
        seen != null && seen - oldest <= EVIL_TWIN_NEW_AP_AGE_MS
    }
    val establishedOuis = established.map { it.bssid.take(8) }.toSet()
    return late.firstOrNull { it.bssid.take(8) !in establishedOuis }
}

/**
 * Check if a set of OUIs appear to be from related devices (same manufacturer family).
 * Mesh router systems sometimes use slightly different OUI prefixes for different model years
 * or different components, but they're all from the same vendor ecosystem.
 */
internal fun RogueWifiMonitor.areOuisRelated(ouis: List<String>): Boolean {
    if (ouis.size < 2) return true

    // Extract the first 4 characters (vendor-like prefix)
    val vendorPrefixes = ouis.map { it.take(5) }.toSet()

    // If vendor prefixes are very similar (only 1-2 unique), likely same manufacturer
    if (vendorPrefixes.size <= 2) return true

    // Check for known mesh router OUI patterns
    // Many mesh systems have OUIs that share the first 4-6 hex characters
    val normalizedOuis = ouis.map { it.replace(":", "").uppercase() }

    // Count how many OUIs share the first 4 hex digits
    val firstFourGroups = normalizedOuis.groupBy { it.take(4) }
    val largestGroup = firstFourGroups.values.maxOfOrNull { it.size } ?: 0

    // If most OUIs share first 4 digits, they're likely related
    return largestGroup >= (ouis.size * 0.6)
}

/**
 * Groups BSSIDs that likely belong to the same physical device.
 * Dual-band and tri-band routers broadcast the same SSID on multiple frequencies
 * (2.4GHz, 5GHz, 6GHz) with different BSSIDs that typically share the same OUI
 * and have similar/sequential MAC addresses.
 *
 * @return List of device groups, where each group contains BSSIDs from the same physical device
 */
internal fun RogueWifiMonitor.groupBssidsByDevice(apDetails: List<ApDetails>): List<List<ApDetails>> {
    if (apDetails.isEmpty()) return emptyList()
    if (apDetails.size == 1) return listOf(apDetails)

    // Get the frequency bands for each AP
    val withBands = apDetails.map { ap ->
        ap to getFrequencyBand(ap.frequency)
    }

    // Group by OUI (first 8 characters of BSSID, e.g., "AA:BB:CC")
    val ouiGroups = withBands.groupBy { it.first.bssid.take(8) }

    val deviceGroups = mutableListOf<List<ApDetails>>()

    for ((_, apsInOui) in ouiGroups) {
        // Within the same OUI, check if BSSIDs are on different bands
        // If they're on different bands, they're likely from the same dual/tri-band device
        val bandsCovered = apsInOui.map { it.second }.toSet()

        if (bandsCovered.size > 1 && areBssidsFromSameDevice(apsInOui.map { it.first })) {
            // Multiple bands from same OUI with similar BSSIDs = same device
            deviceGroups.add(apsInOui.map { it.first })
        } else {
            // Either single band or BSSIDs too different - treat each as separate
            // But still group truly identical devices (same band could be mesh nodes)
            val subGroups = groupBySimilarBssid(apsInOui.map { it.first })
            deviceGroups.addAll(subGroups.map { group -> group })
        }
    }

    return deviceGroups
}

internal fun RogueWifiMonitor.getFrequencyBand(frequency: Int): FrequencyBand {
    return when {
        frequency in 2400..2500 -> FrequencyBand.BAND_2_4GHZ
        frequency in 5150..5900 -> FrequencyBand.BAND_5GHZ
        frequency in 5925..7125 -> FrequencyBand.BAND_6GHZ
        else -> FrequencyBand.UNKNOWN
    }
}

/**
 * Checks if BSSIDs are likely from the same physical device.
 * Dual-band routers often have sequential or very similar MAC addresses
 * that differ only in the last few characters.
 */
internal fun RogueWifiMonitor.areBssidsFromSameDevice(aps: List<ApDetails>): Boolean {
    if (aps.size < 2) return true

    // Extract the MAC addresses without colons for easier comparison
    val macs = aps.map { it.bssid.replace(":", "") }

    // Check if MACs share the first 10 characters (differ only in last 2 hex digits)
    // This is common for dual-band routers: AA:BB:CC:DD:EE:F0 and AA:BB:CC:DD:EE:F1
    val prefixes10 = macs.map { it.take(10) }.toSet()
    if (prefixes10.size == 1) return true

    // Check if the numeric difference between MACs is small (e.g., <= 16)
    // This handles cases where the last octet differs by a small amount
    val macValues = macs.mapNotNull { mac ->
        try {
            mac.takeLast(4).toLong(16)
        } catch (e: NumberFormatException) {
            null
        }
    }

    if (macValues.size == macs.size && macValues.isNotEmpty()) {
        val minVal = macValues.minOrNull() ?: return false
        val maxVal = macValues.maxOrNull() ?: return false
        // If the last 2 bytes differ by 16 or less, likely same device
        // (covers dual-band and tri-band with some margin)
        if (maxVal - minVal <= 16) return true
    }

    return false
}

/**
 * Groups APs by similar BSSID (for mesh networks or APs with very close MACs)
 */
internal fun RogueWifiMonitor.groupBySimilarBssid(aps: List<ApDetails>): List<List<ApDetails>> {
    if (aps.isEmpty()) return emptyList()
    if (aps.size == 1) return listOf(aps)

    val groups = mutableListOf<MutableList<ApDetails>>()
    val assigned = mutableSetOf<String>()

    for (ap in aps) {
        if (ap.bssid in assigned) continue

        val group = mutableListOf(ap)
        assigned.add(ap.bssid)

        for (other in aps) {
            if (other.bssid in assigned) continue
            if (areBssidsFromSameDevice(listOf(ap, other))) {
                group.add(other)
                assigned.add(other.bssid)
            }
        }

        groups.add(group)
    }

    return groups
}
