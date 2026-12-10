package com.flockyou.monitoring

import android.os.Build
import android.util.Log
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.CN0_UNIFORMITY_WARNING_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.EXCELLENT_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.HISTORY_SIZE
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.INDOOR_SIGNAL_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.JAMMING_MAX_SATELLITES_FOR_DETECTION
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MAX_VALID_CN0_DBH
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SPOOFING_ELEVATION_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.STRONG_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.GnssSatelliteMonitor.DriftTrend
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Anomaly analysis building and detail text of GnssSatelliteMonitor.

/**
 * Build comprehensive GNSS analysis
 */
internal fun GnssSatelliteMonitor.buildGnssAnalysis(
    satellites: List<SatelliteInfo>,
    status: GnssEnvironmentStatus
): GnssAnomalyAnalysis {
    // Update baselines
    updateCn0Baseline()

    // Constellation fingerprinting
    // An observation with too few tracked satellites is not scored: "nothing tracked" used
    // to come out as "0% match" and was listed as a spoofing indicator (issue #21).
    val constellationMatch = com.flockyou.detection.gnss.GnssConstellationMatcher.match(
        observedConstellations = satellites.map { it.constellation },
        trackedSatelliteCount = satellites.size,
        lat = currentLatitude,
        lon = currentLongitude,
        deviceReportedConstellations = reportedConstellations.toSet()
    )
    val observed = constellationMatch.observed
    val expected = constellationMatch.expected
    val missing = constellationMatch.missing
    val unexpected = constellationMatch.unexpected.isNotEmpty()

    // Track constellation history
    constellationHistory.add(observed)
    if (constellationHistory.size > HISTORY_SIZE) constellationHistory.removeAt(0)

    val constellationMatchScore = constellationMatch.matchScore

    // C/N0 analysis
    val cn0Values = satellites.map { it.cn0DbHz.toDouble() }
    val currentMean = if (cn0Values.isNotEmpty()) cn0Values.average() else 0.0
    val cn0Variance = calculateVariance(cn0Values)

    val cn0DeviationSigmas = if (cn0BaselineCalculated && cn0BaselineStdDev > 0) {
        abs(currentMean - cn0BaselineMean) / cn0BaselineStdDev
    } else 0.0

    val cn0Anomalous = cn0DeviationSigmas > 3.0

    // Detect indoor attenuation: low variance + low average signal = building attenuating all signals equally
    // This is NOT spoofing - it's normal indoor behavior where walls uniformly reduce all signal strengths
    val isLikelyIndoorAttenuation = cn0Variance < SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD &&
        currentMean < INDOOR_SIGNAL_THRESHOLD &&  // Average signal below 25 dB-Hz suggests indoor
        satellites.size >= minSatellitesForFix

    // Only flag as "too uniform" if variance is EXTREMELY low (< 0.15) AND signal is NOT attenuated
    // Normal GNSS signals have variance of 0.5-5.0 due to different elevation angles, etc.
    // KEY INSIGHT: Spoofed signals have low variance but NORMAL/HIGH average signal (25-45 dB-Hz)
    //              Indoor signals have low variance AND LOW average signal (< 25 dB-Hz)
    val cn0TooUniform = cn0Variance < SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD &&  // < 0.15
        satellites.size >= minSatellitesForFix &&
        !isLikelyIndoorAttenuation  // Don't flag if this looks like indoor attenuation

    // Uniformity score (lower = more uniform = more suspicious)
    val uniformityScore = if (cn0Variance > 0) {
        (cn0Variance / 20.0).coerceIn(0.0, 1.0).toFloat()
    } else 0f

    // Clock drift analysis
    val driftTrend = analyzeDriftTrend()
    val driftJumpCount = countDriftJumps()
    val maxDrift = clockDriftHistory.maxOfOrNull { abs(it) } ?: 0L
    val driftAnomalous = driftTrend == DriftTrend.ERRATIC || driftJumpCount > 3

    // Geometry analysis
    val (geometryScore, elevDistribution, azimuthCoverage) = analyzeGeometry(satellites)

    // Count low elevation with high signal (spoofing indicator)
    // DEBUG: Log the actual satellites that match criteria
    // Satellites without almanac/ephemeris report elevation 0 degrees and must not count.
    val lowElevHighSignalSats = satellites.filter {
        (it.hasEphemeris || it.hasAlmanac) &&
            it.elevationDegrees < SPOOFING_ELEVATION_THRESHOLD && it.cn0DbHz > 40
    }
    val lowElevHighSignal = lowElevHighSignalSats.size
    if (lowElevHighSignal > 0) {
        Log.d(TAG, "Low elev + high signal count: $lowElevHighSignal (threshold: elev<$SPOOFING_ELEVATION_THRESHOLD°, signal>40dB-Hz)")
        lowElevHighSignalSats.forEach { sat ->
            Log.d(TAG, "  Matching sat: ${sat.constellation.code} PRN ${sat.svid}: elev=${sat.elevationDegrees}°, signal=${sat.cn0DbHz}dB-Hz")
        }
    }

    // Signal spike/drop counts from history
    val signalSpikeCount = if (cn0History.size > 2) {
        cn0History.zipWithNext().count { (prev, curr) -> curr - prev > 10 }
    } else 0
    val signalDropCount = if (cn0History.size > 2) {
        cn0History.zipWithNext().count { (prev, curr) -> prev - curr > 10 }
    } else 0

    // Build spoofing indicators list
    // Be careful not to flag normal conditions as suspicious
    val spoofingIndicators = mutableListOf<String>()

    // Log indoor attenuation detection for debugging
    if (isLikelyIndoorAttenuation) {
        Log.d(TAG, "Indoor attenuation detected: variance=${String.format("%.3f", cn0Variance)}, " +
            "avgSignal=${String.format("%.1f", currentMean)} dB-Hz - NOT flagging as spoofing")
    }

    // Only flag uniformity if EXTREMELY low (< 0.15) - normal variance is 0.5-5.0
    if (cn0TooUniform) {
        spoofingIndicators.add("Signal uniformity extremely suspicious (variance: ${String.format("%.3f", cn0Variance)})")
    }

    // Low elevation with high signal is a strong spoofing indicator
    if (lowElevHighSignal > 2) {
        spoofingIndicators.add("$lowElevHighSignal low-elevation satellites with suspiciously high signal (physically implausible)")
    }

    // Clustered satellites suggest potential spoofing
    if (elevDistribution == "Clustered") {
        spoofingIndicators.add("Satellites clustered at similar elevations (unusual distribution)")
    }

    // Abnormally high signals (> 55 dB-Hz) are suspicious
    val highSignalSats = satellites.filter { it.cn0DbHz > MAX_VALID_CN0_DBH }
    if (highSignalSats.isNotEmpty()) {
        spoofingIndicators.add("${highSignalSats.size} satellites with abnormally high signal strength (>${MAX_VALID_CN0_DBH} dB-Hz)")
    }

    // No ephemeris data is unusual for a good fix
    if (satellites.none { it.hasEphemeris } && satellites.size >= minSatellitesForFix) {
        spoofingIndicators.add("No satellites have ephemeris data (unusual for ${satellites.size} visible satellites)")
    }

    // Missing expected constellations
    if (constellationMatch.isMissingExpected) {
        spoofingIndicators.add(
            "Missing expected constellations (only ${constellationMatchScore}% match; " +
                "missing ${missing.joinToString { it.code }})"
        )
    }

    // Build jamming indicators list
    val jammingIndicators = mutableListOf<String>()
    if (signalDropCount > 3) jammingIndicators.add("Multiple sudden signal drops detected")
    if (status.jammingDetected) jammingIndicators.add("Rapid degradation across all signals")
    if (cn0Anomalous && currentMean < cn0BaselineMean) jammingIndicators.add("Signal strength significantly below baseline")

    // Perform cross-constellation validation
    val crossConstellation = analyzeCrossConstellation(satellites)

    // Add cross-constellation spoofing indicators
    spoofingIndicators.addAll(crossConstellation.spoofingIndicators)

    // Calculate composite scores
    val spoofingLikelihood = calculateSpoofingLikelihood(
        cn0TooUniform, lowElevHighSignal, elevDistribution,
        uniformityScore, satellites, status
    )
    val jammingLikelihood = calculateJammingLikelihood(
        status, signalDropCount, cn0Anomalous, currentMean
    )

    // Determine if this is likely normal operation (strong evidence against threats)
    // Indoor attenuation with good satellite count is also normal operation
    val isLikelyNormalOperation = (status.satellitesUsedInFix >= EXCELLENT_FIX_SATELLITES &&
        crossConstellation.constellationCount >= 3 &&
        crossConstellation.constellationsConsistent &&
        !cn0TooUniform &&
        lowElevHighSignal == 0) ||
        (isLikelyIndoorAttenuation && status.satellitesUsedInFix >= GOOD_FIX_SATELLITES)

    // Assess environment context for false positive analysis and LLM prompts
    val environmentAssessment = assessEnvironmentContext(satellites, status)

    // Determine if urban multipath is the likely cause
    val isLikelyUrbanMultipath = environmentAssessment.likelyUrbanCanyon &&
        !cn0TooUniform && // Urban multipath causes HIGH variance, not low
        lowElevHighSignal <= 2 // Urban canyons may block low-elev sats but not spoof them

    // Build false positive indicators list
    val fpIndicators = mutableListOf<String>()
    if (isLikelyIndoorAttenuation) {
        fpIndicators.add("Indoor signal attenuation detected (avg C/N0 ${String.format("%.1f", currentMean)} dB-Hz)")
    }
    if (isLikelyUrbanMultipath) {
        fpIndicators.add("Urban multipath environment (high signal variance ${String.format("%.1f", cn0Variance)} dB-Hz)")
    }
    if (environmentAssessment.likelyNaturalObstruction) {
        fpIndicators.add("Partial sky view detected (natural obstruction)")
    }
    if (isLikelyNormalOperation) {
        fpIndicators.add("Strong multi-constellation fix maintained (${status.satellitesUsedInFix} satellites)")
    }
    if (status.satellitesUsedInFix >= STRONG_FIX_SATELLITES && crossConstellation.constellationCount >= 4) {
        fpIndicators.add("Excellent fix: ${status.satellitesUsedInFix} sats across ${crossConstellation.constellationCount} constellations")
    }
    if (status.hasFix && status.averageCn0DbHz > 35.0 && spoofingLikelihood < 50) {
        fpIndicators.add("Healthy signal environment (avg ${String.format("%.1f", status.averageCn0DbHz)} dB-Hz)")
    }

    // Calculate false positive likelihood as a composite score
    var fpLikelihood = 0f
    if (isLikelyIndoorAttenuation) fpLikelihood += 40f
    if (isLikelyUrbanMultipath) fpLikelihood += 30f
    if (environmentAssessment.likelyNaturalObstruction) fpLikelihood += 20f
    if (isLikelyNormalOperation) fpLikelihood += 30f
    if (status.satellitesUsedInFix >= STRONG_FIX_SATELLITES) fpLikelihood += 20f
    // Reduce FP likelihood if strong spoofing/jamming indicators are present
    if (spoofingLikelihood >= 70) fpLikelihood *= 0.3f
    if (jammingLikelihood >= 70) fpLikelihood *= 0.3f
    if (cn0TooUniform && !isLikelyIndoorAttenuation) fpLikelihood *= 0.5f
    if (lowElevHighSignal > 3) fpLikelihood *= 0.4f
    fpLikelihood = fpLikelihood.coerceIn(0f, 95f)

    return GnssAnomalyAnalysis(
        expectedConstellations = expected,
        observedConstellations = observed,
        missingConstellations = missing,
        unexpectedConstellation = unexpected,
        constellationMatchScore = constellationMatchScore,
        historicalCn0Mean = cn0BaselineMean,
        historicalCn0StdDev = cn0BaselineStdDev,
        currentCn0Mean = currentMean,
        cn0DeviationSigmas = cn0DeviationSigmas,
        cn0Anomalous = cn0Anomalous,
        cn0TooUniform = cn0TooUniform,
        cn0Variance = cn0Variance,
        cumulativeDriftNs = cumulativeClockDriftNs,
        driftTrend = driftTrend,
        driftAnomalous = driftAnomalous,
        maxDriftInWindowNs = maxDrift,
        driftJumpCount = driftJumpCount,
        geometryScore = geometryScore,
        elevationDistribution = elevDistribution,
        azimuthCoverage = azimuthCoverage,
        lowElevHighSignalCount = lowElevHighSignal,
        uniformityScore = uniformityScore,
        signalSpikeCount = signalSpikeCount,
        signalDropCount = signalDropCount,
        spoofingLikelihood = spoofingLikelihood,
        jammingLikelihood = jammingLikelihood,
        spoofingIndicators = spoofingIndicators,
        jammingIndicators = jammingIndicators,
        // Cross-constellation validation
        crossConstellationCount = crossConstellation.constellationCount,
        crossConstellationConsistent = crossConstellation.constellationsConsistent,
        allConstellationsIdenticalSignals = crossConstellation.allConstellationsIdenticalSignals,
        crossConstellationSpoofingAdjustment = crossConstellation.spoofingLikelihoodAdjustment,
        // False positive heuristics - now properly populated
        falsePositiveLikelihood = fpLikelihood,
        fpIndicators = fpIndicators,
        isLikelyNormalOperation = isLikelyNormalOperation,
        isLikelyUrbanMultipath = isLikelyUrbanMultipath,
        isLikelyIndoorSignalLoss = isLikelyIndoorAttenuation,
        // Satellite count & fix quality
        totalSatellitesVisible = status.totalSatellites,
        satellitesUsedInFix = status.satellitesUsedInFix,
        hasFix = status.hasFix,
        // DOP values from GnssEnvironmentStatus (null when chipset doesn't provide them)
        hdop = status.hdop,
        pdop = status.pdop,
        // Environment context
        environmentType = environmentAssessment.signalCharacteristic,
        environmentConfidence = 1f - environmentAssessment.falsePositiveSuppression,
        environmentGuidance = environmentAssessment.userGuidance
    )
}

/**
 * Calculate spoofing likelihood percentage
 *
 * IMPORTANT: Strong satellite fix (many satellites, multiple constellations)
 * is strong evidence AGAINST spoofing. Spoofing is very difficult to do
 * perfectly across multiple constellations.
 */
private fun GnssSatelliteMonitor.calculateSpoofingLikelihood(
    cn0TooUniform: Boolean,
    lowElevHighSignal: Int,
    elevDistribution: String,
    uniformityScore: Float,
    satellites: List<SatelliteInfo>,
    status: GnssEnvironmentStatus
): Float {
    var score = 0f

    // Perform cross-constellation validation
    val crossConstellation = analyzeCrossConstellation(satellites)

    // Only add points for extremely uniform signals (variance < 0.15)
    if (cn0TooUniform) score += 25f

    // Low elevation with high signal is physically implausible
    if (lowElevHighSignal > 2) score += lowElevHighSignal * 10f

    // Clustered elevations are suspicious
    if (elevDistribution == "Clustered") score += 15f

    // Very low uniformity score (but only if variance is truly suspicious)
    if (uniformityScore < 0.01f && satellites.size >= minSatellitesForFix) score += 20f

    // Abnormally high signal strength
    if (satellites.any { it.cn0DbHz > MAX_VALID_CN0_DBH }) score += 15f

    // No ephemeris data is unusual
    if (satellites.none { it.hasEphemeris } && satellites.size >= minSatellitesForFix) score += 10f

    // Apply cross-constellation adjustment (can be positive or negative)
    score += crossConstellation.spoofingLikelihoodAdjustment

    // Add cross-constellation specific indicators
    if (crossConstellation.allConstellationsIdenticalSignals) {
        score += 20f  // Strong spoofing indicator
    }

    // CRITICAL: Strong satellite fix is evidence AGAINST spoofing
    // Spoofing 30+ satellites across 4+ constellations is extremely difficult
    if (status.satellitesUsedInFix >= STRONG_FIX_SATELLITES) {
        score *= 0.3f  // 70% reduction for very strong fix
    } else if (status.satellitesUsedInFix >= EXCELLENT_FIX_SATELLITES) {
        score *= 0.5f  // 50% reduction for excellent fix
    } else if (status.satellitesUsedInFix >= GOOD_FIX_SATELLITES) {
        score *= 0.7f  // 30% reduction for good fix
    }

    // Multiple healthy constellations reduce spoofing likelihood
    if (crossConstellation.constellationCount >= 4 && crossConstellation.constellationsConsistent) {
        score *= 0.6f  // 40% reduction for multi-constellation consistency
    }

    // Boost based on existing risk assessment (but not too much)
    when (status.spoofingRiskLevel) {
        SpoofingRiskLevel.CRITICAL -> score = (score * 1.3f).coerceAtMost(95f)
        SpoofingRiskLevel.HIGH -> score = (score * 1.2f).coerceAtMost(85f)
        else -> {}
    }

    return score.coerceIn(0f, 100f)
}

/**
 * Calculate jamming likelihood percentage
 *
 * CRITICAL: Jamming is INCOMPATIBLE with:
 * - Having many visible satellites (30+)
 * - Having a good position fix (10+ satellites used)
 * - Good signal strength across satellites
 *
 * If any of these are true, jamming likelihood should be ZERO or very low.
 */
private fun GnssSatelliteMonitor.calculateJammingLikelihood(
    status: GnssEnvironmentStatus,
    signalDropCount: Int,
    cn0Anomalous: Boolean,
    currentMean: Double
): Float {
    // CRITICAL: If we have many satellites with good signals, jamming is IMPOSSIBLE
    // True jamming would prevent satellite acquisition entirely
    if (status.totalSatellites > JAMMING_MAX_SATELLITES_FOR_DETECTION) {
        // Cannot claim jamming with 8+ satellites visible
        return 0f
    }

    if (status.satellitesUsedInFix >= GOOD_FIX_SATELLITES) {
        // Cannot claim jamming with 10+ satellites used in fix
        return 0f
    }

    if (status.hasFix && status.averageCn0DbHz > 30.0) {
        // Cannot claim jamming with good fix and good signal strength
        return 0f
    }

    // Calculate score based on actual jamming indicators
    var score = 0f

    // Base score from detected jamming (but only if satellites are actually affected)
    if (status.jammingDetected && status.totalSatellites < minSatellitesForFix) {
        score += 40f
    }

    // Signal drop count - only significant if dramatic
    if (signalDropCount > 5) {
        score += (signalDropCount - 5) * 8f  // Only count drops beyond 5
    }

    // C/N0 significantly below baseline - but only if also losing satellites
    if (cn0Anomalous && currentMean < cn0BaselineMean && status.totalSatellites < GOOD_FIX_SATELLITES) {
        val deviationFromBaseline = cn0BaselineMean - currentMean
        // Up to 25 points, one per dB-Hz below baseline (was divided by 5, capping the
        // term at ~5-9 points and leaving the 80-point report threshold out of reach)
        score += deviationFromBaseline.coerceAtMost(25.0).toFloat()
    }

    // Sudden loss of satellites is the strongest jamming indicator
    if (satelliteCountHistory.size >= 5) {
        val recentCount = satelliteCountHistory.takeLast(3).average()
        val previousCount = satelliteCountHistory.dropLast(3).takeLast(3).let {
            if (it.isEmpty()) return@let 0.0
            it.average()
        }

        if (previousCount > 0) {
            val lossRatio = (previousCount - recentCount) / previousCount
            if (lossRatio > 0.5 && recentCount < minSatellitesForFix) {
                // Lost more than 50% of satellites and now below fix threshold
                score += 35f
            }
        }
    }

    // Final sanity check - reduce score if we still have reasonable satellite visibility
    if (status.totalSatellites >= minSatellitesForFix) {
        score *= 0.5f  // Halve the score if we still have 4+ satellites
    }

    return score.coerceIn(0f, 100f)
}

/**
 * Build enriched technical details from analysis
 */
internal fun GnssSatelliteMonitor.buildGnssTechnicalDetails(analysis: GnssAnomalyAnalysis): String {
    return buildString {
        // Summary assessment
        appendLine("=== Threat Assessment ===")
        appendLine("Spoofing Likelihood: ${String.format("%.0f", analysis.spoofingLikelihood)}%")
        appendLine("Jamming Likelihood: ${String.format("%.0f", analysis.jammingLikelihood)}%")

        if (analysis.isLikelyNormalOperation) {
            appendLine()
            appendLine("*** LIKELY NORMAL OPERATION ***")
            appendLine("Strong satellite fix with consistent multi-constellation data")
            appendLine("suggests legitimate GNSS signals.")
        }

        // Cross-Constellation Analysis
        appendLine()
        appendLine("=== Cross-Constellation Validation ===")
        appendLine("Constellations present: ${analysis.crossConstellationCount}")
        appendLine("Observed: ${analysis.observedConstellations.joinToString { it.code }}")
        if (analysis.missingConstellations.isNotEmpty()) {
            appendLine("Missing: ${analysis.missingConstellations.joinToString { it.code }}")
        }
        appendLine("Constellations consistent: ${if (analysis.crossConstellationConsistent) "Yes" else "No - anomaly detected"}")
        if (analysis.allConstellationsIdenticalSignals) {
            appendLine("WARNING: All constellations have identical signal strength - spoofing indicator")
        }
        if (analysis.crossConstellationSpoofingAdjustment != 0f) {
            val direction = if (analysis.crossConstellationSpoofingAdjustment > 0) "+" else ""
            appendLine("Cross-constellation adjustment: $direction${String.format("%.0f", analysis.crossConstellationSpoofingAdjustment)}%")
        }

        // Signal Analysis
        appendLine()
        appendLine("=== Signal Analysis ===")
        appendLine("Average C/N0: ${String.format("%.1f", analysis.currentCn0Mean)} dB-Hz")
        if (analysis.historicalCn0Mean > 0) {
            appendLine("Baseline C/N0: ${String.format("%.1f", analysis.historicalCn0Mean)} dB-Hz")
        }
        appendLine("Signal variance: ${String.format("%.2f", analysis.cn0Variance)} dB-Hz")

        // Explain variance assessment
        val varianceAssessment = when {
            analysis.cn0Variance < SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD -> "SUSPICIOUS - extremely uniform (< ${SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD})"
            analysis.cn0Variance < CN0_UNIFORMITY_WARNING_THRESHOLD -> "Low - worth monitoring"
            analysis.cn0Variance < 5.0 -> "Normal"
            else -> "High - likely multipath environment"
        }
        appendLine("Variance assessment: $varianceAssessment")

        if (analysis.cn0DeviationSigmas > 2) {
            appendLine("Signal deviation: ${String.format("%.1f", analysis.cn0DeviationSigmas)} sigma from baseline")
        }

        // Geometry Analysis
        appendLine()
        appendLine("=== Satellite Geometry ===")
        appendLine("Geometry score: ${String.format("%.0f", analysis.geometryScore * 100)}%")
        appendLine("Elevation distribution: ${analysis.elevationDistribution}")
        appendLine("Azimuth coverage: ${String.format("%.0f", analysis.azimuthCoverage)}% of sky")
        if (analysis.lowElevHighSignalCount > 0) {
            appendLine("Low-elev high-signal satellites: ${analysis.lowElevHighSignalCount}")
            appendLine("  (Physically implausible - strong spoofing indicator)")
        }

        // Clock Analysis
        if (analysis.driftTrend != DriftTrend.STABLE || analysis.driftJumpCount > 0) {
            appendLine()
            appendLine("=== Clock Analysis ===")
            appendLine("Drift trend: ${analysis.driftTrend.displayName}")
            appendLine("Drift jumps: ${analysis.driftJumpCount}")
            appendLine("Max drift: ${analysis.maxDriftInWindowNs / 1000} microseconds")
        }

        // Actionable recommendations
        appendLine()
        appendLine("=== Recommendations ===")
        when {
            analysis.jammingLikelihood >= 50 && !analysis.isLikelyNormalOperation -> {
                appendLine("- Move to an open sky area away from potential interference")
                appendLine("- Check for nearby RF interference sources")
                appendLine("- If issue persists, report to authorities")
            }
            analysis.spoofingLikelihood >= 50 && !analysis.isLikelyNormalOperation -> {
                appendLine("- Cross-check position with other sources (cellular, WiFi)")
                appendLine("- Compare with visual landmarks if possible")
                appendLine("- Document the anomaly for investigation")
            }
            analysis.isLikelyNormalOperation -> {
                appendLine("- No action needed - GNSS appears to be operating normally")
                appendLine("- Continue monitoring for changes")
            }
            else -> {
                appendLine("- Continue monitoring GNSS status")
                appendLine("- Consider environmental factors (buildings, trees, weather)")
            }
        }
    }
}

/**
 * Build contributing factors from analysis
 */
internal fun GnssSatelliteMonitor.buildGnssContributingFactors(analysis: GnssAnomalyAnalysis): List<String> {
    val factors = mutableListOf<String>()

    // Add spoofing indicators
    factors.addAll(analysis.spoofingIndicators)

    // Add jamming indicators
    factors.addAll(analysis.jammingIndicators)

    // Add geometry issues
    if (analysis.geometryScore < 0.5f) {
        factors.add("Poor satellite geometry (score: ${String.format("%.0f", analysis.geometryScore * 100)}%)")
    }

    // Add constellation issues
    if (analysis.constellationMatchScore < 70) {
        factors.add("Constellation coverage ${analysis.constellationMatchScore}% of expected")
    }

    // Add drift issues
    if (analysis.driftAnomalous) {
        factors.add("Clock drift anomaly (${analysis.driftTrend.displayName}, ${analysis.driftJumpCount} jumps)")
    }

    // Summary scores
    if (analysis.spoofingLikelihood >= 70) {
        factors.add("HIGH spoofing likelihood: ${String.format("%.0f", analysis.spoofingLikelihood)}%")
    } else if (analysis.spoofingLikelihood >= 40) {
        factors.add("Moderate spoofing likelihood: ${String.format("%.0f", analysis.spoofingLikelihood)}%")
    }

    if (analysis.jammingLikelihood >= 70) {
        factors.add("HIGH jamming likelihood: ${String.format("%.0f", analysis.jammingLikelihood)}%")
    } else if (analysis.jammingLikelihood >= 40) {
        factors.add("Moderate jamming likelihood: ${String.format("%.0f", analysis.jammingLikelihood)}%")
    }

    return factors
}
