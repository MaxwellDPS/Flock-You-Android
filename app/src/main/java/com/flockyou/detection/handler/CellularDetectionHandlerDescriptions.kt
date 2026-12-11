package com.flockyou.detection.handler

import com.flockyou.data.CellularPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.service.CellularMonitor

/**
 * Pure mapping and wording helpers of [CellularDetectionHandler]: anomaly type to detection
 * method / pattern / base score / label, signal and trust wording, raw-data strings and the
 * recommendation text. Extracted for file-size management.
 */

/**
 * Get a user-friendly explanation of the anomaly type.
 */
internal fun CellularDetectionHandler.getAnomalyExplanation(type: CellularMonitor.AnomalyType): String {
    return when (type) {
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE ->
            "Your phone was forced to use an older, weaker network (like 2G) that has " +
            "known encryption vulnerabilities. IMSI catchers often force this downgrade " +
            "to intercept communications that would otherwise be encrypted."

        CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK ->
            "Your phone connected to a network using test or invalid identifiers. " +
            "Legitimate cell networks never use these codes. This is a strong indicator " +
            "of surveillance equipment or a misconfigured test system."

        CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE ->
            "Your phone switched to a different cell tower even though you weren't moving. " +
            "Single occurrences are often normal (network load balancing), but repeated " +
            "changes or changes to unfamiliar towers warrant attention."

        CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING ->
            "Your phone is switching between cell towers more frequently than normal. " +
            "This can indicate competing signals from surveillance equipment trying to " +
            "capture your connection."

        CellularMonitor.AnomalyType.SIGNAL_SPIKE ->
            "Your phone's signal strength jumped unusually high. IMSI catchers broadcast " +
            "strong signals to attract nearby phones. However, this can also occur near " +
            "legitimate towers or with antenna alignment."

        CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA ->
            "A cell tower appeared in an area where you've been before, but this specific " +
            "tower has never been seen. This could indicate a new legitimate tower or " +
            "a temporary surveillance device."

        CellularMonitor.AnomalyType.LAC_TAC_ANOMALY ->
            "The cell tower's location area code changed without actually changing towers. " +
            "This is technically unusual and can indicate network manipulation."

        CellularMonitor.AnomalyType.CELL_TOWER_CHANGE ->
            "Your phone switched to a different cell tower. This is usually normal during " +
            "movement, but can be suspicious when combined with other indicators."

        CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE ->
            "Your phone normally reports several neighbouring cells, but for a while it has " +
            "reported none although the cell it is using is strong. Fake cell towers often " +
            "announce no neighbours so that phones stay camped on them. On its own this is a " +
            "weak sign: phones may also stop measuring neighbours right next to a real " +
            "tower, and indoor systems can have none."

        CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO ->
            "The 4G cell your phone is using is strong, reports a timing advance near zero " +
            "(the cell is within roughly 150 metres) and is not a cell this phone has come " +
            "to trust. That fits a portable cell placed close by. On its own this is a weak " +
            "sign: it can be normal indoors or with a small cell nearby."

        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
        CellularMonitor.AnomalyType.REGISTRATION_REJECT,
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT ->
            type.userFriendlyExplanation
    }
}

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
        appendLine("Encryption: ${context.encryptionType.displayName}")
        appendLine("IMSI Score: ${context.imsiCatcherScore}%")
        context.lac?.let { appendLine("LAC: $it") }
        context.tac?.let { appendLine("TAC: $it") }
        appendLine("Roaming: ${if (context.isRoaming) "Yes" else "No"}")
        context.movementType?.let { appendLine("Movement: ${it.displayName}") }
        context.speedKmh?.let { appendLine("Speed: ${String.format("%.1f", it)} km/h") }
        context.cellTrustScore?.let { appendLine("Cell Trust: $it%") }
        context.cellSeenCount?.let { appendLine("Cell Seen Count: $it") }
        context.encryptionDowngradeChain?.let {
            if (it.size > 1) appendLine("Downgrade Chain: ${it.joinToString(" -> ")}")
        }
        if (context.contributingFactors.isNotEmpty()) {
            appendLine("Contributing Factors: ${context.contributingFactors.joinToString(", ")}")
        }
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
        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER -> DetectionMethod.CELL_MODEM_NULL_CIPHER
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE -> DetectionMethod.CELL_IDENTIFIER_DISCLOSURE
        CellularMonitor.AnomalyType.REGISTRATION_REJECT -> DetectionMethod.CELL_REGISTRATION_REJECT
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY -> DetectionMethod.CELL_BARRING_ANOMALY
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING -> DetectionMethod.CELL_NETWORK_SCAN_FINDING
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> DetectionMethod.CELL_FAKE_EMERGENCY_ALERT
    }
}

/**
 * Map from DetectionMethod to CellularPattern for legacy compatibility.
 * Prefer [mapAnomalyToPattern] for anomaly-to-pattern mapping, as it handles
 * the many-to-one relationship between anomaly types and detection methods correctly.
 */
internal fun CellularDetectionHandler.mapMethodToPattern(method: DetectionMethod): CellularPattern? {
    return when (method) {
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE -> CellularPattern.ENCRYPTION_DOWNGRADE
        DetectionMethod.CELL_SUSPICIOUS_NETWORK -> CellularPattern.SUSPICIOUS_NETWORK_ID
        DetectionMethod.CELL_TOWER_CHANGE -> CellularPattern.CELL_ID_CHANGE
        DetectionMethod.CELL_RAPID_SWITCHING -> CellularPattern.RAPID_CELL_SWITCHING
        DetectionMethod.CELL_SIGNAL_ANOMALY -> CellularPattern.SIGNAL_SPIKE
        DetectionMethod.CELL_LAC_TAC_ANOMALY -> CellularPattern.LAC_TAC_ANOMALY
        DetectionMethod.CELL_NEIGHBOUR_COLLAPSE -> CellularPattern.NEIGHBOUR_LIST_COLLAPSE
        DetectionMethod.CELL_TIMING_ADVANCE_NEAR_ZERO -> CellularPattern.TIMING_ADVANCE_NEAR_ZERO
        else -> null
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
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> 60   // 2G downgrade is concerning, but needs context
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
        CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> "Encryption Downgrade"
        CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> "Suspicious Network ID"
        CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> "Unknown Cell in Familiar Area"
        CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> "Rapid Cell Switching"
        CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> "Location Area Anomaly"
        CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> "Cell Changed While Stationary"
        CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE,
        CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO,
        CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
        CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
        CellularMonitor.AnomalyType.REGISTRATION_REJECT,
        CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
        CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
        CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> type.displayName
    }
}

internal fun CellularDetectionHandler.mapNetworkTypeToEncryption(networkType: String): EncryptionType {
    return when {
        networkType.contains("5G", ignoreCase = true) ||
        networkType.contains("NR", ignoreCase = true) -> EncryptionType.STRONG_5G_LTE
        networkType.contains("4G", ignoreCase = true) ||
        networkType.contains("LTE", ignoreCase = true) -> EncryptionType.STRONG_5G_LTE
        networkType.contains("3G", ignoreCase = true) ||
        networkType.contains("UMTS", ignoreCase = true) ||
        networkType.contains("HSPA", ignoreCase = true) -> EncryptionType.MODERATE_3G
        networkType.contains("2G", ignoreCase = true) ||
        networkType.contains("GSM", ignoreCase = true) ||
        networkType.contains("EDGE", ignoreCase = true) ||
        networkType.contains("GPRS", ignoreCase = true) -> EncryptionType.WEAK_2G
        else -> EncryptionType.UNKNOWN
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

internal fun CellularDetectionHandler.getSignalQuality(signalDbm: Int): String {
    return when {
        signalDbm >= -70 -> "Excellent"
        signalDbm >= -85 -> "Good"
        signalDbm >= -100 -> "Fair"
        signalDbm >= -110 -> "Poor"
        else -> "Very Poor"
    }
}

internal fun CellularDetectionHandler.getTrustStatus(trustScore: Int): String {
    return when {
        trustScore >= 80 -> "Trusted (frequently seen)"
        trustScore >= 60 -> "Known (seen before)"
        trustScore >= 30 -> "Unfamiliar (rarely seen)"
        else -> "Unknown (never seen before)"
    }
}

internal fun CellularDetectionHandler.getEncryptionVulnerability(encryption: EncryptionType): String {
    return when (encryption) {
        EncryptionType.NONE -> "No encryption - all communications in plaintext"
        EncryptionType.WEAK_2G -> "A5/1 cipher can be cracked in real-time with commodity hardware"
        EncryptionType.MODERATE_3G -> "KASUMI cipher has known weaknesses but requires significant resources"
        EncryptionType.STRONG_5G_LTE -> "AES-256 encryption - considered secure"
        EncryptionType.UNKNOWN -> "Unknown encryption status"
    }
}

internal fun CellularDetectionHandler.getImsiAssessment(score: Int): String {
    return when {
        score >= 90 -> "CRITICAL - Strong indicators of active IMSI catcher/cell site simulator. Immediate action recommended."
        score >= 70 -> "HIGH - Multiple confirmed surveillance indicators. Exercise caution with communications."
        score >= 50 -> "MEDIUM - Likely surveillance equipment detected. Monitor for additional indicators."
        score >= 30 -> "LOW - Possible surveillance activity. Continue monitoring but no immediate action needed."
        else -> "INFO - Normal cellular behavior with minor anomalies. No action required."
    }
}

internal fun CellularDetectionHandler.getRecommendations(context: CellularDetectionContext): String {
    return buildString {
        when {
            context.imsiCatcherScore >= 90 -> {
                appendLine("*** CRITICAL THREAT - IMMEDIATE ACTIONS REQUIRED ***")
                appendLine()
                appendLine("STEP 1 - DISCONNECT NOW:")
                appendLine("   - Enable airplane mode IMMEDIATELY")
                appendLine("   - This breaks connection to the suspected IMSI catcher")
                appendLine()
                appendLine("STEP 2 - PROTECT YOUR COMMUNICATIONS:")
                appendLine("   - DO NOT make phone calls (can be intercepted)")
                appendLine("   - DO NOT send SMS (can be intercepted)")
                appendLine("   - If you must communicate, use WiFi + VPN + Signal/WhatsApp")
                appendLine()
                appendLine("STEP 3 - MOVE TO SAFETY:")
                appendLine("   - Leave the immediate area if possible")
                appendLine("   - Move at least 500 meters away")
                appendLine("   - Briefly enable cellular to check if anomaly persists")
                appendLine()
                appendLine("STEP 4 - DOCUMENT EVERYTHING:")
                appendLine("   - Screenshot this detection")
                appendLine("   - Note: time, exact location, what you were doing")
                appendLine("   - This could be evidence for legal action or FOIA")
                appendLine()
                appendLine("STEP 5 - VERIFY THE THREAT:")
                appendLine("   - Check cell ID on cellmapper.net or opencellid.org")
                appendLine("   - Samsung users: dial *#0011# for service mode")
                appendLine("   - If cell doesn't exist in databases, highly likely fake")
                appendLine()
                appendLine("STEP 6 - CONSIDER REPORTING:")
                appendLine("   - Contact EFF (eff.org) or ACLU if you believe you're targeted")
                appendLine("   - File FOIA request with local police for StingRay records")
                appendLine("   - Document pattern if this happens repeatedly")
            }
            context.imsiCatcherScore >= 70 -> {
                appendLine("*** HIGH THREAT - TAKE PROTECTIVE ACTION ***")
                appendLine()
                appendLine("IMMEDIATE PRECAUTIONS:")
                appendLine("   - Avoid making sensitive phone calls")
                appendLine("   - Do not send SMS with sensitive content")
                appendLine("   - Use Signal, WhatsApp, or other E2E encrypted apps")
                appendLine()
                appendLine("VERIFICATION STEPS:")
                appendLine("   - Check if cell ID exists: cellmapper.net, opencellid.org")
                appendLine("   - Samsung: *#0011# shows network details")
                appendLine("   - Note LAC value - if 1-10, very suspicious")
                appendLine()
                appendLine("IF ENCRYPTION DOWNGRADE DETECTED:")
                appendLine("   - Your phone may have been forced to 2G")
                appendLine("   - Voice calls on 2G can be intercepted in real-time")
                appendLine("   - Consider airplane mode for any sensitive discussions")
                appendLine()
                appendLine("CONTEXT CHECK:")
                appendLine("   - Are you near: protest, government building, airport, prison?")
                appendLine("   - These locations commonly have IMSI catcher deployment")
                appendLine()
                appendLine("DOCUMENTATION:")
                appendLine("   - Save this detection for your records")
                appendLine("   - If pattern repeats, you may be specifically targeted")
            }
            context.imsiCatcherScore >= 50 -> {
                appendLine("*** MODERATE CONCERN - HEIGHTENED AWARENESS ***")
                appendLine()
                appendLine("CURRENT SITUATION:")
                appendLine("   - Multiple indicators suggest possible surveillance")
                appendLine("   - Could still be a false positive from network issues")
                appendLine("   - Worth monitoring but not emergency")
                appendLine()
                appendLine("RECOMMENDED ACTIONS:")
                appendLine("   - Prefer encrypted messaging (Signal, WhatsApp) over SMS")
                appendLine("   - Be mindful of sensitive phone conversations")
                appendLine("   - Note your location in case pattern develops")
                appendLine()
                appendLine("VERIFICATION:")
                appendLine("   - Check cell ID in cellmapper.net database")
                appendLine("   - If cell doesn't appear, suspicion increases")
                appendLine("   - If cell appears with correct location, likely false positive")
                appendLine()
                appendLine("WATCH FOR:")
                appendLine("   - Additional anomalies in same area = threat increases")
                appendLine("   - Same anomaly in different areas = possible targeted surveillance")
                appendLine("   - Anomaly only at specific times/events = pattern worth noting")
            }
            context.imsiCatcherScore >= 30 -> {
                appendLine("*** LOW CONCERN - MONITOR SITUATION ***")
                appendLine()
                appendLine("ASSESSMENT:")
                appendLine("   - This is likely normal network behavior")
                appendLine("   - Cell networks frequently optimize and hand off")
                appendLine("   - Single events are usually not concerning")
                appendLine()
                appendLine("WHAT TO WATCH FOR:")
                appendLine("   - Repeated similar events = more concerning")
                appendLine("   - Events combined with encryption downgrade = concerning")
                appendLine("   - Pattern tied to specific locations/times = investigate")
                appendLine()
                appendLine("NO IMMEDIATE ACTION REQUIRED")
                appendLine("   - Continue using your phone normally")
                appendLine("   - The app is logging this for pattern analysis")
                appendLine("   - You'll be alerted if threat level increases")
            }
            else -> {
                appendLine("*** INFORMATIONAL - NORMAL BEHAVIOR ***")
                appendLine()
                appendLine("This event was logged but is not concerning:")
                appendLine("   - Minor network event that is common")
                appendLine("   - By itself, this indicates nothing suspicious")
                appendLine("   - Recorded for pattern analysis only")
                appendLine()
                appendLine("Your phone is operating normally.")
                appendLine("No action needed.")
            }
        }
    }
}
