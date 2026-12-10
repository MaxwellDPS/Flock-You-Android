package com.flockyou.detection.tpms

import com.flockyou.data.model.ThreatLevel

/**
 * TPMS (tyre pressure monitoring system) vehicle-tail detection: shared models.
 *
 * Each direct-TPMS wheel sensor broadcasts a fixed 28-32 bit ID at 315 / 433 MHz. The ID is
 * not encrypted and never changes, so the same foreign ID turning up at several places along
 * the user's route means the same vehicle was near the user at each of them.
 *
 * Everything in this package except [TpmsMonitor] and [TpmsStateStore] is plain Kotlin and
 * unit tested.
 */

/** One received TPMS frame. */
data class TpmsSighting(
    /** Sensor ID as 8 upper-case hex digits. */
    val sensorId: String,
    /** Name of the Flipper decoder that produced the frame. */
    val protocol: String,
    val pressureKpa: Double?,
    val temperatureC: Double?,
    val frequencyHz: Long,
    val rssi: Int,
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?
)

/** A distinct place at which a sensor was heard. */
data class TpmsPlace(
    val latitude: Double,
    val longitude: Double,
    val firstSeen: Long,
    val lastSeen: Long,
    val sightings: Int
)

/** Everything kept about one sensor ID (aggregated: individual frames are not stored). */
data class TpmsSensorRecord(
    val sensorId: String,
    val protocol: String,
    val frequencyHz: Long,
    val firstSeen: Long,
    val lastSeen: Long,
    val sightingCount: Int,
    val lastRssi: Int,
    val lastPressureKpa: Double?,
    val lastTemperatureC: Double?,
    /** Distinct places, see [TpmsConfig.placeRadiusMeters] / [TpmsConfig.minPlaceGapMs]. */
    val places: List<TpmsPlace>,
    /** Start time of each separate encounter, see [TpmsConfig.episodeGapMs]. */
    val episodeStarts: List<Long>,
    /** UTC epoch days on which the sensor was heard. */
    val days: List<Long>
)

enum class TpmsOwnership {
    /** Not known to belong to the user. */
    FOREIGN,
    /** Heard at a trip start and not yet settled: possibly one of the user's own sensors. */
    CANDIDATE,
    /** Learned automatically as the user's own vehicle. */
    OWN_LEARNED,
    /** Marked "mine" by the user. */
    OWN_MANUAL
}

/** Tunables. Distances in metres, times in milliseconds. */
data class TpmsConfig(
    /**
     * Two sightings closer than this are the same place. Larger than the 100 m used for
     * WiFi/BLE following because vehicles in the same traffic flow stay together for
     * hundreds of metres without any intent.
     */
    val placeRadiusMeters: Double = 500.0,
    /** A new place only counts this long after the previous new place (as BLE following: 5 min). */
    val minPlaceGapMs: Long = 5 * 60_000L,
    /** Silence that separates two encounters with the same sensor. */
    val episodeGapMs: Long = 30 * 60_000L,
    /** Distinct places that make a single encounter "following" (as BLE / WiFi following: 3). */
    val minLocationsForFollowing: Int = 3,
    /** Evidence older than this is forgotten. */
    val retentionMs: Long = 14L * 24 * 60 * 60_000L,
    val maxSensors: Int = 1000,
    val maxPlacesPerSensor: Int = 40,

    // ---- own-vehicle baseline ----
    /** Movement from the parked position that starts a trip. */
    val tripMoveMeters: Double = 200.0,
    /** No movement for this long ends the trip. */
    val tripEndStationaryMs: Long = 10 * 60_000L,
    /** A sensor heard this long after (or [preTripWindowMs] before) a trip start counts as "at trip start". */
    val tripStartWindowMs: Long = 10 * 60_000L,
    val preTripWindowMs: Long = 3 * 60_000L,
    /** Trip starts at which a sensor must be heard before it is learned as the user's own. */
    val minTripStartHits: Int = 3,
    /** ...and those trips must have started at this many different places. */
    val minStartPlaces: Int = 2,
    val startPlaceRadiusMeters: Double = 300.0,
    /** At most this many sensors are learned automatically (four wheels and a spare). */
    val maxAutoLearned: Int = 5,
    /** With this many own sensors known the baseline is complete and candidates get no benefit of the doubt. */
    val baselineCompleteCount: Int = 4,
    /**
     * A sensor heard at a trip start is held at LOW ("probably yours") only during the first
     * trips, while the user's own sensors are still unknown. After that a sensor that sets
     * off with the user is scored like any other, so a tail waiting at the door is not
     * played down indefinitely.
     */
    val candidateGraceTrips: Int = 5,
    /**
     * Sensors are learned automatically only during this many first trips. Later, a vehicle
     * that keeps turning up where the user sets off is reported, never adopted.
     */
    val autoLearnTrips: Int = 30
)

/** Result of [TpmsFollowingScorer.assess]. */
data class TpmsFollowingAssessment(
    val distinctLocations: Int,
    val episodes: Int,
    val days: Int,
    val sightings: Int,
    /** Length of the most recent encounter. */
    val currentEpisodeMs: Long,
    val score: Int,
    val isFollowing: Boolean,
    val threatLevel: ThreatLevel,
    /** True when the level was held at LOW because the sensor may be the user's own. */
    val ownVehicleCandidate: Boolean,
    val reasons: List<String>
)

/** What the engine concluded from one sighting. */
sealed class TpmsEvent {
    /** The sensor is following: raise or update its detection. */
    data class Following(val record: TpmsSensorRecord, val assessment: TpmsFollowingAssessment) : TpmsEvent()

    /** First sighting of a foreign sensor: counts towards the passing-vehicles aggregate. */
    data class Passing(val record: TpmsSensorRecord) : TpmsEvent()

    /** These sensors now meet the own-vehicle criteria; the caller stores them. */
    data class Learned(val sensorIds: Set<String>) : TpmsEvent()
}

/** Row for the sensor list in the UI. */
data class TpmsSensorView(
    val record: TpmsSensorRecord,
    val ownership: TpmsOwnership,
    val assessment: TpmsFollowingAssessment
)

internal object TpmsGeo {
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }
}
