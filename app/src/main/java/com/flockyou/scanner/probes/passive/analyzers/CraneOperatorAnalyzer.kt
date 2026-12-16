package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * `crane_operator`: finds a regular burst period that persists on a channel, from the
 * activity windows of the Crane listener profile. The firmware reports a period per window
 * (`burstPeriodMs`, 0 = none found); a "heartbeat" here is [requiredWindows] windows in a row
 * whose periods agree. Nothing is decoded: a hit gives the measured period and its jitter and
 * says this is consistent with a remote control's keep-alive, never that it is one.
 *
 * One hit when a channel qualifies, then one update per channel every [updateIntervalMs]
 * while the heartbeat persists.
 */
class CraneOperatorAnalyzer(
    private val requiredWindows: Int = REQUIRED_WINDOWS,
    private val tolerancePercent: Int = PERIOD_TOLERANCE_PERCENT,
    private val missLimit: Int = MISS_LIMIT,
    private val updateIntervalMs: Long = UPDATE_INTERVAL_MS,
    private val staleGapMs: Long = STALE_GAP_MS
) : PassiveProbeAnalyzer {

    private class Channel {
        /** Periods of the current run, newest last; at most the required number is kept. */
        val periods = ArrayDeque<Int>()
        var runWindows = 0
        var misses = 0
        var sinceMs = 0L
        var lastWindowMs = 0L
        var lastHitMs: Long? = null
        var reportedThisRun = false
    }

    private val channels = BoundedMap<Long, Channel>(MAX_CHANNELS)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzActivity) return emptyList()
        val activity = message.activity
        if (activity.probeType != SubGhzProbeType.CRANE || !activity.isUsable()) return emptyList()

        val channel = channels.getOrPut(activity.frequencyHz) { Channel() }
        if (channel.runWindows > 0 && timestampMs - channel.lastWindowMs > staleGapMs) endRun(channel)
        channel.lastWindowMs = timestampMs

        val period = activity.burstPeriodMs
        if (period <= 0) {
            // No regular period in this window: tolerated a few times (fade, collision)
            if (channel.runWindows > 0 && ++channel.misses >= missLimit) endRun(channel)
            return emptyList()
        }
        if (channel.runWindows > 0 && !agrees(period, mean(channel.periods))) {
            // A different period is a different transmitter (or pattern): start over with it
            endRun(channel)
        }
        if (channel.runWindows == 0) channel.sinceMs = timestampMs
        channel.misses = 0
        channel.runWindows++
        channel.periods.addLast(period)
        while (channel.periods.size > requiredWindows) channel.periods.removeFirst()
        if (channel.runWindows < requiredWindows) return emptyList()

        val last = channel.lastHitMs
        if (last != null && timestampMs - last < updateIntervalMs) return emptyList()
        channel.lastHitMs = timestampMs
        val first = !channel.reportedThisRun
        channel.reportedThisRun = true

        val meanPeriod = mean(channel.periods)
        val jitter = channel.periods.maxOf { abs(it - meanPeriod) }
        val frequency = formatMhz(activity.frequencyHz)
        val measured = "one burst every ${meanPeriod.roundToInt()} ms, jitter ±${jitter.roundToInt()} ms " +
            "over the last ${channel.periods.size} windows (${channel.runWindows} in a row), " +
            "mean burst length ${activity.burstMeanMs} ms, ${activity.rssiText()}"
        val detail = if (first) {
            "$measured. A steady repeat is consistent with the keep-alive of an industrial " +
                "remote control; it was not decoded, and any periodic transmitter looks the same."
        } else {
            "$measured. Still regular after ${formatDuration(timestampMs - channel.sinceMs)}."
        }
        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = if (first) "Regular bursts at $frequency" else "Bursts still regular at $frequency",
                detail = detail,
                identifier = frequency,
                frequencyHz = activity.frequencyHz,
                rssi = activity.rssiAvg
            )
        )
    }

    override fun reset() = channels.clear()

    private fun mean(periods: Collection<Int>): Double = periods.sum().toDouble() / periods.size

    private fun agrees(period: Int, reference: Double): Boolean =
        abs(period - reference) * 100.0 <= reference * tolerancePercent

    private fun endRun(channel: Channel) {
        channel.periods.clear()
        channel.runWindows = 0
        channel.misses = 0
        channel.reportedThisRun = false
    }

    companion object {
        const val PROBE_ID = "crane_operator"

        /**
         * This many windows in a row must show the same period. One window with a period can
         * be a remote control key held down or a sensor repeating a frame; four windows, with
         * the radio visiting the profile's other channels in between, is a transmitter that
         * keeps a rhythm for several seconds.
         */
        const val REQUIRED_WINDOWS = 4

        /**
         * Periods agree when a window's period is within this share of the run's mean. The
         * firmware measures the period from RSSI samples taken about every 10 ms
         * (`subghz_activity.h`), so a short period carries a quantisation error of several
         * percent; 15 % accepts that and still separates transmitters whose rhythm differs.
         */
        const val PERIOD_TOLERANCE_PERCENT = 15

        /** This many windows in a row without a period end the heartbeat; one alone is a fade. */
        const val MISS_LIMIT = 2

        /** While a heartbeat persists, its channel gets one update per minute. */
        const val UPDATE_INTERVAL_MS = 60_000L

        /** Windows on a channel further apart than this are not "in a row". */
        const val STALE_GAP_MS = 30_000L

        private const val MAX_CHANNELS = 64
    }
}
