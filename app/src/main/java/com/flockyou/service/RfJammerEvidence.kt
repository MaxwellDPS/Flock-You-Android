package com.flockyou.service

/**
 * Jammer evidence from individual networks, for [RfSignalAnalyzer]. Free of Android types so
 * it can be unit tested.
 *
 * Why not the average RSSI: a jammer raises the noise floor, so the weak networks vanish
 * first and the strong ones are what is left. The average RSSI of the survivors therefore
 * goes UP under jamming, and a check that wanted it to fall by 25 dB could never fire.
 *
 * What does distinguish jamming from walking or driving away: when the user moves out of
 * range a network fades before it is lost, so its last reading is weak. A jammer also knocks
 * out networks that were strong and steady right up to the scan in which they vanished.
 * [update] counts those "abruptly lost strong" networks.
 */
class StrongBssidTracker(
    /** A network at or above this RSSI at its last sighting counts as strong. */
    private val strongRssi: Int = DEFAULT_STRONG_RSSI,
    /** Consecutive scans a network must have been seen in to count as stable. */
    private val minStreak: Int = DEFAULT_MIN_STREAK,
    /**
     * Scans a lost network stays counted, so the evidence lasts through the consecutive
     * readings the jammer check needs; it is also how long an absent network is remembered.
     */
    private val memoryScans: Int = DEFAULT_MEMORY_SCANS,
    /** Hard cap on remembered networks. */
    private val maxTracked: Int = DEFAULT_MAX_TRACKED
) {
    data class Evidence(
        /** Strong, stable networks that vanished abruptly within the memory window. */
        val lostStrong: Int,
        /** Strong, stable networks still present in this scan. */
        val strongPresent: Int
    ) {
        val strongTotal: Int get() = lostStrong + strongPresent
    }

    private class Entry(var lastSeenScan: Long, var streak: Int, var lastRssi: Int)

    private val entries = HashMap<String, Entry>()
    private var scanIndex = 0L

    /** Record one scan (BSSID -> RSSI) and return the evidence for it. */
    fun update(scan: Map<String, Int>): Evidence {
        scanIndex++
        for ((bssid, rssi) in scan) {
            val e = entries[bssid]
            if (e == null) {
                entries[bssid] = Entry(scanIndex, 1, rssi)
            } else {
                e.streak = if (e.lastSeenScan == scanIndex - 1) e.streak + 1 else 1
                e.lastSeenScan = scanIndex
                e.lastRssi = rssi
            }
        }

        var lost = 0
        var present = 0
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (_, e) = iterator.next()
            val absentFor = scanIndex - e.lastSeenScan
            if (absentFor > memoryScans) {
                iterator.remove()
                continue
            }
            if (e.streak < minStreak || e.lastRssi < strongRssi) continue
            if (absentFor == 0L) present++ else lost++
        }

        if (entries.size > maxTracked) {
            entries.entries
                .sortedBy { it.value.lastSeenScan }
                .take(entries.size - maxTracked)
                .map { it.key }
                .forEach { entries.remove(it) }
        }
        return Evidence(lost, present)
    }

    fun clear() {
        entries.clear()
        scanIndex = 0L
    }

    companion object {
        const val DEFAULT_STRONG_RSSI = -70
        const val DEFAULT_MIN_STREAK = 3
        const val DEFAULT_MEMORY_SCANS = 8
        const val DEFAULT_MAX_TRACKED = 1000

        /** Minimum abruptly lost strong networks for the per-network jammer evidence. */
        const val MIN_LOST_STRONG = 2

        /**
         * True when the scan shows networks knocked out rather than faded: at least
         * [MIN_LOST_STRONG] strong, stable networks vanished abruptly, and they are at least a
         * third of the strong, stable set (a jammer may leave the very strongest standing).
         */
        fun indicatesJamming(evidence: Evidence): Boolean =
            evidence.lostStrong >= MIN_LOST_STRONG &&
                evidence.lostStrong * 3 >= evidence.strongTotal
    }
}
