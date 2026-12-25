package com.flockyou.service

/**
 * The "WiFi environment change" (RF_INTERFERENCE) comparison of [RfSignalAnalyzer]. Pure, for tests.
 *
 * It used to compare the average RSSI of whatever networks each scan happened to contain. From
 * a moving car the sets have nothing in common: on rural stretches of a 2026-12-20 drive one
 * network was left (most likely the car's own hotspot) and its RSSI alone became the "average",
 * -76 -> -46 dBm, seven LOW reports with "Networks visible: 1". Now only networks heard both
 * in the older and in the recent scans are compared, and at least [MIN_SHARED_NETWORKS] of them.
 *
 * Detection-lowering change, justification: a change of the set of networks is the user
 * moving, not interference. Interference that weakens the networks around a phone weakens the
 * ones it keeps hearing, which this still measures; a jammer that removes networks is the
 * jammer check's job (checkForJammer, unchanged).
 *
 * Two more ordinary causes are excluded ([looksLikeInterference]). A rise was reported like a
 * loss, so arriving home, where the same networks get 20 dB stronger, was a "change in the RF
 * environment"; interference does not make access points louder. And a loss on a phone being
 * carried away is distance. What still catches the real case: networks getting weaker around a
 * phone that stays put, and the jammer check. Remaining gap: interference that begins while the
 * user is walking is reported once the phone has been at rest for the compared scans.
 */
object EnvironmentChangeRule {
    /** Networks that must be in both the older and the recent scans for a comparison. */
    const val MIN_SHARED_NETWORKS = 5

    /**
     * Mean RSSI change (dB, recent minus older) over the networks present in both [older] and
     * [recent] (each a list of scans, BSSID -> RSSI, averaged per network); null when fewer
     * than [MIN_SHARED_NETWORKS] networks are shared.
     */
    fun sharedSignalDelta(older: List<Map<String, Int>>, recent: List<Map<String, Int>>): Double? {
        val olderAverage = averagePerNetwork(older)
        val recentAverage = averagePerNetwork(recent)
        val shared = olderAverage.keys.intersect(recentAverage.keys)
        if (shared.size < MIN_SHARED_NETWORKS) return null
        return shared.map { recentAverage.getValue(it) - olderAverage.getValue(it) }.average()
    }

    /** The networks heard throughout ([sharedSignalDelta]) weakened, and not because the phone [moved]. */
    fun looksLikeInterference(sharedDeltaDb: Double, moved: Boolean): Boolean =
        !moved && sharedDeltaDb < -RfSignalAnalyzer.SIGNAL_INTERFERENCE_THRESHOLD_DBM

    private fun averagePerNetwork(scans: List<Map<String, Int>>): Map<String, Double> {
        val sums = HashMap<String, Pair<Double, Int>>()
        for (scan in scans) {
            for ((bssid, rssi) in scan) {
                val (sum, n) = sums[bssid] ?: (0.0 to 0)
                sums[bssid] = (sum + rssi) to (n + 1)
            }
        }
        return sums.mapValues { (_, v) -> v.first / v.second }
    }
}

/**
 * Row key of the hidden-network finding (RF_UNUSUAL_ACTIVITY), and with another [prefix] of the
 * environment-change and camera-cluster findings: one stored row per place, so a
 * later report at the same place re-sights that row (seen count, last seen; a higher level
 * raises it, RfAnomalyRows.kt) instead of storing a new one. Without a position, reports
 * within [noPlaceGapMs] of each other share one row.
 *
 * The keys are random and kept in memory only: a key derived from the place would put the
 * position into the stored address field, where the privacy settings that strip coordinates
 * do not reach.
 *
 * Detection-lowering change, justification: only rows are merged. A dense hotel or apartment
 * block was stored as a new MEDIUM row every 3 minutes for 3 hours (62 rows, 2026-12-20). The
 * finding is still made and stored at every new place, and a more severe report at a place
 * raises its row and alerts.
 */
internal class HiddenNetworkRows(
    private val noPlaceGapMs: Long = NO_PLACE_GAP_MS,
    private val maxPlaces: Int = MAX_PLACES,
    private val prefix: String = ROW_PREFIX
) {
    private val keysByPlace = LinkedHashMap<String, String>(16, 0.75f, true)
    private var noPlaceKey: String? = null
    private var noPlaceLastMs = 0L

    @Synchronized
    fun rowKey(latitude: Double?, longitude: Double?, nowMs: Long): String {
        val place = NeighbourhoodRules.placeKey(latitude, longitude)
        if (place != null) {
            val key = keysByPlace.getOrPut(place) { newKey() }
            while (keysByPlace.size > maxPlaces) {
                val eldest = keysByPlace.keys.firstOrNull() ?: break
                keysByPlace.remove(eldest)
            }
            return key
        }
        val current = noPlaceKey
        val key = if (current != null && nowMs - noPlaceLastMs in 0..noPlaceGapMs) current else newKey()
        noPlaceKey = key
        noPlaceLastMs = nowMs
        return key
    }

    @Synchronized
    fun clear() {
        keysByPlace.clear()
        noPlaceKey = null
        noPlaceLastMs = 0L
    }

    private fun newKey() = prefix + java.util.UUID.randomUUID()

    companion object {
        const val ROW_PREFIX = "rf_hidden_networks_"
        const val NO_PLACE_GAP_MS = 30 * 60_000L
        const val MAX_PLACES = 200
    }
}
