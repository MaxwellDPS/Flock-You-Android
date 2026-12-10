package com.flockyou.scanner.esp

/** A continuous strong signal where there is normally none, or only short bursts. */
data class EspRfInterference(
    /** Null for the 2.4 GHz band as a whole (nRF24 sweep). */
    val frequencyHz: Long?,
    val levelDbm: Int?,
    /** Null when the normal level of the frequency is not known (signal there from the start). */
    val baselineDbm: Int?,
    /** For 2.4 GHz: share of the 1 MHz channels with a strong carrier, 0..100. */
    val occupiedPercent: Int?,
    val sustainedMs: Long,
    /** Sub-GHz frequencies held at the same time, this one included. */
    val frequenciesHeld: Int = 1
) {
    /**
     * One held sub-GHz frequency can be a legitimate continuous transmitter (an audio link, a
     * busy gateway) and the level comes from an uncalibrated receiver: medium. Several
     * frequencies at once, or the whole 2.4 GHz band, is what a jammer does: high.
     */
    val high: Boolean get() = frequencyHz == null || frequenciesHeld >= 2
}

/**
 * Looks for jammer-like signals in what the add-on radios measure. Pure Kotlin, unit tested.
 *
 * What a jammer looks like here, and what must not trigger:
 * - Sub-GHz (CC1101): remotes, tyre sensors and weather stations send bursts well under a
 *   second. A jammer holds the frequency. So the test uses the *average* level of each dwell
 *   (a burst barely moves it), needs it at least [SUBGHZ_RISE_DB] above the level learned for
 *   that frequency and at least [SUBGHZ_MIN_DBM] in absolute terms, and needs that without
 *   a gap for [SUSTAIN_MS].
 * - 2.4 GHz (nRF24 carrier detect, which only fires above about -64 dBm, nRF24L01+ product
 *   specification section 6.4 "Received Power Detector"): WiFi fills at most a few 20 MHz
 *   blocks and Bluetooth hops, so at any moment most of the 126 one-MHz channels are free of
 *   a strong carrier. A wideband jammer fills nearly all of them. The test needs
 *   [NRF_OCCUPIED_PERCENT] of the channels to show a carrier in most sweeps, for [SUSTAIN_MS].
 *
 * A signal that is already there when the board starts listening has no normal level to be
 * compared with. It is judged on the absolute level alone ([SUBGHZ_MIN_DBM]) and reported
 * with the normal level unknown; a jammer must not escape by being switched on first.
 *
 * The normal level follows slowly while readings are quiet, so it describes where the user
 * is now and not where the board was plugged in.
 *
 * One report per event: after reporting, a frequency has to fall back to normal before it
 * can be reported again.
 */
class EspRfEnergyDetector {
    companion object {
        const val SUBGHZ_RISE_DB = 20
        /**
         * Absolute floor. A held carrier weaker than this is never reported, and because the
         * normal level follows quiet readings it is slowly learned as normal: it is this
         * floor, not the rise over normal, that a weak jammer escapes.
         */
        const val SUBGHZ_MIN_DBM = -65
        /** Share of a quiet reading that moves the learned normal level (1/N). */
        const val BASELINE_FOLLOW = 32
        const val SUSTAIN_MS = 10_000L
        /** Dwells used to learn the normal level of a frequency before anything is judged. */
        const val BASELINE_SAMPLES = 20
        const val NRF_OCCUPIED_PERCENT = 80
        /** A channel counts as occupied when a carrier was seen in at least this share of sweeps. */
        const val NRF_CHANNEL_HIT_PERCENT = 50
        /** A gap in the readings longer than this ends a run (board unplugged, paused). */
        const val MAX_GAP_MS = 5_000L
        private const val MAX_FREQUENCIES = 32
    }

    private class Track(var baselineSum: Long = 0, var samples: Int = 0, var highSince: Long = -1, var lastSeen: Long = 0, var reported: Boolean = false) {
        /** Learned normal level, times 16 for a little precision while it follows. */
        var learned16: Int? = null
        val baseline: Int? get() = learned16?.let { Math.floorDiv(it, 16) }
        val held: Boolean get() = highSince >= 0
    }

    private val subGhz = LinkedHashMap<Long, Track>()
    private val nrf = Track()

    fun onSubGhzLevel(level: EspSubGhzLevel, nowMs: Long): EspRfInterference? {
        val track = subGhz[level.frequencyHz] ?: run {
            if (subGhz.size >= MAX_FREQUENCIES) return null
            Track().also { subGhz[level.frequencyHz] = it }
        }
        val quiet = level.averageDbm < SUBGHZ_MIN_DBM
        var baseline = track.baseline
        if (baseline == null) {
            // Still learning. Only quiet readings count: a jammer already on when the board
            // is plugged in is not learned as normal.
            if (quiet) {
                track.baselineSum += level.averageDbm
                track.samples++
                if (track.samples >= BASELINE_SAMPLES) track.learned16 = (track.baselineSum * 16 / track.samples).toInt()
            }
        } else if (quiet) {
            val now16 = level.averageDbm * 16
            track.learned16 = track.learned16!! + Math.floorDiv(now16 - track.learned16!!, BASELINE_FOLLOW)
            baseline = track.baseline
        }
        val high = if (baseline != null) {
            level.averageDbm >= SUBGHZ_MIN_DBM && level.averageDbm >= baseline + SUBGHZ_RISE_DB
        } else {
            // Every reading is either quiet (and teaches the normal level) or judged here,
            // so no level escapes both
            !quiet
        }
        return step(track, high, nowMs) { sustained ->
            EspRfInterference(
                level.frequencyHz, level.averageDbm, baseline, null, sustained,
                // A burst on another frequency does not make this "several at once"
                frequenciesHeld = subGhz.values.count {
                    it.held && nowMs - it.lastSeen <= MAX_GAP_MS && it.lastSeen - it.highSince >= SUSTAIN_MS / 2
                }.coerceAtLeast(1)
            )
        }
    }

    fun onNrf24Energy(energy: EspNrf24Energy, nowMs: Long): EspRfInterference? {
        if (energy.sweeps <= 0 || energy.hits.isEmpty()) return null
        val occupied = energy.hits.count { it * 100 >= energy.sweeps * NRF_CHANNEL_HIT_PERCENT }
        val percent = occupied * 100 / energy.hits.size
        return step(nrf, percent >= NRF_OCCUPIED_PERCENT, nowMs) {
            EspRfInterference(null, null, null, percent, it)
        }
    }

    private inline fun step(track: Track, high: Boolean, nowMs: Long, report: (Long) -> EspRfInterference): EspRfInterference? {
        val gap = track.lastSeen != 0L && nowMs - track.lastSeen > MAX_GAP_MS
        track.lastSeen = nowMs
        if (!high || gap) {
            track.highSince = if (high) nowMs else -1
            if (!high) track.reported = false
            return null
        }
        if (track.highSince < 0) track.highSince = nowMs
        val sustained = nowMs - track.highSince
        if (sustained < SUSTAIN_MS || track.reported) return null
        track.reported = true
        return report(sustained)
    }

    fun reset() {
        subGhz.clear()
        nrf.highSince = -1
        nrf.reported = false
        nrf.lastSeen = 0
    }
}
