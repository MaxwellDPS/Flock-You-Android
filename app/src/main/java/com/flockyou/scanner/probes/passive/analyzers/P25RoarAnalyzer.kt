package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `p25_roar`: finds channels with a carrier that stays up, from the activity windows of the
 * P25 listener profile. Energy only: nothing is demodulated, so a hit states the measured
 * duty cycle and signal strength and that this is consistent with a trunked control channel,
 * never that it is one. The profile sweeps 851-869 MHz in 600 kHz slices, far wider than a
 * 12.5 kHz channel, so a hit names the slice the carrier is in ("around"), not its channel.
 *
 * One hit when a channel qualifies, then at most one update per channel every
 * [UPDATE_INTERVAL_MS] while the carrier stays (see [SustainedCarrierTracker]).
 */
class P25RoarAnalyzer(
    onsetDutyPercent: Int = ONSET_DUTY_PERCENT,
    onsetWindows: Int = ONSET_WINDOWS,
    releaseDutyPercent: Int = RELEASE_DUTY_PERCENT,
    releaseWindows: Int = RELEASE_WINDOWS,
    updateIntervalMs: Long = UPDATE_INTERVAL_MS,
    staleGapMs: Long = STALE_GAP_MS
) : PassiveProbeAnalyzer {

    private val tracker = SustainedCarrierTracker(
        onsetDutyPercent, onsetWindows, releaseDutyPercent, releaseWindows, updateIntervalMs, staleGapMs
    )

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzActivity) return emptyList()
        val activity = message.activity
        if (activity.probeType != SubGhzProbeType.P25 || !activity.isUsable()) return emptyList()
        val event = tracker.onWindow(activity, timestampMs) ?: return emptyList()

        val channel = formatMhz(activity.frequencyHz)
        val measured = "duty ${activity.dutyPercent} % in the last ${activity.windowMs} ms window, " +
            "${event.windows} windows in a row, ${activity.rssiText()}"
        val detail = if (event.first) {
            "$measured. ${sweepSliceNote(activity.frequencyHz)} A carrier that never drops is consistent with a trunked radio control " +
                "channel; it was not decoded and may be any other continuous transmitter."
        } else {
            "$measured. Still up after ${formatDuration(timestampMs - event.sinceMs)}, " +
                "somewhere in the slice ${sweepSliceText(activity.frequencyHz)}."
        }
        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                // "around": the frequency is the centre of a sweep slice, not a channel
                title = if (event.first) "Continuous carrier around $channel" else "Carrier still around $channel",
                detail = detail,
                identifier = channel,
                frequencyHz = activity.frequencyHz,
                rssi = activity.rssiAvg
            )
        )
    }

    override fun reset() = tracker.reset()

    companion object {
        const val PROBE_ID = "p25_roar"

        /**
         * A window counts when signal was above the profile's threshold for at least this
         * share of it. A control channel is keyed all the time, so the true figure is 100 %;
         * ten points are left for fades and RSSI samples that dip under the threshold. A voice
         * channel, which is keyed only while somebody talks, rarely fills a whole window.
         */
        const val ONSET_DUTY_PERCENT = 90

        /**
         * This many windows in a row on one channel must count. Between two windows on a
         * channel the radio visits every other channel of the profile, so three windows span
         * several seconds: long enough that one long voice transmission seldom fills them all.
         */
        const val ONSET_WINDOWS = 3

        /** Below this the carrier may be gone; well under the onset level so it cannot flicker. */
        const val RELEASE_DUTY_PERCENT = 70

        /** One low window can be a fade (the user is walking); two in a row end the carrier. */
        const val RELEASE_WINDOWS = 2

        /**
         * While a carrier stays, its channel gets one update per minute. A handful of
         * control channels in range then add a few hits a minute to the 200-hit list.
         */
        const val UPDATE_INTERVAL_MS = 60_000L

        /** Windows on a channel further apart than this are not "in a row". */
        const val STALE_GAP_MS = 30_000L
    }
}
