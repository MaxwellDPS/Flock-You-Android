package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `lorawan_map`: reports bursts of energy per channel from the activity windows of the
 * LoRaWAN listener profile. Signal strength only: the radio cannot demodulate LoRa, so a hit
 * never says what sent the burst.
 *
 * Per channel: a hit for the first burst, then one summary of the bursts since the last hit
 * at most every [summaryIntervalMs], and an early hit when the peak signal is at least
 * [rssiStepDb] stronger than anything reported on the channel so far (the user got closer to
 * a transmitter), at most every [strongerIntervalMs].
 */
class LorawanMapAnalyzer(
    private val continuousDutyPercent: Int = CONTINUOUS_DUTY_PERCENT,
    private val summaryIntervalMs: Long = SUMMARY_INTERVAL_MS,
    private val rssiStepDb: Int = RSSI_STEP_DB,
    private val strongerIntervalMs: Long = STRONGER_INTERVAL_MS
) : PassiveProbeAnalyzer {

    private class Channel {
        var lastHitMs = 0L
        var burstsSinceHit = 0
        var peakSinceHit = Int.MIN_VALUE
        var bestReportedPeak = Int.MIN_VALUE
        var totalBursts = 0
    }

    private val channels = BoundedMap<Long, Channel>(MAX_CHANNELS)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzActivity) return emptyList()
        val activity = message.activity
        if (activity.probeType != SubGhzProbeType.LORAWAN || !activity.isUsable()) return emptyList()
        // A carrier that fills the window is not a burst
        if (activity.burstCount <= 0 || activity.dutyPercent >= continuousDutyPercent) return emptyList()

        val known = channels[activity.frequencyHz]
        val channel = known ?: Channel().also { channels[activity.frequencyHz] = it }
        channel.burstsSinceHit += activity.burstCount
        channel.totalBursts += activity.burstCount
        if (activity.rssiPeak > channel.peakSinceHit) channel.peakSinceHit = activity.rssiPeak

        val sinceHit = timestampMs - channel.lastHitMs
        val stronger = known != null &&
            channel.peakSinceHit >= channel.bestReportedPeak + rssiStepDb &&
            sinceHit >= strongerIntervalMs
        if (known != null && !stronger && sinceHit < summaryIntervalMs) return emptyList()

        val frequency = formatMhz(activity.frequencyHz)
        val bursts = channel.burstsSinceHit
        val peak = channel.peakSinceHit
        val title: String
        val counted: String
        when {
            known == null -> {
                title = "Burst at $frequency"
                counted = (if (bursts == 1) "1 burst" else "$bursts bursts") + " in a ${activity.windowMs} ms window"
            }
            stronger -> {
                title = "Stronger burst at $frequency"
                counted = "$bursts bursts in the last ${formatDuration(sinceHit)}, " +
                    "${peak - channel.bestReportedPeak} dB above the strongest reported here before"
            }
            else -> {
                title = "Bursts at $frequency"
                counted = "$bursts bursts in the last ${formatDuration(sinceHit)}"
            }
        }
        val detail = "$counted, mean length ${activity.burstMeanMs} ms in the last window, " +
            "peak RSSI $peak dBm, ${channel.totalBursts} in total on this channel this session. " +
            "Not decoded: consistent with a LoRaWAN uplink or any other device on the channel."

        channel.lastHitMs = timestampMs
        channel.burstsSinceHit = 0
        channel.peakSinceHit = Int.MIN_VALUE
        if (peak > channel.bestReportedPeak) channel.bestReportedPeak = peak

        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = title,
                detail = detail,
                identifier = frequency,
                frequencyHz = activity.frequencyHz,
                rssi = peak
            )
        )
    }

    override fun reset() = channels.clear()

    companion object {
        const val PROBE_ID = "lorawan_map"

        /**
         * A window filled to this share is a continuous carrier, not bursts, and is left
         * out (same level at which `p25_roar` starts to count a carrier).
         */
        const val CONTINUOUS_DUTY_PERCENT = 90

        /**
         * A channel with ongoing bursts gets one summary a minute. A profile has up to 32
         * channels; with all of them busy that is 32 hits a minute, so the 200-hit list
         * still covers several minutes.
         */
        const val SUMMARY_INTERVAL_MS = 60_000L

        /**
         * 6 dB is four times the received power, in free space about half the distance: a
         * step that means something when walking towards a transmitter, and larger than the
         * burst-to-burst variation of a transmitter that is not moving.
         */
        const val RSSI_STEP_DB = 6

        /** "Stronger" hits of one channel are at least this far apart. */
        const val STRONGER_INTERVAL_MS = 10_000L

        private const val MAX_CHANNELS = 64
    }
}
