package com.flockyou.monitoring

import android.location.GnssMeasurement
import android.location.GnssMeasurementsEvent
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.EXCELLENT_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MULTIPATH_MIN_RATIO
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MULTIPATH_SUPPRESS_ABOVE_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.STRONG_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.DriftTrend
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Raw GNSS measurement processing of GnssSatelliteMonitor.

@RequiresApi(Build.VERSION_CODES.N)
internal fun GnssSatelliteMonitor.processGnssMeasurements(event: GnssMeasurementsEvent) {
    val clock = event.clock
    val measurements = event.measurements

    var hasPseudorange = false
    var hasCarrierPhase = false
    var hasDoppler = false
    val multipathIndicators = mutableListOf<Int>()

    for (m in measurements) {
        val state = m.state
        if (state and GnssMeasurement.STATE_CODE_LOCK != 0) hasPseudorange = true
        if (state and GnssMeasurement.STATE_TOW_DECODED != 0) hasDoppler = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (m.accumulatedDeltaRangeState and GnssMeasurement.ADR_STATE_VALID != 0) {
                hasCarrierPhase = true
            }
        }
        multipathIndicators.add(m.multipathIndicator)
    }

    recordAgcFromEvent(event)

    // Track clock drift accumulation for enriched analysis
    // The receiver clock bias is fullBiasNanos (+ the sub-nanosecond biasNanos). biasNanos
    // alone truncates to 0, so drift was always 0 and CLOCK_ANOMALY could never fire.
    // The discontinuity count is passed so ordinary receiver clock resets restart the
    // tracking instead of being counted as jumps.
    if (clock.hasFullBiasNanos()) {
        val subNsBias = if (clock.hasBiasNanos()) clock.biasNanos else 0.0
        val currentBias = clock.fullBiasNanos + subNsBias.toLong()
        trackClockDriftAccumulation(currentBias, clock.hardwareClockDiscontinuityCount)
    }

    // Clock anomalies from measurements - only report if extremely severe
    // Single clock jumps are common during receiver mode changes, cold starts, etc.
    if (clockDriftHistory.isNotEmpty()) {
        val lastDrift = clockDriftHistory.last()
        val jumpCount = countDriftJumps()
        val driftTrend = if (abs(lastDrift) > maxClockDriftNs) analyzeDriftTrend() else DriftTrend.STABLE
        if (abs(lastDrift) > maxClockDriftNs * 10 && jumpCount > 10 && driftTrend == DriftTrend.ERRATIC) {
            reportAnomaly(
                type = GnssAnomalyType.CLOCK_ANOMALY,
                description = "Severe clock discontinuity detected - trend: ${driftTrend.displayName}",
                technicalDetails = "Clock drift: ${abs(lastDrift)}ns (threshold: ${maxClockDriftNs * 10}ns)\n" +
                    "Cumulative drift: ${cumulativeClockDriftNs / 1_000_000}ms\n" +
                    "Jump count: $jumpCount",
                confidence = AnomalyConfidence.HIGH,
                contributingFactors = listOf(
                    "Clock bias jumped ${abs(lastDrift) / 1_000_000}ms",
                    "Drift trend: ${driftTrend.displayName}",
                    "Total jumps: $jumpCount"
                )
            )
        }
    }

    val measurementData = GnssMeasurementData(
        clockBiasNs = clock.biasNanos,
        clockDriftNsPerSec = clock.driftNanosPerSecond,
        clockDiscontinuityCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            clock.hardwareClockDiscontinuityCount else null,
        measurementCount = measurements.size,
        hasPseudorange = hasPseudorange,
        hasCarrierPhase = hasCarrierPhase,
        hasDoppler = hasDoppler,
        multipathIndicators = multipathIndicators
    )

    _measurements.value = measurementData

    // Check for severe multipath - but suppress in most cases
    // IMPORTANT: Multipath is NORMAL and EXPECTED in:
    // - Urban environments (buildings reflect signals)
    // - Indoor locations (walls, ceilings, floors)
    // - Near water, vehicles, or metal structures
    // - Areas with trees or vegetation
    //
    // Multipath should ONLY be flagged as "severe" if:
    // 1. It's actually degrading position accuracy (low satellite count in fix)
    // 2. It affects multiple constellations uniformly (suggests attack vs. environment)
    // 3. The multipath pattern is inconsistent with the environment
    val severeMultipath = multipathIndicators.count {
        it == GnssMeasurement.MULTIPATH_INDICATOR_DETECTED
    }
    val multipathRatio = if (measurements.isNotEmpty()) severeMultipath.toFloat() / measurements.size else 0f
    val currentStatus = _gnssStatus.value

    // Determine fix quality - the more satellites used, the less concerning multipath is
    val satellitesUsedInFix = currentStatus?.satellitesUsedInFix ?: 0
    val hasFix = currentStatus?.hasFix == true
    val hasGoodFix = satellitesUsedInFix >= GOOD_FIX_SATELLITES
    val hasExcellentFix = satellitesUsedInFix >= EXCELLENT_FIX_SATELLITES
    val hasStrongFix = satellitesUsedInFix >= STRONG_FIX_SATELLITES

    // Check if multipath is affecting position quality
    // With many satellites (15+), multipath doesn't matter - receiver can exclude bad signals
    val multipathAffectingQuality = !hasFix ||
        (satellitesUsedInFix < MULTIPATH_SUPPRESS_ABOVE_SATELLITES && !hasGoodFix)

    // Analyze multipath pattern across constellations
    val constellationMultipathCounts = mutableMapOf<ConstellationType, Pair<Int, Int>>() // (multipath, total)
    val currentSatellites = _satellites.value
    measurements.forEachIndexed { index, m ->
        val svid = m.svid
        val constellation = mapConstellationType(m.constellationType)
        val current = constellationMultipathCounts.getOrDefault(constellation, Pair(0, 0))
        val hasMultipath = multipathIndicators.getOrNull(index) == GnssMeasurement.MULTIPATH_INDICATOR_DETECTED
        constellationMultipathCounts[constellation] = Pair(
            current.first + if (hasMultipath) 1 else 0,
            current.second + 1
        )
    }

    // Check if multipath affects ALL constellations similarly (suggests attack)
    // vs. varying by constellation (suggests natural environment)
    val constellationMultipathRatios = constellationMultipathCounts
        .filter { it.value.second >= 3 }  // Need at least 3 satellites per constellation
        .mapValues { it.value.first.toFloat() / it.value.second }

    val allConstellationsAffectedSimilarly = if (constellationMultipathRatios.size >= 2) {
        val ratios = constellationMultipathRatios.values.toList()
        val minRatio = ratios.minOrNull() ?: 0f
        val maxRatio = ratios.maxOrNull() ?: 0f
        // If all constellations have similar multipath (within 20%), it's suspicious
        maxRatio - minRatio < 0.2f && minRatio > 0.7f
    } else false

    // Build detailed multipath analysis for description
    val affectedConstellationDetails = constellationMultipathCounts
        .filter { it.value.first > 0 }
        .map { "${it.key.code}: ${it.value.first}/${it.value.second}" }
        .joinToString(", ")

    // Only report multipath if ALL these conditions are met:
    // 1. Extremely high multipath ratio (>85% of ALL measurements)
    // 2. We have enough satellites to be meaningful (>4)
    // 3. Multipath is actually affecting position quality (NOT having a good fix)
    // 4. Satellites used in fix is low enough to be concerning
    // 5. Pattern suggests attack (all constellations affected similarly) OR no fix at all
    val shouldReportMultipath = multipathRatio > MULTIPATH_MIN_RATIO &&
        measurements.size >= minSatellitesForFix &&
        multipathAffectingQuality &&
        !hasStrongFix &&  // Never report with 30+ satellites
        (allConstellationsAffectedSimilarly || !hasFix)

    if (shouldReportMultipath) {
        val environmentContext = when {
            hasExcellentFix -> "Note: Good fix quality suggests normal urban multipath"
            hasGoodFix -> "Note: Moderate fix quality, multipath impact limited"
            hasFix -> "Multipath may be affecting position accuracy"
            else -> "Multipath preventing position fix - move to open sky area"
        }

        val userAction = when {
            !hasFix -> "Move to an open sky area away from buildings and obstacles"
            satellitesUsedInFix < minSatellitesForFix -> "Position accuracy degraded - consider moving to open area"
            else -> "Position fix maintained despite multipath - no action needed"
        }

        reportAnomaly(
            type = GnssAnomalyType.MULTIPATH_SEVERE,
            description = if (!hasFix) {
                "Multipath interference preventing position fix"
            } else if (allConstellationsAffectedSimilarly) {
                "Unusual multipath pattern - all constellations affected uniformly"
            } else {
                "Elevated multipath interference detected"
            },
            technicalDetails = buildString {
                appendLine("Multipath: $severeMultipath/${measurements.size} signals (${String.format("%.0f", multipathRatio * 100)}%)")
                appendLine("Satellites used in fix: $satellitesUsedInFix")
                appendLine("By constellation: $affectedConstellationDetails")
                appendLine("All constellations similar: $allConstellationsAffectedSimilarly")
                appendLine()
                appendLine(environmentContext)
                appendLine("Recommendation: $userAction")
            },
            confidence = when {
                !hasFix && allConstellationsAffectedSimilarly -> AnomalyConfidence.MEDIUM
                !hasFix -> AnomalyConfidence.LOW
                allConstellationsAffectedSimilarly -> AnomalyConfidence.LOW
                else -> AnomalyConfidence.LOW
            },
            contributingFactors = listOfNotNull(
                if (!hasFix) "No position fix available" else null,
                if (allConstellationsAffectedSimilarly) "All constellations affected uniformly (unusual)" else null,
                "Likely environment: urban canyon, indoor, or near reflective surfaces",
                "Recommendation: $userAction"
            )
        )
    }
}

/**
 * Read the receiver AGC level from a measurements event: the per-band list on API 33+
 * (reported even when no satellite is tracked), else the per-measurement value (API 26+).
 */
@RequiresApi(Build.VERSION_CODES.N)
@Suppress("DEPRECATION")
private fun GnssSatelliteMonitor.recordAgcFromEvent(event: GnssMeasurementsEvent) {
    val levels: List<Double> = try {
        val perBand = if (Build.VERSION.SDK_INT >= 33) {
            event.gnssAutomaticGainControls.map { it.levelDb }
        } else emptyList()
        perBand.ifEmpty {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                event.measurements.filter { it.hasAutomaticGainControlLevelDb() }
                    .map { it.automaticGainControlLevelDb }
            } else emptyList()
        }
    } catch (e: Exception) {
        Log.d(TAG, "AGC unavailable: ${e.message}")
        emptyList()
    }
    if (levels.isEmpty()) return
    recordAgcSample(levels.average(), System.currentTimeMillis(), _gnssStatus.value?.hasFix == true)
}
