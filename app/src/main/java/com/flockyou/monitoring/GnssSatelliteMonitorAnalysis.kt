package com.flockyou.monitoring

import android.location.GnssStatus
import android.util.Log
import com.flockyou.data.GnssPattern
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.gnss.GnssAgcTracker
import com.flockyou.detection.gnss.GnssCn0Flatness
import com.flockyou.detection.gnss.GnssConstellationDropout
import com.flockyou.detection.gnss.GnssConstellationMatcher
import com.flockyou.detection.gnss.GnssClockAnalyzer
import com.flockyou.detection.gnss.GnssDop
import com.flockyou.detection.gnss.GnssDualBandCheck
import com.flockyou.detection.gnss.GnssPositionCrossCheck
import com.flockyou.detection.gnss.GnssPositionJumpDetector
import com.flockyou.detection.gnss.GnssReportGate
import com.flockyou.detection.gnss.GnssSignalLossClassifier
import com.flockyou.detection.gnss.GnssSignalTimeline
import com.flockyou.detection.gnss.GnssSpoofingScorer
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.BELOW_HORIZON_ELEVATION
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.BELOW_HORIZON_MIN_CN0
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.CORROBORATION_WINDOW_MS
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.FIX_FRESH_MS
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.HISTORY_SIZE
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.LOW_ELEVATION_HIGH_SIGNAL_CN0
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.MAX_VALID_CN0_DBH
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SPOOFING_ELEVATION_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEventType
import com.flockyou.monitoring.GnssSatelliteMonitor.InterferenceEpisode
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import java.util.Locale
import java.util.UUID

// Frame and fix analysis of GnssSatelliteMonitor: interference episodes, spoofing evidence and anomaly reporting.

/**
 * An episode opens once every frame of the recent window shows the loss, i.e. at least
 * RECENT_WINDOW_MS after the signals went, and an AGC sample counts as fresh for
 * SAMPLE_MAX_AGE_MS. This long after the onset every fresh sample was taken during the loss.
 */
private const val AGC_SETTLE_MS = GnssAgcTracker.SAMPLE_MAX_AGE_MS - GnssSignalTimeline.RECENT_WINDOW_MS

/** Everything one frame says about spoofing. */
internal data class SpoofingEvaluation(
    val flatness: GnssCn0Flatness.Result,
    val evidence: GnssSpoofingScorer.Evidence,
    val score: Float,
    val indicators: List<String>,
    val lowElevHighSignal: List<SatelliteInfo>,
    val overCeiling: List<SatelliteInfo>,
    val belowHorizon: List<SatelliteInfo>,
    val constellationMatch: GnssConstellationMatcher.Result,
    val agcDropDb: Double?,
    /** Network position, raw measurements, dual band, barometer (GnssSatelliteMonitorCrossChecks.kt). */
    val crossChecks: CrossCheckSnapshot = CrossCheckSnapshot()
)

/** The interference episode in progress, with its grading for this frame. */
internal data class InterferenceState(
    val episode: InterferenceEpisode,
    val assessment: GnssSignalLossClassifier.Assessment,
    val agcDropDb: Double?,
    /** AGC is reported but its post-onset samples are not in yet: grade, do not report. */
    val awaitingAgc: Boolean
)

private fun fmt(format: String, vararg args: Any?): String = String.format(Locale.US, format, *args)

/**
 * Analyse one GnssStatus frame (already converted from the platform object).
 *
 * @param nowMs monotonic time of the frame
 */
internal fun GnssSatelliteMonitor.processSatelliteFrame(
    satelliteList: List<SatelliteInfo>,
    usedInFix: Int,
    nowMs: Long = clock()
) {
    synchronized(lock) {
        satelliteList.forEach { if (it.constellation != ConstellationType.UNKNOWN) reportedConstellations.add(it.constellation) }

        // Statistics use only satellites the receiver is actually tracking (C/N0 > 0).
        // Many chipsets keep listing almanac-predicted satellites with C/N0 = 0; counting
        // them dragged the average C/N0 down and kept the satellite count up even with
        // every signal lost. The full list is still published in _satellites for display.
        val tracked = satelliteList.filter { it.cn0DbHz > 0f }
        val cn0Values = tracked.map { it.cn0DbHz.toDouble() }
        val avgCn0 = if (cn0Values.isNotEmpty()) cn0Values.average() else 0.0
        val byConstellation = tracked.groupBy { it.constellation }

        val frame = GnssSignalTimeline.Frame(
            timeMs = nowMs,
            tracked = tracked.size,
            usedInFix = usedInFix,
            meanCn0DbHz = avgCn0,
            strongCn0DbHz = GnssSignalTimeline.strongCn0(cn0Values),
            constellations = byConstellation.mapValues { (_, sats) ->
                GnssSignalTimeline.ConstellationState(sats.size, sats.map { it.cn0DbHz.toDouble() }.average())
            },
            // Keeps a slowly ramping jammer out of the C/N0 baseline (GnssSignalTimeline)
            agcDepressed = (agcTracker.evidence(nowMs).maxDropDb ?: 0.0) >= GnssSignalLossClassifier.AGC_JAMMING_DROP_DB
        )
        timeline.add(frame)

        val hasFix = usedInFix >= minSatellitesForFix
        val interference = if (patternEnabled(GnssPattern.JAMMING)) {
            updateInterferenceEpisode(frame, nowMs)
        } else {
            episode = null
            null
        }
        val spoofing = evaluateSpoofing(tracked, usedInFix, hasFix, nowMs)
        val dop = if (hasFix) {
            GnssDop.compute(
                satelliteList.filter { it.usedInFix }
                    .distinctBy { it.constellation to it.svid }
                    .map { it.azimuthDegrees.toDouble() to it.elevationDegrees.toDouble() }
            )
        } else null
        val fixAge = lastFixTimeMs?.let { nowMs - it }

        val envStatus = GnssEnvironmentStatus(
            totalSatellites = tracked.size,
            satellitesUsedInFix = usedInFix,
            constellationCounts = byConstellation.mapValues { it.value.size },
            averageCn0DbHz = avgCn0,
            hasFix = hasFix,
            fixAccuracyMeters = if (fixAge != null && fixAge in 0..FIX_FRESH_MS) lastFixAccuracyM else null,
            hdop = dop?.hdop,
            vdop = dop?.vdop,
            pdop = dop?.pdop,
            spoofingRiskLevel = GnssSpoofingScorer.riskLevel(spoofing.score, tracked.size >= minSatellitesForFix),
            jammingDetected = interference?.assessment?.type == GnssAnomalyType.JAMMING_DETECTED,
            hasRawMeasurements = rawMeasurementsSupported,
            detectorState = buildDetectorState(spoofing, interference, nowMs)
        )

        _satellites.value = satelliteList
        _gnssStatus.value = envStatus

        runAnomalyDetection(tracked, envStatus, spoofing, interference, nowMs)
        publishInterferenceEpisode(nowMs)
    }

    // Report successful scan
    reportScanSuccess()
}

/**
 * Take one fix from the satellite receiver: remember its accuracy, and check it against the
 * previous fixes for a physically impossible jump (the POSITION_JUMP pattern).
 */
internal fun GnssSatelliteMonitor.processFix(fix: GnssPositionJumpDetector.Fix) {
    synchronized(lock) {
        lastFixAccuracyM = fix.accuracyM
        lastFixTimeMs = fix.timeMs
        if (fix.isMock) lastMockFixMs = fix.timeMs
        // A mock fix is not compared: it is software location spoofing, already counted as its
        // own indicator (mockProvider), and comparing it would blame counterfeit satellite signals
        if (patternEnabled(GnssPattern.NETWORK_POSITION_CROSSCHECK) && !fix.isMock) {
            positionCrossCheck.onGnssFix(
                GnssPositionCrossCheck.Fix(fix.timeMs, fix.latitude, fix.longitude, fix.accuracyM, fix.speedMps)
            )
        }

        // The fix history is always kept (the jamming grading asks it whether the device was
        // moving); the jump checks only count when the pattern is on.
        val checkJumps = patternEnabled(GnssPattern.POSITION_JUMP)
        val jump = jumpDetector.onFix(fix, if (checkJumps) stillness.stillSinceMs(fix.timeMs) else null)
        if (jump == null || !checkJumps) return
        lastJump = jump

        val mockNote = if (jump.fromMock) " The fix came from a mock location provider." else ""
        val (confidence, description) = when (jump.kind) {
            GnssPositionJumpDetector.JumpKind.TELEPORT -> AnomalyConfidence.HIGH to
                fmt(
                    "Position jumped %.0f m in %.1f s - %.0f m further than the receiver could have travelled.",
                    jump.magnitude, jump.intervalS, jump.excess
                )
            GnssPositionJumpDetector.JumpKind.SPEED_STEP -> AnomalyConfidence.MEDIUM to
                fmt(
                    "Receiver speed changed by %.0f m/s in %.1f s - more than any vehicle can accelerate.",
                    jump.magnitude, jump.intervalS
                )
            GnssPositionJumpDetector.JumpKind.MOVING_WHILE_AT_REST -> AnomalyConfidence.MEDIUM to
                fmt(
                    "Position moved %.0f m in %.0f s while the accelerometer shows the device lying still.",
                    jump.magnitude, jump.intervalS
                )
        }
        reportAnomaly(
            type = GnssAnomalyType.POSITION_JUMP,
            description = description + mockNote,
            technicalDetails = buildString {
                appendLine("=== Position Jump ===")
                appendLine("Kind: ${jump.kind.name}")
                appendLine(fmt("Magnitude: %.1f", jump.magnitude))
                appendLine(fmt("Beyond the physically possible by: %.1f", jump.excess))
                appendLine(fmt("Interval: %.1f s", jump.intervalS))
                appendLine(fmt("Threshold: %.0f m", jumpDetector.thresholdM))
                appendLine("Fix accuracy: ${fix.accuracyM?.let { fmt("%.0f m", it) } ?: "not reported"}")
                appendLine("Reported speed: ${fix.speedMps?.let { fmt("%.1f m/s", it) } ?: "not reported"}")
                appendLine("Mock provider: ${if (jump.fromMock) "yes" else "no"}")
            },
            confidence = confidence,
            contributingFactors = listOfNotNull(
                when (jump.kind) {
                    GnssPositionJumpDetector.JumpKind.TELEPORT ->
                        "Distance between consecutive GNSS fixes exceeds what speed and elapsed time allow, " +
                            "after allowing for the stated accuracy of both fixes"
                    GnssPositionJumpDetector.JumpKind.SPEED_STEP ->
                        "Doppler-derived speed stepped by more than 4 g between consecutive fixes"
                    GnssPositionJumpDetector.JumpKind.MOVING_WHILE_AT_REST ->
                        "GNSS position left the place where the device has been lying still"
                },
                if (jump.fromMock) "A mock location provider is supplying the fixes (software location spoofing)" else null,
                "A weak-signal fix can also jump: check whether the map position matches where you are"
            ),
            nowMs = fix.timeMs
        )
    }
}

/**
 * Open, continue or close the interference episode for this frame and grade it.
 *
 * An episode opens when the frame history shows a sudden total loss or collapse
 * ([GnssSignalTimeline.assessChange]) and lasts while the signals stay lost or weak, so its
 * duration is real elapsed time and one episode is one report (plus escalations).
 */
private fun GnssSatelliteMonitor.updateInterferenceEpisode(
    frame: GnssSignalTimeline.Frame,
    nowMs: Long
): InterferenceState? {
    var current = episode
    if (current == null) {
        var change = timeline.assessChange(nowMs, minSatellitesForFix, jammingMinSignalDropDb)
        var agcOpened = false
        if (change.kind == GnssSignalTimeline.ChangeKind.NONE &&
            jammingMinSignalDropDb > GnssSignalLossClassifier.AGC_CORROBORATED_MIN_DROP_DB &&
            (agcTracker.evidence(nowMs).maxDropDb ?: 0.0) >= GnssSignalLossClassifier.AGC_JAMMING_DROP_DB
        ) {
            // Receiver gain fell and signals weakened together: direct interference evidence
            // even when the C/N0 fall is below the collapse threshold
            val moderate = timeline.assessChange(
                nowMs, minSatellitesForFix, GnssSignalLossClassifier.AGC_CORROBORATED_MIN_DROP_DB
            )
            if (moderate.kind != GnssSignalTimeline.ChangeKind.NONE) {
                change = moderate
                agcOpened = true
            }
        }
        if (change.kind == GnssSignalTimeline.ChangeKind.NONE) return null
        current = InterferenceEpisode(
            id = nowMs,
            kind = if (change.kind == GnssSignalTimeline.ChangeKind.TOTAL_LOSS) {
                GnssSignalLossClassifier.Kind.TOTAL_LOSS
            } else GnssSignalLossClassifier.Kind.PARTIAL_COLLAPSE,
            onsetMs = nowMs,
            baselineStrongCn0 = change.baselineStrongCn0,
            signalDropDb = change.dropDb,
            stationaryAtOnset = stationaryBefore(nowMs),
            agcOpened = agcOpened
        )
        episode = current
        addTimelineEvent(
            type = GnssEventType.FIX_LOST,
            title = if (current.kind == GnssSignalLossClassifier.Kind.TOTAL_LOSS) "GNSS Signals Lost" else "GNSS Signals Weakened",
            description = fmt("Signal strength fell %.0f dB within seconds", change.dropDb)
        )
    } else {
        val lost = frame.tracked < minSatellitesForFix
        val openedAt = if (current.agcOpened) GnssSignalLossClassifier.AGC_CORROBORATED_MIN_DROP_DB else jammingMinSignalDropDb
        val weak = frame.strongCn0DbHz <= current.baselineStrongCn0 - openedAt / 2
        // An episode opened by the gain fall lasts while the gain stays down
        val gainStillDown = current.agcOpened && frame.agcDepressed
        when {
            lost -> current.kind = GnssSignalLossClassifier.Kind.TOTAL_LOSS
            weak || gainStillDown -> current.kind = GnssSignalLossClassifier.Kind.PARTIAL_COLLAPSE
            else -> {
                episode = null
                return null
            }
        }
        // An episode opened below the collapse threshold is graded on how far it has fallen
        // since (median of the recent frames against the baseline held under the gain drop)
        if (current.agcOpened && !lost) {
            val deeper = timeline.assessChange(nowMs, minSatellitesForFix, 0.0).dropDb
            if (deeper > current.signalDropDb) current.signalDropDb = deeper
        }
    }

    // How long the signals have been gone. A single weak frame in between does not restart it;
    // signals back (weak) for longer than the recent window do.
    if (current.kind == GnssSignalLossClassifier.Kind.TOTAL_LOSS) {
        if (current.lostSinceMs == null) current.lostSinceMs = nowMs
        current.lastLostMs = nowMs
    } else if (nowMs - current.lastLostMs > GnssSignalTimeline.RECENT_WINDOW_MS) {
        current.lostSinceMs = null
    }

    // Receiver gain. A fall seen at any time in the episode is kept. "Gain did not fall" is
    // only accepted once every fresh sample must have been taken after the signals went:
    // before API 33 AGC comes with tracked signals only, so the last sample before a total
    // loss can predate the interference. Until then the episode is graded but not reported
    // (a delay of AGC_SETTLE_MS at most, and only on devices that report AGC).
    val agc = agcTracker.evidence(nowMs)
    val drop = agc.maxDropDb
    if (drop != null) {
        val previous = current.maxAgcDropDb
        if (previous == null || drop > previous) current.maxAgcDropDb = drop
        if (agc.responsive) current.agcResponsive = true
        if (nowMs - current.onsetMs >= AGC_SETTLE_MS) current.postOnsetAgcDropDb = drop
    } else {
        current.postOnsetAgcDropDb = null
    }
    val latched = current.maxAgcDropDb
    val agcDropForGrading = if (latched != null && latched >= GnssSignalLossClassifier.AGC_JAMMING_DROP_DB) {
        latched
    } else current.postOnsetAgcDropDb
    val awaitingAgc = drop != null && agcDropForGrading == null

    // Motion through the loss: a device carried or driven in is not "stationary"
    if (!current.movedDuringLoss && GnssSignalLossClassifier.movedDuringLoss(
            accelerometerReporting = stillness.isReporting(nowMs),
            stillSinceMs = stillness.stillSinceMs(nowMs),
            onsetMs = current.onsetMs - GnssSignalTimeline.RECENT_WINDOW_MS
        )
    ) current.movedDuringLoss = true
    val stationary = if (current.movedDuringLoss) false else current.stationaryAtOnset

    val assessment = GnssSignalLossClassifier.assess(
        GnssSignalLossClassifier.Evidence(
            kind = current.kind,
            // "Signals lost for": not the age of an episode that began as weak signals. Counted
            // from there, a loss of a few seconds was graded HIGH as one of over twenty.
            durationMs = nowMs - (current.lostSinceMs ?: current.onsetMs),
            signalDropDb = current.signalDropDb,
            agcDropDb = agcDropForGrading,
            agcResponsive = current.agcResponsive,
            stationaryAtOnset = stationary,
            belowCollapseThreshold = current.agcOpened && current.signalDropDb < jammingMinSignalDropDb
        )
    )
    return InterferenceState(current, assessment, agcDropForGrading, awaitingAgc)
}

/**
 * Whether the device was not moving when the signals went (episode opening at [nowMs]): from
 * the receiver's speed in the last few fixes, otherwise from the accelerometer; null when
 * neither knows. See [GnssSignalLossClassifier.stationaryAtOnset].
 */
private fun GnssSatelliteMonitor.stationaryBefore(nowMs: Long): Boolean? =
    GnssSignalLossClassifier.stationaryAtOnset(
        recentSpeedsMps = jumpDetector.recentSpeeds(
            nowMs, GnssSignalLossClassifier.ONSET_SPEED_LOOKBACK_MS, GnssSignalLossClassifier.ONSET_SPEED_FIXES
        ),
        stillSinceMs = stillness.stillSinceMs(nowMs),
        onsetMs = nowMs
    )

/**
 * Publish the reported interference episode while it lasts (see
 * [GnssSatelliteMonitor.interferenceEpisode]): on the first report, when a later report
 * changes its type, and then every EPISODE_KEEPALIVE_MS. Call under the lock.
 */
private fun GnssSatelliteMonitor.publishInterferenceEpisode(nowMs: Long) {
    val ep = episode
    val anomalyId = ep?.reportedAnomalyId
    val type = ep?.reportedType
    if (ep == null || anomalyId == null || type == null) {
        if (_interferenceEpisode.value != null) _interferenceEpisode.value = null
        return
    }
    val published = _interferenceEpisode.value
    val wallNow = System.currentTimeMillis()
    if (published != null && published.anomalyId == anomalyId && published.type == type &&
        wallNow - published.lastSeenAt in 0 until GnssSatelliteMonitor.EPISODE_KEEPALIVE_MS
    ) return
    _interferenceEpisode.value = GnssSatelliteMonitor.InterferenceEpisodeInfo(
        anomalyId = anomalyId,
        type = type,
        startedAt = wallNow - (nowMs - ep.onsetMs),
        lastSeenAt = wallNow
    )
}

/** Gather the spoofing evidence of one frame and score it. */
private fun GnssSatelliteMonitor.evaluateSpoofing(
    tracked: List<SatelliteInfo>,
    usedInFix: Int,
    hasFix: Boolean,
    nowMs: Long
): SpoofingEvaluation {
    val crossCheck = patternEnabled(GnssPattern.CONSTELLATION_CROSSCHECK)
    val uniformityWanted = patternEnabled(GnssPattern.SPOOFING) || patternEnabled(GnssPattern.SIGNAL_ANOMALY)
    val geometryWanted = patternEnabled(GnssPattern.SPOOFING) || patternEnabled(GnssPattern.GEOMETRY_ANOMALY)
    val indicators = mutableListOf<String>()

    // Signal strength across the sky. Elevation is only meaningful once the receiver has
    // almanac or ephemeris for the satellite; before that it is reported as 0 degrees.
    val flatness = if (uniformityWanted) {
        GnssCn0Flatness.assess(
            tracked.filter { it.hasEphemeris || it.hasAlmanac }.map {
                GnssCn0Flatness.Sample(
                    cn0DbHz = it.cn0DbHz.toDouble(),
                    elevationDeg = it.elevationDegrees.toDouble(),
                    band = GnssAgcTracker.bandOf(it.carrierFrequencyHz?.toDouble()),
                    constellation = it.constellation.displayName
                )
            }
        )
    } else GnssCn0Flatness.assess(emptyList())
    when (flatness.verdict) {
        GnssCn0Flatness.Verdict.FLAT -> indicators.add(
            fmt(
                "Signal strength is flat across the sky: %d %s signals within %.1f dB (standard deviation) over %.0f° of elevation",
                flatness.satellites, flatness.group, flatness.stdDevDb, flatness.elevationSpanDeg
            )
        )
        GnssCn0Flatness.Verdict.NEAR_FLAT -> indicators.add(
            fmt(
                "Signal strength barely varies with elevation: %d %s signals, standard deviation %.1f dB",
                flatness.satellites, flatness.group, flatness.stdDevDb
            )
        )
        else -> {}
    }
    val flatConstellations = if (crossCheck) flatness.flatConstellations.size else 0
    if (flatConstellations >= 2) {
        indicators.add("Flat signal strength on each of ${flatness.flatConstellations.joinToString()}")
    }

    val lowElevHighSignal = if (geometryWanted) {
        tracked.filter {
            (it.hasEphemeris || it.hasAlmanac) &&
                it.elevationDegrees < SPOOFING_ELEVATION_THRESHOLD &&
                it.elevationDegrees >= BELOW_HORIZON_ELEVATION &&
                it.cn0DbHz > LOW_ELEVATION_HIGH_SIGNAL_CN0
        }
    } else emptyList()
    if (lowElevHighSignal.size > GnssSpoofingScorer.LOW_ELEV_HIGH_SIGNAL_MIN_COUNT) {
        indicators.add("${lowElevHighSignal.size} satellites at the horizon with strong signals (over ${LOW_ELEVATION_HIGH_SIGNAL_CN0.toInt()} dB-Hz)")
    }
    val belowHorizon = if (geometryWanted) {
        tracked.filter {
            it.hasEphemeris && it.elevationDegrees < BELOW_HORIZON_ELEVATION && it.cn0DbHz >= BELOW_HORIZON_MIN_CN0
        }
    } else emptyList()

    val overCeiling = if (uniformityWanted) tracked.filter { it.cn0DbHz > MAX_VALID_CN0_DBH } else emptyList()
    if (overCeiling.isNotEmpty()) {
        indicators.add("${overCeiling.size} signals stronger than a satellite can deliver (over ${MAX_VALID_CN0_DBH.toInt()} dB-Hz)")
    }

    val noEphemeris = hasFix && tracked.size >= minSatellitesForFix && tracked.none { it.hasEphemeris }
    if (noEphemeris) indicators.add("A fix is held but no tracked satellite has ephemeris data")

    // An observation with too few tracked satellites is not scored: "nothing tracked" used
    // to come out as "0% match" and was listed as a spoofing indicator (issue #21).
    val constellationMatch = GnssConstellationMatcher.match(
        observedConstellations = tracked.map { it.constellation },
        trackedSatelliteCount = tracked.size,
        lat = currentLatitude,
        lon = currentLongitude,
        deviceReportedConstellations = reportedConstellations.toSet()
    )
    val missingConstellations = crossCheck && constellationMatch.isMissingExpected
    if (missingConstellations) {
        indicators.add(
            "Missing expected constellations (only ${constellationMatch.matchScore}% match; " +
                "missing ${constellationMatch.missing.joinToString { it.code }})"
        )
    }

    val jump = lastJump
    val recentJump = patternEnabled(GnssPattern.POSITION_JUMP) && jump != null &&
        nowMs - jump.timeMs in 0..CORROBORATION_WINDOW_MS
    if (recentJump && jump != null) indicators.add(fmt("Position discontinuity %.0f s ago", (nowMs - jump.timeMs) / 1000.0))

    val clockSteps = if (patternEnabled(GnssPattern.CLOCK_ANOMALY)) {
        clockAnalyzer.stepsWithin(nowMs, CORROBORATION_WINDOW_MS)
    } else emptyList()
    val timeStep = clockSteps.any { it.kind == GnssClockAnalyzer.StepKind.GNSS_TIME_STEP }
    val biasStep = clockSteps.any { it.kind == GnssClockAnalyzer.StepKind.BIAS_STEP }
    if (timeStep) indicators.add("GNSS time jumped against the phone's own clock")
    else if (biasStep) indicators.add("Receiver clock stepped without its oscillator changing")

    // Receiver gain falling while the fix stays healthy: something is overpowering the sky
    val agc = agcTracker.evidence(nowMs)
    val agcDrop = agc.maxDropDb
    val agcDropHealthy = hasFix && episode == null && agcDrop != null &&
        agcDrop >= GnssSignalLossClassifier.AGC_JAMMING_DROP_DB
    if (agcDropHealthy && agcDrop != null) {
        indicators.add(fmt("Receiver gain fell %.1f dB (%s) while the fix stayed healthy", agcDrop, agc.droppedBand ?: "?"))
    }

    val mockAge = lastMockFixMs?.let { nowMs - it }
    val mock = mockAge != null && mockAge in 0..FIX_FRESH_MS
    if (mock) indicators.add("Fixes are coming from a mock location provider")

    val crossChecks = evaluateCrossChecks(tracked, nowMs, indicators)

    val evidence = GnssSpoofingScorer.Evidence(
        flatness = flatness.verdict,
        flatConstellations = flatConstellations,
        lowElevHighSignalCount = lowElevHighSignal.size,
        overCeilingCount = overCeiling.size,
        recentPositionJump = recentJump,
        recentClockStep = biasStep,
        recentGnssTimeStep = timeStep,
        agcDropWithHealthyFix = agcDropHealthy,
        noEphemeris = noEphemeris,
        missingExpectedConstellations = missingConstellations,
        mockProvider = mock,
        networkPosition = crossChecks.position?.state ?: GnssPositionCrossCheck.State.NOT_ASSESSABLE,
        networkAgreedBefore = crossChecks.position?.agreedBefore == true,
        dopplerCommonMode = crossChecks.dopplerCommonMode,
        codeCarrierMismatch = crossChecks.codeCarrierMismatch,
        dualBand = crossChecks.dualBand?.verdict ?: GnssDualBandCheck.Verdict.NOT_ASSESSABLE,
        altitudeMismatch = crossChecks.altitudeMismatch
    )
    return SpoofingEvaluation(
        flatness = flatness,
        evidence = evidence,
        score = GnssSpoofingScorer.score(evidence),
        indicators = indicators,
        lowElevHighSignal = lowElevHighSignal,
        overCeiling = overCeiling,
        belowHorizon = belowHorizon,
        constellationMatch = constellationMatch,
        agcDropDb = agcDrop,
        crossChecks = crossChecks
    )
}

/**
 * Decide what this frame reports. Each block is gated by its pattern toggle; a block whose
 * pattern is off does not run.
 */
private fun GnssSatelliteMonitor.runAnomalyDetection(
    satellites: List<SatelliteInfo>,
    status: GnssEnvironmentStatus,
    spoofing: SpoofingEvaluation,
    interference: InterferenceState?,
    nowMs: Long
) {
    // The enriched analysis is only built when something is about to be reported
    val analysis by lazy { buildGnssAnalysis(satellites, status, spoofing, interference, nowMs) }
    val affected = satellites.map { it.constellation }.distinct()

    // ---- Spoofing ----
    val reportSpoofing = patternEnabled(GnssPattern.SPOOFING) && spoofing.score >= GnssSpoofingScorer.HIGH_THRESHOLD
    if (reportSpoofing) {
        reportAnomaly(
            type = GnssAnomalyType.SPOOFING_DETECTED,
            description = fmt("GNSS spoofing indicators - likelihood: %.0f%%", spoofing.score),
            technicalDetails = buildGnssTechnicalDetails(analysis),
            confidence = if (spoofing.score >= GnssSpoofingScorer.CRITICAL_THRESHOLD) {
                AnomalyConfidence.CRITICAL
            } else AnomalyConfidence.HIGH,
            contributingFactors = buildGnssContributingFactors(analysis),
            affectedConstellations = affected,
            analysis = analysis,
            nowMs = nowMs
        )
    }

    // A frame without the condition breaks the run the gate counts (GnssReportGate.SUSTAINED_TYPES)
    if (!reportSpoofing) reportGate.miss(GnssAnomalyType.SPOOFING_DETECTED)

    // ---- Independent cross-checks (listed in the spoofing report when that goes out) ----
    if (!reportSpoofing) reportCrossChecks(spoofing.crossChecks, { analysis }, affected, nowMs)

    // ---- Jamming / signal loss ----
    val lossType = interference?.assessment?.type
    if (interference != null && lossType != null && !interference.awaitingAgc) {
        val assessment = interference.assessment
        val ep = interference.episode
        reportAnomaly(
            type = lossType,
            description = assessment.description,
            technicalDetails = buildString {
                appendLine(buildGnssTechnicalDetails(analysis))
                appendLine()
                appendLine("=== Interference Analysis ===")
                appendLine("Kind: ${if (ep.kind == GnssSignalLossClassifier.Kind.TOTAL_LOSS) "total loss" else "partial collapse"}")
                appendLine("Tracked satellites: ${status.totalSatellites}")
                appendLine("Satellites used in fix: ${status.satellitesUsedInFix}")
                appendLine(fmt("Signal strength before: %.1f dB-Hz (strongest four)", ep.baselineStrongCn0))
                appendLine(fmt("Signal strength fell: %.1f dB", ep.signalDropDb))
                appendLine("Lasting: ${(nowMs - ep.onsetMs) / 1000} s")
                appendLine("Receiver gain change: ${interference.agcDropDb?.let { fmt("%.1f dB", -it) } ?: "not available"}")
                appendLine(
                    "Device moving at onset: " + when (ep.stationaryAtOnset) {
                        true -> "no"
                        false -> "yes"
                        null -> "unknown"
                    }
                )
            },
            confidence = assessment.confidence,
            contributingFactors = assessment.factors + listOfNotNull(
                if (!status.hasFix) "Position fix lost" else null,
                "Recommendation: move to open sky if possible and see whether the signals return"
            ),
            affectedConstellations = affected,
            analysis = analysis,
            nowMs = nowMs,
            episodeId = ep.id
        )
    }

    // ---- Signal anomalies ----
    if (patternEnabled(GnssPattern.SIGNAL_ANOMALY)) {
        val flat = spoofing.flatness
        val reportUniformity = !reportSpoofing && !status.jammingDetected && when (flat.verdict) {
            GnssCn0Flatness.Verdict.FLAT -> true
            // Near-flat alone is within what a real sky occasionally shows: needs a second indicator
            GnssCn0Flatness.Verdict.NEAR_FLAT -> spoofing.score >= GnssSpoofingScorer.MEDIUM_THRESHOLD
            else -> false
        }
        if (!reportUniformity) reportGate.miss(GnssAnomalyType.SIGNAL_UNIFORMITY)
        if (reportUniformity) {
            val isFlat = flat.verdict == GnssCn0Flatness.Verdict.FLAT
            val context = if (isFlat) {
                "Satellites at very different elevations arrive at almost the same strength - what one transmitter produces, not a sky"
            } else {
                "Signal strength does not rise with elevation - with the other indicators this may point to one transmitter"
            }
            reportAnomaly(
                type = GnssAnomalyType.SIGNAL_UNIFORMITY,
                description = fmt(
                    "Signal strength %s across the sky - standard deviation %.1f dB over %d %s signals",
                    if (isFlat) "flat" else "nearly flat", flat.stdDevDb, flat.satellites, flat.group
                ),
                technicalDetails = buildString {
                    appendLine(buildGnssTechnicalDetails(analysis))
                    appendLine()
                    appendLine("=== Signal Uniformity Analysis ===")
                    appendLine(fmt("Standard deviation: %.2f dB (%s, %d signals)", flat.stdDevDb, flat.group, flat.satellites))
                    appendLine(fmt("Elevation span: %.0f°", flat.elevationSpanDeg))
                    appendLine(fmt("Change with elevation: %+.1f dB over that span", flat.elevationEffectDb))
                    appendLine(fmt("Open sky is typically 3-6 dB; flat is at most %.1f dB", GnssCn0Flatness.FLAT_STDDEV_DB))
                    appendLine()
                    appendLine(context)
                },
                confidence = if (isFlat) AnomalyConfidence.MEDIUM else AnomalyConfidence.LOW,
                contributingFactors = listOf(context) + spoofing.indicators,
                affectedConstellations = affected,
                analysis = analysis,
                nowMs = nowMs
            )
        }

        // Two or more signals above what a satellite can deliver: a nearby transmitter
        if (spoofing.overCeiling.size >= 2) {
            reportAnomaly(
                type = GnssAnomalyType.CN0_SPIKE,
                description = "${spoofing.overCeiling.size} signals stronger than a satellite can deliver " +
                    "(over ${MAX_VALID_CN0_DBH.toInt()} dB-Hz)",
                technicalDetails = buildGnssTechnicalDetails(analysis),
                confidence = AnomalyConfidence.MEDIUM,
                contributingFactors = listOf(
                    "Strongest: " + spoofing.overCeiling.sortedByDescending { it.cn0DbHz }.take(3)
                        .joinToString { fmt("%s%d %.0f dB-Hz", it.constellation.code, it.svid, it.cn0DbHz) },
                    "Satellite signals reach a phone at no more than about ${MAX_VALID_CN0_DBH.toInt()} dB-Hz; " +
                        "stronger suggests a transmitter nearby"
                ),
                affectedConstellations = spoofing.overCeiling.map { it.constellation }.distinct(),
                analysis = analysis,
                nowMs = nowMs
            )
        }
    }

    // ---- Geometry ----
    if (patternEnabled(GnssPattern.GEOMETRY_ANOMALY)) {
        val lowStrong = spoofing.lowElevHighSignal
        if (lowStrong.size > 5) {
            reportAnomaly(
                type = GnssAnomalyType.ELEVATION_ANOMALY,
                description = "${lowStrong.size} low-elevation satellites with suspiciously high signal",
                technicalDetails = buildGnssTechnicalDetails(analysis),
                confidence = AnomalyConfidence.HIGH,
                contributingFactors = listOf(
                    "Satellites below ${SPOOFING_ELEVATION_THRESHOLD.toInt()}° elevation with C/N0 over ${LOW_ELEVATION_HIGH_SIGNAL_CN0.toInt()} dB-Hz",
                    "Triggering: ${lowStrong.take(3).joinToString { "${it.constellation.code}${it.svid}" }}",
                    "Signals from the horizon pass through the most atmosphere and the weakest part of the antenna pattern"
                ),
                affectedConstellations = lowStrong.map { it.constellation }.distinct(),
                analysis = analysis,
                nowMs = nowMs
            )
        }
        val below = spoofing.belowHorizon
        if (below.size >= 2) {
            reportAnomaly(
                type = GnssAnomalyType.IMPOSSIBLE_GEOMETRY,
                description = "${below.size} satellites tracked that the receiver's own orbit data places below the horizon",
                technicalDetails = buildGnssTechnicalDetails(analysis),
                confidence = AnomalyConfidence.HIGH,
                contributingFactors = listOf(
                    "Tracked: " + below.take(4).joinToString {
                        fmt("%s%d at %.0f° with %.0f dB-Hz", it.constellation.code, it.svid, it.elevationDegrees, it.cn0DbHz)
                    },
                    "A satellite below the horizon cannot be received at ground level; " +
                        "the signals and the orbit data do not belong together"
                ),
                affectedConstellations = below.map { it.constellation }.distinct(),
                analysis = analysis,
                nowMs = nowMs
            )
        }
    }

    // ---- One constellation gone while another carries on ----
    if (patternEnabled(GnssPattern.CONSTELLATION_CROSSCHECK) && interference == null) {
        val change = timeline.constellationChange(nowMs)
        val dropouts = if (change != null) GnssConstellationDropout.detect(change.first, change.second) else emptyList()
        if (dropouts.isNotEmpty()) {
            val agcDrop = spoofing.agcDropDb
            val gainFell = agcDrop != null && agcDrop >= GnssSignalLossClassifier.AGC_JAMMING_DROP_DB
            val names = dropouts.joinToString { it.constellation.displayName }
            val witnesses = dropouts.first().witnesses.joinToString { it.displayName }
            reportAnomaly(
                type = GnssAnomalyType.CONSTELLATION_DROPOUT,
                description = "$names stopped being received while $witnesses carried on unchanged",
                technicalDetails = buildString {
                    appendLine(buildGnssTechnicalDetails(analysis))
                    appendLine()
                    appendLine("=== Constellation Dropout ===")
                    dropouts.forEach {
                        appendLine(
                            fmt(
                                "%s: %d satellites at %.1f dB-Hz -> %d",
                                it.constellation.displayName, it.trackedBefore, it.cn0Before, it.trackedAfter
                            )
                        )
                    }
                    appendLine("Unaffected: $witnesses")
                    appendLine("Receiver gain change: ${agcDrop?.let { fmt("%.1f dB", -it) } ?: "not available"}")
                },
                confidence = if (gainFell) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
                contributingFactors = listOfNotNull(
                    "An obstruction removes satellites of every system alike; losing one system only points to " +
                        "interference on its frequency or a receiver captured on another system",
                    if (gainFell) fmt("Receiver gain fell %.1f dB at the same time", agcDrop) else null,
                    "A receiver saving power can also stop using a constellation by itself"
                ),
                affectedConstellations = dropouts.map { it.constellation },
                analysis = analysis,
                nowMs = nowMs
            )
        }
    }
}

/**
 * Report a GNSS anomaly through the two-stage gate ([com.flockyou.detection.gnss.GnssReportGate]):
 * confirmation (the condition has to be seen repeatedly within a window), then a per-type
 * cooldown of [GnssSatelliteMonitor.DEFAULT_ANOMALY_COOLDOWN_MS], which a more severe report
 * passes. Call under the monitor's lock.
 *
 * @param nowMs monotonic time of the observation
 * @param episodeId the ongoing episode this observation belongs to, if any: an episode is
 *        reported once, plus once per escalation
 * @param confirmed the observation is a discrete event that the caller has already
 *        validated (a clock step), so it skips the repeat-confirmation and goes straight to
 *        the cooldown
 */
internal fun GnssSatelliteMonitor.reportAnomaly(
    type: GnssAnomalyType,
    description: String,
    technicalDetails: String,
    confidence: AnomalyConfidence,
    contributingFactors: List<String>,
    affectedConstellations: List<ConstellationType> = emptyList(),
    analysis: GnssAnomalyAnalysis? = null,
    nowMs: Long = clock(),
    episodeId: Long? = null,
    confirmed: Boolean = false
) {
    if (!confirmed && !reportGate.confirm(type, confidence == AnomalyConfidence.CRITICAL, nowMs)) return
    // A sustained condition is CRITICAL only when its whole run was (GnssReportGate.SUSTAINED_TYPES)
    @Suppress("NAME_SHADOWING")
    val confidence = if (!confirmed && confidence == AnomalyConfidence.CRITICAL &&
        type in GnssReportGate.SUSTAINED_TYPES && !reportGate.lastRunAllCritical(type)
    ) AnomalyConfidence.HIGH else confidence

    val severity = when (confidence) {
        AnomalyConfidence.CRITICAL -> ThreatLevel.CRITICAL
        AnomalyConfidence.HIGH -> ThreatLevel.HIGH
        AnomalyConfidence.MEDIUM -> ThreatLevel.MEDIUM
        AnomalyConfidence.LOW -> ThreatLevel.LOW
    }
    if (!reportGate.allow(type, severity, nowMs, episodeId)) return

    // Every report of one interference episode belongs to the row of its first report
    val current = episode
    val inEpisode = episodeId != null && current != null && current.id == episodeId
    // and reports of any other condition that goes on belong to the row of the first one
    val id = UUID.randomUUID().toString()
    val rowKey = if (inEpisode) current?.reportedAnomalyId else reportGate.rowKey(type, id, nowMs).takeIf { it != id }

    val anomaly = GnssAnomaly(
        id = id,
        rowKey = rowKey,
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

    if (inEpisode && current != null) {
        if (current.reportedAnomalyId == null) current.reportedAnomalyId = anomaly.id
        current.reportedType = type
    }

    // A later report replaces the earlier one of its row in the list (one entry, one row)
    if (rowKey != null) detectedAnomalies.removeAll { it.storedRowKey == rowKey }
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

/** Population variance; 0.0 for fewer than two values. */
internal fun calculateVariance(values: List<Double>): Double {
    if (values.size < 2) return 0.0
    val mean = values.average()
    return values.sumOf { (it - mean) * (it - mean) } / values.size
}
