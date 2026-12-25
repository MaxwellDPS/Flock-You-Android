package com.flockyou.service

import com.flockyou.data.model.*
import com.flockyou.service.RfSignalAnalyzer.AnomalyConfidence
import com.flockyou.service.RfSignalAnalyzer.Companion.MAX_TRACKED_HIDDEN_BSSIDS
import com.flockyou.service.RfSignalAnalyzer.Companion.SURVEILLANCE_AREA_OUIS
import com.flockyou.service.RfSignalAnalyzer.HiddenNetworkAnalysis
import com.flockyou.service.RfSignalAnalyzer.HiddenNetworkData
import com.flockyou.service.RfSignalAnalyzer.RfSnapshot
import com.flockyou.service.RfSignalAnalyzer.VisibleNetworkData

/**
 * Hidden-network analysis of [RfSignalAnalyzer]: builds the per-scan hidden network analysis and
 * the confidence, description, technical details and contributing factors derived from it.
 * Extracted for file-size management.
 */

/**
 * Build comprehensive hidden network analysis from scan data.
 */
internal fun RfSignalAnalyzer.buildHiddenNetworkAnalysis(
    hiddenNetworks: List<HiddenNetworkData>,
    visibleNetworks: List<VisibleNetworkData>,
    openNetworkOuis: Set<String>,
    cameraSignals: List<Int>,
    timestamp: Long
): HiddenNetworkAnalysis {
    // Signal characteristics
    val hiddenSignals = hiddenNetworks.map { it.rssi }
    val visibleSignals = visibleNetworks.map { it.rssi }
    val hiddenAvg = if (hiddenSignals.isNotEmpty()) hiddenSignals.average().toInt() else -100
    val visibleAvg = if (visibleSignals.isNotEmpty()) visibleSignals.average().toInt() else -100

    // Calculate signal variance for hidden networks (low variance = same hardware)
    val hiddenVariance = if (hiddenSignals.size > 1) {
        val mean = hiddenSignals.average()
        hiddenSignals.map { (it - mean) * (it - mean) }.average().toFloat()
    } else 0f

    // Count signal clusters (group signals within 5dBm)
    val signalClusters = countSignalClusters(hiddenSignals, threshold = 5)

    // Band distribution for hidden networks
    var hiddenBand24 = 0
    var hiddenBand5 = 0
    var hiddenBand6 = 0
    for (network in hiddenNetworks) {
        when {
            network.frequency in 2400..2500 -> hiddenBand24++
            network.frequency in 5000..5900 -> hiddenBand5++
            network.frequency in 5925..7125 -> hiddenBand6++
        }
    }
    val predominantBand = when {
        hiddenBand24 >= hiddenBand5 && hiddenBand24 >= hiddenBand6 -> "2.4GHz"
        hiddenBand5 >= hiddenBand24 && hiddenBand5 >= hiddenBand6 -> "5GHz"
        else -> "6GHz"
    }

    // Channel distribution for hidden networks
    val hiddenChannelDist = hiddenNetworks.groupingBy { it.channel }.eachCount()
    val maxChannelCount = hiddenChannelDist.values.maxOrNull() ?: 0
    val channelConcentration = hiddenChannelDist.size <= 3 && maxChannelCount >= hiddenNetworks.size / 2

    // OUI analysis, per radio: one access point announcing several hidden SSIDs (multi-BSSID:
    // mesh backhaul, guest and IoT networks) uses consecutive BSSIDs of one vendor. Counted per
    // BSSID, a single mesh node or hotel AP read as "60 networks share the same vendor" and
    // scored as a coordinated deployment (2026-12-20, at a destination, 62 rows). Collapsing
    // siblings first keeps that rule for what it is meant to find: many separate radios of one
    // vendor. Known surveillance OUIs are still counted per network below.
    val ouiDistribution = hiddenNetworks.filter { it.oui.isNotEmpty() }
        .distinctBy { hiddenRadioKey(it.bssid) }
        .groupingBy { it.oui }.eachCount()
    val uniqueOuiCount = ouiDistribution.size
    val sharedOuiCount = ouiDistribution.values.filter { it > 1 }.sum()
    val knownSurveillanceOuiCount = hiddenNetworks.count { it.oui in SURVEILLANCE_AREA_OUIS }

    // Temporal analysis - track hidden BSSIDs across scans
    val currentHiddenBssids = hiddenNetworks.map { it.bssid }.toSet()

    // New = not heard in the last five minutes (hiddenBssidHistory), counted before this scan is
    // added. Compared with the previous scan only, networks that a single scan happened to miss
    // came back as "appeared simultaneously", +2 points: on 2026-12-21 that helped rate "Many
    // Hidden WiFi Networks" HIGH in a place the phone stayed at for hours, with 32 of the 34
    // networks also listed as persistent. Networks that really switch on together are still new.
    val recentHidden = hiddenBssidHistory.filterValues { seen -> seen.any { it >= timestamp - 300_000L } }.keys
    val newBssids = countNewHiddenBssids(currentHiddenBssids, recentHidden, lastHiddenBssidSet)

    // Update history
    for (bssid in currentHiddenBssids) {
        val history = hiddenBssidHistory.getOrPut(bssid) { mutableListOf() }
        history.add(timestamp)
        // Keep only last 10 sightings
        while (history.size > 10) history.removeAt(0)

        // Track first appearance
        if (bssid !in hiddenNetworkFirstAppearance) {
            hiddenNetworkFirstAppearance[bssid] = timestamp
        }
    }

    // Count persistent BSSIDs (seen in multiple scans)
    val persistentBssids = currentHiddenBssids.count { bssid ->
        (hiddenBssidHistory[bssid]?.size ?: 0) > 1
    }

    // Check for simultaneous appearance (many new hidden networks at once)
    val simultaneousAppearance = newBssids >= effectiveThresholds.hiddenNetworkBurstCount &&
        lastHiddenBssidSet.isNotEmpty()

    // Update tracking for next scan
    lastHiddenBssidSet = currentHiddenBssids

    // Clean up old entries (not seen in 5 minutes)
    val cutoffTime = timestamp - 300_000L
    hiddenBssidHistory.entries.removeIf { (_, timestamps) ->
        timestamps.all { it < cutoffTime }
    }
    // Count cap as well as age: a dense area could hold thousands within 5 minutes
    if (hiddenBssidHistory.size > MAX_TRACKED_HIDDEN_BSSIDS) {
        hiddenBssidHistory.entries
            .sortedBy { it.value.lastOrNull() ?: 0L }
            .take(hiddenBssidHistory.size - MAX_TRACKED_HIDDEN_BSSIDS)
            .map { it.key }
            .forEach { hiddenBssidHistory.remove(it) }
    }
    hiddenNetworkFirstAppearance.entries.removeIf { (bssid, _) ->
        bssid !in hiddenBssidHistory
    }

    // Correlation with cameras - count hidden networks with similar signal to cameras
    val avgCameraSignal = if (cameraSignals.isNotEmpty()) cameraSignals.average() else -100.0
    val hiddenNearCameras = if (cameraSignals.isNotEmpty()) {
        hiddenNetworks.count { kotlin.math.abs(it.rssi - avgCameraSignal) < 10 }
    } else 0

    // Count OUIs that have both open and hidden networks
    val hiddenOuis = hiddenNetworks.map { it.oui }.toSet()
    val openAndHiddenSameOui = hiddenOuis.count { it in openNetworkOuis && it.isNotEmpty() }

    return HiddenNetworkAnalysis(
        hiddenAvgSignalStrength = hiddenAvg,
        visibleAvgSignalStrength = visibleAvg,
        hiddenSignalStrongerThanVisible = hiddenAvg > visibleAvg + 5, // 5dBm threshold
        hiddenSignalVariance = hiddenVariance,
        signalClusterCount = signalClusters,
        hiddenBand24Count = hiddenBand24,
        hiddenBand5Count = hiddenBand5,
        hiddenBand6Count = hiddenBand6,
        predominantBand = predominantBand,
        hiddenChannelDistribution = hiddenChannelDist,
        channelConcentration = channelConcentration,
        hiddenOuiDistribution = ouiDistribution,
        sharedOuiCount = sharedOuiCount,
        knownSurveillanceOuiCount = knownSurveillanceOuiCount,
        uniqueOuiCount = uniqueOuiCount,
        persistentHiddenBssids = persistentBssids,
        newHiddenBssidsThisScan = newBssids,
        simultaneousAppearance = simultaneousAppearance,
        hiddenNearSurveillanceCameras = hiddenNearCameras,
        openAndHiddenFromSameOui = openAndHiddenSameOui
    )
}

/** Hidden BSSIDs of this scan that neither the recent history nor the previous scan holds. */
internal fun countNewHiddenBssids(current: Set<String>, recent: Set<String>, previous: Set<String>): Int =
    current.count { it !in recent && it !in previous }

/**
 * Key of the radio behind a BSSID: the address without its last octet and with the
 * locally-administered bit of the first octet cleared, which is how access points derive the
 * BSSIDs of their extra SSIDs. Addresses that do not parse are their own radio.
 */
internal fun hiddenRadioKey(bssid: String): String {
    val octets = bssid.uppercase().split(':')
    if (octets.size != 6) return bssid.uppercase()
    val first = octets[0].toIntOrNull(16) ?: return bssid.uppercase()
    return "%02X:".format(first and 0x02.inv()) + octets.subList(1, 5).joinToString(":")
}

/**
 * Count signal strength clusters (signals within threshold dBm of each other).
 */
internal fun RfSignalAnalyzer.countSignalClusters(signals: List<Int>, threshold: Int): Int {
    if (signals.isEmpty()) return 0
    val sorted = signals.sorted()
    var clusters = 1
    var clusterStart = sorted[0]
    for (signal in sorted) {
        if (signal - clusterStart > threshold) {
            clusters++
            clusterStart = signal
        }
    }
    return clusters
}

/**
 * Calculate confidence level based on multiple hidden network indicators.
 *
 * LOW (a stored row, no alert) unless some of the hidden networks have the address of a camera
 * maker; MEDIUM at most with them. It used to reach HIGH, with an alert, from indicators that
 * describe any office, hospital or hotel with managed WiFi: many access points of one maker,
 * announcing hidden service networks on the same few channels, stronger than the neighbours'
 * networks, and all "appearing at once" when the user walks in.
 *
 * Detection-lowering change, justification: none of these indicators distinguishes surveillance
 * from managed WiFi, and a hidden name is not a threat by itself. What catches the real cases
 * is about the device, not the count: signatures by address and name, the hidden-camera, rogue
 * access point and following checks. Remaining gap: surveillance equipment on hidden networks
 * whose maker is unknown is only a LOW row here.
 */
internal fun RfSignalAnalyzer.calculateHiddenNetworkConfidence(
    analysis: HiddenNetworkAnalysis?,
    hiddenRatio: Float
): AnomalyConfidence {
    if (analysis == null) return AnomalyConfidence.LOW

    var suspicionScore = 0

    // High hidden ratio is suspicious
    if (hiddenRatio > 0.5f) suspicionScore += 2
    else if (hiddenRatio > 0.4f) suspicionScore += 1

    // Hidden networks stronger than visible = very suspicious
    if (analysis.hiddenSignalStrongerThanVisible) suspicionScore += 2

    // Low signal variance = same hardware = coordinated deployment
    if (analysis.hiddenSignalVariance < 50f && analysis.signalClusterCount <= 2) suspicionScore += 2

    // Multiple hidden networks share same OUI = coordinated
    if (analysis.sharedOuiCount >= 5) suspicionScore += 2
    else if (analysis.sharedOuiCount >= 3) suspicionScore += 1

    // Known surveillance vendor OUIs
    if (analysis.knownSurveillanceOuiCount > 0) suspicionScore += 2

    // Channel concentration suggests coordinated deployment
    if (analysis.channelConcentration) suspicionScore += 1

    // Many new hidden networks appeared simultaneously
    if (analysis.simultaneousAppearance) suspicionScore += 2

    // Hidden networks near surveillance cameras
    if (analysis.hiddenNearSurveillanceCameras >= 5) suspicionScore += 1

    // Persistent hidden networks (seen across multiple scans)
    if (analysis.persistentHiddenBssids >= 10) suspicionScore += 1

    return when {
        analysis.knownSurveillanceOuiCount == 0 -> AnomalyConfidence.LOW
        suspicionScore >= 5 -> AnomalyConfidence.MEDIUM
        else -> AnomalyConfidence.LOW
    }
}

/**
 * Build a descriptive summary based on analysis findings.
 */
internal fun RfSignalAnalyzer.buildHiddenNetworkDescription(analysis: HiddenNetworkAnalysis?): String {
    if (analysis == null) return "Unusually high number of hidden WiFi networks"

    val indicators = mutableListOf<String>()

    if (analysis.hiddenSignalStrongerThanVisible) {
        indicators.add("stronger signals than visible networks")
    }
    if (analysis.sharedOuiCount >= 3) {
        indicators.add("shared hardware vendors")
    }
    if (analysis.knownSurveillanceOuiCount > 0) {
        indicators.add("known surveillance equipment")
    }
    if (analysis.simultaneousAppearance) {
        indicators.add("appeared simultaneously")
    }
    if (analysis.channelConcentration) {
        indicators.add("concentrated on few channels")
    }

    return if (indicators.isNotEmpty()) {
        "Hidden WiFi network anomaly: ${indicators.joinToString(", ")}"
    } else {
        "Unusually high number of hidden WiFi networks"
    }
}

/**
 * Build detailed technical information for the detection.
 */
internal fun RfSignalAnalyzer.buildHiddenNetworkTechnicalDetails(
    snapshot: RfSnapshot,
    hiddenRatio: Float,
    analysis: HiddenNetworkAnalysis?
): String {
    val sb = StringBuilder()

    sb.append("${snapshot.hiddenNetworkCount} of ${snapshot.wifiNetworkCount} ")
    sb.append("networks are hidden (${(hiddenRatio * 100).toInt()}%). ")

    if (analysis != null) {
        // Signal analysis
        sb.append("\n\nSIGNAL ANALYSIS: ")
        sb.append("Hidden networks avg ${analysis.hiddenAvgSignalStrength}dBm ")
        sb.append("vs visible ${analysis.visibleAvgSignalStrength}dBm. ")
        if (analysis.hiddenSignalStrongerThanVisible) {
            sb.append("⚠️ Hidden networks have STRONGER signals (unusual). ")
        }
        if (analysis.hiddenSignalVariance < 100f) {
            sb.append("Signal variance: ${String.format("%.1f", analysis.hiddenSignalVariance)} ")
            sb.append("(${if (analysis.hiddenSignalVariance < 50f) "LOW - suggests same hardware" else "moderate"}). ")
        }
        sb.append("${analysis.signalClusterCount} signal strength clusters detected.")

        // Band distribution
        sb.append("\n\nBAND DISTRIBUTION: ")
        sb.append("2.4GHz: ${analysis.hiddenBand24Count}, ")
        sb.append("5GHz: ${analysis.hiddenBand5Count}, ")
        sb.append("6GHz: ${analysis.hiddenBand6Count}. ")
        sb.append("Predominantly ${analysis.predominantBand}.")

        // Channel analysis
        if (analysis.channelConcentration) {
            sb.append("\n\n⚠️ CHANNEL CONCENTRATION: ")
            sb.append("Hidden networks clustered on ${analysis.hiddenChannelDistribution.size} channels. ")
            sb.append("This suggests coordinated deployment.")
        }

        // OUI/Manufacturer analysis
        sb.append("\n\nMANUFACTURER ANALYSIS: ")
        sb.append("${analysis.uniqueOuiCount} unique vendors identified. ")
        if (analysis.sharedOuiCount > 0) {
            sb.append("${analysis.sharedOuiCount} hidden networks share same vendor OUI. ")
        }
        if (analysis.knownSurveillanceOuiCount > 0) {
            sb.append("⚠️ ${analysis.knownSurveillanceOuiCount} networks from KNOWN surveillance equipment vendors. ")
        }

        // Temporal patterns
        sb.append("\n\nTEMPORAL PATTERNS: ")
        sb.append("${analysis.persistentHiddenBssids} persistent (seen multiple scans), ")
        sb.append("${analysis.newHiddenBssidsThisScan} new this scan. ")
        if (analysis.simultaneousAppearance) {
            sb.append("⚠️ Many hidden networks appeared SIMULTANEOUSLY - suggests coordinated activation.")
        }

        // Correlations
        if (analysis.hiddenNearSurveillanceCameras > 0 || analysis.openAndHiddenFromSameOui > 0) {
            sb.append("\n\nCORRELATIONS: ")
            if (analysis.hiddenNearSurveillanceCameras > 0) {
                sb.append("${analysis.hiddenNearSurveillanceCameras} hidden networks at similar signal strength to cameras. ")
            }
            if (analysis.openAndHiddenFromSameOui > 0) {
                sb.append("${analysis.openAndHiddenFromSameOui} vendors have both open AND hidden networks (dual-mode equipment).")
            }
        }
    } else {
        sb.append("High hidden network density can indicate covert surveillance.")
    }

    return sb.toString()
}

/**
 * Build comprehensive list of contributing factors for the detection.
 */
internal fun RfSignalAnalyzer.buildHiddenNetworkContributingFactors(
    snapshot: RfSnapshot,
    hiddenRatio: Float,
    analysis: HiddenNetworkAnalysis?
): List<String> {
    val factors = mutableListOf<String>()

    // Basic counts
    factors.add("${snapshot.wifiNetworkCount} total networks detected")
    factors.add("${snapshot.hiddenNetworkCount} hidden networks (${(hiddenRatio * 100).toInt()}%)")

    if (analysis != null) {
        // Signal characteristics
        factors.add("Hidden avg signal: ${analysis.hiddenAvgSignalStrength}dBm")
        if (analysis.hiddenSignalStrongerThanVisible) {
            factors.add("⚠️ Hidden signals STRONGER than visible networks")
        }
        if (analysis.hiddenSignalVariance < 50f) {
            factors.add("⚠️ Low signal variance (${String.format("%.1f", analysis.hiddenSignalVariance)}) - same hardware likely")
        }
        factors.add("${analysis.signalClusterCount} signal strength clusters")

        // Band info
        factors.add("Band distribution: ${analysis.hiddenBand24Count} on 2.4GHz, ${analysis.hiddenBand5Count} on 5GHz")

        // Channel concentration
        if (analysis.channelConcentration) {
            factors.add("⚠️ Channel concentration detected (${analysis.hiddenChannelDistribution.size} channels)")
        }

        // OUI analysis
        factors.add("${analysis.uniqueOuiCount} unique hardware vendors")
        if (analysis.sharedOuiCount >= 3) {
            factors.add("⚠️ ${analysis.sharedOuiCount} networks share same vendor")
        }
        if (analysis.knownSurveillanceOuiCount > 0) {
            factors.add("⚠️ ${analysis.knownSurveillanceOuiCount} from known surveillance vendors")
        }

        // Temporal
        if (analysis.persistentHiddenBssids > 5) {
            factors.add("${analysis.persistentHiddenBssids} persistent hidden networks")
        }
        if (analysis.simultaneousAppearance) {
            factors.add("⚠️ ${analysis.newHiddenBssidsThisScan} networks appeared simultaneously")
        }

        // Correlations
        if (analysis.hiddenNearSurveillanceCameras >= 3) {
            factors.add("${analysis.hiddenNearSurveillanceCameras} co-located with cameras")
        }
        if (analysis.openAndHiddenFromSameOui > 0) {
            factors.add("${analysis.openAndHiddenFromSameOui} dual-mode vendors detected")
        }
    }

    return factors
}
