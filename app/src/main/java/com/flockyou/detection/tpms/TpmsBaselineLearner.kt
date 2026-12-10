package com.flockyou.detection.tpms

/** Where a trip began. */
data class TpmsLatLon(val latitude: Double, val longitude: Double)

/** Per-sensor baseline evidence. */
data class TpmsBaselineStats(
    /** Number of trips at whose start the sensor was heard. */
    val tripStartHits: Int,
    /** Index of the last trip that counted, so one trip counts once. */
    val lastHitTrip: Int,
    /** Distinct places those trips started from. */
    val startPlaces: List<TpmsLatLon>
)

/** Persisted part of [TpmsBaselineLearner]. */
data class TpmsBaselineState(
    val tripCount: Int = 0,
    val stats: Map<String, TpmsBaselineStats> = emptyMap()
)

/**
 * Learns which tyre sensors belong to the vehicle the user drives.
 *
 * The user's own sensors start transmitting as soon as the wheels turn, so they are the IDs
 * heard when a trip starts, trip after trip, wherever the trip starts from. A sensor is
 * proposed as "own" once it has been heard at the start of [TpmsConfig.minTripStartHits]
 * trips that began at [TpmsConfig.minStartPlaces] or more different places. The second
 * condition keeps a neighbour's car, heard only when leaving home, out of the baseline.
 *
 * A trip starts when the position moves [TpmsConfig.tripMoveMeters] away from where it was
 * resting, and ends after [TpmsConfig.tripEndStationaryMs] without such movement.
 *
 * Limits, by design visible to the user rather than hidden:
 *  - a sensor heard at trip starts is not proof of ownership. A vehicle that waits wherever
 *    the user sets off would look the same. So at most [TpmsConfig.maxAutoLearned] sensors
 *    are learned, only during the first [TpmsConfig.autoLearnTrips] trips ([TpmsEngine]
 *    enforces both), every learned sensor is written to history and listed in the UI where
 *    it can be rejected, and a rejected sensor is never proposed again;
 *  - with a frequency-hopping Flipper most frames are missed, so learning takes many trips.
 *    Marking sensors by hand is immediate.
 */
class TpmsBaselineLearner(private val config: TpmsConfig = TpmsConfig()) {

    private var tripCount = 0
    private var inTrip = false
    private var tripStartTime = 0L
    private var tripStartPlace: TpmsLatLon? = null

    private var anchor: TpmsLatLon? = null
    private var lastMoveTime = 0L

    /** Sightings shortly before a trip start (sensor ID to time), credited when the trip begins. */
    private val recent = ArrayDeque<Pair<String, Long>>()
    private val stats = HashMap<String, TpmsBaselineStats>()

    val trips: Int get() = tripCount
    val isInTrip: Boolean get() = inTrip

    /** Feed every position fix (or the position of every sighting). */
    fun onLocation(timestamp: Long, latitude: Double, longitude: Double) {
        val resting = anchor
        if (resting == null) {
            anchor = TpmsLatLon(latitude, longitude)
            lastMoveTime = timestamp
            return
        }
        if (inTrip && timestamp - lastMoveTime >= config.tripEndStationaryMs) inTrip = false

        val moved = TpmsGeo.distanceMeters(resting.latitude, resting.longitude, latitude, longitude)
        if (moved >= config.tripMoveMeters) {
            if (!inTrip) startTrip(timestamp, resting)
            anchor = TpmsLatLon(latitude, longitude)
            lastMoveTime = timestamp
        }
    }

    private fun startTrip(timestamp: Long, from: TpmsLatLon) {
        tripCount++
        inTrip = true
        tripStartTime = timestamp
        tripStartPlace = from
        // Sensors heard just before the movement was noticed belong to this trip start
        recent.filter { timestamp - it.second <= config.preTripWindowMs }
            .map { it.first }.distinct().forEach { credit(it) }
        recent.clear()
    }

    /** Feed every sighting, after [onLocation] for the same moment. */
    fun onSighting(sensorId: String, timestamp: Long) {
        if (inTrip && timestamp - tripStartTime <= config.tripStartWindowMs) {
            credit(sensorId)
            return
        }
        if (!inTrip) {
            while (recent.isNotEmpty() && timestamp - recent.first().second > config.preTripWindowMs) {
                recent.removeFirst()
            }
            recent.addLast(sensorId to timestamp)
            while (recent.size > MAX_RECENT) recent.removeFirst()
        }
    }

    private fun credit(sensorId: String) {
        val current = stats[sensorId]
        if (current != null && current.lastHitTrip == tripCount) return

        val start = tripStartPlace
        val places = current?.startPlaces.orEmpty()
        val newPlaces = if (start != null && places.size < MAX_START_PLACES && places.none {
                TpmsGeo.distanceMeters(it.latitude, it.longitude, start.latitude, start.longitude) <
                    config.startPlaceRadiusMeters
            }) places + start else places

        stats[sensorId] = TpmsBaselineStats(
            tripStartHits = (current?.tripStartHits ?: 0) + 1,
            lastHitTrip = tripCount,
            startPlaces = newPlaces
        )
        if (stats.size > MAX_STATS) {
            // Drop the weakest, longest-idle entries
            stats.entries.sortedWith(compareBy({ it.value.tripStartHits }, { it.value.lastHitTrip }))
                .take(stats.size - MAX_STATS).forEach { stats.remove(it.key) }
        }
    }

    /** Heard at a trip start at least once: possibly one of the user's own sensors. */
    fun isCandidate(sensorId: String): Boolean = (stats[sensorId]?.tripStartHits ?: 0) >= 1

    fun statsFor(sensorId: String): TpmsBaselineStats? = stats[sensorId]

    /**
     * Sensors that now qualify as the user's own.
     *
     * @param known already own (manual or learned): never proposed again
     * @param rejected the user said "not mine": never proposed
     * @param slots how many more may be learned
     */
    fun proposals(known: Set<String>, rejected: Set<String>, slots: Int): Set<String> {
        if (slots <= 0) return emptySet()
        return stats.entries
            .filter { (id, s) ->
                id !in known && id !in rejected &&
                    s.tripStartHits >= config.minTripStartHits &&
                    s.startPlaces.size >= config.minStartPlaces
            }
            .sortedByDescending { it.value.tripStartHits }
            .take(slots)
            .map { it.key }
            .toSet()
    }

    fun forget(sensorId: String) {
        stats.remove(sensorId)
        recent.removeAll { it.first == sensorId }
    }

    fun clear() {
        tripCount = 0
        inTrip = false
        anchor = null
        tripStartPlace = null
        stats.clear()
        recent.clear()
    }

    fun exportState(): TpmsBaselineState = TpmsBaselineState(tripCount, HashMap(stats))

    /** Restores counters. The position is not restored: the first fix after a restart is a new resting point. */
    fun importState(state: TpmsBaselineState) {
        clear()
        tripCount = state.tripCount
        stats.putAll(state.stats)
    }

    private companion object {
        const val MAX_RECENT = 64
        const val MAX_STATS = 500
        const val MAX_START_PLACES = 5
    }
}
