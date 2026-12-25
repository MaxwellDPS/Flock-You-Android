package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionMethod
import com.flockyou.service.CellularMonitor
import com.flockyou.service.telephony.isOemTelephonyType

/**
 * Pure mapping and wording helpers of [CellularDetectionHandler]: anomaly type to detection
 * method / base score / label and the raw-data strings. Extracted for file-size management.
 */

internal fun CellularDetectionHandler.buildShannonRawData(anomaly: com.flockyou.shannon.ShannonAnomaly): String {
    return buildString {
        appendLine("Source: Shannon Modem Diagnostic Interface (SDM)")
        appendLine("Anomaly: ${anomaly.type.displayName}")
        appendLine("Severity: ${anomaly.severity.displayName}")
        appendLine("Confidence: ${String.format("%.0f", anomaly.confidence * 100)}%")
        appendLine("Description: ${anomaly.description}")
        if (anomaly.details.isNotEmpty()) {
            appendLine("Details:")
            anomaly.details.forEach { (k, v) -> appendLine("  $k: $v") }
        }
    }
}

internal fun CellularDetectionHandler.buildRawDataString(context: CellularDetectionContext): String {
    return buildString {
        appendLine("Anomaly: ${context.anomalyType.name}")
        appendLine("MCC-MNC: ${context.mcc}-${context.mnc}")
        appendLine("Cell ID: ${context.cellId}")
        context.previousCellId?.let { appendLine("Previous Cell ID: $it") }
        appendLine("Network: ${context.networkType}")
        context.previousNetworkType?.let { appendLine("Previous Network: $it") }
        appendLine("Signal: ${context.signalStrength} dBm")
        context.previousSignalStrength?.let {
            val delta = context.signalStrength - it
            appendLine("Previous Signal: $it dBm (delta: ${if (delta >= 0) "+" else ""}$delta)")
        }
        // Heuristic anomalies know the radio technology only. Privileged modem / telephony
        // events state what they measured in their own contributing factors.
        if (!context.anomalyType.isOemTelephonyType) appendLine("Cipher: not readable by the app")
        appendLine("IMSI Score: ${context.imsiCatcherScore}%")
        context.lac?.let { appendLine("LAC: $it") }
        context.tac?.let { appendLine("TAC: $it") }
        context.isRoaming?.let { appendLine("Roaming: ${if (it) "Yes" else "No"}") }
        context.movement?.let { appendLine("Movement: $it") }
        context.speedKmh?.let { appendLine("Speed: ${String.format("%.1f", it)} km/h") }
        context.cellTrustScore?.let { appendLine("Cell Trust: $it%") }
        context.cellSeenCount?.let { appendLine("Cell Seen Count: $it") }
        context.generationChain?.let {
            if (it.size > 1) appendLine("Generation Chain: ${it.joinToString(" -> ")}")
        }
        context.placeDetails?.let { appendLine(it) }
        if (context.contributingFactors.isNotEmpty()) {
            appendLine("Contributing Factors: ${context.contributingFactors.joinToString(", ")}")
        }
        context.twoGGuidance?.let { appendLine(it) }
    }
}

internal fun CellularDetectionHandler.mapAnomalyTypeToMethod(type: CellularMonitor.AnomalyType): DetectionMethod {
    return when (type) {
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> DetectionMethod.CELL_ENCRYPTION_DOWNGRADE
        CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> DetectionMethod.CELL_SUSPICIOUS_NETWORK
        CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> DetectionMethod.CELL_TOWER_CHANGE
        CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> DetectionMethod.CELL_TOWER_CHANGE
        CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> DetectionMethod.CELL_RAPID_SWITCHING
        CellularMonitor.AnomalyType.SIGNAL_SPIKE -> DetectionMethod.CELL_SIGNAL_ANOMALY
        CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> DetectionMethod.CELL_LAC_TAC_ANOMALY
        CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> DetectionMethod.CELL_TOWER_CHANGE
        CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE -> DetectionMethod.CELL_NEIGHBOUR_COLLAPSE
        CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO -> DetectionMethod.CELL_TIMING_ADVANCE_NEAR_ZERO
        CellularMonitor.AnomalyType.NEIGHBOURHOOD_ANOMALY -> DetectionMethod.CELL_NEIGHBOURHOOD_ANOMALY
        CellularMonitor.AnomalyType.TIMING_ADVANCE_MISMATCH -> DetectionMethod.CELL_TIMING_ADVANCE_MISMATCH
        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER -> DetectionMethod.CELL_MODEM_NULL_CIPHER
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE -> DetectionMethod.CELL_IDENTIFIER_DISCLOSURE
        CellularMonitor.AnomalyType.REGISTRATION_REJECT -> DetectionMethod.CELL_REGISTRATION_REJECT
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY -> DetectionMethod.CELL_BARRING_ANOMALY
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING -> DetectionMethod.CELL_NETWORK_SCAN_FINDING
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> DetectionMethod.CELL_FAKE_EMERGENCY_ALERT
    }
}

/**
 * Get base IMSI score for anomaly type.
 *
 * CALIBRATED BASE SCORES (aligned with CellularMonitor):
 * - Base scores are intentionally LOW for common events that need context
 * - A single cell change while stationary is common (network optimization)
 * - Multiple factors combined increase the total score appropriately
 */
internal fun CellularDetectionHandler.getAnomalyBaseScore(type: CellularMonitor.AnomalyType): Int {
    return when (type) {
        CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> 90     // Test networks = immediate concern
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> 60   // downgrade to 2G
        CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> 25  // Needs multiple factors
        CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> 15     // Very common, needs pattern analysis
        CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> 20       // Needs frequency context
        CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> 20            // Technical anomaly, needs context
        CellularMonitor.AnomalyType.SIGNAL_SPIKE -> 15               // Common near towers, needs context
        CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> 10          // Very common, baseline event
        // Neighbour / timing advance and privileged-source types: base score comes from the
        // enum (see CellularMonitor.AnomalyType)
        CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO,
        CellularMonitor.AnomalyType.NEIGHBOURHOOD_ANOMALY,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_MISMATCH,
        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
        CellularMonitor.AnomalyType.REGISTRATION_REJECT,
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> type.baseScore
    }
}

internal fun CellularDetectionHandler.getAnomalyEmoji(type: CellularMonitor.AnomalyType): String {
    return when (type) {
        CellularMonitor.AnomalyType.SIGNAL_SPIKE -> "📶"
        CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> "🗼"
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> "🔓"
        CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> "⚠️"
        CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> "❓"
        CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> "🔄"
        CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> "📍"
        CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> "🚫"
        CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO,
        CellularMonitor.AnomalyType.NEIGHBOURHOOD_ANOMALY,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_MISMATCH,
        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
        CellularMonitor.AnomalyType.REGISTRATION_REJECT,
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> type.emoji
    }
}

internal fun CellularDetectionHandler.getAnomalyDisplayName(type: CellularMonitor.AnomalyType): String {
    return when (type) {
        CellularMonitor.AnomalyType.SIGNAL_SPIKE -> "Sudden Signal Spike"
        CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> "Cell Tower Change"
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> "Downgraded to 2G (cipher unknown)"
        CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> "Suspicious Network ID"
        CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> "Unknown Cell in Familiar Area"
        CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> "Rapid Cell Switching"
        CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> "Location Area Anomaly"
        CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> "Cell Changed While Stationary"
        CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO,
        CellularMonitor.AnomalyType.NEIGHBOURHOOD_ANOMALY,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_MISMATCH,
        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
        CellularMonitor.AnomalyType.REGISTRATION_REJECT,
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> type.displayName
    }
}

internal fun CellularDetectionHandler.calculateImsiScoreFromAnomaly(anomaly: CellularMonitor.CellularAnomaly): Int {
    var score = getAnomalyBaseScore(anomaly.type)

    // Boost score based on confidence
    when (anomaly.confidence) {
        CellularMonitor.AnomalyConfidence.CRITICAL -> score += 20
        CellularMonitor.AnomalyConfidence.HIGH -> score += 10
        CellularMonitor.AnomalyConfidence.MEDIUM -> score += 5
        CellularMonitor.AnomalyConfidence.LOW -> { /* no boost */ }
    }

    // Boost for multiple contributing factors
    if (anomaly.contributingFactors.size >= 4) score += 15
    else if (anomaly.contributingFactors.size >= 3) score += 10
    else if (anomaly.contributingFactors.size >= 2) score += 5

    return score.coerceIn(0, 100)
}
