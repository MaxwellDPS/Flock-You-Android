package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `pager_snoops`: shows the POCSAG pages the Flipper's decoder printed.
 *
 * Text format (passive-probes contract, "Decoder text formats"):
 * ```
 * POCSAG
 * RIC:<decimal>
 * Func:<0-3>
 * Baud:<512|1200|2400>
 * Type:<ALPHA|NUM|TONE>
 * Msg:<text, may be empty>
 * ```
 * Only `RIC` is required; the other lines may be missing.
 *
 * PRIVACY: a page is somebody else's communication. The message text exists only in the
 * returned hit (which the engine keeps in memory, 200 per probe). This class must never log
 * it, and holds it itself only as a hash for duplicate suppression.
 */
class PagerSnoopsAnalyzer(
    private val duplicateWindowMs: Long = DUPLICATE_WINDOW_MS
) : PassiveProbeAnalyzer {

    /** Hash of (RIC, function, message) -> when it was last shown. */
    private val recent = BoundedMap<Int, Long>(MAX_RECENT)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzDecoded) return emptyList()
        val frame = message.frame
        if (!DecoderText.isProtocol(frame, PROTOCOL)) return emptyList()

        val fields = DecoderText.fields(frame.text)
        val ricValue = fields["ric"] ?: return emptyList()
        // The whole value must be a number: "RIC:12ab" is a damaged line, not RIC 12
        val ric = ricValue.takeIf { RIC.matches(it) }?.toLongOrNull() ?: return emptyList()
        val function = DecoderText.leadingDecimal(fields["func"])?.takeIf { it in 0..3 }
        val baud = DecoderText.leadingDecimal(fields["baud"])
        val type = fields["type"]?.uppercase()?.takeIf { TYPE.matches(it) }
        val text = sanitize(fields["msg"].orEmpty())

        val key = 31 * (31 * ric.hashCode() + (function?.toInt() ?: -1)) + text.hashCode()
        val shownAt = recent[key]
        if (shownAt != null && timestampMs - shownAt < duplicateWindowMs) return emptyList()
        recent.remove(key) // re-insert as the newest entry
        recent[key] = timestampMs

        val about = listOfNotNull(
            type,
            baud?.let { "$it baud" },
            function?.let { "function $it" }
        ).joinToString(" · ")
        val body = if (text.isEmpty()) "(no text)" else text
        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = "RIC $ric",
                detail = if (about.isEmpty()) body else "$about\n$body",
                identifier = ric.toString(),
                frequencyHz = frame.frequency.takeIf { it > 0 },
                rssi = frame.rssi
            )
        )
    }

    override fun reset() = recent.clear()

    /** Printable text only, bounded: the text comes off the air. */
    private fun sanitize(text: String): String =
        text.filter { !it.isISOControl() }.trim().take(MAX_MESSAGE_LENGTH)

    companion object {
        const val PROBE_ID = "pager_snoops"

        /**
         * The same page (same RIC, function and text) is shown once within this time. Paging
         * transmitters commonly send a page more than once so that a pager that missed it
         * gets another chance; one minute folds those repeats into one hit without hiding a
         * page that is really sent again later.
         */
        const val DUPLICATE_WINDOW_MS = 60_000L

        /** Longest message text kept; longer text is cut. */
        const val MAX_MESSAGE_LENGTH = 512

        private const val MAX_RECENT = 64
        private const val PROTOCOL = "POCSAG"
        private val RIC = Regex("\\d{1,10}")
        private val TYPE = Regex("[A-Z]{1,8}")
    }
}
