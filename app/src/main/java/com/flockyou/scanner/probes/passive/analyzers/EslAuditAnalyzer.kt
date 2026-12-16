package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `esl_audit`: a time log of bursts per channel, from the activity windows of the ESL
 * listener profile. Nothing is decoded: an entry says when bursts were measured and how
 * strong, not that a shelf label was updated.
 *
 * A channel gets an entry for the first window with bursts, then at most one every
 * [logIntervalMs]; the bursts of the windows in between are added up into the next entry, so
 * none is lost from the count while a busy channel cannot flood the list.
 */
class EslAuditAnalyzer(
    private val continuousDutyPercent: Int = CONTINUOUS_DUTY_PERCENT,
    private val logIntervalMs: Long = LOG_INTERVAL_MS
) : PassiveProbeAnalyzer {

    private class Channel {
        var lastHitMs = 0L
        var burstsSinceHit = 0
        var firstBurstSinceHitMs = 0L
        var peakSinceHit = Int.MIN_VALUE
    }

    private val channels = BoundedMap<Long, Channel>(MAX_CHANNELS)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzActivity) return emptyList()
        val activity = message.activity
        if (activity.probeType != SubGhzProbeType.ESL || !activity.isUsable()) return emptyList()
        // A carrier that fills the window is not a burst
        if (activity.burstCount <= 0 || activity.dutyPercent >= continuousDutyPercent) return emptyList()

        val known = channels[activity.frequencyHz]
        val channel = known ?: Channel().also { channels[activity.frequencyHz] = it }
        if (channel.burstsSinceHit == 0) channel.firstBurstSinceHitMs = timestampMs
        channel.burstsSinceHit += activity.burstCount
        if (activity.rssiPeak > channel.peakSinceHit) channel.peakSinceHit = activity.rssiPeak
        if (known != null && timestampMs - channel.lastHitMs < logIntervalMs) return emptyList()

        val frequency = formatMhz(activity.frequencyHz)
        val bursts = channel.burstsSinceHit
        val span = timestampMs - channel.firstBurstSinceHitMs
        val counted = (if (bursts == 1) "1 burst" else "$bursts bursts") +
            if (span > 0) " over ${formatDuration(span)}" else " in a ${activity.windowMs} ms window"
        val peak = channel.peakSinceHit
        channel.lastHitMs = timestampMs
        channel.burstsSinceHit = 0
        channel.peakSinceHit = Int.MIN_VALUE

        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = "$counted at $frequency",
                detail = "Mean length ${activity.burstMeanMs} ms in the last window, peak RSSI $peak dBm. " +
                    "Not decoded: the time of a transmission, which may or may not be a shelf-label update.",
                identifier = frequency,
                frequencyHz = activity.frequencyHz,
                rssi = peak
            )
        )
    }

    override fun reset() = channels.clear()

    companion object {
        const val PROBE_ID = "esl_audit"

        /**
         * A window filled to this share is a continuous carrier, not bursts, and is left
         * out (same level at which `p25_roar` starts to count a carrier).
         */
        const val CONTINUOUS_DUTY_PERCENT = 90

        /**
         * At most one log entry per channel in this time. The profile's bands are shared
         * with remote controls and sensors, so a channel can have bursts in every window;
         * four entries a minute per channel keep the timing readable to a quarter of a
         * minute and leave the 200-hit list covering a long visit to a shop.
         */
        const val LOG_INTERVAL_MS = 15_000L

        private const val MAX_CHANNELS = 64
    }
}
