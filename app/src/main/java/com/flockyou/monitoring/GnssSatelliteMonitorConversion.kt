package com.flockyou.monitoring

import com.flockyou.detection.gnss.GnssBaroAltitudeCheck
import com.flockyou.detection.gnss.GnssCn0Flatness
import com.flockyou.detection.gnss.GnssPositionCrossCheck
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.CORROBORATION_WINDOW_MS
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.STRONG_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.DriftTrend
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

// Anomaly analysis building and detail text of GnssSatelliteMonitor.

/** Mean C/N0 step between consecutive frames that counts as a spike or drop. */
private const val CN0_STEP_DB = 10.0
private const val CN0_STEP_WINDOW_MS = 120_000L
private const val CLOCK_STEP_WINDOW_MS = 300_000L

/** Residual clock rate change (ns/s per sample) that counts as a trend. */
private const val CLOCK_RATE_TREND_NS_PER_S = 50.0

private fun fmt(format: String, vararg args: Any?): String = String.format(Locale.US, format, *args)

/**
 * Build the enriched analysis attached to a reported anomaly (UI detail and LLM prompt).
 * Every figure comes from what the monitor measured for this frame: the spoofing score and
 * indicators from [evaluateSpoofing][SpoofingEvaluation], the jamming figure from the
 * interference grading. Call under the monitor's lock.
 */
internal fun GnssSatelliteMonitor.buildGnssAnalysis(
    satellites: List<SatelliteInfo>,
    status: GnssEnvironmentStatus,
    spoofing: SpoofingEvaluation,
    interference: InterferenceState?,
    nowMs: Long
): GnssAnomalyAnalysis {
    val match = spoofing.constellationMatch
    val flat = spoofing.flatness

    // C/N0 against this session's own history
    val cn0Values = satellites.map { it.cn0DbHz.toDouble() }
    val currentMean = if (cn0Values.isNotEmpty()) cn0Values.average() else 0.0
    val cn0Variance = calculateVariance(cn0Values)
    val baseline = timeline.longBaseline()
    val baselineMean = baseline?.first ?: 0.0
    val baselineStdDev = baseline?.second ?: 0.0
    // A floor of 1 dB on the spread: a very steady history must not turn a 2 dB change into "10 sigma"
    val cn0DeviationSigmas = if (baseline != null) abs(currentMean - baselineMean) / baselineStdDev.coerceAtLeast(1.0) else 0.0
    val cn0Anomalous = cn0DeviationSigmas > 3.0
    val (signalSpikeCount, signalDropCount) = timeline.countSteps(nowMs, CN0_STEP_WINDOW_MS, CN0_STEP_DB)

    val weakUniform = flat.verdict == GnssCn0Flatness.Verdict.WEAK_UNIFORM
    val cn0TooUniform = flat.isSuspicious
    val uniformityScore = (cn0Variance / 20.0).coerceIn(0.0, 1.0).toFloat()

    // Receiver clock
    val clockSteps = clockAnalyzer.stepsWithin(nowMs, CLOCK_STEP_WINDOW_MS)
    val rateTrend = clockAnalyzer.rateTrendNsPerSecond()
    val driftTrend = when {
        clockSteps.size >= 3 -> DriftTrend.ERRATIC
        rateTrend > CLOCK_RATE_TREND_NS_PER_S -> DriftTrend.INCREASING
        rateTrend < -CLOCK_RATE_TREND_NS_PER_S -> DriftTrend.DECREASING
        else -> DriftTrend.STABLE
    }

    // Geometry
    val (elevDistribution, azimuthCoverage) = analyzeGeometry(satellites)
    val pdop = status.pdop
    val geometryScore = when {
        pdop != null -> (1f - (pdop - 1f) / 9f).coerceIn(0f, 1f)   // PDOP 1 = 100 %, 10 or worse = 0 %
        else -> (azimuthCoverage / 100f).coerceIn(0f, 1f)
    }

    // Jamming
    val assessment = interference?.assessment
    val jammingLikelihood = when {
        assessment == null || assessment.type == null -> 0f
        assessment.type == GnssAnomalyType.SUDDEN_SIGNAL_LOSS -> 15f
        else -> when (assessment.confidence) {
            AnomalyConfidence.CRITICAL -> 95f
            AnomalyConfidence.HIGH -> 75f
            AnomalyConfidence.MEDIUM -> 50f
            AnomalyConfidence.LOW -> 25f
        }
    }
    val jammingIndicators = mutableListOf<String>()
    if (assessment != null && assessment.type != null) {
        jammingIndicators.add(assessment.description)
        if (assessment.agcEvidence) jammingIndicators.add("Receiver gain fell at the same time as the signals")
        if (assessment.stationaryEvidence) jammingIndicators.add("The device was not moving when the signals went")
    }

    // Environment
    val environment = assessEnvironmentContext(satellites, status, nowMs)
    val constellationCount = match.observed.size
    val indoorLoss = weakUniform || (assessment != null && assessment.agcCounterEvidence) || environment.likelyIndoor
    val urbanMultipath = environment.likelyUrbanCanyon
    val nothingFound = spoofing.score < GnssCheckThresholds.LOW && jammingLikelihood == 0f
    val isLikelyNormalOperation = nothingFound && status.satellitesUsedInFix >= GOOD_FIX_SATELLITES &&
        constellationCount >= 2

    // False positive likelihood. Each term is something measured that explains the
    // observation without an attack. A healthy fix is deliberately NOT one of them: a
    // spoofer's whole purpose is to hand the receiver a healthy-looking fix.
    val fpIndicators = mutableListOf<String>()
    var fpLikelihood = 0f
    if (weakUniform) {
        fpIndicators.add(fmt("Uniformly weak signals (mean %.1f dB-Hz): attenuation by a building, not a transmitter", flat.meanCn0DbHz))
        fpLikelihood += 40f
    }
    if (assessment != null && assessment.agcCounterEvidence) {
        fpIndicators.add("Receiver gain did not fall while the signals did: a jammer would have pushed it down")
        fpLikelihood += 40f
    }
    if (interference != null && interference.episode.stationaryAtOnset == false) {
        fpIndicators.add("The device was moving when the signals fell (entering a building, tunnel or garage)")
        fpLikelihood += 25f
    }
    if (urbanMultipath) {
        fpIndicators.add("The receiver flags most signals as reflected (built-up surroundings)")
        fpLikelihood += 20f
    }
    if (environment.likelyNaturalObstruction) {
        fpIndicators.add("Only high satellites are received (partial sky view)")
        fpLikelihood += 15f
    }
    if (isLikelyNormalOperation) {
        fpIndicators.add("No spoofing or jamming indicator in this frame")
        fpLikelihood += 30f
    }
    if (spoofing.score >= GnssCheckThresholds.HIGH || jammingLikelihood >= 70f) fpLikelihood *= 0.3f
    fpLikelihood = fpLikelihood.coerceIn(0f, 95f)

    val jump = lastJump?.takeIf { nowMs - it.timeMs in 0..CORROBORATION_WINDOW_MS }

    // Independent cross-checks
    val checks = spoofing.crossChecks
    val positionCheck = checks.position?.takeIf { it.state != GnssPositionCrossCheck.State.NOT_ASSESSABLE }
    val altitudeCheck = checks.altitude?.takeIf { it.verdict == GnssBaroAltitudeCheck.Verdict.MISMATCH }

    return GnssAnomalyAnalysis(
        expectedConstellations = match.expected,
        observedConstellations = match.observed,
        missingConstellations = match.missing,
        unexpectedConstellation = match.unexpected.isNotEmpty(),
        constellationMatchScore = match.matchScore,
        historicalCn0Mean = baselineMean,
        historicalCn0StdDev = baselineStdDev,
        currentCn0Mean = currentMean,
        cn0DeviationSigmas = cn0DeviationSigmas,
        cn0Anomalous = cn0Anomalous,
        cn0TooUniform = cn0TooUniform,
        cn0Variance = cn0Variance,
        cumulativeDriftNs = clockAnalyzer.cumulativeResidualNs,
        driftTrend = driftTrend,
        driftAnomalous = clockSteps.isNotEmpty(),
        maxDriftInWindowNs = clockAnalyzer.maxStepNs(),
        driftJumpCount = clockSteps.size,
        geometryScore = geometryScore,
        elevationDistribution = elevDistribution,
        azimuthCoverage = azimuthCoverage,
        lowElevHighSignalCount = spoofing.lowElevHighSignal.size,
        uniformityScore = uniformityScore,
        signalSpikeCount = signalSpikeCount,
        signalDropCount = signalDropCount,
        spoofingLikelihood = spoofing.score,
        jammingLikelihood = jammingLikelihood,
        spoofingIndicators = spoofing.indicators,
        jammingIndicators = jammingIndicators,
        crossConstellationCount = constellationCount,
        // "Consistent" = the constellations do not each show the same flat strength
        crossConstellationConsistent = spoofing.evidence.flatConstellations < 2,
        allConstellationsIdenticalSignals = spoofing.evidence.flatConstellations >= 2 &&
            spoofing.evidence.flatConstellations >= constellationCount,
        crossConstellationSpoofingAdjustment = 0f,
        falsePositiveLikelihood = fpLikelihood,
        fpIndicators = fpIndicators,
        isLikelyNormalOperation = isLikelyNormalOperation,
        isLikelyUrbanMultipath = urbanMultipath,
        isLikelyIndoorSignalLoss = indoorLoss,
        totalSatellitesVisible = status.totalSatellites,
        satellitesUsedInFix = status.satellitesUsedInFix,
        hasFix = status.hasFix,
        hdop = status.hdop,
        pdop = status.pdop,
        environmentType = environment.signalCharacteristic,
        environmentConfidence = 1f - environment.falsePositiveSuppression,
        environmentGuidance = environment.userGuidance,
        cn0StdDevDb = if (flat.satellites > 0) flat.stdDevDb else sqrt(cn0Variance),
        agcDropDb = interference?.agcDropDb ?: spoofing.agcDropDb,
        positionJumpMeters = jump?.magnitude,
        networkPositionChecked = positionCheck != null,
        networkPositionOffsetM = positionCheck?.latest?.distanceM,
        networkPositionAllowanceM = positionCheck?.latest?.allowanceM,
        networkPositionSustained = checks.positionSustained,
        dopplerCommonMode = checks.dopplerCommonMode,
        codeCarrierMismatch = checks.codeCarrierMismatch,
        dualBandFinding = checks.dualBand?.takeIf { it.isSuspicious }?.verdict?.name,
        altitudeMismatchM = altitudeCheck?.let { it.gnssChangeM - it.baroChangeM }
    )
}

/** Score bands of the spoofing scorer, under short names for this file. */
private object GnssCheckThresholds {
    const val LOW = com.flockyou.detection.gnss.GnssSpoofingScorer.LOW_THRESHOLD
    const val HIGH = com.flockyou.detection.gnss.GnssSpoofingScorer.HIGH_THRESHOLD
}

/**
 * Technical detail text of an anomaly. States only what was measured.
 */
internal fun GnssSatelliteMonitor.buildGnssTechnicalDetails(analysis: GnssAnomalyAnalysis): String {
    return buildString {
        appendLine("=== Threat Assessment ===")
        appendLine(fmt("Spoofing Likelihood: %.0f%%", analysis.spoofingLikelihood))
        appendLine(fmt("Jamming Likelihood: %.0f%%", analysis.jammingLikelihood))
        appendLine("Satellites tracked / used in fix: ${analysis.totalSatellitesVisible} / ${analysis.satellitesUsedInFix}")

        appendLine()
        appendLine("=== Constellations ===")
        appendLine("Observed: ${analysis.observedConstellations.joinToString { it.code }}")
        if (analysis.missingConstellations.isNotEmpty()) {
            appendLine("Missing: ${analysis.missingConstellations.joinToString { it.code }}")
        }
        if (analysis.allConstellationsIdenticalSignals) {
            appendLine("Every constellation shows the same flat signal strength")
        }

        appendLine()
        appendLine("=== Signal Analysis ===")
        appendLine(fmt("Average C/N0: %.1f dB-Hz", analysis.currentCn0Mean))
        if (analysis.historicalCn0Mean > 0) {
            appendLine(fmt("Session baseline C/N0: %.1f dB-Hz", analysis.historicalCn0Mean))
        }
        appendLine(fmt("Spread across satellites: %.1f dB (standard deviation)", analysis.cn0StdDevDb))
        val spread = when {
            analysis.cn0TooUniform -> fmt("flat across the sky (open sky is 3-6 dB; flat is at most %.1f dB)", GnssCn0Flatness.FLAT_STDDEV_DB)
            analysis.cn0StdDevDb > 8.0 -> "wide - obstructed or reflected signals"
            else -> "normal"
        }
        appendLine("Spread assessment: $spread")
        analysis.agcDropDb?.let { appendLine(fmt("Receiver gain change: %.1f dB", -it)) }

        appendLine()
        appendLine("=== Satellite Geometry ===")
        analysis.pdop?.let { appendLine(fmt("PDOP: %.1f (computed from the satellites used in the fix)", it)) }
        appendLine("Elevation distribution: ${analysis.elevationDistribution}")
        appendLine(fmt("Azimuth coverage: %.0f%% of sky", analysis.azimuthCoverage))
        if (analysis.lowElevHighSignalCount > 0) {
            appendLine("Strong signals at the horizon: ${analysis.lowElevHighSignalCount}")
        }
        analysis.positionJumpMeters?.let { appendLine(fmt("Recent position discontinuity: %.0f", it)) }

        if (analysis.driftJumpCount > 0 || analysis.driftTrend != DriftTrend.STABLE) {
            appendLine()
            appendLine("=== Clock Analysis ===")
            appendLine("Clock trend: ${analysis.driftTrend.displayName}")
            appendLine("Unexplained clock steps (5 min): ${analysis.driftJumpCount}")
            appendLine("Largest step: ${analysis.maxDriftInWindowNs / 1000} microseconds")
        }

        val offset = analysis.networkPositionOffsetM
        val allowance = analysis.networkPositionAllowanceM
        if (offset != null || analysis.dopplerCommonMode || analysis.codeCarrierMismatch ||
            analysis.dualBandFinding != null || analysis.altitudeMismatchM != null
        ) {
            appendLine()
            appendLine("=== Independent Cross-Checks ===")
            if (offset != null && allowance != null) {
                appendLine(
                    fmt(
                        "GNSS against network-derived position (cell/Wi-Fi): %.0f m apart, %.0f m allowed%s",
                        offset, allowance,
                        when {
                            analysis.networkPositionSustained -> " - disagreeing over several network fixes"
                            offset > allowance -> " - latest comparison disagrees"
                            else -> " - consistent"
                        }
                    )
                )
            }
            if (analysis.dopplerCommonMode) appendLine("Doppler changes are common to every satellite")
            if (analysis.codeCarrierMismatch) appendLine("Code range change disagrees with the carrier Doppler")
            when (analysis.dualBandFinding) {
                "SECOND_BAND_MISSING" -> appendLine("Satellites strong on L1 are not received on their second frequency")
                "BAND_GAP_SHIFT" -> appendLine("L1 became stronger against the second frequency across the sky")
                else -> {}
            }
            analysis.altitudeMismatchM?.let {
                appendLine(fmt("GNSS altitude change differs from the pressure sensor's by %+.0f m", it))
            }
        }

        if (analysis.fpIndicators.isNotEmpty()) {
            appendLine()
            appendLine("=== Innocent Explanations ===")
            analysis.fpIndicators.forEach { appendLine("- $it") }
        }

        appendLine()
        appendLine("=== Recommendations ===")
        when {
            analysis.jammingLikelihood >= 50 -> {
                appendLine("- Move to open sky and see whether the signals return")
                appendLine("- If they stay lost under open sky, something nearby is transmitting on the GNSS band")
            }
            analysis.spoofingLikelihood >= 50 -> {
                appendLine("- Do not rely on the reported position or time")
                appendLine("- Compare the map position with what you can see around you")
                if (!analysis.networkPositionChecked) {
                    appendLine("- No network-derived position (cell/Wi-Fi) was available to compare the GNSS position with")
                }
            }
            analysis.isLikelyNormalOperation -> appendLine("- No action needed")
            else -> {
                appendLine("- Keep monitoring")
                appendLine("- Buildings, trees and vehicles change reception without any attack")
            }
        }
    }
}

/**
 * Contributing factors of an anomaly: the measured indicators, then summary lines.
 */
internal fun GnssSatelliteMonitor.buildGnssContributingFactors(analysis: GnssAnomalyAnalysis): List<String> {
    val factors = mutableListOf<String>()
    factors.addAll(analysis.spoofingIndicators)
    factors.addAll(analysis.jammingIndicators)

    if (analysis.driftAnomalous) {
        factors.add("Receiver clock: ${analysis.driftJumpCount} unexplained step(s) in 5 minutes")
    }
    if (analysis.spoofingLikelihood >= 60) {
        factors.add(fmt("HIGH spoofing likelihood: %.0f%%", analysis.spoofingLikelihood))
    } else if (analysis.spoofingLikelihood >= 40) {
        factors.add(fmt("Moderate spoofing likelihood: %.0f%%", analysis.spoofingLikelihood))
    }
    if (analysis.jammingLikelihood >= 70) {
        factors.add(fmt("HIGH jamming likelihood: %.0f%%", analysis.jammingLikelihood))
    } else if (analysis.jammingLikelihood >= 40) {
        factors.add(fmt("Moderate jamming likelihood: %.0f%%", analysis.jammingLikelihood))
    }
    if (analysis.satellitesUsedInFix >= STRONG_FIX_SATELLITES) {
        factors.add("Note: a strong fix does not rule spoofing out - a spoofer provides one")
    }
    return factors
}
