package com.flockyou.detection.gnss

/**
 * Tracks the receiver's automatic gain control (AGC) level per constellation and band.
 *
 * AGC is the only signal Android exposes that tells interference from obstruction: strong
 * in-band power (a jammer, or a spoofer overpowering the sky) makes the receiver reduce its
 * gain, so the level FALLS; a roof or tunnel removes power, so the level stays or RISES.
 *
 * Why per band: levels differ by several dB between bands and constellations (separate RF
 * paths), so an average over whatever happened to be tracked shifted whenever the tracked set
 * changed, and that shift alone could look like a 5 dB "drop". Each band is compared with its
 * own baseline only.
 *
 * Staleness: before API 33 the level comes with satellite measurements, so it stops arriving
 * exactly when every signal is lost. A sample older than [SAMPLE_MAX_AGE_MS] is not evidence
 * either way. Some receivers report no AGC at all, and some report a constant; a band whose
 * level has never moved by [RESPONSIVE_RANGE_DB] is not accepted as proof that gain "did not
 * drop" (see [Evidence.responsive]).
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssAgcTracker {

    companion object {
        /** A sample older than this says nothing about the present. */
        const val SAMPLE_MAX_AGE_MS = 10_000L

        /** Healthy-reception samples needed before a band has a baseline. */
        const val MIN_BASELINE_SAMPLES = 5

        /** Level range a band must have shown before its steadiness counts as evidence. */
        const val RESPONSIVE_RANGE_DB = 0.5

        /** Weight of a new healthy sample in the baseline (slow: about a minute at 1 Hz). */
        const val BASELINE_ALPHA = 0.02

        /**
         * Band of a carrier frequency. Boundaries sit in the gaps between the GNSS bands, so
         * GLONASS FDMA channels (1598-1606 MHz, 1242-1249 MHz) stay in one band.
         */
        fun bandOf(carrierFrequencyHz: Double?): String {
            val mhz = (carrierFrequencyHz ?: return "L1") / 1e6
            return when {
                mhz >= 1500.0 -> "L1"      // L1/E1/B1/G1, 1559-1610 MHz
                mhz >= 1260.0 -> "E6"      // E6/B3/L6, 1260-1300 MHz
                mhz >= 1215.0 -> "L2"      // L2/G2, 1215-1260 MHz
                mhz >= 1190.0 -> "E5b"     // E5b/B2b, 1190-1215 MHz
                else -> "L5"               // L5/E5a/B2a, 1164-1190 MHz
            }
        }

        fun bandKey(constellation: String, carrierFrequencyHz: Double?): String =
            "$constellation ${bandOf(carrierFrequencyHz)}"
    }

    private class BandState {
        var baselineDb: Double = 0.0
        var baselineSamples: Int = 0
        var latestDb: Double = 0.0
        var latestTimeMs: Long = 0L
        var minDb: Double = Double.POSITIVE_INFINITY
        var maxDb: Double = Double.NEGATIVE_INFINITY
    }

    /**
     * @param maxDropDb largest fall below baseline among bands with a fresh sample (negative
     *        when every band rose); null when no band has both a baseline and a fresh sample
     * @param droppedBand the band [maxDropDb] belongs to
     * @param freshBands bands with a baseline and a fresh sample
     * @param responsive true when at least one fresh band has shown its level can move
     */
    data class Evidence(
        val maxDropDb: Double?,
        val droppedBand: String?,
        val freshBands: Int,
        val responsive: Boolean
    )

    private val bands = HashMap<String, BandState>()

    /**
     * @param receptionHealthy true only while a fix is held and signal strength is not
     *        degraded; the baseline follows the level only then, so interference cannot drag
     *        the baseline down with it
     */
    fun record(band: String, levelDb: Double, nowMs: Long, receptionHealthy: Boolean) {
        if (!levelDb.isFinite()) return
        val s = bands.getOrPut(band) { BandState() }
        if (receptionHealthy) {
            s.baselineDb = if (s.baselineSamples == 0) levelDb
            else if (s.baselineSamples < MIN_BASELINE_SAMPLES) {
                // plain mean while the baseline is forming
                (s.baselineDb * s.baselineSamples + levelDb) / (s.baselineSamples + 1)
            } else s.baselineDb * (1 - BASELINE_ALPHA) + levelDb * BASELINE_ALPHA
            s.baselineSamples++
        }
        s.latestDb = levelDb
        s.latestTimeMs = nowMs
        if (levelDb < s.minDb) s.minDb = levelDb
        if (levelDb > s.maxDb) s.maxDb = levelDb
    }

    fun evidence(nowMs: Long): Evidence {
        var maxDrop: Double? = null
        var band: String? = null
        var fresh = 0
        var responsive = false
        for ((key, s) in bands) {
            if (s.baselineSamples < MIN_BASELINE_SAMPLES) continue
            val age = nowMs - s.latestTimeMs
            if (age < 0 || age > SAMPLE_MAX_AGE_MS) continue
            fresh++
            if (s.maxDb - s.minDb >= RESPONSIVE_RANGE_DB) responsive = true
            val drop = s.baselineDb - s.latestDb
            if (maxDrop == null || drop > maxDrop) {
                maxDrop = drop
                band = key
            }
        }
        return Evidence(maxDrop, band, fresh, responsive)
    }

    /** True when any band has ever delivered a sample this session. */
    val hasAnySample: Boolean get() = bands.isNotEmpty()

    fun reset() = bands.clear()
}
