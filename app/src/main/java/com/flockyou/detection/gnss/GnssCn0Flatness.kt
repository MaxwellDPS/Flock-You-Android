package com.flockyou.detection.gnss

import kotlin.math.sqrt

/**
 * Tests whether signal strength (C/N0) fails to vary across the sky the way real satellite
 * signals do. This replaces the old "variance < 0.15" uniformity test.
 *
 * Physics: real satellites are spread over the sky, so each signal takes a different path
 * (different free-space loss, atmosphere, antenna gain towards that direction, local
 * obstructions). On a phone the result is a spread of several dB between satellites, with
 * low-elevation satellites usually the weakest. A single-antenna spoofer radiates every
 * simulated satellite from one place over one path, so all "satellites" arrive with almost
 * the same strength whatever elevation their navigation data claims.
 *
 * Units: C/N0 values are in dB-Hz; a difference or a standard deviation of C/N0 values is in
 * dB. The old threshold of 0.15 was a variance (dB squared, i.e. a standard deviation of
 * 0.39 dB) labelled "dB-Hz". Receiver C/N0 estimates carry roughly 1 dB of noise of their
 * own, so even a perfect single-transmitter spoof rarely measured under it.
 *
 * Calibration (from published open-sky phone measurements, NOT from logs recorded with this
 * app, so it needs validation on real devices):
 *  - open sky: standard deviation across satellites 3-6 dB, about 8-12 dB between satellites
 *    near the horizon and near the zenith;
 *  - [FLAT_STDDEV_DB] = 1.5 dB leaves room for the ~1 dB estimator noise on top of an
 *    identical true strength;
 *  - the test needs at least [MIN_SATELLITES] signals of one band whose claimed elevations
 *    span [MIN_ELEVATION_SPAN_DEG], because a handful of satellites at similar elevation can
 *    agree by chance;
 *  - signals are compared within one frequency band (L1 and L5 differ systematically by
 *    several dB), both pooled and per constellation, because an L1-only or GPS-only spoofer
 *    leaves the other signals real. A per-constellation group alone needs more signals than
 *    the pooled sky before it can say FLAT (see [assess] and [MIN_SATELLITES_SINGLE_GROUP]).
 *
 * Detection-lowering (false alarms under roofs and in cars): a small single-constellation
 * group that is flat while the rest of the sky is not is now NEAR_FLAT (weak) instead of
 * FLAT (HIGH alone). A spoofer of one constellation with fewer than ten of its satellites in
 * view, next to real signals of the others, is therefore no longer reported by flatness
 * alone; it still adds to the score, and the position, clock and raw-measurement checks it
 * cannot avoid can carry it to a report. A spoofer of the whole sky, or of most
 * constellations, is unaffected.
 *
 * Uniformly WEAK signals (mean below [MIN_MEAN_CN0_DBHZ]) are what a building does to every
 * signal, and a spoofer has to out-power the real signals to capture the receiver, so that
 * case is reported as [Verdict.WEAK_UNIFORM] and is not a spoofing indicator. That guard
 * existed before this rewrite (INDOOR_SIGNAL_THRESHOLD).
 */
object GnssCn0Flatness {

    const val MIN_SATELLITES = 6
    const val MIN_ELEVATION_SPAN_DEG = 30.0

    /**
     * Signals one constellation-and-band group needs before its own FLAT verdict counts
     * while the other groups disagree (see [assess]).
     */
    const val MIN_SATELLITES_SINGLE_GROUP = 10

    /** Standard deviation (dB) at or below which the signals are "flat". */
    const val FLAT_STDDEV_DB = 1.5

    /** Standard deviation (dB) at or below which flat-with-elevation signals are "near flat". */
    const val NEAR_FLAT_STDDEV_DB = 2.5

    /** Largest rise of C/N0 from the lowest to the highest satellite (dB) still called flat. */
    const val FLAT_MAX_ELEVATION_EFFECT_DB = 2.0

    /** Below this mean C/N0 (dB-Hz) uniform signals are attenuation, not a transmitter. */
    const val MIN_MEAN_CN0_DBHZ = 25.0

    enum class Verdict {
        /** Too few satellites, or their elevations are too alike, to say anything. */
        NOT_ASSESSABLE,
        NORMAL,
        /** Uniform but weak: consistent with indoor attenuation. */
        WEAK_UNIFORM,
        NEAR_FLAT,
        FLAT
    }

    /**
     * One tracked signal. Signals are only compared within the same [band], pooled and per
     * [constellation].
     */
    data class Sample(val cn0DbHz: Double, val elevationDeg: Double, val band: String, val constellation: String)

    data class Result(
        val verdict: Verdict,
        /** Signals in the group that produced the verdict. */
        val satellites: Int,
        /** Standard deviation of C/N0 across those signals, dB. */
        val stdDevDb: Double,
        val meanCn0DbHz: Double,
        val elevationSpanDeg: Double,
        /** Fitted change of C/N0 from the lowest to the highest elevation, dB (signed). */
        val elevationEffectDb: Double,
        /** Group the verdict is about, e.g. "L1" or "GPS L1"; empty when not assessable. */
        val group: String,
        /** Constellations that are flat on their own (at least [MIN_SATELLITES] each). */
        val flatConstellations: Set<String>
    ) {
        val isSuspicious: Boolean get() = verdict == Verdict.FLAT || verdict == Verdict.NEAR_FLAT
    }

    private val NOT_ASSESSABLE = Result(Verdict.NOT_ASSESSABLE, 0, 0.0, 0.0, 0.0, 0.0, "", emptySet())

    /**
     * @param samples tracked signals whose elevation is known (almanac or ephemeris present)
     */
    fun assess(samples: List<Sample>): Result {
        if (samples.size < MIN_SATELLITES) return NOT_ASSESSABLE

        // The whole tracked sky of each band: every verdict counts
        val pooled = samples.groupBy { it.band }.map { (band, s) -> assessGroup(band, s) }

        // Per constellation and band. Under a roof or in a car the strength-versus-elevation
        // pattern is scrambled; with a true spread of 2.5 dB a group of six comes out at or
        // under 1.5 dB in roughly one frame in six, and several such groups are tested per
        // frame. A single transmitter flattens every signal it produces, not one small group,
        // so a per-constellation FLAT only counts as FLAT when most assessable groups agree,
        // or when the group alone is large ([MIN_SATELLITES_SINGLE_GROUP]; same spread, ten
        // signals: about one frame in sixteen, and the report gate then needs an unbroken run
        // of frames). Otherwise it is NEAR_FLAT, which scores as a weak indicator only. A
        // per-constellation NEAR_FLAT is not a verdict at all: with six signals it is what a
        // scrambled sky shows most of the time.
        val perConstellation = samples.groupBy { it.constellation to it.band }
            .map { (key, s) -> key.first to assessGroup("${key.first} ${key.second}", s) }
        val assessable = perConstellation.filter { it.second.verdict != Verdict.NOT_ASSESSABLE }
        val flatGroups = perConstellation.filter { it.second.verdict == Verdict.FLAT }
        // Strictly more than half: with two groups one flat by chance is not "most"
        val mostAgree = assessable.size >= 2 && flatGroups.size * 2 > assessable.size
        val fromConstellations = flatGroups.map { (_, r) ->
            if (mostAgree || r.satellites >= MIN_SATELLITES_SINGLE_GROUP) r else r.copy(verdict = Verdict.NEAR_FLAT)
        }
        val flatConstellations = flatGroups.map { it.first }.toSet()

        val best = (pooled + fromConstellations).maxWithOrNull(
            compareBy<Result> { rank(it.verdict) }.thenBy { it.satellites }
        ) ?: return NOT_ASSESSABLE
        return best.copy(flatConstellations = flatConstellations)
    }

    private fun rank(v: Verdict): Int = when (v) {
        Verdict.NOT_ASSESSABLE -> 0
        Verdict.NORMAL -> 1
        Verdict.WEAK_UNIFORM -> 2
        Verdict.NEAR_FLAT -> 3
        Verdict.FLAT -> 4
    }

    private fun assessGroup(group: String, samples: List<Sample>): Result {
        val n = samples.size
        if (n < MIN_SATELLITES) return NOT_ASSESSABLE
        val meanCn0 = samples.sumOf { it.cn0DbHz } / n
        val meanElev = samples.sumOf { it.elevationDeg } / n
        val span = samples.maxOf { it.elevationDeg } - samples.minOf { it.elevationDeg }
        val stdDev = sqrt(samples.sumOf { (it.cn0DbHz - meanCn0) * (it.cn0DbHz - meanCn0) } / n)
        if (span < MIN_ELEVATION_SPAN_DEG) {
            return Result(Verdict.NOT_ASSESSABLE, n, stdDev, meanCn0, span, 0.0, group, emptySet())
        }
        // Least-squares slope of C/N0 against elevation, expressed over the observed span
        val sxx = samples.sumOf { (it.elevationDeg - meanElev) * (it.elevationDeg - meanElev) }
        val sxy = samples.sumOf { (it.elevationDeg - meanElev) * (it.cn0DbHz - meanCn0) }
        val elevationEffect = if (sxx > 0.0) sxy / sxx * span else 0.0
        val risesWithElevation = elevationEffect > FLAT_MAX_ELEVATION_EFFECT_DB

        val uniform = when {
            stdDev <= FLAT_STDDEV_DB && !risesWithElevation -> Verdict.FLAT
            stdDev <= NEAR_FLAT_STDDEV_DB && !risesWithElevation -> Verdict.NEAR_FLAT
            else -> Verdict.NORMAL
        }
        val verdict = if (uniform != Verdict.NORMAL && meanCn0 < MIN_MEAN_CN0_DBHZ) Verdict.WEAK_UNIFORM else uniform
        return Result(verdict, n, stdDev, meanCn0, span, elevationEffect, group, emptySet())
    }
}
