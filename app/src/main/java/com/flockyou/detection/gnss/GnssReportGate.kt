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
 * CRITICAL-confidence conditions need only [CRITICAL_CONFIRMATION_COUNT].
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

        /** Detections required within a window, per anomaly type. */
        val CONFIRMATION_REQUIREMENTS: Map<GnssAnomalyType, Pair<Int, Long>> = mapOf(
            GnssAnomalyType.SPOOFING_DETECTED to Pair(6, 120_000L),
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
         * transmitter keeps it flat in every frame. A uniform spoof is still reported after
         * six consecutive frames, about six seconds, as before.
         */
        val SUSTAINED_TYPES: Set<GnssAnomalyType> = setOf(
            GnssAnomalyType.SPOOFING_DETECTED,
            GnssAnomalyType.SIGNAL_UNIFORMITY
        )
    }

    private class Pending(val firstMs: Long, var lastCountedMs: Long, var count: Int)

    /**
     * Stage 1 for a [SUSTAINED_TYPES] condition: the frame was analysed and did NOT show it,
     * so the run of frames that did is broken and counting starts again. A gap with no frames
     * at all (receiver duty-cycled off) is not a miss: it says nothing either way.
     */
    fun miss(type: GnssAnomalyType) {
        if (type in SUSTAINED_TYPES) pending.remove(type)
    }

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
        val required = if (critical) minOf(configured, CRITICAL_CONFIRMATION_COUNT) else configured
        val state = pending[type]
        if (state == null || nowMs - state.firstMs > windowMs || nowMs < state.lastCountedMs) {
            if (required <= 1) return true
            pending[type] = Pending(nowMs, nowMs, 1)
            return false
        }
        if (nowMs - state.lastCountedMs < MIN_COUNT_SPACING_MS) return false
        state.count++
        state.lastCountedMs = nowMs
        if (state.count >= required) {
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

    fun pendingCount(type: GnssAnomalyType): Int = pending[type]?.count ?: 0

    fun reset() {
        pending.clear()
        lastReportMs.clear()
        lastSeverity.clear()
        lastEpisode.clear()
    }
}
