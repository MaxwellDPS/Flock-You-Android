package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.service.CellularMonitor
import com.flockyou.service.telephony.isOemTelephonyType
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns CellularMonitor anomalies (and Shannon modem anomalies) into Detections: applies the
 * user's settings (master switch, pattern toggles), the severity gate and the report rate limit.
 *
 * What a stock phone can measure, and therefore what the anomalies mean:
 * - ENCRYPTION_DOWNGRADE: the radio generation dropped from 3G/4G/5G to 2G. The cipher in use
 *   is not readable; the name is historic.
 * - SUSPICIOUS_NETWORK: test / reserved MCC-MNC.
 * - STATIONARY_CELL_CHANGE / CELL_TOWER_CHANGE / UNKNOWN_CELL_FAMILIAR_AREA: a cell this phone
 *   does not trust, reached without moving, faster than possible, or where the area is known.
 * - RAPID_CELL_SWITCHING, SIGNAL_SPIKE (same radio technology only), LAC_TAC_ANOMALY.
 * - NEIGHBOUR_LIST_COLLAPSE, TIMING_ADVANCE_NEAR_ZERO: weak radio hints.
 *
 * Pattern toggles (CellularPattern), see [mapAnomalyToPattern]:
 * - ENCRYPTION_DOWNGRADE       -> AnomalyType.ENCRYPTION_DOWNGRADE
 * - SUSPICIOUS_NETWORK_ID      -> AnomalyType.SUSPICIOUS_NETWORK
 * - UNKNOWN_CELL_TOWER         -> AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA, STATIONARY_CELL_CHANGE,
 *                                 CELL_TOWER_CHANGE
 * - RAPID_CELL_SWITCHING       -> AnomalyType.RAPID_CELL_SWITCHING
 * - SIGNAL_SPIKE               -> AnomalyType.SIGNAL_SPIKE
 * - LAC_TAC_ANOMALY            -> AnomalyType.LAC_TAC_ANOMALY
 * - NEIGHBOUR_LIST_COLLAPSE    -> AnomalyType.NEIGHBOUR_LIST_COLLAPSE (also switches the rule off at the monitor)
 * - TIMING_ADVANCE_NEAR_ZERO   -> AnomalyType.TIMING_ADVANCE_NEAR_ZERO (also switches the rule off at the monitor)
 * - CELL_NEIGHBOURHOOD_ANOMALY -> AnomalyType.NEIGHBOURHOOD_ANOMALY (also switches the rules off at the monitor)
 * - TIMING_ADVANCE_MISMATCH    -> AnomalyType.TIMING_ADVANCE_MISMATCH (also switches the rule off at the monitor)
 * - SDM_*                      -> Shannon modem anomalies ([convertShannonAnomalyToDetection])
 * There is no roaming pattern and no "cell ID change" pattern: Android exposes no roaming
 * signal that separates a fake cell from ordinary roaming, and the former CELL_ID_CHANGE
 * toggle (default off) only served to switch off the stationary / impossible-speed rules.
 *
 * Rate limiting is keyed by DetectionMethod; STATIONARY_CELL_CHANGE, CELL_TOWER_CHANGE and
 * UNKNOWN_CELL_FAMILIAR_AREA share DetectionMethod.CELL_TOWER_CHANGE and so one window.
 * Downgrades to 2G, suspicious network IDs, privileged modem / telephony events and anything
 * more severe than the last report of the same method are never held back
 * (see CellularReportRateLimiter).
 */
@Singleton
class CellularDetectionHandler @Inject constructor(
    private val detectionSettingsRepository: DetectionSettingsRepository
) {

    companion object {
        private const val TAG = "CellularDetectionHandler"

        // IMSI catcher score thresholds - centralized in DetectionConstants.Cellular
        private const val IMSI_CRITICAL_THRESHOLD = DetectionConstants.Cellular.IMSI_CRITICAL_THRESHOLD
        private const val IMSI_HIGH_THRESHOLD = DetectionConstants.Cellular.IMSI_HIGH_THRESHOLD
        private const val IMSI_MEDIUM_THRESHOLD = DetectionConstants.Cellular.IMSI_MEDIUM_THRESHOLD
        private const val IMSI_LOW_THRESHOLD = DetectionConstants.Cellular.IMSI_LOW_THRESHOLD
    }

    /**
     * Per-DetectionMethod rate limit on top of CellularMonitor's own per-type limits.
     * Downgrades, suspicious network IDs, privileged modem events and anything more severe
     * than the last report bypass it; see [CellularReportRateLimiter]. Uses elapsedRealtime.
     */
    internal var rateLimiter = CellularReportRateLimiter()

    /**
     * Evaluate a context, telling a final rejection apart from a rate-limit deferral.
     */
    suspend fun evaluate(
        context: CellularDetectionContext,
        // Test mode passes its own limiter so that test traffic never defers a real detection
        limiter: CellularReportRateLimiter = rateLimiter
    ): CellularEvaluation {
        val settings = detectionSettingsRepository.settings.first()

        // Check if cellular detection is enabled globally
        if (!settings.enableCellularDetection) {
            Log.d(TAG, "Cellular detection disabled globally")
            return CellularEvaluation.Rejected("cellular detection disabled")
        }

        val detectionMethod = mapAnomalyTypeToMethod(context.anomalyType)

        // Check if this detection pattern is enabled.
        // We map from anomaly type directly to pattern rather than going through
        // DetectionMethod, because multiple anomaly types share the same DetectionMethod
        // (e.g., UNKNOWN_CELL_FAMILIAR_AREA and CELL_TOWER_CHANGE both map to
        // CELL_TOWER_CHANGE method).
        // A combined report (several indicators on one cell) passes when the pattern of any
        // contributing indicator is enabled: its primary type alone used to decide, so on the
        // ESSENTIAL preset a four-indicator report whose primary was e.g. rapid switching was
        // rejected whole. The monitor leaves disabled patterns out of the score.
        val patterns = (listOf(context.anomalyType) + context.contributingTypes)
            .mapNotNull { mapAnomalyToPattern(it) }.distinct()
        if (patterns.isNotEmpty() && patterns.none { it in settings.enabledCellularPatterns }) {
            Log.d(TAG, "Detection patterns ${patterns.joinToString { it.name }} for anomaly ${context.anomalyType.name} are disabled, skipping")
            return CellularEvaluation.Rejected("pattern ${patterns.first().name} disabled")
        }

        val thresholds = settings.cellularThresholds

        // Check severity threshold - only HIGH and CRITICAL generate detections by default
        if (context.severity != null && context.severity !in listOf(ThreatLevel.HIGH, ThreatLevel.CRITICAL)) {
            if (context.severity == ThreatLevel.MEDIUM) {
                // Privileged-source anomalies (modem reports, reject causes, ...) have their
                // severity assigned per event in service/telephony/, not derived from the
                // IMSI heuristic score, so MEDIUM there is already a considered verdict.
                // Otherwise only with an IMSI score of at least LOW (30)
                if (!context.anomalyType.isOemTelephonyType && context.imsiCatcherScore < IMSI_LOW_THRESHOLD) {
                    Log.d(TAG, "Anomaly doesn't meet thresholds: ${context.anomalyType}")
                    return CellularEvaluation.Rejected("below IMSI score threshold")
                }
            } else {
                Log.d(TAG, "Anomaly severity too low: ${context.severity}")
                return CellularEvaluation.Rejected("severity ${context.severity} too low")
            }
        }

        // Rate limiting, checked after the final filters so a dropped anomaly never starts
        // a window that would suppress a reportable one.
        if (!limiter.isAllowed(detectionMethod, context.anomalyType, context.severity,
                thresholds.minAnomalyIntervalMs)) {
            Log.d(TAG, "Rate limiting detection ${detectionMethod.name}")
            return CellularEvaluation.Deferred("rate limited")
        }

        // Build the detection
        val detection = buildDetection(context, detectionMethod)
        limiter.record(detectionMethod, detection.threatLevel)

        Log.i(TAG, "Created detection: ${detection.deviceName}, threat=${detection.threatLevel}, " +
            "IMSI score=${context.imsiCatcherScore}%")

        return CellularEvaluation.Reported(detection)
    }

    /**
     * Evaluate a CellularAnomaly; see [CellularEvaluation] for the meaning of each outcome.
     */
    suspend fun evaluateAnomaly(
        anomaly: CellularMonitor.CellularAnomaly,
        limiter: CellularReportRateLimiter = rateLimiter
    ): CellularEvaluation {
        // Build context from anomaly
        val context = CellularDetectionContext(
            anomalyType = anomaly.type,
            mcc = anomaly.mccMnc?.split("-")?.getOrNull(0),
            mnc = anomaly.mccMnc?.split("-")?.getOrNull(1),
            cellId = anomaly.cellId,
            previousCellId = anomaly.previousCellId,
            lac = anomaly.lac,
            tac = anomaly.tac,
            signalStrength = anomaly.signalStrength,
            previousSignalStrength = anomaly.previousSignalStrength,
            networkType = anomaly.networkType,
            previousNetworkType = anomaly.previousNetworkType,
            isRoaming = anomaly.analysis?.isRoaming,
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            timestamp = anomaly.timestamp,
            imsiCatcherScore = if (anomaly.type.isOemTelephonyType) {
                // Keep the displayed score in step with the severity the source assigned.
                com.flockyou.service.telephony.OemTelephonyMonitor.scoreForSeverity(anomaly.severity)
            } else {
                // The monitor's composite score is what its severity was derived from; the
                // local formula is only a fallback for anomalies that carry no analysis.
                selectImsiScore(anomaly) { calculateImsiScoreFromAnomaly(anomaly) }
            },
            contributingFactors = anomaly.contributingFactors,
            confidence = anomaly.confidence,
            severity = anomaly.severity,
            movement = anomaly.analysis?.takeIf { it.movementKnown }?.movementType?.displayName,
            speedKmh = anomaly.analysis?.takeIf { it.movementKnown }?.speedKmh,
            cellTrustScore = anomaly.analysis?.cellTrustScore,
            cellSeenCount = anomaly.analysis?.cellSeenCount,
            generationChain = anomaly.analysis?.encryptionDowngradeChain,
            twoGGuidance = anomaly.twoGGuidance,
            contributingTypes = anomaly.contributingTypes.orEmpty(),
            placeDetails = anomaly.placeDetails
        )

        return evaluate(context, limiter)
    }

    /**
     * Convert a Shannon SDM anomaly to a Detection.
     * Shannon anomalies come from modem-level NAS/RRC signaling and are
     * more definitive than API-based heuristics.
     *
     * Returns null if cellular detection or the corresponding SDM pattern is disabled; there
     * is no rate limit here, so null is always a final verdict.
     */
    suspend fun convertShannonAnomalyToDetection(
        anomaly: com.flockyou.shannon.ShannonAnomaly,
        latitude: Double?,
        longitude: Double?
    ): Detection? {
        val settings = detectionSettingsRepository.settings.first()
        if (!settings.enableCellularDetection) return null

        // Map ShannonAnomalyType to CellularPattern for settings check
        val pattern = when (anomaly.type) {
            com.flockyou.shannon.ShannonAnomalyType.NULL_CIPHER -> CellularPattern.SDM_NULL_CIPHER
            com.flockyou.shannon.ShannonAnomalyType.NULL_INTEGRITY -> CellularPattern.SDM_NULL_CIPHER
            com.flockyou.shannon.ShannonAnomalyType.IMSI_PAGING,
            com.flockyou.shannon.ShannonAnomalyType.DEVICE_IDENTITY_REQUEST -> CellularPattern.SDM_IMSI_PAGING
            com.flockyou.shannon.ShannonAnomalyType.SILENT_SMS -> CellularPattern.SDM_SILENT_SMS
            com.flockyou.shannon.ShannonAnomalyType.FORCED_2G,
            com.flockyou.shannon.ShannonAnomalyType.LEGACY_PRIORITY,
            com.flockyou.shannon.ShannonAnomalyType.NO_RESELECTION_INFO -> CellularPattern.SDM_FORCED_2G
            com.flockyou.shannon.ShannonAnomalyType.AUTH_ANOMALY -> CellularPattern.SDM_AUTH_ANOMALY
        }

        // Check if pattern is enabled
        if (pattern !in settings.enabledCellularPatterns) {
            Log.d(TAG, "SDM pattern ${pattern.name} is disabled, skipping")
            return null
        }

        // Map to DetectionMethod
        val method = when (anomaly.type) {
            com.flockyou.shannon.ShannonAnomalyType.NULL_CIPHER -> DetectionMethod.SDM_NULL_CIPHER_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.NULL_INTEGRITY -> DetectionMethod.SDM_NULL_CIPHER_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.IMSI_PAGING,
            com.flockyou.shannon.ShannonAnomalyType.DEVICE_IDENTITY_REQUEST -> DetectionMethod.SDM_IMSI_PAGING_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.SILENT_SMS -> DetectionMethod.SDM_SILENT_SMS_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.FORCED_2G,
            com.flockyou.shannon.ShannonAnomalyType.LEGACY_PRIORITY,
            com.flockyou.shannon.ShannonAnomalyType.NO_RESELECTION_INFO -> DetectionMethod.SDM_FORCED_2G_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.AUTH_ANOMALY -> DetectionMethod.SDM_AUTHENTICATION_ANOMALY
        }

        // Calculate threat score: SDM detections have inherently high confidence
        val threatScore = when (anomaly.severity) {
            com.flockyou.shannon.ShannonSeverity.CRITICAL -> (95 * anomaly.confidence).toInt()
            com.flockyou.shannon.ShannonSeverity.HIGH -> (85 * anomaly.confidence).toInt()
            com.flockyou.shannon.ShannonSeverity.MEDIUM -> (65 * anomaly.confidence).toInt()
            com.flockyou.shannon.ShannonSeverity.LOW -> (45 * anomaly.confidence).toInt()
        }.coerceIn(0, 100)

        val threatLevel = com.flockyou.data.model.scoreToThreatLevel(threatScore)

        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = anomaly.timestamp,
            protocol = DetectionProtocol.CELLULAR,
            detectionMethod = method,
            deviceType = DeviceType.STINGRAY_IMSI,
            deviceName = "\u26a0\ufe0f SDM: ${anomaly.type.displayName}",
            macAddress = null,
            ssid = null,
            rssi = -50, // Not applicable for modem-level detection
            signalStrength = rssiToSignalStrength(-50),
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            threatScore = threatScore,
            manufacturer = "Shannon Modem SDM",
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = "SDM:${anomaly.type.name}",
            rawData = buildShannonRawData(anomaly),
            isActive = true,
            seenCount = 1,
            lastSeenTimestamp = anomaly.timestamp,
            detectionSource = com.flockyou.data.model.DetectionSource.SHANNON_SDM
        )
    }

    private fun buildDetection(context: CellularDetectionContext, method: DetectionMethod): Detection {
        val anomalyEmoji = getAnomalyEmoji(context.anomalyType)
        val anomalyName = getAnomalyDisplayName(context.anomalyType)
        val deviceName = "$anomalyEmoji $anomalyName"

        val threatLevel = determineThreatLevel(context)
        // Stored score must sort with its threat level
        val threatScore = alignScoreWithThreatLevel(context.imsiCatcherScore, threatLevel)

        // Contributing factors as a JSON list (a factor may contain a comma)
        val matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(context.contributingFactors)

        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = context.timestamp,
            protocol = DetectionProtocol.CELLULAR,
            detectionMethod = method,
            // A cell change / switching / neighbourhood finding below HIGH is an observation
            // (CELLULAR_ANOMALY); at HIGH and for attack-evidence methods it is STINGRAY_IMSI
            deviceType = com.flockyou.detection.ObservationDeviceTypes.cellularType(method, threatLevel),
            deviceName = deviceName,
            macAddress = null,
            ssid = null,
            rssi = context.signalStrength,
            // Cellular dBm scale (-50 excellent .. -110 very weak), not the WiFi/BLE one
            signalStrength = com.flockyou.data.model.cellularDbmToSignalStrength(context.signalStrength),
            latitude = context.latitude,
            longitude = context.longitude,
            threatLevel = threatLevel,
            threatScore = threatScore,
            manufacturer = "Cell: ${context.cellId ?: "Unknown"}",
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = matchedPatterns,
            rawData = buildRawDataString(context),
            isActive = true,
            seenCount = 1,
            lastSeenTimestamp = context.timestamp,
            detectionSource = com.flockyou.data.model.DetectionSource.CELLULAR
        )
    }

    private fun determineThreatLevel(context: CellularDetectionContext): ThreatLevel {
        // Use provided severity if available
        context.severity?.let { return it }

        // FIXED: Severity MUST match the IMSI likelihood score
        // This ensures consistency between what we report and the actual threat level
        return when {
            context.imsiCatcherScore >= IMSI_CRITICAL_THRESHOLD -> ThreatLevel.CRITICAL  // 90-100%
            context.imsiCatcherScore >= IMSI_HIGH_THRESHOLD -> ThreatLevel.HIGH          // 70-89%
            context.imsiCatcherScore >= IMSI_MEDIUM_THRESHOLD -> ThreatLevel.MEDIUM      // 50-69%
            context.imsiCatcherScore >= IMSI_LOW_THRESHOLD -> ThreatLevel.LOW            // 30-49%
            else -> ThreatLevel.INFO                                                      // 0-29%
        }
    }

    /**
     * Map directly from AnomalyType to CellularPattern for settings checks.
     *
     * This is more accurate than going through DetectionMethod because some anomaly types
     * share a DetectionMethod but are controlled by different pattern settings.
     *
     * STATIONARY_CELL_CHANGE and CELL_TOWER_CHANGE (impossible speed) are gated by
     * UNKNOWN_CELL_TOWER, which is on by default and part of every preset. They used to be
     * gated by CELL_ID_CHANGE ("logs all cell tower changes", off by default and absent from
     * ESSENTIAL), which silently switched off the two heuristics that can see a catcher that
     * keeps the phone on 4G/5G.
     */
    internal fun mapAnomalyToPattern(type: CellularMonitor.AnomalyType): CellularPattern? = cellularPatternOf(type)
}

/**
 * The CellularPattern toggle of an anomaly type; null for the privileged-source types. Shared
 * by the handler and by CellularMonitor (which leaves disabled indicators out of its score).
 */
internal fun cellularPatternOf(type: CellularMonitor.AnomalyType): CellularPattern? {
        return when (type) {
            CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> CellularPattern.ENCRYPTION_DOWNGRADE
            CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> CellularPattern.SUSPICIOUS_NETWORK_ID
            CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> CellularPattern.UNKNOWN_CELL_TOWER
            CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> CellularPattern.UNKNOWN_CELL_TOWER
            CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> CellularPattern.RAPID_CELL_SWITCHING
            CellularMonitor.AnomalyType.SIGNAL_SPIKE -> CellularPattern.SIGNAL_SPIKE
            CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> CellularPattern.LAC_TAC_ANOMALY
            CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> CellularPattern.UNKNOWN_CELL_TOWER
            CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE -> CellularPattern.NEIGHBOUR_LIST_COLLAPSE
            CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO -> CellularPattern.TIMING_ADVANCE_NEAR_ZERO
            CellularMonitor.AnomalyType.NEIGHBOURHOOD_ANOMALY -> CellularPattern.CELL_NEIGHBOURHOOD_ANOMALY
            CellularMonitor.AnomalyType.TIMING_ADVANCE_MISMATCH -> CellularPattern.TIMING_ADVANCE_MISMATCH
            // Privileged-source anomalies are switched on/off in OemCellularSettings, at the
            // source, rather than by a CellularPattern toggle.
            CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
            CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
            CellularMonitor.AnomalyType.REGISTRATION_REJECT,
            CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
            CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
            CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> null
        }
}
