package com.flockyou.detection.gnss

import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType

/**
 * Two-stage gate in front of every GNSS anomaly report.
 *
 * **Stage 1, confirmation**: a condition has to be seen repeatedly inside a time window
 * before it is reported, so one odd frame (cold start, a brief obstruction) raises nothing.
 * Observations are counted at most once per [MIN_COUNT_SPACING_MS], so "6 detections" means
 * about six seconds of the condition whatever rate the receiver delivers frames at.
 * CRITICAL-confidence conditions need only [CRITICAL_CONFIRMATION_COUNT], except the
 * [SUSTAINED_TYPES], which always need their full run (see there).
 *
 * **Stage 2, cooldown**: after a report, the same anomaly type is not reported again for
 * [cooldownMs] ([DEFAULT_COOLDOWN_MS] = 5 minutes), unless the new report is more severe.
 * A condition that belongs to an ongoing episode (a signal loss that has not ended) is
 * reported once per episode, plus once for each escalation, however long it lasts.
 *
 * The cooldown is a constant. It used to be set from the GNSS *scan interval* setting
 * (1-30 s), which the old code clamped to its 60 s minimum: an ongoing loss produced a new
 * stored detection every minute.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssReportGate(val cooldownMs: Long = DEFAULT_COOLDOWN_MS) {

    companion object {
        const val DEFAULT_COOLDOWN_MS = 300_000L
        const val CRITICAL_CONFIRMATION_COUNT = 3
        const val MIN_COUNT_SPACING_MS = 800L
        const val SPOOFING_CONFIRMATION_COUNT = 30

        /**
         * A report this soon after the last one of its type is the same condition still going
         * on (the cooldown lets one through every five minutes) and belongs to the same row.
         */
        const val CONTINUATION_MS = 2 * DEFAULT_COOLDOWN_MS

        /** Types whose every report is an event of its own or has its own episode rows. */
        private val OWN_ROW_TYPES = setOf(
            GnssAnomalyType.POSITION_JUMP,
            GnssAnomalyType.JAMMING_DETECTED,
            GnssAnomalyType.SUDDEN_SIGNAL_LOSS
        )
        const val SPOOFING_MAX_CONSECUTIVE_MISSES = 2
        const val SPOOFING_FRAMES_PER_MISS = 5

        /** Detections required within a window, per anomaly type. */
        val CONFIRMATION_REQUIREMENTS: Map<GnssAnomalyType, Pair<Int, Long>> = mapOf(
            // About 30 s of the condition, see SUSTAINED_TYPES
            GnssAnomalyType.SPOOFING_DETECTED to Pair(SPOOFING_CONFIRMATION_COUNT, 120_000L),
            GnssAnomalyType.JAMMING_DETECTED to Pair(6, 120_000L),
            GnssAnomalyType.SIGNAL_UNIFORMITY to Pair(8, 300_000L),
            GnssAnomalyType.CLOCK_ANOMALY to Pair(10, 300_000L),
            GnssAnomalyType.MULTIPATH_SEVERE to Pair(10, 600_000L),
            GnssAnomalyType.IMPOSSIBLE_GEOMETRY to Pair(6, 120_000L),
            GnssAnomalyType.SUDDEN_SIGNAL_LOSS to Pair(4, 60_000L),
            GnssAnomalyType.CONSTELLATION_DROPOUT to Pair(8, 300_000L),
            GnssAnomalyType.CN0_SPIKE to Pair(6, 120_000L),
            GnssAnomalyType.ELEVATION_ANOMALY to Pair(8, 300_000L),
            GnssAnomalyType.POSITION_JUMP to Pair(1, 60_000L),
            // Already sustained over several network fixes by GnssPositionCrossCheck itself
            GnssAnomalyType.POSITION_MISMATCH to Pair(1, 60_000L),
            GnssAnomalyType.MEASUREMENT_INCONSISTENCY to Pair(6, 120_000L),
            GnssAnomalyType.DUAL_BAND_MISMATCH to Pair(8, 300_000L),
            GnssAnomalyType.ALTITUDE_MISMATCH to Pair(6, 120_000L)
        )

        /**
         * Conditions judged frame by frame from signal strength across the sky. Their count
         * must come from an unbroken run of frames (see [miss]), not any N frames in the
         * window: under a roof a scrambled sky comes out flat in scattered frames, while a
         * transmitter keeps it flat in every frame.
         *
         * Detection-lowering, confirmed by the user on 2026-12-17 ("ok if detection takes
         * longer for GNSS but have high confidence"), after a CRITICAL spoofing alert on a
         * Pixel 9 Pro XL lying still indoors (strongest signal 31 dB-Hz, position steady):
         * seven L5 signals stayed within 1.5 dB for three seconds, and three CRITICAL frames
         * were enough.
         *  - A spoofing report now needs [SPOOFING_CONFIRMATION_COUNT] counted frames (about
         *    30 s, was 6 s) and CRITICAL confidence no longer shortens the run (was 3 s).
         *    Masked: a spoof that lasts under about 30 s. A spoofer has to hold the receiver
         *    for as long as it wants the false position believed, so one that matters lasts
         *    longer; the discrete checks (position jump, clock and time step) are reported
         *    under their own types without this run.
         *  - The report is CRITICAL only when every counted frame of the run was CRITICAL;
         *    otherwise it goes out as HIGH ([lastRunAllCritical]).
         *  - The run survives up to [SPOOFING_MAX_CONSECUTIVE_MISSES] frames in a row without
         *    the condition, and at most one such frame per [SPOOFING_FRAMES_PER_MISS] counted
         *    (this raises detection: with a 1.5 dB limit and about 1 dB of
         *    estimator noise a real flat sky misses a few frames in a hundred, and one miss
         *    used to restart the count, which a 30-frame run would rarely survive).
         */
        val SUSTAINED_TYPES: Set<GnssAnomalyType> = setOf(
            GnssAnomalyType.SPOOFING_DETECTED,
            GnssAnomalyType.SIGNAL_UNIFORMITY
        )
    }

    private class Pending(val firstMs: Long, var lastCountedMs: Long, var count: Int) {
        var consecutiveMisses = 0
        var totalMisses = 0
        var allCritical = true
    }

    /**
     * Stage 1 for a [SUSTAINED_TYPES] condition: the frame was analysed and did NOT show it,
     * so the run of frames that did is broken and counting starts again. A gap with no frames
     * at all (receiver duty-cycled off) is not a miss: it says nothing either way.
     */
    fun miss(type: GnssAnomalyType) {
        if (type !in SUSTAINED_TYPES) return
        val state = pending[type] ?: return
        val tolerated = if (type == GnssAnomalyType.SPOOFING_DETECTED) SPOOFING_MAX_CONSECUTIVE_MISSES else 0
        state.consecutiveMisses++
        state.totalMisses++
        // Misses must stay rare as well as short: at most one for every
        // SPOOFING_FRAMES_PER_MISS counted frames, so a sky that is flat in scattered frames
        // (every other one, one in three) never completes a run
        if (state.consecutiveMisses > tolerated || state.totalMisses * SPOOFING_FRAMES_PER_MISS > state.count) {
            pending.remove(type)
        }
    }

    /**
     * True when every counted frame of the run that last completed for [type] was at
     * CRITICAL confidence. Read right after [confirm] returned true.
     */
    fun lastRunAllCritical(type: GnssAnomalyType): Boolean = runAllCritical[type] ?: true

    private val runAllCritical = HashMap<GnssAnomalyType, Boolean>()

    private val pending = HashMap<GnssAnomalyType, Pending>()
    private val lastReportMs = HashMap<GnssAnomalyType, Long>()
    private val lastSeverity = HashMap<GnssAnomalyType, ThreatLevel>()
    private val lastEpisode = HashMap<GnssAnomalyType, Long>()

    /**
     * Stage 1. Returns true when this observation completes the confirmation.
     *
     * @param critical the observation is at CRITICAL confidence
     */
    fun confirm(type: GnssAnomalyType, critical: Boolean, nowMs: Long): Boolean {
        val (configured, windowMs) = CONFIRMATION_REQUIREMENTS[type] ?: Pair(2, 30_000L)
        val required = if (critical && type !in SUSTAINED_TYPES) {
            minOf(configured, CRITICAL_CONFIRMATION_COUNT)
        } else configured
        val state = pending[type]
        if (state == null || nowMs - state.firstMs > windowMs || nowMs < state.lastCountedMs) {
            runAllCritical[type] = critical
            if (required <= 1) return true
            pending[type] = Pending(nowMs, nowMs, 1).also { it.allCritical = critical }
            return false
        }
        state.consecutiveMisses = 0
        if (!critical) state.allCritical = false
        if (nowMs - state.lastCountedMs < MIN_COUNT_SPACING_MS) return false
        state.count++
        state.lastCountedMs = nowMs
        if (state.count >= required) {
            runAllCritical[type] = state.allCritical
            pending.remove(type)
            return true
        }
        return false
    }

    /**
     * Stage 2. Returns true when the report may go out, and records it.
     *
     * @param episodeId identifies the ongoing episode the condition belongs to, or null for
     *        a condition that is not part of an episode
     */
    fun allow(type: GnssAnomalyType, severity: ThreatLevel, nowMs: Long, episodeId: Long? = null): Boolean {
        val previous = lastSeverity[type]
        val last = lastReportMs[type]
        val escalation = previous != null && severity.severity > previous.severity
        val sameEpisode = episodeId != null && lastEpisode[type] == episodeId
        val coolingDown = last != null && nowMs - last < cooldownMs
        if (!escalation && (sameEpisode || coolingDown)) return false
        lastReportMs[type] = nowMs
        lastSeverity[type] = severity
        if (episodeId != null) lastEpisode[type] = episodeId else lastEpisode.remove(type)
        return true
    }

    private class Row(val key: String, val lastMs: Long)
    private val rows = HashMap<GnssAnomalyType, Row>()

    /**
     * Row key of an allowed report that is not part of an interference episode: the key of the
     * first report while the condition keeps being reported, otherwise [newKey].
     *
     * A condition that went on for hours used to store a new detection every five minutes: 460
     * GNSS rows in one week of driving came from about 120 occurrences. The row's last-seen time
     * and count now carry on instead, a stronger report raises it and alerts
     * (GnssEpisodeRowPolicy), and a condition that stopped and came back has its own row.
     */
    fun rowKey(type: GnssAnomalyType, newKey: String, nowMs: Long): String {
        if (type in OWN_ROW_TYPES) return newKey
        val key = rows[type]?.takeIf { nowMs - it.lastMs in 0..CONTINUATION_MS }?.key ?: newKey
        rows[type] = Row(key, nowMs)
        return key
    }

    fun pendingCount(type: GnssAnomalyType): Int = pending[type]?.count ?: 0

    fun reset() {
        pending.clear()
        lastReportMs.clear()
        lastSeverity.clear()
        lastEpisode.clear()
        runAllCritical.clear()
        rows.clear()
    }
}
