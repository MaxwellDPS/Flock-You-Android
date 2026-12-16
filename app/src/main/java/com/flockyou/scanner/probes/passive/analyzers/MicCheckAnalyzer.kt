package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `mic_check`: finds carriers that stay up without a break, from the activity windows of the
 * MicCheck listener profile. Energy only: no audio is demodulated and the activity window
 * carries no bandwidth, so a hit states the measured duty cycle and signal strength and that
 * this is consistent with an analogue wireless microphone, never that it is one. The profile
 * sweeps 902-928 MHz in 600 kHz slices, so a hit names the slice the carrier is in
 * ("around"), not the microphone's frequency.
 *
 * One hit when a channel qualifies, then at most one update per channel every
 * [UPDATE_INTERVAL_MS] while the carrier stays (see [SustainedCarrierTracker]).
 */
class MicCheckAnalyzer(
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
        if (activity.probeType != SubGhzProbeType.MIC_CHECK || !activity.isUsable()) return emptyList()
        val event = tracker.onWindow(activity, timestampMs) ?: return emptyList()

        val channel = formatMhz(activity.frequencyHz)
        val measured = "duty ${activity.dutyPercent} % in the last ${activity.windowMs} ms window, " +
            "${event.windows} windows in a row, ${activity.rssiText()}"
        val detail = if (event.first) {
            "$measured. ${sweepSliceNote(activity.frequencyHz)} An unbroken carrier is consistent with an analogue wireless microphone " +
                "or another always-on transmitter; no audio was demodulated and its bandwidth " +
                "was not measured."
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
        const val PROBE_ID = "mic_check"

        /**
         * A window counts when signal was above the profile's threshold for at least this
         * share of it. An analogue microphone transmits without any gap, and the 902-928 MHz
         * band is full of frequency-hopping and bursty devices that reach a high duty for a
         * moment, so the level is stricter than for `p25_roar`: only five points are left for
         * samples that dip under the threshold.
         */
        const val ONSET_DUTY_PERCENT = 95

        /**
         * This many windows in a row on one channel must count. A hopping device lands on a
         * channel for single windows; five in a row, with the radio visiting every other
         * channel of the profile in between, is a transmitter that stays on the channel.
         */
        const val ONSET_WINDOWS = 5

        /** Below this the carrier may be gone; well under the onset level so it cannot flicker. */
        const val RELEASE_DUTY_PERCENT = 75

        /** One low window can be a fade (a performer turning away); two in a row end the carrier. */
        const val RELEASE_WINDOWS = 2

        /** While a carrier stays, its channel gets one update per minute. */
        const val UPDATE_INTERVAL_MS = 60_000L

        /** Windows on a channel further apart than this are not "in a row". */
        const val STALE_GAP_MS = 30_000L
    }
}
