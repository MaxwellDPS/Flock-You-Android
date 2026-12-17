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

/** One episode of held-carrier reports (firmware jamming verdicts). */
internal data class HeldCarrierEpisode(
    /** First report of the episode; part of the row address. */
    val startMs: Long,
    val reports: Int,
    /** Hop frequencies a carrier was held on during the episode. */
    val frequencies: Set<Long>,
    /** From the first to the latest report. */
    val spanMs: Long
) {
    val rowKey: String get() = "${HeldCarrierLadder.ROW_KEY_PREFIX}$startMs"
}

/**
 * Groups the firmware's held-carrier reports into episodes. Pure (the caller passes the clock);
 * not thread-safe: call from the one coroutine that reads the Flipper's messages.
 */
internal class HeldCarrierEpisodeTracker(private val gapMs: Long = SubGhzHopTiming.EPISODE_GAP_MS) {
    private var startMs = 0L
    private var lastMs = 0L
    private var reports = 0
    private val frequencies = LinkedHashSet<Long>()

    fun onReport(frequency: Long, nowMs: Long): HeldCarrierEpisode {
        // A long silence (or a clock step back) ends the episode
        if (reports == 0 || nowMs < lastMs || nowMs - lastMs > gapMs) {
            startMs = nowMs
            reports = 0
            frequencies.clear()
        }
        reports++
        lastMs = nowMs
        frequencies += frequency
        return HeldCarrierEpisode(startMs, reports, frequencies.toSet(), nowMs - startMs)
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
 */
internal object HeldCarrierLadder {
    /** Row address of a held-carrier episode: prefix + the time of its first report. */
    const val ROW_KEY_PREFIX = "subghz_jam_ep_"
    const val MULTI_FREQUENCY = 3
    const val SUSTAINED_MS = 60_000L
    const val MIN_REPORTS_SUSTAINED = 3

    fun level(episode: HeldCarrierEpisode): ThreatLevel = when {
        episode.frequencies.size >= MULTI_FREQUENCY -> ThreatLevel.HIGH
        episode.reports >= MIN_REPORTS_SUSTAINED && episode.spanMs >= SUSTAINED_MS -> ThreatLevel.HIGH
        else -> ThreatLevel.MEDIUM
    }

    fun reasons(episode: HeldCarrierEpisode): List<String> = listOfNotNull(
        "Strong carrier held with no decodable frame",
        "Reported ${episode.reports} time(s) over ${episode.spanMs / 1000} s on ${episode.frequencies.size} " +
            "frequenc${if (episode.frequencies.size == 1) "y" else "ies"}: " +
            episode.frequencies.sorted().joinToString(", ") { SubGhzFrequencies.formatFrequency(it) },
        if (level(episode) == ThreatLevel.HIGH) null
        else "One carrier on one frequency is also what a nearby handheld radio or wireless headset produces"
    )
}
