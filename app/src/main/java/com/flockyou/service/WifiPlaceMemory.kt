package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.NetworkSighting

/**
 * Where each access point has been heard, as a short list of places per BSSID.
 *
 * The following detection of [RogueWifiMonitor] keeps every sighting of the last hour in
 * memory. That cannot show "the same network at home on Monday and at work on Tuesday", and a
 * process restart loses everything. This class keeps the long-lived part: one entry per place
 * (the phone's position when the access point was heard there), with first seen, last seen
 * and a count. It is small enough to be stored ([WifiPlacePersistence], table
 * `wifi_place_sightings`) and is turned back into sightings for [WifiFollowingScorer].
 *
 * A fixed access point is heard at one place. Only something that travels is heard at places
 * more than [PLACE_RADIUS_M] apart, so nearly every BSSID holds a single entry.
 *
 * Pure (no Android, no database) and synchronized: the scan thread, the persistence
 * coroutine and the purge paths all use it.
 */
internal class WifiPlaceMemory(
    private val maxBssids: Int = MAX_BSSIDS,
    private val maxPlacesPerBssid: Int = MAX_PLACES_PER_BSSID
) {

    companion object {
        /**
         * Sightings within this distance of a stored place belong to it. Larger than the
         * range a phone hears a normal access point over, so a fixed network stays one place
         * while the user walks around it.
         */
        const val PLACE_RADIUS_M = 150.0

        const val MAX_BSSIDS = 6_000
        const val MAX_PLACES_PER_BSSID = 40

        /** A stored place is rewritten at most this often while the network stays in range. */
        const val TOUCH_INTERVAL_MS = 5 * 60_000L

        /**
         * Position uncertainty of an observation: the fix's reported accuracy plus the stale-fix
         * drift ([WifiFollowingScorer.staleDriftMeters]). Null when neither is known (an exact
         * fix as far as anyone can tell, as everywhere else in the app).
         */
        fun uncertaintyOf(accuracyM: Float?, staleDriftM: Float): Float? =
            if (accuracyM == null && staleDriftM <= 0f) null else (accuracyM ?: 0f) + staleDriftM
    }

    /** One access point heard by the phone at one position. */
    data class Observation(
        val bssid: String,
        val latitude: Double,
        val longitude: Double,
        val rssi: Int,
        val timestamp: Long,
        /** Position uncertainty in metres ([uncertaintyOf]); null when none was reported. */
        val accuracyM: Float? = null
    )

    /** A place as stored: what [WifiPlacePersistence] reads and writes. */
    data class StoredPlace(
        val rowId: Long,
        val bssid: String,
        val latitude: Double,
        val longitude: Double,
        val firstSeen: Long,
        val lastSeen: Long,
        val sightingCount: Int,
        val lastRssi: Int,
        /** Best position uncertainty, metres (0 = exact / not reported); null = unknown (stored before schema 18). */
        val accuracyM: Float? = null
    )

    class Place internal constructor(
        val bssid: String,
        val latitude: Double,
        val longitude: Double,
        var firstSeen: Long,
        var lastSeen: Long,
        var sightingCount: Int,
        var lastRssi: Int,
        /** Row id in the store; null while not stored. */
        var rowId: Long?,
        /** [lastSeen] as last written to the store. */
        var storedLastSeen: Long?,
        /**
         * False once the place was observed while nothing may be stored (memory-only mode,
         * location storage off). Such a place is never written, also not after the mode
         * changes back.
         */
        var mayStore: Boolean,
        /** Best (smallest) position uncertainty of the sightings here, metres; null = exact / not reported. */
        var bestAccuracyM: Float? = null,
        /**
         * The place was loaded from a store row without accuracy (written before schema 18,
         * when the table had no such column), and no live sighting has joined it since. Such a place
         * counts as evidence only with two or more sightings ([WifiFollowingScorer.isTrustedPlace]).
         */
        var accuracyUnknown: Boolean = false
    )

    /** A place to write, with its values as they were when [pendingWrites] ran. */
    class Write(val place: Place, val row: StoredPlace)

    /** What has to be written: new places, and stored places seen again since the last write. */
    class PendingWrites(val inserts: List<Write>, val updates: List<Write>) {
        val isEmpty: Boolean get() = inserts.isEmpty() && updates.isEmpty()
    }

    private val places = HashMap<String, MutableList<Place>>()

    /** BSSIDs whose stored places have been read into [places]. */
    private val hydrated = HashSet<String>()

    /** Of [bssids], those whose stored places have not been loaded yet. */
    @Synchronized
    fun unhydrated(bssids: Collection<String>): List<String> = bssids.filter { it !in hydrated }.distinct()

    /**
     * Take the stored places of [bssids] into memory. Every BSSID asked for is marked loaded,
     * also the ones with no stored place. A stored place next to one already in memory (seen
     * before the load finished) is merged into it.
     */
    @Synchronized
    fun hydrate(bssids: Collection<String>, stored: List<StoredPlace>) {
        for (row in stored) {
            val list = places.getOrPut(row.bssid) { mutableListOf() }
            val near = list.firstOrNull { it.rowId == row.rowId }
                ?: list.firstOrNull { it.rowId == null && distance(it, row.latitude, row.longitude) <= PLACE_RADIUS_M }
            if (near == null) {
                list.add(
                    Place(
                        bssid = row.bssid, latitude = row.latitude, longitude = row.longitude,
                        firstSeen = row.firstSeen, lastSeen = row.lastSeen,
                        sightingCount = row.sightingCount, lastRssi = row.lastRssi,
                        rowId = row.rowId, storedLastSeen = row.lastSeen, mayStore = true,
                        bestAccuracyM = row.accuracyM,
                        accuracyUnknown = row.accuracyM == null
                    )
                )
            } else if (near.mayStore) {
                near.rowId = row.rowId
                near.storedLastSeen = row.lastSeen
                near.firstSeen = minOf(near.firstSeen, row.firstSeen)
                if (row.lastSeen > near.lastSeen) {
                    near.lastSeen = row.lastSeen
                    near.lastRssi = row.lastRssi
                }
                near.sightingCount += row.sightingCount
            }
        }
        hydrated.addAll(bssids)
    }

    /**
     * Record one sighting.
     *
     * @param mayStore whether the place may be written to the store (see [Place.mayStore])
     */
    @Synchronized
    fun observe(observation: Observation, mayStore: Boolean) {
        val list = places.getOrPut(observation.bssid) { mutableListOf() }
        val place = list.firstOrNull { distance(it, observation.latitude, observation.longitude) <= PLACE_RADIUS_M }
        if (place != null) {
            if (!mayStore) place.mayStore = false
            if (observation.timestamp >= place.lastSeen) {
                place.lastSeen = observation.timestamp
                place.lastRssi = observation.rssi
            }
            place.firstSeen = minOf(place.firstSeen, observation.timestamp)
            place.sightingCount++
            val accuracy = observation.accuracyM ?: 0f
            place.bestAccuracyM = if (place.accuracyUnknown) accuracy else minOf(place.bestAccuracyM ?: 0f, accuracy)
            place.accuracyUnknown = false
            return
        }
        if (list.size >= maxPlacesPerBssid) {
            // Something heard at this many places is moving for certain; the oldest place
            // adds the least. Its stored row, if any, ages out with the retention period.
            list.minByOrNull { it.lastSeen }?.let { list.remove(it) }
        }
        list.add(
            Place(
                bssid = observation.bssid, latitude = observation.latitude, longitude = observation.longitude,
                firstSeen = observation.timestamp, lastSeen = observation.timestamp,
                sightingCount = 1, lastRssi = observation.rssi,
                rowId = null, storedLastSeen = null, mayStore = mayStore,
                bestAccuracyM = observation.accuracyM
            )
        )
        if (places.size > maxBssids) evictOldest()
    }

    private fun evictOldest() {
        val excess = places.size - maxBssids
        if (excess <= 0) return
        val oldest = places.entries
            .sortedBy { entry -> entry.value.maxOfOrNull { it.lastSeen } ?: 0L }
            .take(excess + maxBssids / 20)
            .map { it.key }
        for (bssid in oldest) {
            places.remove(bssid)
            // Its stored places are read again when the access point is next heard
            hydrated.remove(bssid)
        }
    }

    /**
     * Places that need writing now. Only for access points whose stored places have been
     * loaded ([hydrate]): otherwise a place that is already stored would be stored twice.
     */
    @Synchronized
    fun pendingWrites(): PendingWrites {
        val inserts = ArrayList<Write>()
        val updates = ArrayList<Write>()
        for ((bssid, list) in places) {
            if (bssid !in hydrated) continue
            for (place in list) {
                if (!place.mayStore) continue
                val stored = place.storedLastSeen
                val rowId = place.rowId
                if (rowId == null) {
                    inserts.add(Write(place, place.toStored(0L)))
                } else if (stored == null || place.lastSeen - stored >= TOUCH_INTERVAL_MS) {
                    updates.add(Write(place, place.toStored(rowId)))
                }
            }
        }
        return PendingWrites(inserts, updates)
    }

    private fun Place.toStored(rowId: Long) = StoredPlace(
        rowId = rowId, bssid = bssid, latitude = latitude, longitude = longitude,
        firstSeen = firstSeen, lastSeen = lastSeen, sightingCount = sightingCount, lastRssi = lastRssi,
        // Unknown stays unknown (null); a known accuracy is stored, "not reported" as 0
        accuracyM = if (accuracyUnknown) null else (bestAccuracyM ?: 0f)
    )

    /** [place] is stored as row [rowId] with its current last-seen time. */
    @Synchronized
    fun markStored(place: Place, rowId: Long, storedLastSeen: Long) {
        place.rowId = rowId
        place.storedLastSeen = storedLastSeen
    }

    /**
     * The row of [place] is gone from the store: the history was cleared, or retention removed
     * it, in the other process. What the deleted row held is forgotten here too; the place
     * starts again from its latest sighting.
     */
    @Synchronized
    fun markRowMissing(place: Place) {
        place.rowId = null
        place.storedLastSeen = null
        place.firstSeen = place.lastSeen
        place.sightingCount = 1
    }

    /** Number of places [bssid] has been heard at. */
    @Synchronized
    fun placeCount(bssid: String): Int = places[bssid]?.size ?: 0

    /**
     * When [bssid] was first heard within [PLACE_RADIUS_M] of the given position, over every
     * remembered visit (stored places included once loaded); null when never heard there.
     * The evil-twin check uses it as arrival-order evidence across visits.
     */
    @Synchronized
    fun firstSeenNear(bssid: String, latitude: Double, longitude: Double): Long? =
        places[bssid]
            ?.filter { distance(it, latitude, longitude) <= PLACE_RADIUS_M }
            ?.minOfOrNull { it.firstSeen }

    /** Positions of the places of [bssid]. */
    @Synchronized
    fun positions(bssid: String): List<Pair<Double, Double>> =
        places[bssid]?.map { it.latitude to it.longitude }.orEmpty()

    /** The places of [bssid] with the time span it was heard at each (vehicle mobility evidence). */
    @Synchronized
    fun visits(bssid: String): List<VehicleWifiRules.PlaceVisit> =
        places[bssid]?.map { VehicleWifiRules.PlaceVisit(it.latitude, it.longitude, it.firstSeen, it.lastSeen) }.orEmpty()

    /**
     * The places of [bssid] as sightings older than [before], oldest first: the first and the
     * last sighting at each place. Sightings from [before] on are held in full by the caller
     * (the monitor's one-hour list), so they are left out here and nothing is counted twice.
     */
    @Synchronized
    fun sightingsBefore(bssid: String, before: Long): List<NetworkSighting> {
        val list = places[bssid] ?: return emptyList()
        val out = ArrayList<NetworkSighting>()
        for (place in list) {
            if (place.firstSeen < before) out.add(place.toSighting(place.firstSeen))
            if (place.lastSeen < before && place.lastSeen > place.firstSeen) out.add(place.toSighting(place.lastSeen))
        }
        out.sortBy { it.timestamp }
        return out
    }

    private fun Place.toSighting(time: Long) = NetworkSighting(
        timestamp = time,
        latitude = latitude,
        longitude = longitude,
        rssi = lastRssi,
        userLatitude = latitude,
        userLongitude = longitude,
        accuracyM = bestAccuracyM,
        supportCount = sightingCount,
        accuracyUnknown = accuracyUnknown
    )

    /** Forget places last seen before [cutoff] (retention). */
    @Synchronized
    fun prune(cutoff: Long) {
        val iterator = places.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.removeAll { it.lastSeen < cutoff }
            if (entry.value.isEmpty()) {
                iterator.remove()
                hydrated.remove(entry.key)
            }
        }
    }

    @Synchronized
    fun clear() {
        places.clear()
        hydrated.clear()
    }

    @Synchronized
    fun bssidCount(): Int = places.size

    private fun distance(place: Place, latitude: Double, longitude: Double): Double =
        WifiFollowingScorer.haversineDistanceMeters(place.latitude, place.longitude, latitude, longitude)
}
