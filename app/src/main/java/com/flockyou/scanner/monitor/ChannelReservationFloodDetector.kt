package com.flockyou.scanner.monitor

import com.flockyou.detection.config.DetectionConstants

/** A flood of RTS / CTS frames holding one channel silent. */
data class ChannelReservationFlood(
    /** Centre frequency in MHz; 0 when the source did not report one. */
    val frequencyMhz: Int,
    /** RTS / CTS frames with a near-maximum reservation inside the window. */
    val frames: Int,
    /** Silence those frames asked for, in milliseconds. */
    val reservedMs: Long,
    val rtsFrames: Int,
    val ctsFrames: Int,
    val signalDbm: Int?,
    /** [DetectionConstants.Wifi.RESERVATION_HIGH_FRAMES] or more. */
    val high: Boolean
)

/**
 * Finds RTS / CTS flooding ("virtual jamming"): frames whose Duration field tells every
 * station in range to keep quiet, repeated so the channel never becomes free. No radio noise
 * is involved, so nothing looks wrong except that WiFi stops working. Pure Kotlin, unit
 * tested in `ChannelReservationFloodDetectorTest`.
 *
 * Only frames reserving close to the maximum are counted; the plain RTS / CTS rate is never
 * a reason. Thresholds and their reasoning: [DetectionConstants.Wifi].
 *
 * Known false positive: a WiFi / Bluetooth combo chip that protects its Bluetooth slots with
 * long CTS-to-self frames, if it sends them at flood rate. Not observed, not ruled out.
 */
class ChannelReservationFloodDetector(
    private val windowMs: Long = DetectionConstants.Wifi.RESERVATION_WINDOW_MS,
    private val minFrames: Int = DetectionConstants.Wifi.RESERVATION_MIN_FRAMES,
    private val highFrames: Int = DetectionConstants.Wifi.RESERVATION_HIGH_FRAMES
) {
    companion object {
        const val MAX_TRACKED_FREQUENCIES = 64
        /** Samples kept per channel; one arrives per batch, so the window never needs more. */
        private const val MAX_SAMPLES = 32
    }

    private class Sample(val atMs: Long, val seen: MonitorReservations)

    private val history = LinkedHashMap<Int, ArrayDeque<Sample>>()

    /** Feeds the RTS / CTS counts of one window; returns the channels that are over the floor now. */
    fun onWindow(reservations: List<MonitorReservations>, nowMs: Long): List<ChannelReservationFlood> {
        for (seen in reservations) {
            if (seen.longFrames <= 0) continue
            if (seen.frequencyMhz !in history && history.size >= MAX_TRACKED_FREQUENCIES) continue
            val samples = history.getOrPut(seen.frequencyMhz) { ArrayDeque() }
            samples.addLast(Sample(nowMs, seen))
            while (samples.size > MAX_SAMPLES) samples.removeFirst()
        }
        val floods = ArrayList<ChannelReservationFlood>()
        val entries = history.entries.iterator()
        while (entries.hasNext()) {
            val (frequency, samples) = entries.next()
            while (samples.isNotEmpty() && nowMs - samples.first().atMs > windowMs) samples.removeFirst()
            if (samples.isEmpty()) { entries.remove(); continue }
            val frames = samples.sumOf { it.seen.longFrames }
            if (frames < minFrames) continue
            floods.add(
                ChannelReservationFlood(
                    frequencyMhz = frequency,
                    frames = frames,
                    reservedMs = samples.sumOf { it.seen.longReservedMicros } / 1000L,
                    rtsFrames = samples.sumOf { it.seen.rtsFrames },
                    ctsFrames = samples.sumOf { it.seen.ctsFrames },
                    signalDbm = samples.mapNotNull { it.seen.signalDbm }.maxOrNull(),
                    high = frames >= highFrames
                )
            )
        }
        return floods
    }

    fun clear() = history.clear()
}
