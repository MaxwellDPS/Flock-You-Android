package com.flockyou.monitoring

import com.flockyou.data.GnssPattern
import com.flockyou.detection.gnss.GnssAgcTracker
import com.flockyou.detection.gnss.GnssBaroAltitudeCheck
import com.flockyou.detection.gnss.GnssDualBandCheck
import com.flockyou.detection.gnss.GnssPositionCrossCheck
import com.flockyou.detection.gnss.GnssRawConsistency
import com.flockyou.detection.gnss.GnssSignalLossClassifier
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssDetectorState
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import java.util.Locale

// Independent cross-checks of GnssSatelliteMonitor: the GNSS position against the
// network-derived position, raw-measurement consistency, the two frequency bands against
// each other, and the GNSS altitude against the barometer. The rules are the pure objects in
// detection/gnss/; this file feeds them, turns their results into spoofing evidence and
// reports them.

/** What the cross-checks say for one frame; a field is null when its pattern is switched off. */
internal data class CrossCheckSnapshot(
    val position: GnssPositionCrossCheck.Assessment? = null,
    val raw: GnssRawConsistency.Result? = null,
    val dualBand: GnssDualBandCheck.Result? = null,
    val altitude: GnssBaroAltitudeCheck.Result? = null
) {
    val positionSustained: Boolean get() = position?.state == GnssPositionCrossCheck.State.SUSTAINED
    val dopplerCommonMode: Boolean
        get() = raw?.commonMode?.verdict == GnssRawConsistency.CommonMode.COMMON_ONLY
    val codeCarrierMismatch: Boolean
        get() = raw?.codeRate?.verdict == GnssRawConsistency.CodeRate.MISMATCH
    val altitudeMismatch: Boolean get() = altitude?.verdict == GnssBaroAltitudeCheck.Verdict.MISMATCH
}

/**
 * Detector-state text while the network-position cross-check has nothing to compare: it only
 * takes network fixes other clients cause and never asks for one.
 */
internal const val POSITION_WAITING_TEXT =
    "Waiting for a network fix (taken passively only; none recent enough to compare)"

private fun fmt(format: String, vararg args: Any?): String = String.format(Locale.US, format, *args)

private fun distanceText(meters: Double): String =
    if (meters >= 1000.0) fmt("%.1f km", meters / 1000.0) else fmt("%.0f m", meters)

// ==================== Inputs ====================

/**
 * Take one network-derived position fix (already filtered to real, non-mock fixes of the
 * network provider) and compare it with the receiver's fix nearest in time.
 */
internal fun GnssSatelliteMonitor.processNetworkFix(fix: GnssPositionCrossCheck.Fix) {
    synchronized(lock) {
        if (!patternEnabled(GnssPattern.NETWORK_POSITION_CROSSCHECK)) return
        positionCrossCheck.onNetworkFix(fix)
    }
}

/** Take one pressure sample (hPa) from the barometer. */
internal fun GnssSatelliteMonitor.processPressure(timeMs: Long, pressureHpa: Double) {
    synchronized(lock) {
        if (!patternEnabled(GnssPattern.BARO_ALTITUDE)) return
        baroCheck.onPressure(timeMs, pressureHpa)
    }
}

/** Take the altitude of one fix from the satellite receiver. */
internal fun GnssSatelliteMonitor.processAltitude(
    timeMs: Long,
    altitudeM: Double,
    verticalAccuracyM: Float?,
    speedMps: Float?
) {
    synchronized(lock) {
        if (!patternEnabled(GnssPattern.BARO_ALTITUDE)) return
        baroCheck.onAltitude(timeMs, altitudeM, verticalAccuracyM, speedMps)
    }
}

/** Take one epoch of raw measurements (see [GnssRawConsistency] for what must be valid). */
internal fun GnssSatelliteMonitor.processRawEpoch(epoch: GnssRawConsistency.Epoch) {
    synchronized(lock) {
        if (!patternEnabled(GnssPattern.RAW_MEASUREMENT_CONSISTENCY)) {
            lastRawConsistency = null
            return
        }
        lastRawConsistency = rawConsistency.addEpoch(epoch)
    }
}

// ==================== Evidence ====================

/**
 * Gather the cross-check results for one frame and add their wording to [indicators]. Call
 * under the monitor's lock. A check whose pattern is off is not run and its state is dropped,
 * so switching it on again starts clean.
 */
internal fun GnssSatelliteMonitor.evaluateCrossChecks(
    tracked: List<SatelliteInfo>,
    nowMs: Long,
    indicators: MutableList<String>
): CrossCheckSnapshot {
    // ---- GNSS position against the network-derived position ----
    val position = if (patternEnabled(GnssPattern.NETWORK_POSITION_CROSSCHECK)) {
        positionCrossCheck.assess(nowMs)
    } else {
        positionCrossCheck.reset()
        null
    }
    val comparison = position?.latest
    if (position != null && comparison != null) {
        when (position.state) {
            GnssPositionCrossCheck.State.SUSTAINED -> indicators.add(
                fmt(
                    "GNSS position is %s from the network-derived position (cell/Wi-Fi); both accuracies and travel " +
                        "allow %s. %d comparisons over %d s all disagree",
                    distanceText(comparison.distanceM), distanceText(comparison.allowanceM),
                    position.divergentComparisons, position.divergentForMs / 1000
                ) + if (position.agreedBefore) "; the two agreed shortly before at this place" else ""
            )
            GnssPositionCrossCheck.State.DIVERGENT -> indicators.add(
                fmt(
                    "GNSS position is %s from the network-derived position (cell/Wi-Fi) in the latest comparison, " +
                        "not yet confirmed by further network fixes",
                    distanceText(comparison.distanceM)
                )
            )
            GnssPositionCrossCheck.State.CONSISTENT,
            GnssPositionCrossCheck.State.NOT_ASSESSABLE -> {}
        }
    }

    // ---- raw measurements ----
    val raw = if (patternEnabled(GnssPattern.RAW_MEASUREMENT_CONSISTENCY)) {
        // re-assessed at frame time so results age out when measurement events stop
        if (lastRawConsistency != null) rawConsistency.assess(nowMs).also { lastRawConsistency = it } else null
    } else {
        rawConsistency.reset()
        lastRawConsistency = null
        null
    }
    if (raw != null) {
        if (raw.commonMode.verdict == GnssRawConsistency.CommonMode.COMMON_ONLY) {
            indicators.add(
                fmt(
                    "Doppler changes are the same on all %d satellites (common part %.2f m/s², direction-dependent " +
                        "part %.2f m/s², beyond what the receiver's stated clock drift explains): what signals arriving from " +
                        "one transmitter produce",
                    raw.commonMode.satellites, raw.commonMode.commonMps2, raw.commonMode.motionMps2
                )
            )
        }
        if (raw.codeRate.verdict == GnssRawConsistency.CodeRate.MISMATCH) {
            indicators.add(
                fmt(
                    "Code-measured range change disagrees with the carrier Doppler on %d of %d satellites, " +
                        "differently from satellite to satellite (typically by %.1f m/s)",
                    raw.codeRate.mismatched, raw.codeRate.assessed, raw.codeRate.spreadMps
                )
            )
        }
    }

    // ---- the two frequency bands ----
    val dualBand = if (patternEnabled(GnssPattern.DUAL_FREQUENCY)) {
        dualBandCheck.assess(
            tracked.filter { it.carrierFrequencyHz != null }.map {
                GnssDualBandCheck.Signal(
                    constellation = it.constellation.displayName,
                    svid = it.svid,
                    band = GnssAgcTracker.bandOf(it.carrierFrequencyHz?.toDouble()),
                    cn0DbHz = it.cn0DbHz.toDouble()
                )
            },
            lowerBandConstellations
        )
    } else {
        dualBandCheck.reset()
        null
    }
    if (dualBand != null) {
        when (dualBand.verdict) {
            GnssDualBandCheck.Verdict.SECOND_BAND_MISSING -> indicators.add(
                "${dualBand.expectedSecondBand} satellites that transmit on a second frequency are strong on L1 " +
                    "and none of them is received on the second frequency"
            )
            GnssDualBandCheck.Verdict.BAND_GAP_SHIFT -> indicators.add(
                fmt(
                    "L1 is %.0f dB stronger against the second frequency than earlier this session, " +
                        "on %d satellites at once",
                    (dualBand.gapDb ?: 0.0) - (dualBand.baselineGapDb ?: 0.0), dualBand.dualSatellites
                )
            )
            GnssDualBandCheck.Verdict.CONSISTENT,
            GnssDualBandCheck.Verdict.NOT_ASSESSABLE -> {}
        }
    }

    // ---- GNSS altitude against the barometer ----
    val altitude = if (patternEnabled(GnssPattern.BARO_ALTITUDE)) {
        baroCheck.current(nowMs)
    } else {
        baroCheck.reset()
        null
    }
    if (altitude != null && altitude.verdict == GnssBaroAltitudeCheck.Verdict.MISMATCH) {
        indicators.add(
            fmt(
                "GNSS altitude changed %+.0f m within about a minute; the pressure sensor saw %+.0f m",
                altitude.gnssChangeM, altitude.baroChangeM
            )
        )
    }

    return CrossCheckSnapshot(position, raw, dualBand, altitude)
}

// ==================== Reports ====================

/**
 * Report what the cross-checks found by themselves. Not called while the combined spoofing
 * report is going out for this frame: that report already lists them as indicators.
 *
 * Severities follow the evidence. The position disagreement is HIGH when the two positions
 * agreed shortly before at this place and MEDIUM when it was there from the first comparison (a
 * relocated access point also does that). Every other cross-check has an everyday innocent
 * cause and is not reported alone, only when another one agrees (LOW); two raw-measurement
 * findings together are MEDIUM. All of them add to the spoofing score, where corroboration
 * escalates them.
 */
internal fun GnssSatelliteMonitor.reportCrossChecks(
    checks: CrossCheckSnapshot,
    analysis: () -> GnssAnomalyAnalysis,
    affected: List<ConstellationType>,
    nowMs: Long
) {
    val position = checks.position
    val comparison = position?.latest
    if (position != null && comparison != null && checks.positionSustained) {
        reportAnomaly(
            type = GnssAnomalyType.POSITION_MISMATCH,
            description = fmt(
                "GNSS position is %s from where cell towers and Wi-Fi place this device",
                distanceText(comparison.distanceM)
            ),
            technicalDetails = buildString {
                appendLine("=== Position Cross-Check ===")
                appendLine("Distance between GNSS and network-derived position: ${distanceText(comparison.distanceM)}")
                appendLine("Allowed by both accuracies and travel: ${distanceText(comparison.allowanceM)}")
                appendLine(fmt("GNSS accuracy: %.0f m", comparison.gnssAccuracyM))
                appendLine(fmt("Network position accuracy: %.0f m", comparison.networkAccuracyM))
                appendLine(fmt("Time between the two fixes: %.1f s", comparison.pairGapMs / 1000.0))
                appendLine("Consecutive disagreeing comparisons: ${position.divergentComparisons}")
                appendLine("Disagreeing for: ${position.divergentForMs / 1000} s")
                appendLine("Agreed shortly before at this place: ${if (position.agreedBefore) "yes" else "no"}")
                appendLine()
                appendLine(buildGnssTechnicalDetails(analysis()))
            },
            confidence = if (position.agreedBefore) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
            contributingFactors = listOfNotNull(
                "The satellite position and the position derived from cell towers and Wi-Fi disagree by far more " +
                    "than both stated accuracies allow, over several network fixes",
                if (position.agreedBefore) {
                    "The two positions agreed shortly before at this place, so the place itself is not the explanation"
                } else {
                    "The two have not agreed here shortly before: a Wi-Fi access point that was moved is also " +
                        "reported at its old place"
                },
                "Counterfeit satellite signals move the GNSS position; they cannot move the cell towers and " +
                    "access points around you",
                "Check: does the map position match where you are?"
            ),
            affectedConstellations = affected,
            analysis = analysis(),
            nowMs = nowMs
        )
    }

    val raw = checks.raw
    // Another GNSS check that holds in this frame (position against cell/Wi-Fi, altitude
    // against the barometer, the two bands against each other)
    val otherCheck = when {
        checks.positionSustained -> "the position disagrees with the cell/Wi-Fi position"
        checks.altitudeMismatch -> "the altitude disagrees with the pressure sensor"
        checks.dualBand?.isSuspicious == true -> "the two frequency bands disagree"
        else -> null
    }
    val both = checks.dopplerCommonMode && checks.codeCarrierMismatch
    // Detection-lowering change, justification: one raw-measurement check alone is no longer
    // stored as a detection of its own. On a 2026-12-20 drive the Doppler common-mode check held
    // for 4.5 hours of freeway driving and at home on a desk (52 + 34 rows, one per 5-minute
    // cooldown, typed as a GNSS spoofer), and the code/carrier check fired indoors from
    // reflections; neither is evidence on its own. It still counts: it is an indicator of the
    // combined spoofing assessment (the indicators above), and it is reported here as soon as
    // the other raw check or another GNSS check agrees. A spoofer that moves the position or
    // time is caught by the position cross-check, the position / clock jump checks and C/N0
    // uniformity, none of which changed.
    if (raw != null && (checks.dopplerCommonMode || checks.codeCarrierMismatch) && (both || otherCheck != null)) {
        reportAnomaly(
            type = GnssAnomalyType.MEASUREMENT_INCONSISTENCY,
            description = when {
                both -> "Raw satellite measurements are inconsistent: Doppler changes common to every satellite, " +
                    "and code and carrier disagree"
                checks.dopplerCommonMode -> fmt(
                    "Doppler changes are identical on all %d satellites beyond what the receiver clock explains",
                    raw.commonMode.satellites
                )
                else -> fmt(
                    "Code and carrier measurements disagree on %d of %d satellites",
                    raw.codeRate.mismatched, raw.codeRate.assessed
                )
            },
            technicalDetails = buildString {
                appendLine("=== Raw Measurement Consistency ===")
                appendLine("Doppler common mode: ${raw.commonMode.verdict.name}")
                appendLine(fmt("  common to all satellites: %.2f m/s² (median over %d epochs)", raw.commonMode.commonMps2, raw.commonMode.epochs))
                appendLine(fmt("  explained by motion: %.2f m/s²", raw.commonMode.motionMps2))
                appendLine("Code against carrier: ${raw.codeRate.verdict.name}")
                appendLine("  satellites assessed / mismatched: ${raw.codeRate.assessed} / ${raw.codeRate.mismatched}")
                appendLine(fmt("  median residual: %.2f m/s, largest: %.2f m/s", raw.codeRate.medianResidualMps, raw.codeRate.maxResidualMps))
                appendLine(
                    fmt("  before the clock term: %.2f m/s; clock term: ", raw.codeRate.rawMedianResidualMps) +
                        (raw.codeRate.clockTermMps?.let { fmt("%.2f m/s", it) } ?: "drift not stated") +
                        "; rate convention: ${raw.codeRate.convention.name}"
                )
                appendLine()
                appendLine(buildGnssTechnicalDetails(analysis()))
            },
            confidence = if (both) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW,
            contributingFactors = listOfNotNull(
                if (checks.dopplerCommonMode) {
                    "Satellites lie in different directions, so a real sky changes their Doppler differently; here " +
                        "every satellite changed alike, beyond what the receiver's own clock explains, as signals " +
                        "from one transmitter do"
                } else null,
                if (checks.codeCarrierMismatch) {
                    "The range change measured from the code does not match the carrier Doppler; a real " +
                        "satellite keeps the two in step"
                } else null,
                otherCheck?.let { "Agrees with another GNSS check: $it" },
                "Receiver firmware faults and heavy signal reflections can also cause this; it is weak evidence alone"
            ),
            affectedConstellations = affected,
            analysis = analysis(),
            nowMs = nowMs
        )
    }

    // Detection-lowering change, justification: the two frequency bands or the two altitudes
    // disagreeing is no longer stored without a second check that agrees (approved by the owner,
    // 2026-12-25). All 13 such rows of a week of driving stood alone, and both have an everyday
    // cause: the receiver switching L5 off to save power, and the wander of GNSS height between
    // buildings. Both still add to the spoofing score. Masked: a transmitter imitating only L1
    // that moves neither position, time nor altitude and does not flatten the sky.
    val rawSuspicious = checks.dopplerCommonMode || checks.codeCarrierMismatch
    val dualBand = checks.dualBand
    val dualBandAgrees = checks.positionSustained || checks.altitudeMismatch || rawSuspicious
    if (dualBand != null && dualBand.isSuspicious && dualBandAgrees) {
        val missing = dualBand.verdict == GnssDualBandCheck.Verdict.SECOND_BAND_MISSING
        val shiftDb = (dualBand.gapDb ?: 0.0) - (dualBand.baselineGapDb ?: 0.0)
        reportAnomaly(
            type = GnssAnomalyType.DUAL_BAND_MISMATCH,
            description = if (missing) {
                "${dualBand.expectedSecondBand} satellites strong on L1 are not received on their second frequency"
            } else {
                fmt("L1 became %.0f dB stronger against the second frequency across the sky", shiftDb)
            },
            technicalDetails = buildString {
                appendLine("=== Dual-Frequency Check ===")
                appendLine("Verdict: ${dualBand.verdict.name}")
                appendLine("Strong L1 satellites that transmit a second frequency: ${dualBand.expectedSecondBand}")
                appendLine("Of those received on the second frequency: ${dualBand.trackedSecondBand}")
                appendLine("Satellites on both frequencies: ${dualBand.dualSatellites}")
                dualBand.gapDb?.let { appendLine(fmt("L1 minus second frequency: %.1f dB (median)", it)) }
                dualBand.baselineGapDb?.let { appendLine(fmt("Session baseline of that difference: %.1f dB", it)) }
                appendLine()
                appendLine(buildGnssTechnicalDetails(analysis()))
            },
            confidence = AnomalyConfidence.LOW,
            contributingFactors = listOf(
                if (missing) {
                    "A transmitter that imitates only the L1 signals leaves the second frequency without a match"
                } else {
                    "A transmitter overpowering L1 raises L1 against the second frequency on every satellite at once"
                },
                "Receivers also switch the second frequency off to save power, and a hand or case can shade " +
                    "one antenna; weak evidence alone"
            ),
            affectedConstellations = affected,
            analysis = analysis(),
            nowMs = nowMs
        )
    }

    val altitude = checks.altitude
    val altitudeAgrees = checks.positionSustained || checks.dualBand?.isSuspicious == true || rawSuspicious
    if (altitude != null && checks.altitudeMismatch && altitudeAgrees) {
        reportAnomaly(
            type = GnssAnomalyType.ALTITUDE_MISMATCH,
            description = fmt(
                "GNSS altitude changed %+.0f m in about a minute; the pressure sensor saw %+.0f m",
                altitude.gnssChangeM, altitude.baroChangeM
            ),
            technicalDetails = buildString {
                appendLine("=== Barometric Altitude Check ===")
                appendLine(fmt("GNSS altitude change: %+.1f m", altitude.gnssChangeM))
                appendLine(fmt("Barometric altitude change: %+.1f m", altitude.baroChangeM))
                appendLine(fmt("Allowed difference: %.0f m", altitude.allowanceM))
                appendLine()
                appendLine(buildGnssTechnicalDetails(analysis()))
            },
            confidence = AnomalyConfidence.LOW,
            contributingFactors = listOf(
                "A real change of height changes the air pressure; this one did not",
                "Height is the least accurate GNSS coordinate and wanders between buildings; weak evidence alone"
            ),
            affectedConstellations = affected,
            analysis = analysis(),
            nowMs = nowMs
        )
    }
}

// ==================== Detector state for the advanced UI ====================

/**
 * Snapshot of what every check found in this frame, anomaly or not. Values are formatted
 * here so the UI process only displays them.
 */
internal fun GnssSatelliteMonitor.buildDetectorState(
    spoofing: SpoofingEvaluation,
    interference: InterferenceState?,
    nowMs: Long
): GnssDetectorState {
    val pending = LinkedHashMap<String, Int>()
    for (type in GnssAnomalyType.values()) {
        val count = reportGate.pendingCount(type)
        if (count > 0) pending[type.name] = count
    }

    val spoofingRows = LinkedHashMap<String, String>()
    spoofingRows["Score"] = fmt("%.0f / 100", spoofing.score)
    spoofingRows["Signal strength across the sky"] = spoofing.flatness.verdict.name
    spoofing.indicators.forEachIndexed { i, text -> spoofingRows["Indicator ${i + 1}"] = text }
    when (clockTimeCheckAvailable) {
        true -> spoofingRows["GNSS time against phone clock"] = "checked (receiver timestamp)"
        false -> spoofingRows["GNSS time against phone clock"] = "not checked: the receiver gives no hardware timestamp"
        null -> {}
    }

    val interferenceRows = LinkedHashMap<String, String>()
    if (interference != null) {
        val ep = interference.episode
        interferenceRows["Kind"] =
            if (ep.kind == GnssSignalLossClassifier.Kind.TOTAL_LOSS) "total loss" else "partial collapse"
        interferenceRows["Lasting"] = "${(nowMs - ep.onsetMs) / 1000} s"
        interferenceRows["Signal strength fell"] = fmt("%.1f dB", ep.signalDropDb)
        interferenceRows["Graded as"] = interference.assessment.type?.displayName ?: "not reported"
        interferenceRows["Receiver gain change"] =
            interference.agcDropDb?.let { fmt("%.1f dB", -it) } ?: "not available"
        if (interference.awaitingAgc) interferenceRows["Waiting for"] = "receiver gain samples after the onset"
    }

    val checks = spoofing.crossChecks
    val positionRows = LinkedHashMap<String, String>()
    checks.position?.let { position ->
        if (position.state == GnssPositionCrossCheck.State.NOT_ASSESSABLE) {
            // Passive only: nothing was compared, so say so rather than show a verdict
            positionRows["State"] = POSITION_WAITING_TEXT
            return@let
        }
        positionRows["State"] = position.state.name
        position.latest?.let { c ->
            positionRows["Distance GNSS to network position"] = distanceText(c.distanceM)
            positionRows["Allowed"] = distanceText(c.allowanceM)
            positionRows["GNSS accuracy"] = fmt("%.0f m", c.gnssAccuracyM)
            positionRows["Network accuracy"] = fmt("%.0f m", c.networkAccuracyM)
            positionRows["Comparison age"] = "${(nowMs - c.timeMs) / 1000} s"
        }
        positionRows["Disagreeing comparisons"] = position.divergentComparisons.toString()
        positionRows["Agreed shortly before at this place"] = if (position.agreedBefore) "yes" else "no"
    }

    val rawRows = LinkedHashMap<String, String>()
    checks.raw?.let { raw ->
        rawRows["Code against carrier"] = raw.codeRate.verdict.name
        rawRows["Satellites assessed / mismatched"] = "${raw.codeRate.assessed} / ${raw.codeRate.mismatched}"
        rawRows["Median residual"] = fmt("%.2f m/s", raw.codeRate.medianResidualMps)
        rawRows["Spread of the residuals"] = fmt("%.2f m/s", raw.codeRate.spreadMps)
        rawRows["Median residual before the clock term"] = fmt("%.2f m/s", raw.codeRate.rawMedianResidualMps)
        rawRows["Receiver clock term"] = raw.codeRate.clockTermMps?.let { fmt("%.2f m/s", it) } ?: "drift not stated"
        rawRows["Rate convention"] = raw.codeRate.convention.name
        rawRows["Doppler common mode"] = raw.commonMode.verdict.name
        rawRows["Common to all satellites"] = fmt("%.2f m/s²", raw.commonMode.commonMps2)
        rawRows["Explained by motion"] = fmt("%.2f m/s²", raw.commonMode.motionMps2)
        rawRows["Epochs in window"] = raw.commonMode.epochs.toString()
    }

    val dualRows = LinkedHashMap<String, String>()
    checks.dualBand?.let { dual ->
        dualRows["Verdict"] = dual.verdict.name
        dualRows["Strong L1 with a second frequency expected"] = dual.expectedSecondBand.toString()
        dualRows["Received on the second frequency"] = dual.trackedSecondBand.toString()
        dualRows["Satellites on both frequencies"] = dual.dualSatellites.toString()
        dual.gapDb?.let { dualRows["L1 minus second frequency"] = fmt("%.1f dB", it) }
        dual.baselineGapDb?.let { dualRows["Session baseline"] = fmt("%.1f dB", it) }
    }

    val baroRows = LinkedHashMap<String, String>()
    checks.altitude?.let { altitude ->
        baroRows["Verdict"] = altitude.verdict.name
        if (altitude.verdict != GnssBaroAltitudeCheck.Verdict.NOT_ASSESSABLE) {
            baroRows["GNSS altitude change"] = fmt("%+.1f m", altitude.gnssChangeM)
            baroRows["Barometric altitude change"] = fmt("%+.1f m", altitude.baroChangeM)
            baroRows["Allowed difference"] = fmt("%.0f m", altitude.allowanceM)
        }
    }

    return GnssDetectorState(
        pendingConfirmations = pending,
        spoofing = spoofingRows,
        interference = interferenceRows,
        positionCrossCheck = positionRows,
        rawMeasurements = rawRows,
        dualBand = dualRows,
        barometer = baroRows
    )
}
