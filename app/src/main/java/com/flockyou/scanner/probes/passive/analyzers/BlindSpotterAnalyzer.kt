package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperSubGhzDecodedFrame
import com.flockyou.scanner.flipper.FlipperSubGhzDetection
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * `blind_spotter`: counts the transmissions ("trips") of each alarm sensor while the user
 * walks, and shows how long ago the sensor's previous trip was.
 *
 * The frames come from the Flipper SDK's own decoders, whose text differs per decoder, so the
 * sensor is identified leniently: a `Sn:` field, else `Id:`, else `Key:` (hexadecimal, with
 * or without `0x`), else a CRC-32 of the whole text. With the fallback a sensor whose frames
 * differ from one transmission to the next shows up as several entries.
 *
 * What the firmware sends per decoded frame (`scanners/subghz/subghz_decoder.c`): first a
 * `SubGhzScanResult` (protocol name and frequency only), then, except for protocols it
 * classes as remote controls, a `SubGhzDecoded` with the text. So a scan result is held back
 * until the next message: if that is the decoded text of the same frame the two are one
 * transmission; if not, the transmission is counted without an ID, per protocol and
 * frequency. A held-back transmission is therefore listed when the Flipper's next message
 * arrives, with its own time.
 *
 * A sensor repeats a transmission several times in a row; frames less than [tripGapMs] apart
 * are one trip. Only frames on the listener profile's frequencies count.
 */
class BlindSpotterAnalyzer(
    private val profileFrequenciesHz: List<Long> = PROFILE_FREQUENCIES_HZ,
    private val tripGapMs: Long = TRIP_GAP_MS
) : PassiveProbeAnalyzer {

    private class Sensor {
        var trips = 0
        var lastFrameMs = 0L
        var lastTripMs = 0L
    }

    private class Held(val detection: FlipperSubGhzDetection, val timestampMs: Long)

    private val sensors = BoundedMap<String, Sensor>(MAX_SENSORS)
    private val held = ArrayList<Held>()

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        val hits = ArrayList<PassiveProbeHit>()
        when (message) {
            is FlipperMessage.SubGhzDecoded -> {
                val frame = message.frame
                // The scan result of this very frame is not a second transmission
                val pair = held.indexOfFirst {
                    it.detection.frequency == frame.frequency &&
                        it.detection.protocolName.trim().equals(frame.protocolName.trim(), ignoreCase = true) &&
                        timestampMs - it.timestampMs <= PAIR_WINDOW_MS
                }
                if (pair >= 0) held.removeAt(pair)
                flushHeld(hits)
                onDecoded(frame, timestampMs)?.let { hits += it }
            }
            is FlipperMessage.SubGhzScanResult -> {
                flushHeld(hits)
                for (detection in message.result.detections) {
                    if (onProfile(detection.frequency) && held.size < MAX_HELD) held += Held(detection, timestampMs)
                }
            }
            else -> flushHeld(hits)
        }
        return hits
    }

    override fun reset() {
        sensors.clear()
        held.clear()
    }

    private fun flushHeld(into: MutableList<PassiveProbeHit>) {
        for (item in held) {
            val detection = item.detection
            val protocol = detection.protocolName.trim().ifEmpty { "Unknown protocol" }.take(MAX_NAME_LENGTH)
            val key = "${protocol.lowercase(Locale.ROOT)}@${detection.frequency}"
            trip(
                key = key,
                title = "$protocol transmission, sender not identified",
                note = "the Flipper sent no ID for this protocol, so all its senders on this " +
                    "frequency are counted together",
                frequencyHz = detection.frequency,
                rssi = detection.rssi,
                timestampMs = item.timestampMs
            )?.let { into += it }
        }
        held.clear()
    }

    private fun onDecoded(frame: FlipperSubGhzDecodedFrame, timestampMs: Long): PassiveProbeHit? {
        if (!onProfile(frame.frequency)) return null
        val protocol = DecoderText.displayName(frame).ifEmpty { "Unknown protocol" }
        val (label, id, note) = identify(frame.text)
        return trip(
            key = "${protocol.lowercase(Locale.ROOT)}/$label/$id",
            title = "$protocol sensor $label $id",
            note = note,
            frequencyHz = frame.frequency,
            rssi = frame.rssi,
            timestampMs = timestampMs
        )
    }

    /** @return field label, identifier, and a note when the identifier is only a hash */
    private fun identify(text: String): Triple<String, String, String?> {
        for ((label, pattern) in ID_FIELDS) {
            val digits = pattern.find(text)?.groupValues?.get(1) ?: continue
            return Triple(label, digits.uppercase(Locale.ROOT).trimStart('0').ifEmpty { "0" }, null)
        }
        val crc = CRC32().apply { update(text.trim().toByteArray(Charsets.UTF_8)) }.value
        return Triple(
            "#",
            String.format(Locale.US, "%08X", crc),
            "no serial, ID or key in the frame: identified by a checksum of its text"
        )
    }

    private fun trip(
        key: String,
        title: String,
        note: String?,
        frequencyHz: Long,
        rssi: Int,
        timestampMs: Long
    ): PassiveProbeHit? {
        val known = sensors[key]
        val sensor = known ?: Sensor().also { sensors[key] = it }
        val sameTrip = known != null && timestampMs - sensor.lastFrameMs < tripGapMs
        sensor.lastFrameMs = timestampMs
        if (sameTrip) return null

        val previousTripMs = sensor.lastTripMs
        sensor.trips++
        sensor.lastTripMs = timestampMs
        val parts = ArrayList<String>()
        parts += if (sensor.trips == 1) {
            "first transmission heard"
        } else {
            "transmission ${sensor.trips}, previous one ${formatDuration(timestampMs - previousTripMs)} earlier"
        }
        note?.let { parts += it }
        return PassiveProbeHit(
            probeId = PROBE_ID,
            timestampMs = timestampMs,
            title = title,
            detail = parts.joinToString(" · "),
            identifier = key,
            frequencyHz = frequencyHz,
            rssi = rssi
        )
    }

    private fun onProfile(frequencyHz: Long): Boolean =
        profileFrequenciesHz.isEmpty() || profileFrequenciesHz.any { abs(it - frequencyHz) <= FREQUENCY_TOLERANCE_HZ }

    companion object {
        const val PROBE_ID = "blind_spotter"

        /**
         * The listener profile's frequencies, from the passive-probes contract's hardware
         * table (blind_spotter: "315 / 319.5 / 345 / 433.92"). While the profile runs the
         * Flipper hops only these, so this filter drops only frames decoded before the radio
         * retuned (a "listening" reply precedes the retune by up to one scheduler tick). An
         * empty list switches the filter off.
         */
        val PROFILE_FREQUENCIES_HZ: List<Long> = listOf(315_000_000L, 319_500_000L, 345_000_000L, 433_920_000L)

        /**
         * A frame within this distance of a profile frequency is on it. The firmware reports
         * the frequency it tuned to, so this only allows for a profile entry a few tens of
         * kHz beside the nominal channel.
         */
        const val FREQUENCY_TOLERANCE_HZ = 100_000L

        /**
         * Frames of one sensor closer together than this are one trip. A sensor repeats a
         * transmission several times within about a second; three seconds joins those
         * repeats, while two trips of a walk test, the user walking out of and back into a
         * detection zone, are further apart than that.
         */
        const val TRIP_GAP_MS = 3_000L

        /**
         * The firmware sends a frame's scan result and its decoded text back to back; on the
         * phone they arrive within one BLE / USB delivery. Two seconds is generous for that
         * and still far below the gap between unrelated transmissions.
         */
        const val PAIR_WINDOW_MS = 2_000L

        private const val MAX_SENSORS = 500
        private const val MAX_HELD = 16
        private const val MAX_NAME_LENGTH = 32

        /** Serial first (stable per device), then ID, then the whole key. */
        private val ID_FIELDS: List<Pair<String, Regex>> = listOf("Sn", "Id", "Key").map { label ->
            label to Regex("(?i)(?<![a-z0-9])$label\\s*[:=]\\s*(?:0x)?([0-9a-f]{1,16})(?![0-9a-f])")
        }
    }
}
