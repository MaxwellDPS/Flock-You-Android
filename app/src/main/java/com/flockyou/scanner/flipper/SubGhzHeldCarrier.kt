package com.flockyou.scanner.flipper

import com.flockyou.data.model.ThreatLevel

/**
 * How the Flock Bridge firmware hops (default scan, no listener profile). The phone-side jamming
 * rules take their windows from these; SubGhzFirmwareParityTest checks them against the firmware.
 *
 *  - Dwell: flock_bridge.c configures the scheduler with `.subghz_hop_interval_ms = 1000`, which
 *    replaces the scheduler default SUBGHZ_HOP_INTERVAL_MS (2500, detection_scheduler.h) by
 *    detection_scheduler_configure(). So a visit lasts 1 s normally.
 *  - A hop is deferred while a frame is being received or a strong carrier is being timed, but
 *    never past dwell + SUBGHZ_MAX_HOP_DEFER_MS (3000, sched_internal.h): at most 4 s per visit.
 *    Under jamming a visit is about 1.1 to 1.5 s (the carrier hold ends when jamming is
 *    confirmed after 1 s; the frame deferral is capped at 1.5 s from the first pulse).
 *  - Ten hop frequencies (SUBGHZ_FREQUENCIES); the preset changes once per rotation, four
 *    presets (SubGhzPresetTypeCount).
 *
 * Rotation (each frequency once): 10 s nominal, 40 s worst case. Each frequency / preset pair
 * comes back every four rotations: 40 s nominal, 160 s worst case.
 */
internal object SubGhzHopTiming {
    const val DWELL_MS = 1_000L
    const val MAX_HOP_DEFER_MS = 3_000L
    const val FREQUENCY_COUNT = 10
    const val PRESET_COUNT = 4

    /** Longest a visit can last. */
    const val WORST_VISIT_MS = DWELL_MS + MAX_HOP_DEFER_MS
    /** Longest one pass over all hop frequencies can take. */
    const val WORST_ROTATION_MS = WORST_VISIT_MS * FREQUENCY_COUNT

    /**
     * Two jamming reports (or floor readings) less than this apart belong to one episode; a
     * longer silence ends it and the next report starts a new episode with its own row and
     * alert. Ten minutes is fifteen worst-case rotations: an ongoing jammer is re-read many
     * times within it, while another day or another drive is always a new episode.
     */
    const val EPISODE_GAP_MS = 10 * 60_000L
}

/** What was counted in one stretch of time: held-carrier reports, their frequencies and span. */
data class HeldCarrierCount(
    val reports: Int,
    /** Hop frequencies a carrier was held on. */
    val frequencies: Set<Long>,
    /** From the first to the latest of [reports]. */
    val spanMs: Long
)

/**
 * One episode of held-carrier reports (firmware jamming verdicts). The episode is the stored
 * row; [reports], [frequencies] and [spanMs] cover only its latest [HeldCarrierLadder.WINDOW_MS].
 */
data class HeldCarrierEpisode(
    /** First report of the episode; part of the row address. */
    val startMs: Long,
    /** Reports within the window, the latest included. */
    val reports: Int,
    /** Hop frequencies a carrier was held on within the window. */
    val frequencies: Set<Long>,
    /** From the first to the latest report within the window. */
    val spanMs: Long,
    /** The count that first made this episode HIGH; null while it never was. */
    val raisedBy: HeldCarrierCount? = null
) {
    val rowKey: String get() = "${HeldCarrierLadder.ROW_KEY_PREFIX}$startMs"
}

/**
 * Groups the firmware's held-carrier reports into episodes and counts the recent ones. Pure (the
 * caller passes the clock); not thread-safe: call from the one coroutine that reads the
 * Flipper's messages.
 *
 * An episode lasts until a silence of [gapMs], so one jammer keeps one row. The counts that
 * decide the level cover only the last [windowMs] ([HeldCarrierLadder.WINDOW_MS] says why). A
 * level reached once stays for the rest of the episode ([HeldCarrierEpisode.raisedBy]).
 */
internal class HeldCarrierEpisodeTracker(
    private val gapMs: Long = SubGhzHopTiming.EPISODE_GAP_MS,
    private val windowMs: Long = HeldCarrierLadder.WINDOW_MS
) {
    private class Report(val timeMs: Long, val frequency: Long)

    private var startMs = 0L
    private var raisedBy: HeldCarrierCount? = null

    /** Reports of the episode within the window, oldest first; the latest one is always kept. */
    private val recent = ArrayDeque<Report>()

    fun onReport(frequency: Long, nowMs: Long): HeldCarrierEpisode {
        val last = recent.lastOrNull()
        // A long silence (or a clock step back) ends the episode
        if (last == null || nowMs < last.timeMs || nowMs - last.timeMs > gapMs) {
            startMs = nowMs
            raisedBy = null
            recent.clear()
        }
        recent.addLast(Report(nowMs, frequency))
        while (nowMs - recent.first().timeMs > windowMs) recent.removeFirst()

        val count = HeldCarrierCount(
            reports = recent.size,
            frequencies = recent.map { it.frequency }.toSet(),
            spanMs = nowMs - recent.first().timeMs
        )
        if (raisedBy == null && HeldCarrierLadder.isHigh(count)) raisedBy = count
        return HeldCarrierEpisode(startMs, count.reports, count.frequencies, count.spanMs, raisedBy)
    }
}

/**
 * Severity of a held-carrier episode. The firmware reports a carrier above -50 dBm held for
 * over a second with no decodable frame on the frequency it is visiting.
 *
 * Detection-lowering, on purpose: a single report used to be HIGH at once. One carrier on one
 * frequency for one second is what ordinary transmitters close to the Flipper produce: an
 * LPD433 / PMR handheld radio during a call (433.05-434.79 MHz, voice for seconds), 868 MHz
 * wireless headphones and audio links (continuous), a baby monitor, a weather station's
 * neighbour on a long frame. So the first report is MEDIUM (still stored, alerted as new,
 * broadcast). A jammer does not stop at one report:
 *  - a broadband jammer holds the carrier on every hop frequency it covers, so the next visits
 *    report it again on other frequencies: HIGH from [MULTI_FREQUENCY] frequencies, i.e.
 *    within one rotation (10 s nominal, 40 s worst case, [SubGhzHopTiming]); the noise-floor
 *    rule (SubGhzFloorJamming.kt) reports it independently;
 *  - a narrowband jammer on one frequency is reported on every return to it: HIGH once it has
 *    been reported [MIN_REPORTS_SUSTAINED] times over at least [SUSTAINED_MS] (60 s nominal,
 *    80 s with worst-case rotations). The floor rule makes a raised floor on several
 *    frequencies HIGH after the same 60 s, so it is never rated below a single carrier of the
 *    same duration.
 *
 * Both rules count only the last [WINDOW_MS]. Detection-lowering: they used to count the whole
 * episode, which goes on until ten minutes of silence, so three radio calls minutes apart, or
 * unrelated carriers on three frequencies over an hour, became a HIGH jammer. It is safe because
 * a working jammer is reported again on every rotation and so always meets a rule within the
 * window. The reports stay stored as MEDIUM. Remaining gap: a narrowband jammer switched on only
 * briefly and more than about a minute and a half apart, or one so weak that most rotations miss
 * it, stays MEDIUM. Three calls within the window are still HIGH.
 */
internal object HeldCarrierLadder {
    /** Row address of a held-carrier episode: prefix + the time of its first report. */
    const val ROW_KEY_PREFIX = "subghz_jam_ep_"
    const val MULTI_FREQUENCY = 3
    const val SUSTAINED_MS = 60_000L
    const val MIN_REPORTS_SUSTAINED = 3

    /**
     * How far back reports count: 104 s. A steady carrier is reported once per rotation, and
     * two reports are at most one worst-case rotation plus one visit apart (44 s; the report
     * may come early in one visit and late in the next). So the oldest report still inside this
     * window is always at least [SUSTAINED_MS] old once the carrier has lasted that long, at any
     * rotation time, and with gaps of at most 44 s those 60 s hold at least three reports. Two
     * worst-case rotations (80 s) would not do: with rotations of 29 s the reports kept would
     * span only 58 s.
     */
    const val WINDOW_MS = SUSTAINED_MS + SubGhzHopTiming.WORST_ROTATION_MS + SubGhzHopTiming.WORST_VISIT_MS

    fun isHigh(count: HeldCarrierCount): Boolean =
        count.frequencies.size >= MULTI_FREQUENCY ||
            (count.reports >= MIN_REPORTS_SUSTAINED && count.spanMs >= SUSTAINED_MS)

    fun level(episode: HeldCarrierEpisode): ThreatLevel =
        if (episode.raisedBy != null || isHigh(countOf(episode))) ThreatLevel.HIGH else ThreatLevel.MEDIUM

    fun reasons(episode: HeldCarrierEpisode): List<String> {
        val now = countOf(episode)
        return listOfNotNull(
            "Strong carrier held with no decodable frame",
            "Counted in the last ${WINDOW_MS / 1000} s: ${describe(now)}",
            // The row keeps its level when the count drops again: say what it rests on
            episode.raisedBy?.takeIf { !isHigh(now) }?.let { "Rated high earlier in this episode: ${describe(it)}" },
            if (level(episode) == ThreatLevel.HIGH) null
            else "One carrier on one frequency is also what a nearby handheld radio or wireless headset produces"
        )
    }

    private fun countOf(episode: HeldCarrierEpisode) =
        HeldCarrierCount(episode.reports, episode.frequencies, episode.spanMs)

    private fun describe(count: HeldCarrierCount): String =
        "${count.reports} report${if (count.reports == 1) "" else "s"} over ${count.spanMs / 1000} s on " +
            "${count.frequencies.size} frequenc${if (count.frequencies.size == 1) "y" else "ies"} (" +
            count.frequencies.sorted().joinToString(", ") { SubGhzFrequencies.formatFrequency(it) } + ")"
}
