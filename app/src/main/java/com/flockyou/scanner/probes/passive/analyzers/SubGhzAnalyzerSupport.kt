package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperSubGhzActivity
import com.flockyou.scanner.flipper.FlipperSubGhzDecodedFrame
import java.util.Locale

/**
 * Shared helpers of the Sub-GHz passive-probe analyzers. Pure Kotlin.
 */

/**
 * Reads the text a Sub-GHz decoder printed for a frame: first line = protocol name, then
 * `Key:Value` lines (the passive-probes contract's decoder text formats). Lenient: any line
 * ending, `:` or `=`, any case, spaces around key and value, lines in any order.
 */
internal object DecoderText {

    private val KEY = Regex("[A-Za-z][A-Za-z0-9 _-]{0,23}")

    /** Lower-cased key -> trimmed value; the first occurrence of a key wins. */
    fun fields(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val separator = line.indexOfFirst { it == ':' || it == '=' }
            if (separator <= 0) continue
            val key = line.substring(0, separator).trim()
            if (!KEY.matches(key)) continue
            val normalized = key.lowercase(Locale.ROOT)
            if (normalized !in out) out[normalized] = line.substring(separator + 1).trim()
        }
        return out
    }

    fun firstLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun normalize(name: String): String =
        name.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /**
     * True if the frame's decoder name, or the first line of its text, starts with [wanted]
     * (upper-case letters and digits only, e.g. "ERTSCM" matches "ERT-SCM" and "ert scm").
     */
    fun isProtocol(frame: FlipperSubGhzDecodedFrame, wanted: String): Boolean =
        normalize(frame.protocolName).startsWith(wanted) || normalize(firstLine(frame.text)).startsWith(wanted)

    /**
     * The frame's protocol name for display: the decoder name, else the text's first line.
     *
     * The name field on the wire holds 15 characters, so the firmware cuts a longer decoder
     * name ("LaCrosse-TX141THBv2" arrives as "LaCrosse-TX141T"). Flock Bridge's own decoders
     * print their full name as the first line of the text; when that line is a single word
     * that continues the cut name, it is used instead. The SDK decoders' first line carries
     * more than the name ("Princeton 24bit"), and their names fit, so they are left alone.
     */
    fun displayName(frame: FlipperSubGhzDecodedFrame): String {
        val name = frame.protocolName.trim()
        if (name.isEmpty()) return firstLine(frame.text).take(MAX_NAME_LENGTH)
        if (name.length >= WIRE_NAME_LENGTH) {
            val full = firstLine(frame.text)
            if (full.length > name.length && full.startsWith(name) && full.none { it.isWhitespace() || it == ':' }) {
                return full.take(MAX_NAME_LENGTH)
            }
        }
        return name.take(MAX_NAME_LENGTH)
    }

    /** The first run of decimal digits in [value], e.g. "1200 baud" -> 1200. */
    fun leadingDecimal(value: String?): Long? =
        value?.let { DECIMAL.find(it)?.value?.toLongOrNull() }

    private val DECIMAL = Regex("\\d{1,18}")
    private const val MAX_NAME_LENGTH = 32

    /** `protocol_name[16]` of the firmware's detection record: 15 characters and a NUL. */
    private const val WIRE_NAME_LENGTH = 15
}

/** A map that forgets its oldest entry beyond [maxEntries], so a long session stays bounded. */
internal class BoundedMap<K, V>(private val maxEntries: Int) : LinkedHashMap<K, V>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
}

/** "433.92 MHz", "854.2 MHz", "439.9875 MHz": up to four decimals, at least one. */
internal fun formatMhz(frequencyHz: Long): String {
    val text = String.format(Locale.US, "%.4f", frequencyHz / 1_000_000.0).trimEnd('0')
    return (if (text.endsWith('.')) text + "0" else text) + " MHz"
}

/**
 * Width of one slice of the firmware's band sweeps (`scanners/subghz/subghz_profiles.c`: the
 * P25 and MicCheck profiles step through their band in 600 kHz steps with the 650 kHz
 * receiver). A frequency reported by such a profile is the centre of a slice, not the
 * frequency of the transmitter.
 */
internal const val SWEEP_SLICE_WIDTH_HZ = 600_000L

/** "854.0-854.6 MHz": the slice a swept profile's centre frequency stands for. */
internal fun sweepSliceText(centreHz: Long): String {
    val low = formatMhz(centreHz - SWEEP_SLICE_WIDTH_HZ / 2).removeSuffix(" MHz")
    return "$low-${formatMhz(centreHz + SWEEP_SLICE_WIDTH_HZ / 2)}"
}

/**
 * Says where a carrier found by a band sweep is: somewhere in a slice, never "at" its centre.
 */
internal fun sweepSliceNote(centreHz: Long): String =
    "The band is swept in ${SWEEP_SLICE_WIDTH_HZ / 1000} kHz slices: the carrier is somewhere in " +
        "${sweepSliceText(centreHz)}, and ${formatMhz(centreHz)} is only the centre of that slice."

/** "42 s", "3 min 05 s", "2 h 04 min". */
internal fun formatDuration(durationMs: Long): String {
    val seconds = (durationMs.coerceAtLeast(0) + 500) / 1000
    return when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> String.format(Locale.US, "%d min %02d s", seconds / 60, seconds % 60)
        else -> String.format(Locale.US, "%d h %02d min", seconds / 3600, seconds % 3600 / 60)
    }
}

internal fun formatOneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)

/** "RSSI avg -71 dBm, peak -63 dBm" of one activity window. */
internal fun FlipperSubGhzActivity.rssiText(): String = "RSSI avg $rssiAvg dBm, peak $rssiPeak dBm"

/** A window is usable when it covers some time; the firmware never sends an empty one. */
internal fun FlipperSubGhzActivity.isUsable(): Boolean = windowMs > 0 && frequencyHz > 0

/**
 * Finds a carrier that stays up on a channel: [onsetWindows] consecutive activity windows on
 * the same frequency with a duty cycle of at least [onsetDutyPercent].
 *
 * Hysteresis and flood control:
 *  - once found, the carrier counts as present until [releaseWindows] consecutive windows fall
 *    below [releaseDutyPercent] (lower than the onset level, so a carrier fading around the
 *    onset level does not toggle);
 *  - at most one event per channel every [updateIntervalMs], whether it is the first report,
 *    a "still there" update or a re-appearance;
 *  - windows on a channel more than [staleGapMs] apart are not "consecutive": the state of
 *    the channel starts over.
 */
internal class SustainedCarrierTracker(
    private val onsetDutyPercent: Int,
    private val onsetWindows: Int,
    private val releaseDutyPercent: Int,
    private val releaseWindows: Int,
    private val updateIntervalMs: Long,
    private val staleGapMs: Long
) {
    /** A report about one channel. */
    data class Event(
        /** True for the first report since the carrier (re)appeared, false for an update. */
        val first: Boolean,
        /** Consecutive qualifying windows so far. */
        val windows: Int,
        /** Phone time of the first window of the run. */
        val sinceMs: Long
    )

    private class Channel {
        var streak = 0
        var lowStreak = 0
        var present = false
        var reportedThisRun = false
        var sinceMs = 0L
        var lastWindowMs = 0L
        var lastEventMs: Long? = null
    }

    private val channels = BoundedMap<Long, Channel>(MAX_CHANNELS)

    fun reset() = channels.clear()

    fun onWindow(activity: FlipperSubGhzActivity, nowMs: Long): Event? {
        val channel = channels.getOrPut(activity.frequencyHz) { Channel() }
        if (channel.streak > 0 && nowMs - channel.lastWindowMs > staleGapMs) endRun(channel)
        channel.lastWindowMs = nowMs
        val duty = activity.dutyPercent

        if (!channel.present) {
            if (duty < onsetDutyPercent) {
                endRun(channel)
                return null
            }
            if (channel.streak == 0) channel.sinceMs = nowMs
            channel.streak++
            if (channel.streak < onsetWindows) return null
            channel.present = true
        } else if (duty < releaseDutyPercent) {
            channel.lowStreak++
            if (channel.lowStreak >= releaseWindows) endRun(channel)
            return null
        } else {
            channel.lowStreak = 0
            channel.streak++
        }

        val last = channel.lastEventMs
        if (last != null && nowMs - last < updateIntervalMs) return null
        channel.lastEventMs = nowMs
        val first = !channel.reportedThisRun
        channel.reportedThisRun = true
        return Event(first = first, windows = channel.streak, sinceMs = channel.sinceMs)
    }

    private fun endRun(channel: Channel) {
        channel.streak = 0
        channel.lowStreak = 0
        channel.present = false
        channel.reportedThisRun = false
    }

    private companion object {
        /** A listener profile has at most 32 frequencies; anything beyond this is not ours. */
        const val MAX_CHANNELS = 64
    }
}
