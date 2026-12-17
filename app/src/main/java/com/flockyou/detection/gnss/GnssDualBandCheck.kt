package com.flockyou.detection.gnss

/**
 * Compares what the receiver tracks on its two frequency bands (L1/E1/B1 against
 * L5/E5a/B2a and the other lower bands), on devices that report the carrier frequency of
 * each signal (API 26, chipset dependent; single-band receivers are never assessed).
 *
 * The common, cheap spoofer transmits on L1 only. A dual-band receiver under such a spoofer
 * shows one of two pictures, and neither needs any reference outside the phone:
 *
 *  - [Verdict.SECOND_BAND_MISSING]: several satellites that are known to transmit on the
 *    second band are strong on L1 and not one of them is tracked on the second band. Which
 *    satellites transmit a second signal is learnt from this session (a satellite seen on
 *    both bands). For Galileo and QZSS, whose satellites all transmit E5a / L5 (Galileo OS
 *    SIS ICD; IS-QZSS-L5), every satellite counts once the receiver is known to track that
 *    constellation's lower band at all. GPS and BeiDou satellites are only counted once seen
 *    on both bands, because older GPS (before Block IIF) and BeiDou-2 satellites have no
 *    L5/B2a.
 *  - [Verdict.BAND_GAP_SHIFT]: satellites are still tracked on both bands, but L1 has become
 *    stronger than the second band by [GAP_SHIFT_DB] more than this session's own baseline
 *    for that difference, across the sky at once (the median over the dual-band satellites).
 *
 * Innocent causes, which is why either verdict is weak evidence by itself: receivers may
 * stop using the second band to save power, and the two bands use different antennas, so a
 * hand or a case can attenuate one band only.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssDualBandCheck {

    companion object {
        const val PRIMARY_BAND = "L1"

        /** L1 strength (dB-Hz) at which a second-band signal of the same satellite is normally tracked too. */
        const val STRONG_PRIMARY_CN0_DBHZ = 35.0

        /** Strong second-band-capable satellites needed before their second band is missed. */
        const val MIN_EXPECTED_SATELLITES = 4

        /** Dual-band satellites needed for the strength difference to be compared. */
        const val MIN_DUAL_SATELLITES = 3

        /** Frames with enough dual-band satellites before the baseline counts. */
        const val MIN_BASELINE_FRAMES = 30

        /** Rise of (L1 - second band) over its baseline that counts as a shift, dB. */
        const val GAP_SHIFT_DB = 10.0

        /** The baseline only follows differences within this of itself, dB. */
        const val BASELINE_FOLLOW_DB = 4.0
        const val BASELINE_ALPHA = 0.02

        /** Constellations whose satellites all transmit on the lower band. */
        val ALWAYS_DUAL_BAND: Set<String> = setOf("Galileo", "QZSS")
    }

    /**
     * One tracked signal (C/N0 above zero).
     *
     * @property band as [GnssAgcTracker.bandOf] names it
     */
    data class Signal(val constellation: String, val svid: Int, val band: String, val cn0DbHz: Double)

    enum class Verdict { NOT_ASSESSABLE, CONSISTENT, SECOND_BAND_MISSING, BAND_GAP_SHIFT }

    data class Result(
        val verdict: Verdict,
        /** Second-band-capable satellites that are strong on L1 in this frame. */
        val expectedSecondBand: Int,
        /** How many of those are tracked on the second band. */
        val trackedSecondBand: Int,
        /** Satellites tracked on both bands in this frame. */
        val dualSatellites: Int,
        /** Median (L1 - second band) C/N0 of this frame, dB; null with too few dual satellites. */
        val gapDb: Double?,
        /** This session's baseline of [gapDb]; null until it has formed. */
        val baselineGapDb: Double?
    ) {
        val isSuspicious: Boolean
            get() = verdict == Verdict.SECOND_BAND_MISSING || verdict == Verdict.BAND_GAP_SHIFT
    }

    /** Satellites ("constellation svid") seen on both bands this session. */
    private val dualCapable = HashSet<String>()
    private var secondBandSeen = false
    /** Constellations seen on a lower band this session. */
    private val secondBandConstellations = HashSet<String>()
    private var baselineGap = 0.0
    private var baselineFrames = 0

    /**
     * @param lowerBandConstellations constellations for which the platform states the
     *        receiver supports a lower band (GnssCapabilities signal types, API 34); null or
     *        empty when unknown. Without it a constellation counts as dual-band once one of
     *        its satellites has been tracked on a lower band in this session.
     */
    fun assess(signals: List<Signal>, lowerBandConstellations: Set<String>? = null): Result {
        val stated = lowerBandConstellations ?: emptySet()
        val bySatellite = signals.groupBy { "${it.constellation} ${it.svid}" }
        var expected = 0
        var tracked = 0
        val gaps = ArrayList<Double>()
        for ((key, list) in bySatellite) {
            val primary = list.filter { it.band == PRIMARY_BAND }.maxOfOrNull { it.cn0DbHz }
            val second = list.filter { it.band != PRIMARY_BAND }.maxOfOrNull { it.cn0DbHz }
            val constellation = list.first().constellation
            // Capability known before this frame, so a satellite is not its own witness
            val capable = key in dualCapable || (constellation in ALWAYS_DUAL_BAND &&
                (constellation in secondBandConstellations || constellation in stated))
            if (second != null) {
                secondBandSeen = true
                secondBandConstellations.add(constellation)
            }
            if (primary != null && primary >= STRONG_PRIMARY_CN0_DBHZ && capable) {
                expected++
                if (second != null) tracked++
            }
            if (primary != null && second != null) {
                dualCapable.add(key)
                gaps.add(primary - second)
            }
        }

        val dualBandReceiver = stated.isNotEmpty() || secondBandSeen
        val gap = if (gaps.size >= MIN_DUAL_SATELLITES) gaps.sorted().let { s ->
            if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        } else null
        val baseline = if (baselineFrames >= MIN_BASELINE_FRAMES) baselineGap else null

        val verdict = when {
            !dualBandReceiver -> Verdict.NOT_ASSESSABLE
            expected >= MIN_EXPECTED_SATELLITES && tracked == 0 -> Verdict.SECOND_BAND_MISSING
            gap != null && baseline != null && gap - baseline >= GAP_SHIFT_DB -> Verdict.BAND_GAP_SHIFT
            expected >= MIN_EXPECTED_SATELLITES || gap != null -> Verdict.CONSISTENT
            else -> Verdict.NOT_ASSESSABLE
        }

        // The baseline forms from the first frames and then follows only small changes, so a
        // shift cannot drag it along
        if (gap != null) {
            if (baselineFrames < MIN_BASELINE_FRAMES) {
                baselineGap = (baselineGap * baselineFrames + gap) / (baselineFrames + 1)
                baselineFrames++
            } else if (kotlin.math.abs(gap - baselineGap) <= BASELINE_FOLLOW_DB) {
                baselineGap = baselineGap * (1 - BASELINE_ALPHA) + gap * BASELINE_ALPHA
                baselineFrames++
            }
        }
        return Result(verdict, expected, tracked, gaps.size, gap, baseline)
    }

    fun reset() {
        dualCapable.clear()
        secondBandSeen = false
        secondBandConstellations.clear()
        baselineGap = 0.0
        baselineFrames = 0
    }
}
