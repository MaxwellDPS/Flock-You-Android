package com.flockyou.scanner.monitor

import com.flockyou.detection.config.DetectionConstants

/** Two things one access point address cannot both be, heard at overlapping times. */
data class BeaconInconsistency(
    val kind: Kind,
    val bssid: String,
    /** Network name the conflict is about; for [Kind.SSID] the first of the two names. */
    val ssid: String?,
    /** [Kind.SSID]: the other name. */
    val otherSsid: String? = null,
    /** [Kind.CHANNEL]: the 2.4 GHz channels claimed at the same time. */
    val channels: List<Int> = emptyList(),
    val signalDbm: Int?
) {
    enum class Kind {
        /** The address advertises two different network names. */
        SSID,
        /** The address advertises its network both with and without encryption. */
        SECURITY,
        /** The address and name are on two 2.4 GHz channels at once: two transmitters. */
        CHANNEL
    }
}

/**
 * Finds evidence of a second transmitter using an access point's address (the usual way to
 * build an evil twin that existing clients roam to). Pure Kotlin, unit tested in
 * `BeaconInconsistencyDetectorTest`.
 *
 * A conflict is only reported when both values keep being heard: value A in a window, value B
 * in a window, and A again in a later one (and likewise B). What that leaves out on purpose:
 *  - a rename, a security change or a channel switch: the old value is never heard again;
 *  - multi-SSID access points: each network has its own BSSID, so there is no conflict;
 *  - hidden beacons next to probe responses carrying the name: an empty name is not a name;
 *  - WPA2 against WPA3 and other finer security differences: a frame cut short by the snap
 *    length loses exactly those elements, so only open against encrypted is compared.
 *
 * It does not need every beacon: one sighting of each value per window is enough, so a
 * source that thins beacons to one per second and BSSID loses nothing.
 *
 * Known false positive: a repeater configured to clone its upstream access point's address
 * on another channel is two transmitters with one address, which is what this reports.
 */
class BeaconInconsistencyDetector(
    private val windowMs: Long = DetectionConstants.Wifi.BEACON_CONFLICT_WINDOW_MS
) {
    companion object {
        const val MAX_TRACKED_APS = 512
        /** Distinct names / (name, channel) pairs remembered per access point. */
        const val MAX_VALUES_PER_AP = 8
    }

    /** First and last window a value was heard in. */
    private class Span(val first: Long, var last: Long)

    private class Entry {
        val names = LinkedHashMap<String, Span>()
        val channels = LinkedHashMap<Pair<String, Int>, Span>()
        var open: Span? = null
        var protectedSpan: Span? = null
        var signal: Int? = null
    }

    private val history = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) =
            size > MAX_TRACKED_APS
    }

    /**
     * Feeds the claims of one window; returns the conflicts that hold now.
     *
     * @param skipSsidConflict addresses already reported as karma responders in this pass: a
     *   responder answering for many names is one finding, not also a name conflict
     */
    fun onWindow(
        claims: List<MonitorApClaims>, nowMs: Long, skipSsidConflict: Set<String> = emptySet()
    ): List<BeaconInconsistency> {
        for (claim in claims) {
            val entry = history.getOrPut(claim.bssid) { Entry() }
            entry.signal = claim.signalDbm ?: entry.signal
            for (name in claim.beaconSsids + claim.probeResponseSsids) touch(entry.names, name, nowMs)
            for ((name, channels) in claim.channelsBySsid) {
                for (channel in channels) touch(entry.channels, name to channel, nowMs)
            }
            if (claim.openSeen) entry.open = touched(entry.open, nowMs)
            if (claim.protectedSeen) entry.protectedSpan = touched(entry.protectedSpan, nowMs)
        }

        val found = ArrayList<BeaconInconsistency>()
        val entries = history.entries.iterator()
        while (entries.hasNext()) {
            val (bssid, entry) = entries.next()
            entry.names.values.removeAll { expired(it, nowMs) }
            entry.channels.values.removeAll { expired(it, nowMs) }
            if (entry.open?.let { expired(it, nowMs) } == true) entry.open = null
            if (entry.protectedSpan?.let { expired(it, nowMs) } == true) entry.protectedSpan = null
            if (entry.names.isEmpty() && entry.channels.isEmpty() && entry.open == null && entry.protectedSpan == null) {
                entries.remove()
                continue
            }
            val anyName = entry.names.keys.firstOrNull()

            val open = entry.open
            val protectedSpan = entry.protectedSpan
            if (open != null && protectedSpan != null && overlap(open, protectedSpan)) {
                found.add(BeaconInconsistency(BeaconInconsistency.Kind.SECURITY, bssid, anyName, signalDbm = entry.signal))
            }
            if (bssid !in skipSsidConflict) {
                firstOverlap(entry.names)?.let { (a, b) ->
                    found.add(BeaconInconsistency(BeaconInconsistency.Kind.SSID, bssid, a, otherSsid = b, signalDbm = entry.signal))
                }
            }
            // Same name on two channels; two names on two channels is the SSID conflict above
            val sameName = entry.channels.entries.groupBy({ it.key.first }, { it.key.second to it.value })
            for ((name, spans) in sameName) {
                val pair = firstOverlap(spans.toMap()) ?: continue
                found.add(
                    BeaconInconsistency(
                        BeaconInconsistency.Kind.CHANNEL, bssid, name,
                        channels = listOf(pair.first, pair.second).sorted(), signalDbm = entry.signal
                    )
                )
                break
            }
        }
        return found
    }

    fun clear() = history.clear()

    private fun <K> touch(map: LinkedHashMap<K, Span>, key: K, nowMs: Long) {
        val span = map[key]
        // Heard again after a gap longer than the window: a new sighting, not a continuation
        if (span != null && !expired(span, nowMs)) { span.last = nowMs; return }
        if (span != null) { map[key] = Span(nowMs, nowMs); return }
        // Full: the value heard longest ago makes room, so a stream of new values cannot grow it
        if (map.size >= MAX_VALUES_PER_AP) {
            val oldest = map.entries.minByOrNull { it.value.last } ?: return
            map.remove(oldest.key)
        }
        map[key] = Span(nowMs, nowMs)
    }

    private fun touched(span: Span?, nowMs: Long): Span =
        span?.takeIf { !expired(it, nowMs) }?.also { it.last = nowMs } ?: Span(nowMs, nowMs)

    private fun expired(span: Span, nowMs: Long) = nowMs - span.last > windowMs

    /**
     * Each value was heard in a window after the one the other first appeared in. A change
     * from A to B inside one window gives A.last == B.first, which is not an overlap.
     */
    private fun overlap(a: Span, b: Span): Boolean = a.first < b.last && b.first < a.last

    private fun <K> firstOverlap(spans: Map<K, Span>): Pair<K, K>? {
        val entries = spans.entries.toList()
        for (i in entries.indices) for (j in i + 1 until entries.size) {
            if (overlap(entries[i].value, entries[j].value)) return entries[i].key to entries[j].key
        }
        return null
    }
}
