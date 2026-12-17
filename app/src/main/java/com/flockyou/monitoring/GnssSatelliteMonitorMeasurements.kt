package com.flockyou.monitoring

import android.location.GnssMeasurement
import android.location.GnssMeasurementsEvent
import android.os.Build
import android.util.Log
import com.flockyou.data.GnssPattern
import com.flockyou.detection.gnss.GnssAgcTracker
import com.flockyou.detection.gnss.GnssClockAnalyzer
import com.flockyou.detection.gnss.GnssRawConsistency
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MULTIPATH_MIN_RATIO
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MULTIPATH_SUPPRESS_ABOVE_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.STRONG_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEventType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData
import java.util.Locale

// Raw GNSS measurement processing of GnssSatelliteMonitor: receiver clock, AGC, multipath,
// and the per-signal inputs of the raw-measurement consistency checks.

/** GnssMeasurement.STATE_TOW_KNOWN (API 29); the bit is simply never set on older versions. */
private const val STATE_TOW_KNOWN = 16384

/** GnssMeasurement.STATE_GLO_TOD_KNOWN (API 29); never set on older versions. */
private const val STATE_GLO_TOD_KNOWN = 32768

/** A stated pseudorange-rate uncertainty above this (m/s) is a placeholder, not a measurement. */
private const val MAX_USABLE_RATE_UNCERTAINTY_MPS = 10.0

/** Bias steps within this window that together make a HIGH report. */
private const val CLOCK_STEP_BURST_WINDOW_MS = 60_000L
private const val CLOCK_STEP_BURST_COUNT = 3

internal fun GnssSatelliteMonitor.processGnssMeasurements(event: GnssMeasurementsEvent) {
    val gnssClock = event.clock
    val measurements = event.measurements
    val nowMs = clock()
    // The receiver's own timestamp of the epoch (API 29+, when the chipset sets it)
    val hardwareElapsedNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && gnssClock.hasElapsedRealtimeNanos()) {
        gnssClock.elapsedRealtimeNanos
    } else null
    clockTimeCheckAvailable = hardwareElapsedNs != null

    var hasPseudorange = false
    var hasCarrierPhase = false
    var hasDoppler = false
    val multipathIndicators = ArrayList<Int>(measurements.size)
    val multipathByConstellation = HashMap<ConstellationType, Pair<Int, Int>>() // (flagged, total)

    for (m in measurements) {
        val state = m.state
        // A pseudorange needs code lock and a time of week (decoded or otherwise known)
        if (state and GnssMeasurement.STATE_CODE_LOCK != 0 &&
            state and (GnssMeasurement.STATE_TOW_DECODED or STATE_TOW_KNOWN) != 0
        ) hasPseudorange = true
        // Doppler is the pseudorange rate; receivers that do not measure it state no usable uncertainty
        val rateUncertainty = m.pseudorangeRateUncertaintyMetersPerSecond
        if (rateUncertainty.isFinite() && rateUncertainty > 0.0 && rateUncertainty < MAX_USABLE_RATE_UNCERTAINTY_MPS) {
            hasDoppler = true
        }
        if (m.accumulatedDeltaRangeState and GnssMeasurement.ADR_STATE_VALID != 0) hasCarrierPhase = true

        val flagged = m.multipathIndicator == GnssMeasurement.MULTIPATH_INDICATOR_DETECTED
        multipathIndicators.add(m.multipathIndicator)
        val constellation = mapConstellationType(m.constellationType)
        val counts = multipathByConstellation[constellation] ?: Pair(0, 0)
        multipathByConstellation[constellation] = Pair(counts.first + if (flagged) 1 else 0, counts.second + 1)
    }

    val agcLevels = readAgcLevels(event)

    var firstEvent = false
    synchronized(lock) {
        if (!rawMeasurementsSupported) {
            rawMeasurementsSupported = true
            firstEvent = true
        }
        val healthy = receptionHealthy()
        agcLevels.forEach { (band, level) -> recordAgcSample(band, level, nowMs, healthy) }
    }
    if (firstEvent) {
        addTimelineEvent(
            type = GnssEventType.MEASUREMENTS_AVAILABLE,
            title = "Raw GNSS Measurements Available",
            description = "Receiver clock" + (if (agcLevels.isNotEmpty()) ", gain (AGC)" else "") +
                (if (patternEnabled(GnssPattern.RAW_MEASUREMENT_CONSISTENCY)) {
                    ", multipath and raw-measurement consistency"
                } else " and multipath") + " checks are running" +
                if (hardwareElapsedNs == null) {
                    ". GNSS time is not checked against the phone's clock: the receiver gives no hardware timestamp"
                } else ""
        )
    }

    // The receiver clock bias is fullBiasNanos plus the sub-nanosecond biasNanos; biasNanos
    // alone is always within +-1 ns and says nothing.
    if (gnssClock.hasFullBiasNanos()) {
        processClockSample(
            timeNanos = gnssClock.timeNanos,
            fullBiasNanos = gnssClock.fullBiasNanos,
            biasNanos = if (gnssClock.hasBiasNanos()) gnssClock.biasNanos else 0.0,
            discontinuityCount = gnssClock.hardwareClockDiscontinuityCount,
            // Without the hardware timestamp the GNSS-time-against-phone-clock check is
            // skipped, not run on callback arrival time (see GnssClockAnalyzer.addSample)
            elapsedRealtimeNanos = hardwareElapsedNs,
            nowMs = nowMs
        )
    }

    _measurements.value = GnssMeasurementData(
        clockBiasNs = if (gnssClock.hasBiasNanos()) gnssClock.biasNanos else null,
        clockDriftNsPerSec = if (gnssClock.hasDriftNanosPerSecond()) gnssClock.driftNanosPerSecond else null,
        clockDiscontinuityCount = gnssClock.hardwareClockDiscontinuityCount,
        measurementCount = measurements.size,
        hasPseudorange = hasPseudorange,
        hasCarrierPhase = hasCarrierPhase,
        hasDoppler = hasDoppler,
        multipathIndicators = multipathIndicators
    )

    processMultipath(multipathByConstellation, nowMs)

    if (patternEnabled(GnssPattern.RAW_MEASUREMENT_CONSISTENCY)) {
        processRawEpoch(buildRawEpoch(event, nowMs))
    }
}

/**
 * Convert one measurements event into the plain input of [GnssRawConsistency] (API 24 fields
 * only). Validity is decided here from the receiver's own flags:
 *  - the transmit time counts only with code lock and a decoded or known time of week
 *    (GLONASS: time of day), and not when the receiver flags the signal as multipath;
 *  - the pseudorange rate has no flag of its own; its stated uncertainty is passed on and
 *    [GnssRawConsistency] ignores rates whose uncertainty is missing or too large.
 * The direction of each satellite comes from the latest GnssStatus frame, for satellites the
 * receiver has almanac or ephemeris for.
 */
private fun GnssSatelliteMonitor.buildRawEpoch(event: GnssMeasurementsEvent, nowMs: Long): GnssRawConsistency.Epoch {
    val directions = _satellites.value
        .filter { it.hasEphemeris || it.hasAlmanac }
        .associateBy({ it.constellation to it.svid }, { it.azimuthDegrees to it.elevationDegrees })
    val measurements = event.measurements.map { m ->
        val constellation = mapConstellationType(m.constellationType)
        val band = GnssAgcTracker.bandOf(if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else null)
        val state = m.state
        val timeKnown = state and (GnssMeasurement.STATE_TOW_DECODED or STATE_TOW_KNOWN) != 0 ||
            (constellation == ConstellationType.GLONASS &&
                state and (GnssMeasurement.STATE_GLO_TOD_DECODED or STATE_GLO_TOD_KNOWN) != 0)
        val direction = directions[constellation to m.svid]
        GnssRawConsistency.Measurement(
            key = "${constellation.code}${m.svid} $band",
            receivedSvTimeNanos = m.receivedSvTimeNanos,
            receivedSvTimeUncertaintyNanos = m.receivedSvTimeUncertaintyNanos,
            timeOffsetNanos = m.timeOffsetNanos,
            pseudorangeRateMps = m.pseudorangeRateMetersPerSecond,
            pseudorangeRateUncertaintyMps = m.pseudorangeRateUncertaintyMetersPerSecond,
            timeValid = state and GnssMeasurement.STATE_CODE_LOCK != 0 && timeKnown &&
                m.multipathIndicator != GnssMeasurement.MULTIPATH_INDICATOR_DETECTED,
            azimuthDeg = direction?.first?.toDouble(),
            elevationDeg = direction?.second?.toDouble()
        )
    }
    return GnssRawConsistency.Epoch(
        nowMs = nowMs,
        timeNanos = event.clock.timeNanos,
        discontinuityCount = event.clock.hardwareClockDiscontinuityCount,
        measurements = measurements,
        driftNanosPerSecond = if (event.clock.hasDriftNanosPerSecond()) event.clock.driftNanosPerSecond else null
    )
}

/**
 * Feed one receiver clock sample to [GnssClockAnalyzer] and report what it finds (the
 * CLOCK_ANOMALY pattern).
 *
 *  - GNSS time stepping against the phone's monotonic clock while a fix is held: HIGH. Only
 *    with the receiver's hardware timestamp ([elapsedRealtimeNanos] not null).
 *  - A burst of bias steps (three within a minute): HIGH.
 *  - A single bias step of at least the "clock step" slider value (default 1 ms): MEDIUM.
 *  - A smaller single step is not reported by itself; it counts as spoofing evidence for a
 *    minute (see evaluateSpoofing).
 *
 * Steps the receiver announces through its hardware discontinuity count are never counted.
 */
internal fun GnssSatelliteMonitor.processClockSample(
    timeNanos: Long,
    fullBiasNanos: Long,
    biasNanos: Double,
    discontinuityCount: Int?,
    elapsedRealtimeNanos: Long?,
    nowMs: Long
) {
    synchronized(lock) {
        if (!patternEnabled(GnssPattern.CLOCK_ANOMALY)) return
        val steps = clockAnalyzer.addSample(
            timeNanos = timeNanos,
            fullBiasNanos = fullBiasNanos,
            biasNanos = biasNanos,
            discontinuityCount = discontinuityCount,
            elapsedRealtimeNanos = elapsedRealtimeNanos,
            hasFix = _gnssStatus.value?.hasFix == true,
            nowMs = nowMs
        )
        for (step in steps) {
            val burst = clockAnalyzer.stepsWithin(nowMs, CLOCK_STEP_BURST_WINDOW_MS)
                .count { it.kind == GnssClockAnalyzer.StepKind.BIAS_STEP }
            val isTimeStep = step.kind == GnssClockAnalyzer.StepKind.GNSS_TIME_STEP
            val confidence = when {
                isTimeStep -> AnomalyConfidence.HIGH
                burst >= CLOCK_STEP_BURST_COUNT -> AnomalyConfidence.HIGH
                step.magnitudeNs >= maxClockDriftNs -> AnomalyConfidence.MEDIUM
                else -> null
            } ?: continue

            val magnitude = formatDuration(step.magnitudeNs)
            reportAnomaly(
                type = GnssAnomalyType.CLOCK_ANOMALY,
                description = if (isTimeStep) {
                    "GNSS time jumped $magnitude against the phone's own clock while a fix was held"
                } else if (burst >= CLOCK_STEP_BURST_COUNT) {
                    "Receiver clock stepped $burst times within a minute (latest: $magnitude)"
                } else {
                    "Receiver clock stepped $magnitude without the receiver announcing a reset"
                },
                technicalDetails = buildString {
                    appendLine("=== Clock Analysis ===")
                    appendLine("Kind: ${if (isTimeStep) "GNSS time against monotonic clock" else "receiver clock bias step"}")
                    appendLine("Magnitude: $magnitude")
                    appendLine(String.format(Locale.US, "Sample interval: %.1f s", step.intervalS))
                    appendLine("Bias steps in the last minute: $burst")
                    clockAnalyzer.rateNsPerSecond()?.let {
                        appendLine(String.format(Locale.US, "Oscillator drift: %+.0f ns/s", it))
                    }
                    appendLine("Hardware discontinuity count: ${discontinuityCount ?: "not reported"}")
                },
                confidence = confidence,
                contributingFactors = listOf(
                    if (isTimeStep) {
                        "The time decoded from the satellites moved, the phone's oscillator did not: " +
                            "what a spoofer with a wrong clock or a replayed signal produces"
                    } else {
                        "The receiver's clock offset jumped beyond its oscillator drift, with no hardware reset reported: " +
                            "consistent with the receiver being pulled onto a counterfeit signal"
                    },
                    "A receiver restart or firmware quirk can also cause this; a single event is not proof"
                ),
                nowMs = nowMs,
                confirmed = true
            )
        }
    }
}

private fun formatDuration(ns: Long): String = when {
    ns >= 1_000_000_000L -> String.format(Locale.US, "%.2f s", ns / 1e9)
    ns >= 1_000_000L -> String.format(Locale.US, "%.1f ms", ns / 1e6)
    else -> String.format(Locale.US, "%.0f µs", ns / 1e3)
}

/**
 * The receiver's own multipath flags. The share of flagged signals is always recorded (it
 * tells the environment assessment whether the surroundings are built-up); the
 * MULTIPATH_SEVERE report is gated by the MULTIPATH pattern.
 *
 * Reflections are ordinary between buildings and indoors, so a report needs: nearly every
 * signal flagged, enough signals to mean something, the position actually suffering, and
 * either no fix at all or every constellation affected alike.
 */
private fun GnssSatelliteMonitor.processMultipath(
    byConstellation: Map<ConstellationType, Pair<Int, Int>>,
    nowMs: Long
) {
    val total = byConstellation.values.sumOf { it.second }
    val flagged = byConstellation.values.sumOf { it.first }
    val ratio = if (total > 0) flagged.toFloat() / total else 0f

    synchronized(lock) {
        lastMultipathRatio = if (total > 0) ratio else null
        lastMultipathTimeMs = nowMs
        if (!patternEnabled(GnssPattern.MULTIPATH)) return

        val status = _gnssStatus.value
        val satellitesUsedInFix = status?.satellitesUsedInFix ?: 0
        val hasFix = status?.hasFix == true
        val hasGoodFix = satellitesUsedInFix >= GOOD_FIX_SATELLITES
        val affectingQuality = !hasFix ||
            (satellitesUsedInFix < MULTIPATH_SUPPRESS_ABOVE_SATELLITES && !hasGoodFix)

        // The same share on every constellation is unusual for reflections off real surfaces
        val ratios = byConstellation.filter { it.value.second >= 3 }
            .map { it.value.first.toFloat() / it.value.second }
        val allSimilar = ratios.size >= 2 && ratios.max() - ratios.min() < 0.2f && ratios.min() > 0.7f

        val report = ratio > MULTIPATH_MIN_RATIO &&
            total >= minSatellitesForFix &&
            affectingQuality &&
            satellitesUsedInFix < STRONG_FIX_SATELLITES &&
            (allSimilar || !hasFix)
        if (!report) return

        val userAction = if (!hasFix) {
            "Move to open sky away from buildings and large reflecting surfaces"
        } else "Position accuracy is degraded - consider moving to an open area"
        val detail = byConstellation.filter { it.value.first > 0 }
            .map { "${it.key.code}: ${it.value.first}/${it.value.second}" }
            .joinToString(", ")

        reportAnomaly(
            type = GnssAnomalyType.MULTIPATH_SEVERE,
            description = when {
                !hasFix -> "Reflected signals are preventing a position fix"
                else -> "Unusual multipath pattern - every constellation affected alike"
            },
            technicalDetails = buildString {
                appendLine(String.format(Locale.US, "Multipath: %d/%d signals (%.0f%%)", flagged, total, ratio * 100))
                appendLine("Satellites used in fix: $satellitesUsedInFix")
                appendLine("By constellation: $detail")
                appendLine("All constellations similar: $allSimilar")
                appendLine("Recommendation: $userAction")
            },
            confidence = if (!hasFix && allSimilar) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW,
            contributingFactors = listOfNotNull(
                if (!hasFix) "No position fix available" else null,
                if (allSimilar) "Every constellation affected alike (unusual for reflections)" else null,
                "Usual cause: street canyon, indoors, or large reflecting surfaces nearby",
                "Recommendation: $userAction"
            ),
            nowMs = nowMs
        )
    }
}

/**
 * Read the receiver gain (AGC) per constellation and band from a measurements event: the
 * per-band list on API 33+ (reported even when no satellite is tracked), else the
 * per-measurement value (API 26+, only while that signal is tracked). Levels of different
 * bands are never averaged together: each front end has its own gain, and a jammer on L1
 * leaves L5 untouched. Empty on devices that report no AGC.
 */
@Suppress("DEPRECATION")
private fun readAgcLevels(event: GnssMeasurementsEvent): Map<String, Double> {
    return try {
        val samples = ArrayList<Pair<String, Double>>()
        if (Build.VERSION.SDK_INT >= 33) {
            for (agc in event.gnssAutomaticGainControls) {
                samples.add(
                    GnssAgcTracker.bandKey(constellationName(agc.constellationType), agc.carrierFrequencyHz.toDouble()) to
                        agc.levelDb
                )
            }
        }
        if (samples.isEmpty()) {
            for (m in event.measurements) {
                // per-measurement AGC: the only source before API 33
                if (!m.hasAutomaticGainControlLevelDb()) continue
                val frequency = if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else null
                samples.add(
                    GnssAgcTracker.bandKey(constellationName(m.constellationType), frequency) to
                        m.automaticGainControlLevelDb
                )
            }
        }
        samples.groupBy({ it.first }, { it.second }).mapValues { it.value.average() }
    } catch (e: Exception) {
        Log.d(TAG, "AGC unavailable: ${e.message}")
        emptyMap()
    }
}

private fun constellationName(type: Int): String = when (type) {
    android.location.GnssStatus.CONSTELLATION_GPS -> "GPS"
    android.location.GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
    android.location.GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
    android.location.GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
    android.location.GnssStatus.CONSTELLATION_QZSS -> "QZSS"
    android.location.GnssStatus.CONSTELLATION_SBAS -> "SBAS"
    android.location.GnssStatus.CONSTELLATION_IRNSS -> "NavIC"
    else -> "Unknown"
}
