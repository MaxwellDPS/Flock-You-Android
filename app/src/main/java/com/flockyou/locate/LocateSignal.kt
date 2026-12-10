package com.flockyou.locate

/**
 * Signal maths for "Locate tracker" mode. Pure Kotlin (no Android types) so it is unit tested.
 *
 * RSSI from a single advertisement is very noisy (body shadowing, multipath, the three
 * advertising channels differ by several dB), so nothing here turns it into metres. The output is
 * a smoothed level, a trend and a coarse band.
 */

/**
 * Median-then-EMA filter. The median over the last [medianWindow] samples throws away single
 * outliers (one deep fade or one lucky reflection); the exponential moving average over the
 * medians removes the remaining jitter while still following a person walking.
 */
class RssiSmoother(
    private val medianWindow: Int = DEFAULT_MEDIAN_WINDOW,
    private val alpha: Double = DEFAULT_ALPHA
) {
    init {
        require(medianWindow >= 1) { "medianWindow must be >= 1" }
        require(alpha > 0.0 && alpha <= 1.0) { "alpha must be in (0, 1]" }
    }

    private val window = ArrayDeque<Int>()

    /** Current smoothed RSSI in dBm, null until the first valid sample. */
    var value: Double? = null
        private set

    /**
     * Feed one raw RSSI reading and return the smoothed value. Readings that are not a real
     * received power (0 or above, 127 = "not available", below -127) are ignored.
     */
    fun add(rssi: Int): Double? {
        if (!isValidRssi(rssi)) return value
        window.addLast(rssi)
        while (window.size > medianWindow) window.removeFirst()
        val median = median(window)
        val previous = value
        value = if (previous == null) median else previous + alpha * (median - previous)
        return value
    }

    fun reset() {
        window.clear()
        value = null
    }

    companion object {
        const val DEFAULT_MEDIAN_WINDOW = 5
        const val DEFAULT_ALPHA = 0.35

        fun isValidRssi(rssi: Int): Boolean = rssi in -127..-1

        internal fun median(values: Collection<Int>): Double {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }
}

enum class ProximityTrend(val label: String) {
    CLOSER("Getting closer"),
    FARTHER("Getting farther"),
    STEADY("Steady"),
    UNKNOWN("Move around slowly")
}

/**
 * Trend of the smoothed level: the mean of the newer half of the last [windowMs] is compared with
 * the mean of the older half. A change of at least [thresholdDb] is a trend; less is "steady".
 */
class TrendDetector(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val thresholdDb: Double = DEFAULT_THRESHOLD_DB,
    private val minSamples: Int = DEFAULT_MIN_SAMPLES,
    private val minSpanMs: Long = DEFAULT_MIN_SPAN_MS
) {
    private val samples = ArrayDeque<Pair<Long, Double>>()

    fun add(timestampMs: Long, smoothedRssi: Double): ProximityTrend {
        samples.addLast(timestampMs to smoothedRssi)
        while (samples.isNotEmpty() && timestampMs - samples.first().first > windowMs) samples.removeFirst()
        return current()
    }

    fun current(): ProximityTrend {
        if (samples.size < minSamples) return ProximityTrend.UNKNOWN
        val start = samples.first().first
        val end = samples.last().first
        if (end - start < minSpanMs) return ProximityTrend.UNKNOWN
        val midpoint = start + (end - start) / 2
        val older = samples.filter { it.first <= midpoint }
        val newer = samples.filter { it.first > midpoint }
        if (older.isEmpty() || newer.isEmpty()) return ProximityTrend.UNKNOWN
        val delta = newer.map { it.second }.average() - older.map { it.second }.average()
        return when {
            delta >= thresholdDb -> ProximityTrend.CLOSER
            delta <= -thresholdDb -> ProximityTrend.FARTHER
            else -> ProximityTrend.STEADY
        }
    }

    fun reset() = samples.clear()

    companion object {
        const val DEFAULT_WINDOW_MS = 5_000L
        const val DEFAULT_THRESHOLD_DB = 3.0
        const val DEFAULT_MIN_SAMPLES = 4
        const val DEFAULT_MIN_SPAN_MS = 1_500L
    }
}

/**
 * Coarse distance bands. Deliberately not metres: a tag inside a bag, behind a car bumper or on
 * the far side of a body reads 10-20 dB weaker than the same tag in free air.
 */
enum class ProximityBand(val label: String, val hint: String) {
    ARMS_REACH("Within arm's reach", "Very strong signal. Search by hand right where you are."),
    SAME_ROOM("Same room", "Strong signal. Move slowly and watch which direction makes it rise."),
    FARTHER("Farther away", "Weak signal. Walk around to find where it gets stronger.")
}

object ProximityBands {
    /**
     * Band edges in dBm (smoothed). Heuristic: coin-cell trackers advertise at roughly 0 to
     * +4 dBm, which on a phone reads about -55 to -65 dBm at one metre in the open and better
     * than -60 dBm only within about an arm's length. Below about -80 dBm the tag is usually
     * several metres away or behind a wall / car body.
     */
    const val ARMS_REACH_MIN_DBM = -60.0
    const val SAME_ROOM_MIN_DBM = -80.0

    /** Extra margin needed to leave the current band, so the label does not flicker at an edge. */
    const val HYSTERESIS_DB = 3.0

    /** Level shown as an empty / full gauge. */
    const val GAUGE_MIN_DBM = -100.0
    const val GAUGE_MAX_DBM = -40.0

    fun bandFor(smoothedRssi: Double, previous: ProximityBand? = null): ProximityBand {
        val raw = rawBand(smoothedRssi)
        if (previous == null || raw == previous) return raw
        // Keep the previous band while the level is within the hysteresis margin of its edges.
        val low = when (previous) {
            ProximityBand.ARMS_REACH -> ARMS_REACH_MIN_DBM
            ProximityBand.SAME_ROOM -> SAME_ROOM_MIN_DBM
            ProximityBand.FARTHER -> Double.NEGATIVE_INFINITY
        }
        val high = when (previous) {
            ProximityBand.ARMS_REACH -> Double.POSITIVE_INFINITY
            ProximityBand.SAME_ROOM -> ARMS_REACH_MIN_DBM
            ProximityBand.FARTHER -> SAME_ROOM_MIN_DBM
        }
        return if (smoothedRssi >= low - HYSTERESIS_DB && smoothedRssi < high + HYSTERESIS_DB) previous else raw
    }

    private fun rawBand(smoothedRssi: Double): ProximityBand = when {
        smoothedRssi >= ARMS_REACH_MIN_DBM -> ProximityBand.ARMS_REACH
        smoothedRssi >= SAME_ROOM_MIN_DBM -> ProximityBand.SAME_ROOM
        else -> ProximityBand.FARTHER
    }

    /** 0.0 (cold) to 1.0 (hot) for the gauge. */
    fun gaugeFraction(smoothedRssi: Double): Float =
        ((smoothedRssi - GAUGE_MIN_DBM) / (GAUGE_MAX_DBM - GAUGE_MIN_DBM)).coerceIn(0.0, 1.0).toFloat()

    const val TICK_SLOWEST_MS = 1_500L
    const val TICK_FASTEST_MS = 120L

    /** Interval between haptic / audio ticks: slow when cold, fast when hot (Geiger-counter style). */
    fun tickIntervalMs(smoothedRssi: Double): Long {
        val f = gaugeFraction(smoothedRssi)
        return (TICK_SLOWEST_MS - f * (TICK_SLOWEST_MS - TICK_FASTEST_MS)).toLong()
    }
}

enum class SignalState {
    /** Nothing heard from the target yet. */
    WAITING,
    /** Fresh readings. */
    LIVE,
    /** No advertisement for a few seconds; the last reading is getting old. */
    STALE,
    /** Nothing for long enough that the tag is out of range, switched off, or changed address. */
    LOST
}

data class LocateReading(
    val state: SignalState,
    val rawRssi: Int?,
    val smoothedRssi: Double?,
    val trend: ProximityTrend,
    val band: ProximityBand?,
    val gaugeFraction: Float,
    val tickIntervalMs: Long?,
    val lastSeenMs: Long?
)

/**
 * Combines smoothing, trend, band and signal-lost handling for one target.
 *
 * Timing: DULT caps the advertising interval at 4 s (2 s recommended) and a separated AirTag
 * advertises every 2 s, so one missed interval is normal. [staleAfterMs] is a little more than
 * one worst-case interval, [lostAfterMs] several.
 */
class LocateSignalTracker(
    private val staleAfterMs: Long = DEFAULT_STALE_AFTER_MS,
    private val lostAfterMs: Long = DEFAULT_LOST_AFTER_MS,
    private val smoother: RssiSmoother = RssiSmoother(),
    private val trendDetector: TrendDetector = TrendDetector()
) {
    private var lastRaw: Int? = null
    private var lastSeenMs: Long? = null
    private var band: ProximityBand? = null

    fun onSample(timestampMs: Long, rssi: Int) {
        if (!RssiSmoother.isValidRssi(rssi)) return
        // After a gap the old level says nothing about where the user is now: start again.
        val last = lastSeenMs
        if (last != null && timestampMs - last > lostAfterMs) resetFilters()
        val smoothed = smoother.add(rssi) ?: return
        lastRaw = rssi
        lastSeenMs = timestampMs
        trendDetector.add(timestampMs, smoothed)
        band = ProximityBands.bandFor(smoothed, band)
    }

    /**
     * Treat the target as just seen without a reading (e.g. after a GATT connection, during which
     * the tag does not advertise), so the gap is not reported as a lost signal.
     */
    fun touch(timestampMs: Long) {
        if (lastSeenMs != null) lastSeenMs = timestampMs
    }

    fun reading(nowMs: Long): LocateReading {
        val last = lastSeenMs
        val smoothed = smoother.value
        if (last == null || smoothed == null) {
            return LocateReading(SignalState.WAITING, null, null, ProximityTrend.UNKNOWN, null, 0f, null, null)
        }
        val age = nowMs - last
        val state = when {
            age > lostAfterMs -> SignalState.LOST
            age > staleAfterMs -> SignalState.STALE
            else -> SignalState.LIVE
        }
        return when (state) {
            SignalState.LOST -> LocateReading(state, lastRaw, null, ProximityTrend.UNKNOWN, null, 0f, null, last)
            else -> LocateReading(
                state = state,
                rawRssi = lastRaw,
                smoothedRssi = smoothed,
                trend = if (state == SignalState.LIVE) trendDetector.current() else ProximityTrend.UNKNOWN,
                band = band,
                gaugeFraction = ProximityBands.gaugeFraction(smoothed),
                // No ticks on old data: a steady tick would suggest a live reading.
                tickIntervalMs = if (state == SignalState.LIVE) ProximityBands.tickIntervalMs(smoothed) else null,
                lastSeenMs = last
            )
        }
    }

    fun reset() {
        resetFilters()
        lastRaw = null
        lastSeenMs = null
    }

    private fun resetFilters() {
        smoother.reset()
        trendDetector.reset()
        band = null
    }

    companion object {
        const val DEFAULT_STALE_AFTER_MS = 6_000L
        const val DEFAULT_LOST_AFTER_MS = 15_000L
    }
}
