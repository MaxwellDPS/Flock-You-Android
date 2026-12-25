package com.flockyou.detection.gnss

import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType

/**
 * Grades a sudden loss or collapse of GNSS signals as interference versus an environmental
 * cause.
 *
 * Walking into a building, driving into a tunnel or stepping into a lift looks exactly like
 * a jammer on C/N0 and satellite counts alone. Signal loss by itself, however long it lasts,
 * is therefore never graded above MEDIUM; HIGH and CRITICAL need evidence a structure cannot
 * produce:
 *
 *  - **Receiver gain (AGC) fell** in some band (see [GnssAgcTracker]): strong in-band power
 *    arrived. Total loss -> CRITICAL, partial collapse -> HIGH.
 *  - **The device was not moving when the signals went** (see [stationaryAtOnset] and
 *    [movedDuringLoss]): a structure cannot appear around a device that stays where it is.
 *    Total loss -> HIGH once it has lasted [STATIONARY_CONFIRM_MS], partial collapse ->
 *    MEDIUM. Closing a garage door or a lift door on a stationary phone produces the same
 *    picture, so this evidence does not reach CRITICAL.
 *
 * A loss with neither kind of evidence is a SUDDEN_SIGNAL_LOSS (stored as GNSS_SIGNAL_LOSS),
 * not JAMMING_DETECTED: the stored method has to say what was measured, and the cross-detector
 * rule (ai/correlation/BroadbandJammingRule.kt) treats GNSS_JAMMING as direct jamming evidence
 * and GNSS_SIGNAL_LOSS as supporting only. Its level is unchanged (MEDIUM for a total loss).
 *
 * Counter-evidence demotes: when a responsive AGC is being reported and it did NOT fall, the
 * power reaching the antenna did not rise, which is obstruction. A total loss is then a LOW
 * "signal loss" (not "jamming"), and so is a partial collapse.
 *
 * Detection-lowering changes against the previous classifier, and why real jamming stays
 * visible:
 *  1. A loss that merely persisted for 3 minutes used to become HIGH. Sitting in a basement
 *     or an underground car park for 3 minutes is far more common than a jammer, and the
 *     duration adds no information about the cause. It now stays MEDIUM ("possible jamming,
 *     may be environmental") unless AGC or stationary evidence exists; the detection is still
 *     stored and shown, at the level the evidence supports.
 *  2. With AGC reported, responsive and not fallen, a total loss used to be MEDIUM jamming and
 *     is now LOW signal loss. A jammer strong enough to remove every signal raises in-band
 *     power by tens of dB, which a responsive AGC cannot fail to show; a receiver whose AGC
 *     value never moves is treated as having no AGC, not as counter-evidence.
 *  3. A loss with no AGC and no stationary evidence is stored as a signal loss instead of
 *     jamming, at the same MEDIUM level. Nothing measured says "jamming"; the row is still
 *     stored and shown, it simply stops counting as a jamming band in the cross-detector
 *     rule, where an underground car park next to a 2G fallback produced a HIGH finding.
 *     A jammer is still graded jamming by the AGC fall it causes, or by the device being
 *     still.
 *  4. A partial collapse with a receiver-gain fall between [AGC_JAMMING_DROP_DB] and
 *     [AGC_STRONG_DROP_DB] on a device that was moving when it began is MEDIUM, not HIGH
 *     (approved by the owner, 2026-12-17). Observed on a Pixel: signal strength fell 8 dB and
 *     gain 5.3 dB in the minute the phone was carried indoors, and the HIGH "GNSS
 *     interference" repeated 49 times while it lay inside. The gain of this receiver does
 *     move by a few dB on going under cover, so a fall just over the limit, on a phone that
 *     was moving, does not separate interference from a building. Still HIGH: a fall of
 *     [AGC_STRONG_DROP_DB] or more, a device that was not moving or whose motion is unknown.
 *     Still CRITICAL: a total loss with a gain fall. The row stays a jamming row and is
 *     stored and shown.
 *  5. A loss or collapse with a responsive gain that did not fall, on a device that was moving,
 *     is not reported at all (approved by the owner, 2026-12-25); it stays an event of the GNSS
 *     timeline. Two measurements agree on going under cover: 33 of the 34 signal-loss rows of a
 *     week of driving were this. The episode is still followed, and reported as jamming as soon
 *     as the gain falls. Masked: a jammer on a receiver whose gain reading moves but is wrong.
 *     Still reported: no gain reading, a gain that never moves, a device that was not moving or
 *     whose motion is unknown.
 */
object GnssSignalLossClassifier {

    /** AGC drop (dB below the healthy-reception baseline) treated as in-band interference. */
    const val AGC_JAMMING_DROP_DB = 5.0

    /**
     * AGC drop (dB) from which a partial collapse is graded HIGH even on a device that was
     * moving when it began. Twice [AGC_JAMMING_DROP_DB]: far outside the few dB the gain
     * was seen to move on going indoors. From that reasoning, not from a measurement series.
     */
    const val AGC_STRONG_DROP_DB = 10.0

    /** A responsive AGC that fell less than this (or rose) is evidence of obstruction. */
    const val AGC_COUNTER_MAX_DROP_DB = 2.0

    /** How long a stationary-onset total loss must last before it is graded HIGH. */
    const val STATIONARY_CONFIRM_MS = 20_000L

    /** GNSS speed (m/s) below which the device counts as not moving. */
    const val STATIONARY_MAX_SPEED_MPS = 0.5

    /**
     * A C/N0 fall this large (dB) together with an AGC fall of [AGC_JAMMING_DROP_DB] opens an
     * interference episode even below the user's collapse threshold: the two measurements
     * agree that in-band power rose, which an obstruction cannot do.
     */
    const val AGC_CORROBORATED_MIN_DROP_DB = 5.0

    /** Fixes before the onset looked at for motion: those of this window before the episode opened. */
    const val ONSET_SPEED_LOOKBACK_MS = 12_000L

    /** The most recent fixes (with speed) of that window that are used. */
    const val ONSET_SPEED_FIXES = 3

    /** Accelerometer stillness must predate the onset by this much to count as "not moving". */
    const val STILL_BEFORE_ONSET_MS = 15_000L

    /** Longer than a tunnel, lift or garage ramp; only used in the wording. */
    const val STRUCTURE_ENTRY_WINDOW_MS = 180_000L

    enum class Kind { TOTAL_LOSS, PARTIAL_COLLAPSE }

    /**
     * @param agcDropDb largest AGC fall below baseline, latched over the episode; null when
     *        the device reports no usable AGC
     * @param agcResponsive whether the AGC has shown that its level can move
     * @param stationaryAtOnset true / false when the motion around the onset is known (see
     *        [stationaryAtOnset], false as well once [movedDuringLoss]), null when it is not
     * @param belowCollapseThreshold the episode was opened by an AGC fall with a C/N0 fall
     *        smaller than the user's collapse threshold (see [AGC_CORROBORATED_MIN_DROP_DB])
     */
    data class Evidence(
        val kind: Kind,
        val durationMs: Long,
        val signalDropDb: Double,
        val agcDropDb: Double?,
        val agcResponsive: Boolean,
        val stationaryAtOnset: Boolean?,
        val belowCollapseThreshold: Boolean = false
    )

    /**
     * Whether the device was standing still when the signals went.
     *
     * Only the motion immediately before the onset counts: [recentSpeedsMps] are the speeds of
     * the last [ONSET_SPEED_FIXES] fixes of the [ONSET_SPEED_LOOKBACK_MS] before the episode
     * opened (oldest first). All of them must be below [STATIONARY_MAX_SPEED_MPS]. A median
     * over 45 s used to read "waited 30 s at a car park barrier, then drove in" as stationary
     * and graded the loss HIGH jamming. Without at least two such fixes, accelerometer
     * stillness of [STILL_BEFORE_ONSET_MS] before [onsetMs] counts; otherwise unknown.
     *
     * @param stillSinceMs accelerometer stillness start, null when moving or no data
     */
    fun stationaryAtOnset(recentSpeedsMps: List<Double>, stillSinceMs: Long?, onsetMs: Long): Boolean? {
        if (recentSpeedsMps.size >= 2) return recentSpeedsMps.all { it < STATIONARY_MAX_SPEED_MPS }
        if (stillSinceMs != null && onsetMs - stillSinceMs >= STILL_BEFORE_ONSET_MS) return true
        return null
    }

    /**
     * True when the accelerometer, while delivering data, shows the device moving at some
     * point after [onsetMs] (it is not at rest now, or its rest began after the onset). A
     * device carried or driven into a structure is moving through the loss; one that is not
     * delivering accelerometer data is not judged.
     *
     * Detection-lowering: a phone held in the hand (never "at rest" to the accelerometer)
     * no longer gets the HIGH "was not moving" grading from GNSS speed alone. That grading is
     * a claim that nothing moved; a moving accelerometer contradicts it. The loss is still
     * reported (MEDIUM), and a receiver-gain fall still makes it CRITICAL jamming.
     */
    fun movedDuringLoss(accelerometerReporting: Boolean, stillSinceMs: Long?, onsetMs: Long): Boolean =
        accelerometerReporting && (stillSinceMs == null || stillSinceMs > onsetMs)

    data class Assessment(
        /** JAMMING_DETECTED or SUDDEN_SIGNAL_LOSS; null when nothing should be reported. */
        val type: GnssAnomalyType?,
        val confidence: AnomalyConfidence,
        val agcEvidence: Boolean,
        val agcCounterEvidence: Boolean,
        val stationaryEvidence: Boolean,
        val description: String,
        val factors: List<String>
    )

    fun assess(e: Evidence): Assessment {
        val agcEvidence = e.agcDropDb != null && e.agcDropDb >= AGC_JAMMING_DROP_DB
        val agcCounter = !agcEvidence && e.agcDropDb != null && e.agcResponsive &&
            e.agcDropDb < AGC_COUNTER_MAX_DROP_DB
        val stationary = e.stationaryAtOnset == true && !agcCounter
        val wentUnderCover = agcCounter && e.stationaryAtOnset == false
        val minutes = e.durationMs / 60_000.0
        val dropText = String.format(java.util.Locale.US, "%.0f", e.signalDropDb)
        val agcText = e.agcDropDb?.let { String.format(java.util.Locale.US, "%.1f", it) }

        val graded: Triple<GnssAnomalyType?, AnomalyConfidence, String> = when (e.kind) {
            Kind.TOTAL_LOSS -> when {
                agcEvidence -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.CRITICAL,
                    "GNSS jamming: receiver gain fell $agcText dB while all signals " +
                        "were lost (strong in-band interference)"
                )
                agcCounter -> Triple(
                    GnssAnomalyType.SUDDEN_SIGNAL_LOSS,
                    AnomalyConfidence.LOW,
                    "All GNSS signals lost, receiver gain did not fall - signals are " +
                        "being blocked (building, tunnel, vehicle), not jammed"
                )
                stationary && e.durationMs >= STATIONARY_CONFIRM_MS -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.HIGH,
                    "Probable GNSS jamming: all signals were lost while the device " +
                        "was not moving, so no structure came between it and the sky"
                )
                stationary -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.MEDIUM,
                    "Possible GNSS jamming: all signals were lost while the device was not moving"
                )
                // No interference evidence: a signal loss, at the level it always had
                else -> Triple(
                    GnssAnomalyType.SUDDEN_SIGNAL_LOSS,
                    AnomalyConfidence.MEDIUM,
                    if (e.durationMs >= STRUCTURE_ENTRY_WINDOW_MS) {
                        "GNSS signals lost for ${String.format(java.util.Locale.US, "%.1f", minutes)} min - " +
                            "possible jamming; could be environmental (underground, inside a large structure)"
                    } else {
                        "Sudden loss of all GNSS signals - could be environmental (tunnel, underground " +
                            "car park, lift, building) or jamming"
                    }
                )
            }
            Kind.PARTIAL_COLLAPSE -> when {
                agcEvidence && e.belowCollapseThreshold -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.MEDIUM,
                    "Possible GNSS interference: receiver gain fell $agcText dB while signal " +
                        "strength fell $dropText dB (in-band power rose)"
                )
                agcEvidence && e.stationaryAtOnset == false && (e.agcDropDb ?: 0.0) < AGC_STRONG_DROP_DB -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.MEDIUM,
                    "Possible GNSS interference: signal strength fell $dropText dB and receiver gain fell " +
                        "$agcText dB as the device was moving - going under cover can do this too"
                )
                agcEvidence -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.HIGH,
                    "GNSS interference: signal strength fell $dropText dB and receiver " +
                        "gain fell $agcText dB while satellites were still tracked (partial jamming)"
                )
                // Reported (LOW) rather than dropped: a jammer that lowers C/N0 by this much
                // raises the noise power at the antenna by about as much, which a responsive
                // AGC shows, so this is almost certainly obstruction; but the row costs nothing
                // and keeps the episode visible if the AGC reading is wrong.
                agcCounter -> Triple(
                    GnssAnomalyType.SUDDEN_SIGNAL_LOSS,
                    AnomalyConfidence.LOW,
                    "Signal strength fell $dropText dB with receiver gain unchanged - most likely obstruction"
                )
                stationary -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.MEDIUM,
                    "Possible GNSS interference: signal strength fell $dropText dB on " +
                        "all satellites while the device was not moving"
                )
                else -> Triple(
                    GnssAnomalyType.SUDDEN_SIGNAL_LOSS,
                    AnomalyConfidence.LOW,
                    "GNSS signal strength fell $dropText dB on all satellites - usually " +
                        "going under cover; interference cannot be ruled out on this device"
                )
            }
        }

        val (gradedType, confidence, description) = graded
        // Detection-lowering, justification: point 5 of the object comment
        val type = if (wentUnderCover) null else gradedType

        val factors = buildList {
            when {
                agcEvidence -> add(
                    "Automatic gain control fell $agcText dB below normal - an obstruction leaves " +
                        "receiver gain unchanged or raises it, in-band interference lowers it"
                )
                agcCounter -> add(
                    "Receiver gain did not fall (change ${String.format(java.util.Locale.US, "%.1f", -(e.agcDropDb ?: 0.0))} dB) - " +
                        "consistent with signals being blocked rather than jammed"
                )
                e.agcDropDb != null -> add(
                    "Receiver gain change is inconclusive (${String.format(java.util.Locale.US, "%.1f", -e.agcDropDb)} dB)"
                )
                else -> add("Receiver gain (AGC) not available from this device right now - cannot tell blocking from jamming by gain")
            }
            when (e.stationaryAtOnset) {
                true -> add("Device was not moving when the signals went (GNSS speed near zero in the last seconds, or accelerometer at rest) and has not moved since")
                false -> add("Device was moving when the signals went - entering a structure is a likely cause")
                null -> add("Movement before the loss unknown")
            }
            add("Signal strength fell $dropText dB")
            if (e.kind == Kind.TOTAL_LOSS) {
                add("Signals lost for ${e.durationMs / 1000} s")
            }
        }

        return Assessment(type, confidence, agcEvidence, agcCounter, stationary, description, factors)
    }
}
