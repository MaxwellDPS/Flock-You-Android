package com.flockyou.scanner.monitor

import com.flockyou.detection.config.DetectionConstants

/** One access point address answering probe requests for several different network names. */
data class KarmaResponder(
    val bssid: String,
    /** Names it answered for inside the window, oldest first (at most [KarmaResponderDetector.MAX_SSIDS_PER_AP]). */
    val ssids: List<String>,
    val signalDbm: Int?,
    /** [DetectionConstants.Wifi.KARMA_HIGH_SSIDS] names or more. */
    val high: Boolean
)

/**
 * Finds a karma / rogue responder: a device that answers probe requests for whatever network
 * a phone asks for (WiFi Pineapple "PineAP", hostapd-mana and similar), so the phone joins it
 * believing it is a network it knows. Pure Kotlin, unit tested in `KarmaResponderDetectorTest`.
 *
 * Only probe responses are counted. Names in beacons are a different matter (an access point
 * renamed, or [BeaconInconsistencyDetector]), and a hidden network answering with its one
 * real name is ordinary. Thresholds and their reasoning: [DetectionConstants.Wifi].
 */
class KarmaResponderDetector(
    private val windowMs: Long = DetectionConstants.Wifi.KARMA_WINDOW_MS,
    private val minSsids: Int = DetectionConstants.Wifi.KARMA_MIN_SSIDS,
    private val highSsids: Int = DetectionConstants.Wifi.KARMA_HIGH_SSIDS
) {
    companion object {
        const val MAX_TRACKED_APS = 256
        const val MAX_SSIDS_PER_AP = 32
    }

    private class Entry {
        /** Name -> when it was last heard. */
        val ssids = LinkedHashMap<String, Long>()
        var signal: Int? = null
    }

    /** Access order, oldest dropped: forged addresses push each other out, not the table up. */
    private val history = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) =
            size > MAX_TRACKED_APS
    }

    /** Feeds the claims of one window; returns the responders that are over the floor now. */
    fun onWindow(claims: List<MonitorApClaims>, nowMs: Long): List<KarmaResponder> {
        for (claim in claims) {
            if (claim.probeResponseSsids.isEmpty()) continue
            val entry = history.getOrPut(claim.bssid) { Entry() }
            for (ssid in claim.probeResponseSsids) {
                if (ssid !in entry.ssids && entry.ssids.size >= MAX_SSIDS_PER_AP) continue
                entry.ssids[ssid] = nowMs
            }
            entry.signal = claim.signalDbm ?: entry.signal
        }
        val found = ArrayList<KarmaResponder>()
        val entries = history.entries.iterator()
        while (entries.hasNext()) {
            val (bssid, entry) = entries.next()
            entry.ssids.values.removeAll { nowMs - it > windowMs }
            if (entry.ssids.isEmpty()) { entries.remove(); continue }
            if (entry.ssids.size < minSsids) continue
            found.add(KarmaResponder(bssid, entry.ssids.keys.toList(), entry.signal, entry.ssids.size >= highSsids))
        }
        return found
    }

    fun clear() = history.clear()
}
