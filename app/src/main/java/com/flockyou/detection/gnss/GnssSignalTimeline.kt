package com.flockyou.detection.gnss

import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType

/**
 * Time-stamped history of GnssStatus frames, and the comparisons made on it.
 *
 * The histories used to be plain lists compared by position ("last 3 frames against the 5
 * before"), which assumed one frame per second. Frames stop whenever the GNSS engine is off,
 * so two "adjacent" frames could be minutes apart and a slow change over a gap looked like a
 * sudden one. Every comparison here selects frames by time instead:
 *
 *  - the **baseline** is the median over [BASELINE_FROM_MS]..[BASELINE_TO_MS] before now;
 *  - the **recent** state is the frames of the last [RECENT_WINDOW_MS];
 *  - when either window holds too few frames (a gap), nothing is concluded;
 *  - a total loss needs frames without a gap over the whole recent window ([watchedThroughout]).
 *
 * A change is therefore "sudden" only when it completed within about [BASELINE_TO_MS].
 *
 * Frames taken while the receiver gain (AGC) is depressed ([Frame.agcDepressed]) never enter
 * the baseline, and the baseline in force when the gain first fell is kept until it recovers:
 * otherwise a jammer that ramps up over more than about 25 s is learnt as the new normal and
 * never seen as a change.
 *
 * Signal strength is summarised as the mean C/N0 of the strongest [STRONGEST_COUNT] tracked
 * satellites ("strong C/N0"). The plain mean is biased under interference: the weak
 * satellites drop out first, which RAISES the mean of the ones still tracked.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssSignalTimeline {

    companion object {
        const val RETENTION_MS = 120_000L
        const val BASELINE_FROM_MS = 60_000L
        const val BASELINE_TO_MS = 8_000L
        const val RECENT_WINDOW_MS = 5_000L
        const val MIN_BASELINE_FRAMES = 5
        const val MIN_RECENT_FRAMES = 2
        const val STRONGEST_COUNT = 4

        /** Frames further apart than this are not consecutive: the engine was off in between. */
        const val MAX_FRAME_GAP_MS = 3_000L

        /** Mean C/N0 of the strongest [STRONGEST_COUNT] values; 0 when nothing is tracked. */
        fun strongCn0(cn0Values: List<Double>): Double {
            if (cn0Values.isEmpty()) return 0.0
            return cn0Values.sortedDescending().take(STRONGEST_COUNT).average()
        }

        private fun median(values: List<Double>): Double {
            val s = values.sorted()
            val mid = s.size / 2
            return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
        }
    }

    data class ConstellationState(val tracked: Int, val meanCn0DbHz: Double)

    data class Frame(
        val timeMs: Long,
        val tracked: Int,
        val usedInFix: Int,
        /** Plain mean C/N0 of tracked satellites, 0 when none. */
        val meanCn0DbHz: Double,
        val strongCn0DbHz: Double,
        val constellations: Map<ConstellationType, ConstellationState>,
        /** The receiver gain was at least an interference-sized fall below normal. */
        val agcDepressed: Boolean = false
    )

    enum class ChangeKind { NONE, TOTAL_LOSS, PARTIAL_COLLAPSE }

    data class Change(
        val kind: ChangeKind,
        /** Fall of strong C/N0 from the baseline median to the median recent frame, dB. */
        val dropDb: Double,
        val baselineStrongCn0: Double,
        val recentStrongCn0: Double,
        val baselineTracked: Double,
        val recentTracked: Int
    )

    data class Baseline(
        val frames: Int,
        val strongCn0: Double,
        val meanCn0: Double,
        val tracked: Double,
        val usedInFix: Double
    )

    private val frames = ArrayDeque<Frame>()

    /** Baseline held while the AGC is depressed; null otherwise. */
    private var heldBaseline: Baseline? = null

    val size: Int get() = frames.size
    val latest: Frame? get() = frames.lastOrNull()

    fun add(frame: Frame) {
        // A clock that went backwards (should not happen with a monotonic source) restarts history
        if (frames.isNotEmpty() && frame.timeMs < frames.last().timeMs) {
            frames.clear()
            heldBaseline = null
        }
        if (!frame.agcDepressed) {
            heldBaseline = null
        } else if (heldBaseline == null) {
            // Gain just fell: hold the baseline of the frames before it
            heldBaseline = baseline(frame.timeMs)
        }
        frames.addLast(frame)
        while (frames.isNotEmpty() && frame.timeMs - frames.first().timeMs > RETENTION_MS) frames.removeFirst()
    }

    fun clear() {
        frames.clear()
        heldBaseline = null
    }

    private fun baselineFrames(nowMs: Long): List<Frame> =
        frames.filter { !it.agcDepressed && nowMs - it.timeMs in BASELINE_TO_MS..BASELINE_FROM_MS }

    private fun recentFrames(nowMs: Long): List<Frame> =
        frames.filter { nowMs - it.timeMs in 0..RECENT_WINDOW_MS }

    /**
     * True when frames came without a gap over the whole recent window, up to [nowMs].
     *
     * A receiver that was off (scan interval) has nothing tracked in its first frames. Two of
     * those compared with the sky of half a minute ago used to read as the loss of all signals.
     * A real loss is still seen: a receiver without signals keeps searching and delivering
     * empty frames, so it is only told up to [RECENT_WINDOW_MS] after the engine started.
     */
    private fun watchedThroughout(nowMs: Long): Boolean {
        var from = nowMs
        for (f in frames.asReversed()) {
            if (from - f.timeMs > MAX_FRAME_GAP_MS) return false
            from = f.timeMs
            if (nowMs - from >= RECENT_WINDOW_MS) return true
        }
        return false
    }

    fun baseline(nowMs: Long): Baseline? {
        heldBaseline?.let { return it }
        val b = baselineFrames(nowMs)
        if (b.size < MIN_BASELINE_FRAMES) return null
        return Baseline(
            frames = b.size,
            strongCn0 = median(b.map { it.strongCn0DbHz }),
            meanCn0 = median(b.map { it.meanCn0DbHz }),
            tracked = median(b.map { it.tracked.toDouble() }),
            usedInFix = median(b.map { it.usedInFix.toDouble() })
        )
    }

    /**
     * Compare the recent frames with the baseline.
     *
     * @param minSatellites satellites needed for a fix
     * @param minDropDb fall of strong C/N0 that counts as a collapse (user slider)
     * @return [ChangeKind.TOTAL_LOSS] when signals that could give a fix are gone in every
     *         recent frame and the receiver was running all that time; [ChangeKind.PARTIAL_COLLAPSE] when enough satellites are still
     *         tracked and the median recent frame is at least [minDropDb] weaker than the
     *         baseline. Median against median, so the threshold means what the setting says:
     *         comparing with the best recent frame measured a true 10 dB collapse as 9-9.5 dB
     *         (estimator noise lifts the maximum of several frames) and missed it at the
     *         default 10 dB threshold.
     */
    fun assessChange(nowMs: Long, minSatellites: Int, minDropDb: Double): Change {
        val base = baseline(nowMs)
        val recent = recentFrames(nowMs)
        if (base == null || recent.size < MIN_RECENT_FRAMES) {
            return Change(ChangeKind.NONE, 0.0, base?.strongCn0 ?: 0.0, 0.0, base?.tracked ?: 0.0, 0)
        }
        // Satellite count of the best recent frame: one frame with a fix means the signals are not gone
        val recentTracked = recent.maxOf { it.tracked }
        // Strength: median of the recent frames that still track enough satellites (a frame
        // with nothing tracked belongs to a total loss, not to a weaker sky); all of them when
        // every recent frame is lost
        val recentStrong = if (recentTracked < minSatellites) {
            median(recent.map { it.strongCn0DbHz })
        } else {
            median(recent.filter { it.tracked >= minSatellites }.map { it.strongCn0DbHz })
        }
        val drop = base.strongCn0 - recentStrong
        val hadSignals = base.tracked >= minSatellites
        val kind = when {
            !hadSignals -> ChangeKind.NONE
            recentTracked < minSatellites && drop >= minDropDb ->
                if (watchedThroughout(nowMs)) ChangeKind.TOTAL_LOSS else ChangeKind.NONE
            recentTracked >= minSatellites && drop >= minDropDb -> ChangeKind.PARTIAL_COLLAPSE
            else -> ChangeKind.NONE
        }
        return Change(kind, drop, base.strongCn0, recentStrong, base.tracked, recentTracked)
    }

    /** Per-constellation state: baseline medians and the best of the recent frames. */
    fun constellationChange(
        nowMs: Long
    ): Pair<Map<ConstellationType, ConstellationState>, Map<ConstellationType, ConstellationState>>? {
        val b = baselineFrames(nowMs)
        val r = recentFrames(nowMs)
        if (b.size < MIN_BASELINE_FRAMES || r.size < MIN_RECENT_FRAMES) return null
        val keys = (b + r).flatMap { it.constellations.keys }.toSet()
        val before = HashMap<ConstellationType, ConstellationState>()
        val after = HashMap<ConstellationType, ConstellationState>()
        for (c in keys) {
            before[c] = ConstellationState(
                tracked = median(b.map { (it.constellations[c]?.tracked ?: 0).toDouble() }).toInt(),
                meanCn0DbHz = median(b.map { it.constellations[c]?.meanCn0DbHz ?: 0.0 })
            )
            after[c] = ConstellationState(
                tracked = r.maxOf { it.constellations[c]?.tracked ?: 0 },
                meanCn0DbHz = r.maxOf { it.constellations[c]?.meanCn0DbHz ?: 0.0 }
            )
        }
        return before to after
    }

    /**
     * Number of step changes of mean C/N0 of at least [stepDb] between frames that really are
     * consecutive (at most [maxGapMs] apart), within the last [windowMs]. Positive steps are
     * spikes, negative ones drops.
     */
    fun countSteps(nowMs: Long, windowMs: Long, stepDb: Double, maxGapMs: Long = MAX_FRAME_GAP_MS): Pair<Int, Int> {
        var spikes = 0
        var drops = 0
        var prev: Frame? = null
        for (f in frames) {
            val p = prev
            prev = f
            if (p == null || nowMs - f.timeMs > windowMs) continue
            if (f.timeMs - p.timeMs > maxGapMs) continue
            val d = f.meanCn0DbHz - p.meanCn0DbHz
            if (d >= stepDb) spikes++ else if (-d >= stepDb) drops++
        }
        return spikes to drops
    }

    /** Mean and standard deviation of mean C/N0 over the whole retained history (trimmed 10 %). */
    fun longBaseline(): Pair<Double, Double>? {
        if (frames.size < 20) return null
        val sorted = frames.map { it.meanCn0DbHz }.sorted()
        val trimmed = sorted.subList((sorted.size * 0.1).toInt(), (sorted.size * 0.9).toInt())
        if (trimmed.size < 2) return null
        val mean = trimmed.average()
        val variance = trimmed.sumOf { (it - mean) * (it - mean) } / trimmed.size
        return mean to kotlin.math.sqrt(variance)
    }
}
