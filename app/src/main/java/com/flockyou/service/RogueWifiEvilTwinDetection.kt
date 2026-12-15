package com.flockyou.service

import android.net.wifi.ScanResult
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.ApDetails
import com.flockyou.service.RogueWifiMonitor.Companion.COMMON_LEGITIMATE_SSIDS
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
    for ((ssid, bssids) in ssidToBssids) {
        if (bssids.size < 2) continue
        // All APs with this SSID in this scan. A result without a valid RSSI is still present,
        // but its signal is unknown (null), never 0 dBm: see WifiRssi.
        val apDetails = results
            .filter { it.SSID == ssid && it.BSSID != null }
            .map {
                ApDetails(
                    bssid = it.BSSID!!.uppercase(),
                    rssi = WifiRssi.measuredOrNull(it.level),
                    frequency = it.frequency,
                    capabilities = it.capabilities ?: ""
                )
            }
            .distinctBy { it.bssid }
        evaluateEvilTwin(ssid, apDetails, bssids, now)
    }
}

/**
 * Evil-twin analysis of one SSID's access points in the current scan.
 * Separate from [checkForEvilTwins] so it can be tested without Android scan results.
 */
internal fun RogueWifiMonitor.evaluateEvilTwin(
    ssid: String,
    allApDetails: List<ApDetails>,
    bssids: Collection<String>,
    now: Long = System.currentTimeMillis()
) {
    // Skip SSIDs that are in the common legitimate list
    if (COMMON_LEGITIMATE_SSIDS.any { ssid.lowercase().contains(it) }) return

    // ==================== NEIGHBORHOOD WALKING FALSE POSITIVE CHECK ====================
    // Walking through a suburb, you'll see the SAME SSID from DIFFERENT homes.
    // This is NOT an evil twin attack - it's just common names (ISP defaults, router
    // manufacturer defaults, popular names multiple people choose).
    //
    // An evil twin attack requires:
    // 1. Attacker spoofing YOUR specific network's SSID
    // 2. Attacker's AP being in close proximity to trick YOUR device
    //
    // Walking past "xfinitywifi" from 10 different Comcast routers is NOT this.
    // Walking past "NETGEAR" from 5 homes with default SSIDs is NOT this.
    //
    // Skip SSIDs that match neighborhood-common patterns.
    val isNeighborhoodCommonSsid = NEIGHBORHOOD_COMMON_SSID_PATTERNS.any { pattern ->
        pattern.matches(ssid)
    }
    if (isNeighborhoodCommonSsid) {
        Log.d(TAG, "SSID matches neighborhood-common pattern - skipping evil twin check")
        return
    }

    if (allApDetails.size < 2) return

    // ==================== SAME-RADIO VIRTUAL BSSIDS ====================
    // Merge the virtual BSSIDs of one radio into one entry, unless their behaviour says
    // they are two devices; a copied BSSID with a security downgrade (or channel mismatch
    // plus late appearance) is reported here. Reasoning: see BssidSiblings.
    val apDetails = collapseSameRadioSiblings(ssid, allApDetails, bssids, now) ?: return

    if (apDetails.size >= 2) {
        // ==================== OUI DIVERSITY CHECK ====================
        // Evil twin: Attacker spoofs SSID with their own hardware = SAME OUI ecosystem
        // Neighborhood walking: Different homes' routers = DIVERSE OUIs from different vendors
        //
        // If we see completely different OUI prefixes (different manufacturers),
        // this is almost certainly different homes, not an attack.
        val uniqueOuis = apDetails.map { it.bssid.take(8) }.toSet()
        val ouiDiversity = uniqueOuis.size.toFloat() / apDetails.size

        // ==================== SAME OUI = SAME HOUSEHOLD ====================
        // If ALL APs have the EXACT same OUI prefix, this is almost certainly:
        // - A mesh network (e.g., Google WiFi, Eero, Orbi)
        // - A multi-AP setup from the same router (dual/tri-band)
        // - Multiple routers from the same manufacturer in one household
        //
        // Real evil twin attacks use DIFFERENT hardware than the target!
        // An attacker wouldn't use the exact same manufacturer OUI.
        if (uniqueOuis.size == 1 && apDetails.size >= 2) {
            Log.d(TAG, "SSID has ${apDetails.size} APs all with same OUI - clearly same household, not evil twin")
            return
        }

        // High OUI diversity (many different manufacturers) = neighborhood, not attack
        // A real evil twin would use the same or similar OUI to avoid detection
        if (ouiDiversity > 0.7f && uniqueOuis.size >= 3) {
            Log.d(TAG, "SSID has high OUI diversity (${uniqueOuis.size} different vendors) - likely different homes, not evil twin")
            return
        }

        // Group BSSIDs that likely belong to the same physical device
        // (dual-band/tri-band routers broadcasting on 2.4GHz, 5GHz, and/or 6GHz)
        val deviceGroups = groupBssidsByDevice(apDetails)

        // If all BSSIDs belong to the same device group, this is likely a dual/tri-band router
        if (deviceGroups.size <= 1) {
            Log.d(TAG, "SSID has ${apDetails.size} BSSIDs but they appear to be from same dual/tri-band device")
            return
        }

        // ==================== SAME OUI CHECK FOR 2 APs ====================
        // For exactly 2 APs with the same OUI prefix, this is almost certainly:
        // 1. A dual-band router (2.4GHz + 5GHz) that wasn't grouped by device
        // 2. A 2-node mesh network (e.g., main router + satellite)
        // 3. Two APs from the same manufacturer in the same household
        //
        // Evil twins typically use DIFFERENT hardware than the target network.
        // Same OUI with only 2 APs is very unlikely to be an attack.
        if (apDetails.size == 2 && uniqueOuis.size == 1) {
            // Both APs have the same OUI - likely same manufacturer/household
            // Check if they've both been seen consistently (not new/suspicious)
            val bothEstablished = apDetails.all { ap ->
                val history = networkHistory[ap.bssid]
                (history?.seenCount ?: 0) >= 2
            }
            if (bothEstablished) {
                Log.d(TAG, "SSID has 2 APs with same OUI - likely dual-band or small mesh, not evil twin")
                return
            }
        }

        // Check if this looks like a mesh network (multiple nodes from same ecosystem)
        // Mesh networks have:
        // 1. Similar OUI prefixes (often differ only slightly)
        // 2. Multiple APs with consistent presence over time
        // 3. All BSSIDs seen frequently (not a new/suspicious AP)
        val isMeshNetwork = isLikelyMeshNetwork(ssid, apDetails)
        if (isMeshNetwork) {
            Log.d(TAG, "SSID appears to be a mesh network with ${apDetails.size} nodes - not flagging as evil twin")
            return
        }

        // ==================== BRIEF SIGHTING CHECK ====================
        // If ALL the APs were only seen 1-2 times, we're likely walking past them
        // Evil twin attacks require sustained presence to capture credentials
        val allBriefSightings = apDetails.all { ap ->
            val history = networkHistory[ap.bssid]
            (history?.seenCount ?: 0) <= 2
        }
        if (allBriefSightings && apDetails.size >= 3) {
            Log.d(TAG, "SSID - all ${apDetails.size} APs seen briefly (<=2 times) - likely walking past different homes")
            return
        }

        // We have multiple distinct devices that don't appear to be a mesh - check for evil twin
        // Only real measurements take part: an AP without a valid reading has an unknown
        // signal, not 0 dBm (0 against -88 used to read as an 88 dB difference).
        val signals = apDetails.mapNotNull { WifiRssi.measuredOrNull(it.rssi) }
        val maxDiff = if (signals.size >= 2) signals.max() - signals.min() else 0

        // Increase threshold to reduce false positives - multiple legitimate APs in a building
        // can have 15-20 dBm variance. True evil twins typically have larger differences
        // because they're trying to overpower the legitimate AP from a different location.
        val adjustedThreshold = if (deviceGroups.size >= 3) {
            // 3+ device groups is likely a mesh or enterprise deployment
            EVIL_TWIN_SIGNAL_DIFF_THRESHOLD + 15 // 30 dBm
        } else {
            EVIL_TWIN_SIGNAL_DIFF_THRESHOLD + 5 // 20 dBm
        }

        if (maxDiff > adjustedThreshold) {
            // Different signal strengths from different devices - possible evil twin
            val strongestAp = apDetails.maxByOrNull { WifiRssi.measuredOrNull(it.rssi) ?: Int.MIN_VALUE }

            // The suspect is whichever AP is the newcomer, not necessarily the strongest:
            // a rogue twin that is weaker than the real AP must still be reported.
            // "New" = rarely seen, or first seen recently while a sibling AP with the
            // same SSID has been around much longer.
            val histories = apDetails.mapNotNull { networkHistory[it.bssid] }
            val oldestFirstSeen = histories.minOfOrNull { it.firstSeen } ?: now
            val hasNewcomer = apDetails.any { ap ->
                val h = networkHistory[ap.bssid]
                h == null || h.seenCount < 5 ||
                    (now - h.firstSeen < EVIL_TWIN_NEW_AP_AGE_MS &&
                        h.firstSeen - oldestFirstSeen > EVIL_TWIN_NEW_AP_AGE_MS)
            }

            // Report the newest AP as the suspect
            val suspectAp = apDetails.maxByOrNull { networkHistory[it.bssid]?.firstSeen ?: Long.MAX_VALUE }
                ?: strongestAp

            // Only report if a suspicious AP is new/rarely seen
            if (hasNewcomer) {
                reportAnomaly(
                    type = WifiAnomalyType.EVIL_TWIN,
                    description = "Multiple APs advertising same SSID with different signal strengths",
                    technicalDetails = "SSID '$ssid' seen from ${deviceGroups.size} different devices " +
                        "(${apDetails.size} total BSSIDs). Signal variance: ${maxDiff}dBm suggests " +
                        "different physical locations/devices. Mesh networks and dual-band APs were excluded.",
                    ssid = ssid,
                    bssid = suspectAp?.bssid,
                    rssi = suspectAp?.rssi,
                    confidence = AnomalyConfidence.MEDIUM,
                    contributingFactors = listOf(
                        "${deviceGroups.size} distinct devices with same SSID",
                        "Signal difference: ${maxDiff}dBm",
                        "BSSIDs: ${bssids.take(3).joinToString(", ")}"
                    ),
                    relatedNetworks = bssids.toList()
                )
            }
        }
    }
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
