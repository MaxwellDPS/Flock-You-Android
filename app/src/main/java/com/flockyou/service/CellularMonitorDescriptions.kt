package com.flockyou.service

import android.content.Context
import android.os.Build
import android.telephony.*
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.CellularMonitor.MovementType
import kotlinx.coroutines.*

// Description and naming helpers of CellularMonitor.

@Suppress("DEPRECATION")
internal fun CellularMonitor.getNetworkGeneration(networkType: Int): Int {
    return when (networkType) {
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN,
        TelephonyManager.NETWORK_TYPE_GSM -> 2
        
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> 3
        
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_IWLAN -> 4
        
        TelephonyManager.NETWORK_TYPE_NR -> 5
        
        else -> 0
    }
}

@Suppress("DEPRECATION")
internal fun CellularMonitor.getNetworkTypeName(networkType: Int): String {
    return when (networkType) {
        TelephonyManager.NETWORK_TYPE_GPRS -> "GPRS (2G)"
        TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE (2G)"
        TelephonyManager.NETWORK_TYPE_CDMA -> "CDMA (2G)"
        TelephonyManager.NETWORK_TYPE_1xRTT -> "1xRTT (2G)"
        TelephonyManager.NETWORK_TYPE_IDEN -> "iDEN (2G)"
        TelephonyManager.NETWORK_TYPE_GSM -> "GSM (2G)"
        TelephonyManager.NETWORK_TYPE_UMTS -> "UMTS (3G)"
        TelephonyManager.NETWORK_TYPE_EVDO_0 -> "EVDO 0 (3G)"
        TelephonyManager.NETWORK_TYPE_EVDO_A -> "EVDO A (3G)"
        TelephonyManager.NETWORK_TYPE_HSDPA -> "HSDPA (3G)"
        TelephonyManager.NETWORK_TYPE_HSUPA -> "HSUPA (3G)"
        TelephonyManager.NETWORK_TYPE_HSPA -> "HSPA (3G)"
        TelephonyManager.NETWORK_TYPE_EVDO_B -> "EVDO B (3G)"
        TelephonyManager.NETWORK_TYPE_EHRPD -> "eHRPD (3G)"
        TelephonyManager.NETWORK_TYPE_HSPAP -> "HSPA+ (3G)"
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "TD-SCDMA (3G)"
        TelephonyManager.NETWORK_TYPE_LTE -> "LTE (4G)"
        TelephonyManager.NETWORK_TYPE_IWLAN -> "IWLAN (4G)"
        TelephonyManager.NETWORK_TYPE_NR -> "NR (5G)"
        else -> "Unknown"
    }
}

/**
 * Get human-readable name for TelephonyDisplayInfo override network type.
 * Used for 5G NSA detection logging.
 */
@Suppress("DEPRECATION") // NR_NSA_MMWAVE is still reported by older Android versions
internal fun CellularMonitor.getOverrideTypeName(overrideType: Int): String {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        when (overrideType) {
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE -> "NONE"
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA -> "LTE_CA"
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "LTE_ADVANCED_PRO"
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA -> "NR_NSA (5G)"
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE -> "NR_NSA_MMWAVE (5G)"
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "NR_ADVANCED (5G)"
            else -> "UNKNOWN($overrideType)"
        }
    } else {
        "N/A (API < 30)"
    }
}

/**
 * Build a rich, actionable description for the user.
 * This replaces generic messages like "Multiple suspicious indicators detected"
 * with specific, contextual information about what was detected and why it matters.
 */
internal fun CellularMonitor.buildRichDescription(
    type: AnomalyType,
    analysis: CellularAnomalyAnalysis?,
    contributingFactors: List<String>,
    imsiScore: Int
): String {
    val sb = StringBuilder()

    // Start with the user-friendly explanation of this anomaly type
    sb.append(type.userFriendlyExplanation)
    sb.append("\n\n")

    // Add assessment based on IMSI score
    val assessmentLabel = when {
        imsiScore >= 90 -> "CRITICAL THREAT"
        imsiScore >= 70 -> "HIGH THREAT"
        imsiScore >= 50 -> "MODERATE CONCERN"
        imsiScore >= 30 -> "LOW CONCERN"
        else -> "INFORMATIONAL"
    }
    sb.append("Assessment: $assessmentLabel (${imsiScore}% IMSI catcher likelihood)\n\n")

    // List specific contributing factors
    if (contributingFactors.isNotEmpty()) {
        sb.append("Why this was flagged:\n")
        contributingFactors.take(5).forEach { factor ->
            sb.append("  - $factor\n")
        }
        sb.append("\n")
    }

    // Add movement context if available
    analysis?.let { a ->
        if (a.movementType == MovementType.STATIONARY) {
            sb.append("Context: You appear to be stationary. ")
            if (a.cellTrustScore >= 60) {
                sb.append("The cell you switched to is one you've seen before, which reduces suspicion.\n")
            } else {
                sb.append("Switching to an unfamiliar cell while not moving is more suspicious than while traveling.\n")
            }
        } else if (a.movementType == MovementType.VEHICLE || a.movementType == MovementType.HIGH_SPEED_VEHICLE) {
            sb.append("Context: You appear to be traveling (${String.format("%.0f", a.speedKmh)} km/h). Cell changes while moving are normal.\n")
        }

        if (a.impossibleSpeed) {
            sb.append("\nWARNING: The calculated movement speed (${String.format("%.0f", a.speedKmh)} km/h) is physically impossible. This could indicate location spoofing or a mobile IMSI catcher.\n")
        }
    }

    // Add recommendations based on threat level
    sb.append("\n")
    sb.append(getRecommendationsForScore(imsiScore))

    return sb.toString()
}

/**
 * Get specific recommendations based on the IMSI score.
 */
private fun CellularMonitor.getRecommendationsForScore(imsiScore: Int): String {
    return when {
        imsiScore >= 90 -> """
            |IMMEDIATE ACTIONS RECOMMENDED:
            |  1. Enable airplane mode to disconnect from cellular network
            |  2. Use only WiFi with a VPN for communications
            |  3. Leave the area if possible
            |  4. Do NOT make phone calls or send SMS - use encrypted apps only
            |  5. Report this detection to local authorities if you believe you're being targeted
        """.trimMargin()

        imsiScore >= 70 -> """
            |HIGH THREAT - TAKE PRECAUTIONS:
            |  1. Avoid making sensitive phone calls or sending SMS
            |  2. Use end-to-end encrypted messaging apps (Signal, WhatsApp)
            |  3. Consider enabling airplane mode if you need to discuss sensitive topics
            |  4. Note your location for future reference
            |  5. Monitor for additional anomalies in this area
        """.trimMargin()

        imsiScore >= 50 -> """
            |MODERATE CONCERN - MONITOR SITUATION:
            |  1. Be cautious with sensitive communications
            |  2. Prefer encrypted messaging apps over SMS
            |  3. The detection could be a false positive, but stay alert
            |  4. If you see more anomalies, the threat level increases
        """.trimMargin()

        imsiScore >= 30 -> """
            |LOW CONCERN - STAY AWARE:
            |  1. This is likely normal network behavior
            |  2. Continue monitoring - patterns matter more than single events
            |  3. No immediate action required
        """.trimMargin()

        else -> """
            |INFORMATIONAL - NO ACTION NEEDED:
            |  1. This event was logged for pattern analysis
            |  2. By itself, this is not concerning
            |  3. Multiple similar events would warrant investigation
        """.trimMargin()
    }
}

/**
 * Build enriched technical details string from analysis
 */
internal fun CellularMonitor.buildCellularTechnicalDetails(
    analysis: CellularAnomalyAnalysis,
    current: CellSnapshot,
    previous: CellSnapshot?
): String {
    val parts = mutableListOf<String>()

    // IMSI Catcher likelihood
    parts.add("IMSI Catcher Likelihood: ${analysis.imsiCatcherScore}%")

    // Encryption details
    parts.add("Encryption: ${analysis.currentEncryption.displayName}")
    if (analysis.encryptionDowngraded && analysis.previousEncryption != null) {
        parts.add("Downgrade: ${analysis.previousEncryption.displayName} → ${analysis.currentEncryption.displayName}")
    }
    analysis.vulnerabilityNote?.let { parts.add("⚠️ $it") }

    // Movement analysis
    if (analysis.distanceMeters > 0) {
        parts.add("Movement: ${String.format("%.1f", analysis.distanceMeters)}m at ${String.format("%.1f", analysis.speedKmh)} km/h (${analysis.movementType.displayName})")
    }
    if (analysis.impossibleSpeed) {
        parts.add("⚠️ IMPOSSIBLE SPEED - potential location spoofing or IMSI catcher mobility")
    }

    // Cell trust
    parts.add("Cell Trust: ${analysis.cellTrustScore}% (seen ${analysis.cellSeenCount} times)")
    if (analysis.cellAgeSeconds > 0) {
        val ageMinutes = analysis.cellAgeSeconds / 60
        parts.add("Cell age: ${ageMinutes}min in database")
    }

    // Network context
    analysis.networkGenerationChange?.let { parts.add("Network change: $it") }
    if (analysis.lacTacChanged) parts.add("⚠️ LAC/TAC changed without cell change")
    if (analysis.operatorChanged) parts.add("⚠️ Operator changed")
    if (analysis.isRoaming) parts.add("Currently roaming")

    // Signal
    parts.add("Signal: ${analysis.currentSignalDbm} dBm (${analysis.signalQuality})")
    if (analysis.signalSpikeDetected) {
        parts.add("⚠️ Signal spiked +${analysis.signalDeltaDbm} dBm")
    }

    // Downgrade chain
    if (analysis.encryptionDowngradeChain.size > 1) {
        parts.add("Recent network chain: ${analysis.encryptionDowngradeChain.joinToString(" → ")}")
    }

    return parts.joinToString("\n")
}

/**
 * Build contributing factors list from analysis
 */
internal fun CellularMonitor.buildCellularContributingFactors(
    analysis: CellularAnomalyAnalysis
): List<String> {
    val factors = mutableListOf<String>()

    if (analysis.encryptionDowngraded) {
        factors.add("Encryption downgraded to ${analysis.currentEncryption.displayName}")
    }

    if (analysis.downgradeWithSignalSpike) {
        factors.add("Downgrade coincided with signal spike (+${analysis.signalDeltaDbm} dBm)")
    }

    if (analysis.downgradeWithNewTower) {
        factors.add("Downgrade to unknown/untrusted cell tower")
    }

    if (analysis.impossibleSpeed) {
        factors.add("Impossible movement speed (${String.format("%.0f", analysis.speedKmh)} km/h)")
    }

    if (analysis.movementType == MovementType.STATIONARY && analysis.cellTrustScore < 30) {
        factors.add("Cell changed while stationary to untrusted tower")
    }

    if (analysis.cellTrustScore < 20) {
        factors.add("Very low cell trust score (${analysis.cellTrustScore}%)")
    }

    if (!analysis.isInFamiliarArea && analysis.nearbyTrustedCells == 0) {
        factors.add("In unfamiliar area with no trusted cells nearby")
    }

    if (analysis.lacTacChanged) {
        factors.add("Location area code changed without cell change (unusual)")
    }

    if (analysis.operatorChanged) {
        factors.add("Carrier/operator changed unexpectedly")
    }

    if (analysis.signalSpikeDetected) {
        factors.add("Sudden signal spike detected")
    }

    analysis.vulnerabilityNote?.let {
        factors.add("Vulnerability: $it")
    }

    // IMSI catcher chain detection
    val chain = analysis.encryptionDowngradeChain
    if (chain.size >= 3 && chain.last() == "2G") {
        factors.add("Progressive downgrade pattern detected: ${chain.joinToString(" → ")}")
    }

    if (analysis.imsiCatcherScore >= 70) {
        factors.add("HIGH IMSI catcher signature score: ${analysis.imsiCatcherScore}%")
    } else if (analysis.imsiCatcherScore >= 50) {
        factors.add("Moderate IMSI catcher signature score: ${analysis.imsiCatcherScore}%")
    }

    return factors
}
