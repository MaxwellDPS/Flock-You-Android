package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperNfcDetection
import com.flockyou.scanner.flipper.NfcType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `vicinity_tracker`: ISO 15693 (NFC-V) tags in the Flipper's NFC scan results.
 *
 * One hit per distinct UID when it is first read, and one more each time the Flipper reports
 * it again [ABSENCE_GAP_MS] or more after its last report. The firmware
 * (`scanners/nfc/nfc_scanner.c`) reports a tag when it is new, when it returns after 15 s
 * away, and every 60 s while it stays in the field, and the report does not say which of
 * the last two it is. A repeat is therefore called a report, never a new sighting: a tag
 * left on the Flipper gets one every minute. Other NFC types are
 * ignored. An NFC-V entry without UID (the Flipper was not switched to UID reporting) is
 * tracked as one anonymous tag.
 *
 * At most [MAX_TAGS] tags are remembered; the one not seen for longest is forgotten first.
 */
class VicinityTagAnalyzer : PassiveProbeAnalyzer {

    private class Tag(var lastSeenMs: Long) {
        var sightings = 1
    }

    private val tags = HashMap<String, Tag>()

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.NfcScanResult) return emptyList()
        return message.result.detections.mapNotNull { onDetection(it, timestampMs) }
    }

    private fun onDetection(detection: FlipperNfcDetection, now: Long): PassiveProbeHit? {
        if (detection.nfcType != NfcType.TYPE_V) return null
        if (detection.uidLength < 0 || detection.uidLength > detection.uid.size) return null
        val uid = detection.uidString.takeIf { detection.uidLength > 0 }
        val key = uid ?: NO_UID_KEY

        val known = tags[key]
        if (known != null) {
            val wasGone = now - known.lastSeenMs >= ABSENCE_GAP_MS
            known.lastSeenMs = now
            if (!wasGone) return null
            known.sightings++
        } else {
            if (tags.size >= MAX_TAGS) {
                tags.entries.minByOrNull { it.value.lastSeenMs }?.let { tags.remove(it.key) }
            }
            tags[key] = Tag(now)
        }
        val sightings = tags.getValue(key).sightings

        val what = if (uid != null) "UID $uid" else "The Flipper reported no UID for it"
        val count = if (sightings == 1) {
            "First sighting"
        } else {
            "Report $sightings (it came back, or it is still in the field: the Flipper repeats a tag that stays every 60 s)"
        }
        return PassiveProbeHit(
            probeId = PROBE_ID,
            timestampMs = now,
            title = if (uid != null) "ISO 15693 tag $uid" else "ISO 15693 tag (no UID)",
            detail = "$what. $count since this listener was started. " +
                "Read within a few centimetres of the Flipper.",
            identifier = uid
        )
    }

    override fun reset() {
        tags.clear()
    }

    companion object {
        const val PROBE_ID = "vicinity_tracker"

        /** Reports of one tag closer together than this are one report. */
        const val ABSENCE_GAP_MS = 5_000L

        const val MAX_TAGS = 500

        private const val NO_UID_KEY = "no-uid"
    }
}
