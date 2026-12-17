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
 *  - **The device was not moving when the signals went** (GNSS speed before the onset near
 *    zero, see [Evidence.stationaryAtOnset]): a structure cannot appear around a device that
 *    stays where it is. Total loss -> HIGH once it has lasted [STATIONARY_CONFIRM_MS],
 *    partial collapse -> MEDIUM. Closing a garage door or a lift door on a stationary phone
 *    produces the same picture, so this evidence does not reach CRITICAL.
 *
 * Counter-evidence demotes: when a responsive AGC is being reported and it did NOT fall, the
 * power reaching the antenna did not rise, which is obstruction. A total loss is then a LOW
 * "signal loss" (not "jamming") and a partial collapse is not reported at all.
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
 */
object GnssSignalLossClassifier {

    /** AGC drop (dB below the healthy-reception baseline) treated as in-band interference. */
    const val AGC_JAMMING_DROP_DB = 5.0

    /** A responsive AGC that fell less than this (or rose) is evidence of obstruction. */
    const val AGC_COUNTER_MAX_DROP_DB = 2.0

    /** How long a stationary-onset total loss must last before it is graded HIGH. */
    const val STATIONARY_CONFIRM_MS = 20_000L

    /** GNSS speed (m/s) below which the device counts as not moving. */
    const val STATIONARY_MAX_SPEED_MPS = 0.5

    /** Longer than a tunnel, lift or garage ramp; only used in the wording. */
    const val STRUCTURE_ENTRY_WINDOW_MS = 180_000L

    enum class Kind { TOTAL_LOSS, PARTIAL_COLLAPSE }

    /**
     * @param agcDropDb largest AGC fall below baseline, latched over the episode; null when
     *        the device reports no usable AGC
     * @param agcResponsive whether the AGC has shown that its level can move
     * @param stationaryAtOnset true / false when GNSS speed before the onset is known, null
     *        when it is not
     */
    data class Evidence(
        val kind: Kind,
        val durationMs: Long,
        val signalDropDb: Double,
        val agcDropDb: Double?,
        val agcResponsive: Boolean,
        val stationaryAtOnset: Boolean?
    )

    data class Assessment(
        /** JAMMING_DETECTED, SUDDEN_SIGNAL_LOSS, or null when nothing should be reported. */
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
                else -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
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
                agcEvidence -> Triple(
                    GnssAnomalyType.JAMMING_DETECTED,
                    AnomalyConfidence.HIGH,
                    "GNSS interference: signal strength fell $dropText dB and receiver " +
                        "gain fell $agcText dB while satellites were still tracked (partial jamming)"
                )
                agcCounter -> Triple(
                    null,
                    AnomalyConfidence.LOW,
                    "Signal strength fell $dropText dB with receiver gain unchanged - obstruction"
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

        val (type, confidence, description) = graded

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
                true -> add("Device was not moving when the signals went (GNSS speed near zero, or accelerometer at rest, before the loss)")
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
