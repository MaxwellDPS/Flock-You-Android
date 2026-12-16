package com.flockyou.monitoring

import android.location.GnssClock
import android.location.GnssStatus
import android.os.Build
import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.CN0_UNIFORMITY_WARNING_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.DEFAULT_ANOMALY_COOLDOWN_MS
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.EXCELLENT_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.HISTORY_SIZE
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.JAMMING_MAX_SATELLITES_FOR_DETECTION
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.JAMMING_MIN_SATELLITE_LOSS
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MAX_VALID_CN0_DBH
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SPOOFING_ELEVATION_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.STRONG_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.GnssSatelliteMonitor.ConfirmationState
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.DriftTrend
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEventType
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Anomaly detection of GnssSatelliteMonitor: spoofing/jamming analysis, C/N0 baseline, clock drift and anomaly reporting.

/**
 * Check if an anomaly should be reported based on confirmation requirements.
 *
 * Critical confidence needs fewer detections ([CRITICAL_CONFIRMATION_COUNT]) but no longer
 * bypasses confirmation: spoofing and jamming are only ever reported at CRITICAL
 * confidence, so a bypass meant one transient GnssStatus frame raised an immediate
 * CRITICAL alert and the documented confirmation period never applied to them.
 * Returns true if the anomaly is confirmed and should be reported.
 */
private fun GnssSatelliteMonitor.shouldReportAnomaly(type: GnssAnomalyType, confidence: AnomalyConfidence): Boolean {
    val now = System.currentTimeMillis()
    val (configuredCount, windowMs) = ANOMALY_CONFIRMATION_REQUIREMENTS[type] ?: Pair(2, 30_000L)
    val requiredCount = if (confidence == AnomalyConfidence.CRITICAL) {
        minOf(configuredCount, CRITICAL_CONFIRMATION_COUNT)
    } else {
        configuredCount
    }
    val currentState = pendingConfirmations[type]

    if (currentState == null || (now - currentState.firstDetectionTime) > windowMs) {
        // Start new confirmation window
        pendingConfirmations[type] = ConfirmationState(
            firstDetectionTime = now,
            detectionCount = 1,
            requiredCount = requiredCount,
            windowMs = windowMs
        )
        Log.d(TAG, "Started confirmation window for $type: 1/$requiredCount")
        return false  // Don't report yet - first detection
    }

    // Increment count within existing window
    val newCount = currentState.detectionCount + 1
    pendingConfirmations[type] = currentState.copy(detectionCount = newCount)
    Log.d(TAG, "Confirmation for $type: $newCount/$requiredCount")

    if (newCount >= requiredCount) {
        // Confirmed! Clear state and allow report
        pendingConfirmations.remove(type)
        Log.i(TAG, "Anomaly $type CONFIRMED after $newCount detections")
        return true
    }

    return false  // Not yet confirmed
}

internal fun GnssSatelliteMonitor.analyzeSpoofingRisk(satellites: List<SatelliteInfo>, avgCn0: Double): SpoofingRiskLevel {
    if (satellites.isEmpty()) return SpoofingRiskLevel.UNKNOWN

    var riskFactors = 0

    // Check 1: Too uniform C/N0 values (spoofing signature)
    val cn0Values = satellites.map { it.cn0DbHz.toDouble() }
    val cn0Variance = calculateVariance(cn0Values)
    if (cn0Variance < SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD && satellites.size >= minSatellitesForFix) {
        riskFactors += 2
    }

    // Check 2: Abnormally high C/N0 values
    val highCn0Count = satellites.count { it.cn0DbHz > MAX_VALID_CN0_DBH }
    if (highCn0Count > 0) riskFactors++

    // Check 3: Low elevation satellites with high signal strength
    // Elevation is only meaningful once the receiver has almanac/ephemeris for the
    // satellite; before that it is reported as 0 degrees.
    val suspiciousElevation = satellites.count {
        (it.hasEphemeris || it.hasAlmanac) &&
            it.elevationDegrees < SPOOFING_ELEVATION_THRESHOLD && it.cn0DbHz > 40
    }
    if (suspiciousElevation > 2) riskFactors += 2

    // Check 4: All satellites from single constellation (unusual)
    val constellations = satellites.map { it.constellation }.distinct()
    if (constellations.size == 1 && satellites.size >= 6) riskFactors++

    // Check 5: No satellites have ephemeris (unusual for a good fix)
    val withEphemeris = satellites.count { it.hasEphemeris }
    if (withEphemeris == 0 && satellites.size >= minSatellitesForFix) riskFactors++

    return when {
        riskFactors >= 5 -> SpoofingRiskLevel.CRITICAL
        riskFactors >= 4 -> SpoofingRiskLevel.HIGH
        riskFactors >= 3 -> SpoofingRiskLevel.MEDIUM
        riskFactors >= 1 -> SpoofingRiskLevel.LOW
        else -> SpoofingRiskLevel.NONE
    }
}

/**
 * Analyze for GNSS jamming indicators.
 *
 * TRUE jamming characteristics:
 * 1. Satellite count drops DRAMATICALLY (not just slightly)
 * 2. Signal strength degrades across ALL satellites simultaneously
 * 3. Loss of position fix
 * 4. Cannot have 30+ satellites and claim jamming - that's impossible
 *
 * FALSE POSITIVE indicators (do NOT flag as jamming):
 * - Many satellites visible (30+) with good signals
 * - Good position fix maintained
 * - Only one constellation affected (likely just bad geometry)
 * - Minor signal fluctuations
 */
internal fun GnssSatelliteMonitor.analyzeJamming(satellites: List<SatelliteInfo>, avgCn0: Double): Boolean {
    // Thread-safe access to history
    val cn0HistorySnapshot = synchronized(cn0History) { cn0History.toList() }
    val satCountHistorySnapshot = synchronized(satelliteCountHistory) { satelliteCountHistory.toList() }

    if (cn0HistorySnapshot.size < 5) return false

    // CRITICAL CHECK: Cannot claim jamming if we have many satellites
    // True jamming would prevent satellite acquisition entirely
    val currentSatelliteCount = satellites.size
    val satellitesUsedInFix = satellites.count { it.usedInFix }

    if (currentSatelliteCount > JAMMING_MAX_SATELLITES_FOR_DETECTION) {
        // Having 8+ visible satellites is incompatible with jamming
        return false
    }

    if (satellitesUsedInFix >= minSatellitesForFix) {
        // If we can maintain a fix, we're not being jammed
        return false
    }

    // Check for sudden SIGNIFICANT drop in signal strength (not minor fluctuation)
    // Safe bounds checking before accessing history
    val recentCn0 = cn0HistorySnapshot.takeLast(3)
    if (recentCn0.isEmpty()) return false
    val recentAvg = recentCn0.average()

    val previousList = if (cn0HistorySnapshot.size > 3) {
        cn0HistorySnapshot.dropLast(3).takeLast(5)
    } else {
        emptyList()
    }

    if (previousList.isEmpty()) return false
    val previousAvg = previousList.average()

    val signalDropDb = previousAvg - recentAvg
    val hasSignificantSignalDrop = signalDropDb > jammingMinSignalDropDb

    // Check for sudden DRAMATIC loss of satellites (not just a few)
    var hasDramaticSatelliteLoss = false
    if (satCountHistorySnapshot.size >= 8) {
        val recentCount = satCountHistorySnapshot.takeLast(3).average()
        val previousCountList = if (satCountHistorySnapshot.size > 3) {
            satCountHistorySnapshot.dropLast(3).takeLast(5)
        } else {
            emptyList()
        }

        if (previousCountList.isNotEmpty()) {
            val previousCount = previousCountList.average()
            val satelliteLoss = previousCount - recentCount

            // Must lose at least JAMMING_MIN_SATELLITE_LOSS satellites
            hasDramaticSatelliteLoss = satelliteLoss >= JAMMING_MIN_SATELLITE_LOSS &&
                recentCount < minSatellitesForFix
        }
    }

    // Check if signal drop affects ALL constellations (true jamming)
    // vs. just one constellation (likely obstruction or geometry)
    val constellationSignals = satellites.groupBy { it.constellation }
        .mapValues { it.value.map { sat -> sat.cn0DbHz.toDouble() }.average() }

    // All constellations below 25 dB-Hz. Vacuously true when nothing is tracked at all:
    // total signal loss is the strongest form of this indicator (the other indicators
    // still have to agree, so an empty sky at startup does not qualify on its own).
    val allConstellationsWeakSignal = constellationSignals.values.all { it < 25.0 }

    // Only report jamming if we have MULTIPLE strong indicators
    val jammingIndicatorCount = listOf(
        hasSignificantSignalDrop,
        hasDramaticSatelliteLoss,
        allConstellationsWeakSignal,
        currentSatelliteCount < minSatellitesForFix
    ).count { it }

    // Need at least 3 indicators for jamming determination
    return jammingIndicatorCount >= 3
}

internal fun GnssSatelliteMonitor.runAnomalyDetection(satellites: List<SatelliteInfo>, status: GnssEnvironmentStatus) {
    // Build comprehensive enriched analysis
    val analysis = buildGnssAnalysis(satellites, status)

    // Spoofing detection with enriched analysis
    // IMPORTANT: Do not report spoofing if indoor attenuation is detected
    // Indoor environments cause uniform low signals which can look like spoofing,
    // but real spoofing has uniform NORMAL/HIGH signals
    val canReportSpoofing = !analysis.isLikelyIndoorSignalLoss

    if (canReportSpoofing && (status.spoofingRiskLevel == SpoofingRiskLevel.CRITICAL ||
        analysis.spoofingLikelihood >= 80)) {

        val enrichedFactors = buildGnssContributingFactors(analysis)

        val confidence = when {
            analysis.spoofingLikelihood >= 80 -> AnomalyConfidence.CRITICAL
            status.spoofingRiskLevel == SpoofingRiskLevel.CRITICAL -> AnomalyConfidence.CRITICAL
            analysis.spoofingLikelihood >= 60 -> AnomalyConfidence.HIGH
            status.spoofingRiskLevel == SpoofingRiskLevel.HIGH -> AnomalyConfidence.HIGH
            analysis.spoofingLikelihood >= 40 -> AnomalyConfidence.MEDIUM
            else -> AnomalyConfidence.LOW
        }

        reportAnomaly(
            type = GnssAnomalyType.SPOOFING_DETECTED,
            description = "GNSS spoofing indicators - likelihood: ${String.format("%.0f", analysis.spoofingLikelihood)}%",
            technicalDetails = buildGnssTechnicalDetails(analysis),
            confidence = confidence,
            contributingFactors = enrichedFactors,
            affectedConstellations = satellites.map { it.constellation }.distinct(),
            analysis = analysis  // Include full heuristics for LLM
        )
    }

    // Jamming detection with enriched analysis
    // CRITICAL: Do NOT report jamming if we have many satellites with good signals
    // True jamming would prevent satellite acquisition
    val canReportJamming = status.totalSatellites <= JAMMING_MAX_SATELLITES_FOR_DETECTION &&
        status.satellitesUsedInFix < GOOD_FIX_SATELLITES &&
        !(status.hasFix && status.averageCn0DbHz > 30.0)

    // A sudden total loss starts an episode that lasts while the signals stay lost. The
    // loss alone is graded MEDIUM (a tunnel, car park or lift produces exactly the same
    // picture); AGC evidence or persistence raises it (see GnssSignalLossClassifier).
    val now = System.currentTimeMillis()
    val lossOnsetNow = canReportJamming && status.jammingDetected && analysis.jammingLikelihood >= 80
    val lossOngoing = !status.hasFix && status.totalSatellites < minSatellitesForFix
    if (lossOnsetNow && signalLossOnsetMs == null) signalLossOnsetMs = now
    if (!lossOnsetNow && !lossOngoing) signalLossOnsetMs = null
    val lossOnset = signalLossOnsetMs

    if (lossOnset != null) {
        val enrichedFactors = buildGnssContributingFactors(analysis)
        val agcDrop = com.flockyou.detection.gnss.GnssSignalLossClassifier.agcDropDb(
            agcBaselineDb, lastAgcDb, now - lastAgcTimeMs
        )
        val lossAssessment = com.flockyou.detection.gnss.GnssSignalLossClassifier.assess(
            agcDropDb = agcDrop,
            lossDurationMs = now - lossOnset
        )
        val confidence = lossAssessment.confidence

        val jammingDescription = buildString {
            append(lossAssessment.description)
            append(" (likelihood: ${String.format("%.0f", analysis.jammingLikelihood)}%)")
        }

        reportAnomaly(
            type = GnssAnomalyType.JAMMING_DETECTED,
            description = jammingDescription,
            technicalDetails = buildString {
                appendLine(buildGnssTechnicalDetails(analysis))
                appendLine()
                appendLine("=== Jamming Analysis ===")
                appendLine("Visible satellites: ${status.totalSatellites}")
                appendLine("Satellites used in fix: ${status.satellitesUsedInFix}")
                appendLine("Has position fix: ${status.hasFix}")
                appendLine("Average signal strength: ${String.format("%.1f", status.averageCn0DbHz)} dB-Hz")
                appendLine("Signal lost for: ${(now - lossOnset) / 1000}s")
                appendLine("Receiver gain change: ${agcDrop?.let { String.format("%.1f dB", -it) } ?: "not reported"}")
                if (satelliteCountHistory.size >= 5) {
                    val recentCount = satelliteCountHistory.takeLast(3).average()
                    val previousCount = satelliteCountHistory.dropLast(3).takeLast(3).let {
                        if (it.isEmpty()) 0.0 else it.average()
                    }
                    appendLine("Recent satellite trend: ${String.format("%.1f", previousCount)} -> ${String.format("%.1f", recentCount)}")
                }
            },
            confidence = confidence,
            contributingFactors = lossAssessment.factors + enrichedFactors + listOfNotNull(
                if (!status.hasFix) "Position fix lost" else null,
                if (status.totalSatellites < minSatellitesForFix) "Very few satellites visible (${status.totalSatellites})" else null,
                "Recommendation: Move to open sky area if possible"
            ),
            analysis = analysis  // Include full heuristics for LLM
        )
    }

    // Signal uniformity anomaly (spoofing indicator) - enriched
    //
    // IMPORTANT: Signal variance explained:
    // - Real GNSS signals have variance due to: different elevation angles, atmospheric conditions,
    //   multipath, different satellite transmit powers, antenna gain patterns, etc.
    // - Variance of 0.5-5.0 is NORMAL and EXPECTED
    // - Only variance < 0.15 is truly suspicious (indicates all signals are artificially identical)
    // - Variance < 0.5 is noteworthy only if OTHER spoofing indicators are present
    //
    // A variance of 0.53 (as seen in debug data) is COMPLETELY NORMAL and should NOT be flagged
    val hasStrongFix = status.satellitesUsedInFix >= STRONG_FIX_SATELLITES  // 30+ satellites
    val hasExcellentFix = status.satellitesUsedInFix >= EXCELLENT_FIX_SATELLITES  // 20+ satellites
    val hasGoodFix = status.satellitesUsedInFix >= GOOD_FIX_SATELLITES  // 10+ satellites

    // Only flag uniformity if variance is EXTREMELY low (clear spoofing indicator)
    // The spread of signal strengths says something only when there are enough signals to compare.
    // With none or one tracked satellite calculateVariance() is 0.0, and two or three can agree by
    // chance; a receiver that has just started, or sits indoors, tracks that few for many seconds.
    // A spoofer has to present at least minSatellitesForFix signals to produce a position at all,
    // so this guard cannot hide one. Same condition as cn0TooUniform and analyzeSpoofingRisk().
    val enoughSatellitesToCompare = satellites.size >= minSatellitesForFix
    val isExtremelyUniform = enoughSatellitesToCompare &&
        analysis.cn0Variance < SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD  // < 0.15
    val isSomewhatUniform = enoughSatellitesToCompare &&
        analysis.cn0Variance < CN0_UNIFORMITY_WARNING_THRESHOLD  // < 0.5

    // Count other spoofing indicators (excluding uniformity-related ones)
    val otherSpoofingIndicators = analysis.spoofingIndicators.filter {
        !it.contains("uniformity", ignoreCase = true) && !it.contains("variance", ignoreCase = true)
    }
    val hasStrongSpoofingIndicators = otherSpoofingIndicators.size >= 2 ||
        analysis.lowElevHighSignalCount > 2 ||
        status.spoofingRiskLevel == SpoofingRiskLevel.HIGH ||
        status.spoofingRiskLevel == SpoofingRiskLevel.CRITICAL

    // Decision matrix for reporting signal uniformity:
    // - Extremely uniform (< 0.15) AND not good fix -> Report with MEDIUM confidence
    // - Extremely uniform (< 0.15) AND good fix -> Only report if other strong indicators
    // - Somewhat uniform (< 0.5) -> Only report if multiple other strong spoofing indicators
    // - Normal variance (>= 0.5) -> NEVER report (this is the debug data case: 0.53)
    // - Indoor attenuation detected -> NEVER report (low variance + low signal = building, not spoofing)
    val shouldReportUniformity = when {
        analysis.isLikelyIndoorSignalLoss -> false  // Indoor attenuation - uniform low signals are normal
        !isExtremelyUniform && !isSomewhatUniform -> false  // Normal variance - don't report
        hasStrongFix -> false  // 30+ satellites - don't report uniformity at all
        isExtremelyUniform && !hasGoodFix -> true  // Very suspicious
        isExtremelyUniform && hasStrongSpoofingIndicators -> true  // Multiple indicators
        isSomewhatUniform && !hasExcellentFix && hasStrongSpoofingIndicators -> true  // Combined evidence
        else -> false
    }

    if (shouldReportUniformity && !status.jammingDetected) {
        val uniformityContext = when {
            isExtremelyUniform -> "All satellite signals have nearly identical strength - strong spoofing indicator"
            isSomewhatUniform -> "Signal variance is low - combined with other indicators, may suggest spoofing"
            else -> "Signal uniformity detected"
        }

        reportAnomaly(
            type = GnssAnomalyType.SIGNAL_UNIFORMITY,
            description = if (isExtremelyUniform) {
                "Signal uniformity highly suspicious - variance: ${String.format("%.3f", analysis.cn0Variance)} dB-Hz"
            } else {
                "Signal uniformity elevated - variance: ${String.format("%.2f", analysis.cn0Variance)} dB-Hz (corroborating indicator)"
            },
            technicalDetails = buildString {
                appendLine(buildGnssTechnicalDetails(analysis))
                appendLine()
                appendLine("=== Signal Uniformity Analysis ===")
                appendLine("Signal variance: ${String.format("%.3f", analysis.cn0Variance)} dB-Hz")
                appendLine("Normal range: 0.5-5.0 dB-Hz")
                appendLine("Suspicious threshold: < ${SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD} dB-Hz")
                appendLine()
                appendLine(uniformityContext)
                if (otherSpoofingIndicators.isNotEmpty()) {
                    appendLine()
                    appendLine("Corroborating indicators: ${otherSpoofingIndicators.joinToString(", ")}")
                }
            },
            confidence = if (isExtremelyUniform) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW,
            contributingFactors = listOf(uniformityContext) + otherSpoofingIndicators
        )
    }

    // Clock drift anomaly - only report if extremely severe (many jumps + erratic)
    if (analysis.driftAnomalous && analysis.driftJumpCount > 10 && analysis.driftTrend == DriftTrend.ERRATIC) {
        reportAnomaly(
            type = GnssAnomalyType.CLOCK_ANOMALY,
            description = "Clock drift anomaly - ${analysis.driftTrend.displayName}, ${analysis.driftJumpCount} jumps",
            technicalDetails = buildGnssTechnicalDetails(analysis),
            confidence = AnomalyConfidence.HIGH,
            contributingFactors = listOf(
                "Drift trend: ${analysis.driftTrend.displayName}",
                "Jump count: ${analysis.driftJumpCount}",
                "Max drift: ${analysis.maxDriftInWindowNs / 1000} µs"
            )
        )
    }

    // Elevation anomaly (low elevation + high signal = spoofing) - only report with many anomalous sats
    if (analysis.lowElevHighSignalCount > 5 && analysis.spoofingLikelihood >= 50) {
        // Log which satellites triggered this for debugging
        val triggeringSats = satellites.filter {
            it.elevationDegrees < SPOOFING_ELEVATION_THRESHOLD && it.cn0DbHz > 40
        }
        Log.w(TAG, "ELEVATION_ANOMALY: ${analysis.lowElevHighSignalCount} satellites with low elev (<${SPOOFING_ELEVATION_THRESHOLD}°) + high signal (>40 dB-Hz)")
        triggeringSats.forEach { sat ->
            Log.w(TAG, "  - ${sat.constellation.code} PRN ${sat.svid}: elev=${String.format("%.1f", sat.elevationDegrees)}°, signal=${String.format("%.1f", sat.cn0DbHz)} dB-Hz")
        }

        reportAnomaly(
            type = GnssAnomalyType.ELEVATION_ANOMALY,
            description = "${analysis.lowElevHighSignalCount} low-elevation satellites with suspiciously high signal",
            technicalDetails = buildGnssTechnicalDetails(analysis),
            confidence = AnomalyConfidence.HIGH,
            contributingFactors = listOf(
                "Low elevation (<${SPOOFING_ELEVATION_THRESHOLD}°) satellites with C/N0 > 40 dB-Hz",
                "Triggering: ${triggeringSats.take(3).joinToString { "${it.constellation.code}${it.svid}" }}",
                "This pattern is physically implausible without spoofing",
                "Geometry score: ${String.format("%.0f", analysis.geometryScore * 100)}%"
            )
        )
    }

    // Constellation dropout - suppressed: single constellation visible is almost always
    // normal receiver/environment behavior, not an attack indicator
}

/**
 * Report a GNSS anomaly after two-stage gating:
 *
 * STAGE 1 - Confirmation Period:
 * Each anomaly type has its own confirmation requirement (see [ANOMALY_CONFIRMATION_REQUIREMENTS]).
 * Multiple detections within a time window are required before an anomaly is reported.
 * This prevents transient conditions (cold start, brief obstruction) from generating alerts.
 * Confirmation requirements by type:
 *   - SPOOFING_DETECTED:     6 detections in 2 minutes
 *   - JAMMING_DETECTED:      6 detections in 2 minutes
 *   - SIGNAL_UNIFORMITY:     8 detections in 5 minutes
 *   - CLOCK_ANOMALY:        10 detections in 5 minutes
 *   - MULTIPATH_SEVERE:     10 detections in 10 minutes
 *   - IMPOSSIBLE_GEOMETRY:   6 detections in 2 minutes
 *   - SUDDEN_SIGNAL_LOSS:    4 detections in 60 seconds
 *   - CONSTELLATION_DROPOUT: 8 detections in 5 minutes
 *   - CN0_SPIKE:             6 detections in 2 minutes
 *   - ELEVATION_ANOMALY:     8 detections in 5 minutes
 * CRITICAL confidence needs only [CRITICAL_CONFIRMATION_COUNT] detections in the window.
 *
 * STAGE 2 - Rate Limiting (Cooldown):
 * After confirmation, a per-type cooldown prevents duplicate alerts.
 * Default cooldown: [DEFAULT_ANOMALY_COOLDOWN_MS] = 5 minutes (300,000 ms).
 * This cooldown applies uniformly across ALL anomaly types; a report more severe than
 * the last one of its type is let through.
 * The cooldown can be adjusted via [updateScanTiming] but should not be set
 * below 60 seconds to avoid alert flooding.
 */
internal fun GnssSatelliteMonitor.reportAnomaly(
    type: GnssAnomalyType,
    description: String,
    technicalDetails: String,
    confidence: AnomalyConfidence,
    contributingFactors: List<String>,
    affectedConstellations: List<ConstellationType> = emptyList(),
    analysis: GnssAnomalyAnalysis? = null
) {
    // STAGE 1: Confirmation check - require multiple sustained detections before alerting
    // This prevents false positives from transient conditions
    if (!shouldReportAnomaly(type, confidence)) {
        return  // Not yet confirmed - waiting for more detections
    }

    val severity = when (confidence) {
        AnomalyConfidence.CRITICAL -> ThreatLevel.CRITICAL
        AnomalyConfidence.HIGH -> ThreatLevel.HIGH
        AnomalyConfidence.MEDIUM -> ThreatLevel.MEDIUM
        AnomalyConfidence.LOW -> ThreatLevel.LOW
    }

    // STAGE 2: Rate limiting cooldown (after confirmation)
    // Prevents the same anomaly type from generating alerts more than once per cooldown
    // period, unless the new report is more severe (e.g. a signal loss first graded as
    // possibly environmental that later shows jamming evidence).
    val now = System.currentTimeMillis()
    val lastTime = lastAnomalyTimes[type] ?: 0L
    val escalation = lastAnomalySeverities[type]?.let { severity.severity > it.severity } ?: false
    if (now - lastTime < anomalyCooldownMs && !escalation) return
    lastAnomalyTimes[type] = now
    lastAnomalySeverities[type] = severity

    val anomaly = GnssAnomaly(
        type = type,
        severity = severity,
        confidence = confidence,
        description = description,
        technicalDetails = technicalDetails,
        affectedConstellations = affectedConstellations,
        contributingFactors = contributingFactors,
        latitude = currentLatitude,
        longitude = currentLongitude,
        analysis = analysis
    )

    detectedAnomalies.add(0, anomaly)
    if (detectedAnomalies.size > HISTORY_SIZE) {
        detectedAnomalies.removeAt(detectedAnomalies.size - 1)
    }
    _anomalies.value = detectedAnomalies.toList()

    addTimelineEvent(
        type = GnssEventType.ANOMALY_DETECTED,
        title = "${type.emoji} ${type.displayName}",
        description = description,
        isAnomaly = true,
        threatLevel = severity
    )

    Log.w(TAG, "GNSS Anomaly CONFIRMED: ${type.displayName} - $description")
}

internal fun GnssSatelliteMonitor.mapConstellationType(type: Int): ConstellationType {
    return when (type) {
        GnssStatus.CONSTELLATION_GPS -> ConstellationType.GPS
        GnssStatus.CONSTELLATION_GLONASS -> ConstellationType.GLONASS
        GnssStatus.CONSTELLATION_GALILEO -> ConstellationType.GALILEO
        GnssStatus.CONSTELLATION_BEIDOU -> ConstellationType.BEIDOU
        GnssStatus.CONSTELLATION_QZSS -> ConstellationType.QZSS
        GnssStatus.CONSTELLATION_SBAS -> ConstellationType.SBAS
        GnssStatus.CONSTELLATION_IRNSS -> ConstellationType.IRNSS
        else -> ConstellationType.UNKNOWN
    }
}

/**
 * Calculate variance of a list of values.
 * Returns 0.0 for empty or single-element lists.
 * Callers should check for empty/single-element input to avoid
 * using 0.0 variance in division operations.
 */
internal fun GnssSatelliteMonitor.calculateVariance(values: List<Double>): Double {
    if (values.size < 2) return 0.0 // Need at least 2 values for meaningful variance
    val mean = values.average()
    return values.map { (it - mean) * (it - mean) }.average()
}

/**
 * Update C/N0 baseline from history - creates adaptive thresholds
 */
internal fun GnssSatelliteMonitor.updateCn0Baseline() {
    // Thread-safe snapshot of cn0 history
    val historySnapshot = synchronized(cn0History) { cn0History.toList() }

    if (historySnapshot.size < 20) return

    // Use the middle 80% of samples to exclude outliers
    val sorted = historySnapshot.sorted()
    val trimStart = (sorted.size * 0.1).toInt()
    val trimEnd = (sorted.size * 0.9).toInt()

    // Ensure we have a valid range (at least 2 elements for variance calculation)
    if (trimEnd <= trimStart + 1) return

    // Safe subList access with bounds checking
    val safeStart = trimStart.coerceIn(0, sorted.size)
    val safeEnd = trimEnd.coerceIn(safeStart, sorted.size)

    if (safeEnd <= safeStart + 1) return

    val trimmed = sorted.subList(safeStart, safeEnd)

    if (trimmed.size >= 2) {
        cn0BaselineMean = trimmed.average()
        val variance = calculateVariance(trimmed)
        // Only update stdDev if variance is positive (avoid NaN from sqrt of 0)
        cn0BaselineStdDev = if (variance > 0.0) kotlin.math.sqrt(variance) else 0.0
        cn0BaselineCalculated = true
    }
}

/**
 * Track clock drift accumulation and detect anomalies.
 * Handles hardware clock discontinuities properly by resetting
 * cumulative tracking when a discontinuity is detected.
 *
 * @param biasNs Current clock bias in nanoseconds
 * @param discontinuityCount Hardware clock discontinuity count (from GnssClock)
 */
internal fun GnssSatelliteMonitor.trackClockDriftAccumulation(biasNs: Long, discontinuityCount: Int? = null) {
    // Check for hardware clock discontinuity - reset tracking if detected
    discontinuityCount?.let { currentCount ->
        lastDiscontinuityCount?.let { lastCount ->
            if (currentCount != lastCount) {
                Log.d(TAG, "Clock discontinuity detected ($lastCount -> $currentCount), resetting drift tracking")
                lastClockBiasNs = null
                cumulativeClockDriftNs = 0L
                synchronized(clockDriftHistory) {
                    clockDriftHistory.clear()
                }
            }
        }
        lastDiscontinuityCount = currentCount
    }

    lastClockBiasNs?.let { prevBias ->
        val drift = biasNs - prevBias
        cumulativeClockDriftNs += drift

        synchronized(clockDriftHistory) {
            clockDriftHistory.add(drift)
            while (clockDriftHistory.size > maxDriftHistorySize) {
                clockDriftHistory.removeAt(0)
            }
        }
    }
    lastClockBiasNs = biasNs
}

/**
 * Analyze clock drift trend
 */
internal fun GnssSatelliteMonitor.analyzeDriftTrend(): DriftTrend {
    // Thread-safe snapshot of drift history
    val driftSnapshot = synchronized(clockDriftHistory) { clockDriftHistory.toList() }

    if (driftSnapshot.size < 5) return DriftTrend.STABLE

    val recent = driftSnapshot.takeLast(5)
    val older = if (driftSnapshot.size > 5) {
        driftSnapshot.dropLast(5).takeLast(5)
    } else {
        emptyList()
    }

    if (older.isEmpty()) return DriftTrend.STABLE

    val recentAvg = recent.average()
    val olderAvg = older.average()

    // Check for erratic behavior (high variance)
    val variance = calculateVariance(recent.map { it.toDouble() })
    if (variance > driftJumpThresholdNs * driftJumpThresholdNs) {
        return DriftTrend.ERRATIC
    }

    return when {
        olderAvg != 0.0 && recentAvg > olderAvg * 1.5 -> DriftTrend.INCREASING
        olderAvg != 0.0 && recentAvg < olderAvg * 0.5 -> DriftTrend.DECREASING
        else -> DriftTrend.STABLE
    }
}

/**
 * Count significant drift jumps
 */
internal fun GnssSatelliteMonitor.countDriftJumps(): Int {
    val driftSnapshot = synchronized(clockDriftHistory) { clockDriftHistory.toList() }
    return driftSnapshot.count { abs(it) > driftJumpThresholdNs }
}
