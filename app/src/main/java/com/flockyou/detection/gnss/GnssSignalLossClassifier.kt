package com.flockyou.detection.gnss

import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence

/**
 * Grades a sudden total loss of GNSS signals as jamming versus an environmental cause.
 *
 * Driving into a tunnel or underground car park, or stepping into a lift, looks exactly like
 * a jammer on C/N0 and satellite counts alone: every signal disappears at once and the fix is
 * lost. So the loss alone is reported at MEDIUM with wording that says it may be
 * environmental, and the level only rises with evidence:
 *
 *  - **Receiver gain (AGC) fell** while the signals were lost -> CRITICAL. AGC rises when
 *    less power reaches the antenna (a structure blocking the sky) and falls when strong
 *    in-band power arrives (a jammer), so a drop is something a structure cannot produce.
 *    Android reports it per measurement (API 26) or per band (API 33); many devices do not.
 *  - **The loss persisted** beyond [STRUCTURE_ENTRY_WINDOW_MS] -> HIGH. A tunnel or lift
 *    passes in well under that, so a genuine sustained jammer still reaches HIGH on a device
 *    without AGC. A long stay in an underground car park can also reach it, which is why the
 *    wording keeps the environmental caveat.
 */
object GnssSignalLossClassifier {

    /** AGC drop (dB below the healthy-reception baseline) treated as in-band interference. */
    const val AGC_JAMMING_DROP_DB = 5.0

    /** An AGC sample older than this says nothing about the current loss. */
    const val AGC_SAMPLE_MAX_AGE_MS = 10_000L

    /** Longer than a tunnel, lift or garage ramp; a loss lasting beyond this is "sustained". */
    const val STRUCTURE_ENTRY_WINDOW_MS = 180_000L

    data class Assessment(
        val confidence: AnomalyConfidence,
        val agcEvidence: Boolean,
        val sustained: Boolean,
        val description: String,
        val factors: List<String>
    )

    /**
     * AGC drop in dB for the current moment, or null when there is no usable sample.
     *
     * @param baselineDb AGC level during healthy reception
     * @param latestDb most recent AGC level
     * @param latestAgeMs age of [latestDb]
     */
    fun agcDropDb(baselineDb: Double?, latestDb: Double?, latestAgeMs: Long): Double? {
        if (baselineDb == null || latestDb == null) return null
        if (latestAgeMs < 0 || latestAgeMs > AGC_SAMPLE_MAX_AGE_MS) return null
        return baselineDb - latestDb
    }

    /**
     * @param agcDropDb from [agcDropDb]; null when the device does not report AGC
     * @param lossDurationMs time since the sudden loss began (loss still ongoing)
     */
    fun assess(agcDropDb: Double?, lossDurationMs: Long): Assessment {
        val agcEvidence = agcDropDb != null && agcDropDb >= AGC_JAMMING_DROP_DB
        val sustained = lossDurationMs >= STRUCTURE_ENTRY_WINDOW_MS
        val minutes = lossDurationMs / 60_000.0

        val confidence = when {
            agcEvidence -> AnomalyConfidence.CRITICAL
            sustained -> AnomalyConfidence.HIGH
            else -> AnomalyConfidence.MEDIUM
        }

        val description = when {
            agcEvidence -> "GNSS jamming: receiver gain fell ${String.format("%.1f", agcDropDb)} dB " +
                "while all signals were lost (strong in-band interference)"
            sustained -> "GNSS signals lost for ${String.format("%.1f", minutes)} min - possible jamming " +
                "(expected if you are underground or inside a large structure)"
            else -> "Sudden loss of all GNSS signals - could be environmental (tunnel, underground " +
                "car park, lift, building) or jamming"
        }

        val factors = buildList {
            if (agcEvidence) {
                add("Automatic gain control dropped ${String.format("%.1f", agcDropDb)} dB below normal - " +
                    "a tunnel or building raises receiver gain, a jammer lowers it")
            } else if (agcDropDb != null) {
                add("Receiver gain did not drop (change ${String.format("%.1f", -agcDropDb)} dB) - " +
                    "consistent with signals being blocked rather than jammed")
            } else {
                add("Receiver gain (AGC) not reported by this device - cannot tell blocking from jamming")
            }
            if (sustained) {
                add("Loss has persisted ${String.format("%.1f", minutes)} min - longer than a tunnel or lift")
            } else if (!agcEvidence) {
                add("Signal loss could be environmental: tunnels, underground car parks, lifts and " +
                    "buildings block GNSS completely")
            }
        }

        return Assessment(confidence, agcEvidence, sustained, description, factors)
    }
}
