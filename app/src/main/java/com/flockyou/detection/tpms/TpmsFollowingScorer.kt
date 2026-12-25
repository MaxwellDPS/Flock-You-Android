package com.flockyou.detection.tpms

import com.flockyou.data.model.ThreatLevel

/**
 * Aggregates sightings into per-sensor records and scores them for following.
 *
 * The style follows the existing following detectors (BLE tracker following, WiFi
 * [com.flockyou.service.WifiFollowingScorer]): count places that are distinct in distance
 * and time, report at three. Two things differ for vehicles:
 *
 *  - places must be 500 m apart, not 100 m: a car in the same lane stays within radio range
 *    for a long stretch without following anyone;
 *  - a re-encounter counts for more than a long single encounter. Sharing a motorway for
 *    twenty minutes is ordinary; the same car near the user again after half an hour apart,
 *    somewhere else, is what a tail looks like. Only that pattern reaches HIGH.
 */
object TpmsFollowingScorer {

    private const val DAY_MS = 24 * 60 * 60_000L
    private const val LONG_ENCOUNTER_MS = 20 * 60_000L

    /**
     * Calendar day of [timestamp] in the phone's time zone. It was the UTC day, which changes at
     * 16:00 in California: one drive across that moment read "Seen on 2 different days" (+10).
     */
    private fun dayOf(timestamp: Long): Long =
        Math.floorDiv(timestamp + java.util.TimeZone.getDefault().getOffset(timestamp), DAY_MS)

    /** Add [s] to [existing] (null for a sensor not seen before). */
    fun record(existing: TpmsSensorRecord?, s: TpmsSighting, config: TpmsConfig): TpmsSensorRecord {
        val cutoff = s.timestamp - config.retentionMs
        val day = dayOf(s.timestamp)

        if (existing == null) {
            return TpmsSensorRecord(
                sensorId = s.sensorId,
                protocol = s.protocol,
                frequencyHz = s.frequencyHz,
                firstSeen = s.timestamp,
                lastSeen = s.timestamp,
                sightingCount = 1,
                lastRssi = s.rssi,
                lastPressureKpa = s.pressureKpa,
                lastTemperatureC = s.temperatureC,
                places = updatePlaces(emptyList(), s, config),
                episodeStarts = listOf(s.timestamp),
                days = listOf(day)
            )
        }

        val newEpisode = s.timestamp - existing.lastSeen >= config.episodeGapMs
        val episodes = existing.episodeStarts.filter { it >= cutoff }
            .let { if (newEpisode || it.isEmpty()) it + s.timestamp else it }
            .takeLast(MAX_EPISODES)
        val days = (existing.days.filter { it >= dayOf(cutoff) } + day).distinct().takeLast(MAX_DAYS)

        return existing.copy(
            protocol = s.protocol,
            frequencyHz = s.frequencyHz,
            lastSeen = maxOf(existing.lastSeen, s.timestamp),
            sightingCount = existing.sightingCount + 1,
            lastRssi = s.rssi,
            lastPressureKpa = s.pressureKpa ?: existing.lastPressureKpa,
            lastTemperatureC = s.temperatureC ?: existing.lastTemperatureC,
            places = updatePlaces(existing.places.filter { it.lastSeen >= cutoff }, s, config),
            episodeStarts = episodes,
            days = days
        )
    }

    private fun updatePlaces(places: List<TpmsPlace>, s: TpmsSighting, config: TpmsConfig): List<TpmsPlace> {
        val lat = s.latitude ?: return places
        val lon = s.longitude ?: return places

        val index = places.indexOfFirst {
            TpmsGeo.distanceMeters(it.latitude, it.longitude, lat, lon) < config.placeRadiusMeters
        }
        if (index >= 0) {
            val p = places[index]
            return places.toMutableList().also {
                it[index] = p.copy(lastSeen = maxOf(p.lastSeen, s.timestamp), sightings = p.sightings + 1)
            }
        }
        // A new place only counts some time after the previous new one, so a burst of frames
        // while driving past does not turn into several "places"
        val lastNewPlace = places.maxOfOrNull { it.firstSeen }
        if (lastNewPlace != null && s.timestamp - lastNewPlace < config.minPlaceGapMs) return places

        return (places + TpmsPlace(lat, lon, s.timestamp, s.timestamp, 1)).takeLast(config.maxPlacesPerSensor)
    }

    /**
     * Score [record].
     *
     * @param ownVehicleCandidate the sensor was heard at trip starts while the own-vehicle
     *   baseline is still incomplete: it is reported, but held at LOW and worded as
     *   "probably your own vehicle" until the user decides or the baseline settles.
     */
    fun assess(
        record: TpmsSensorRecord,
        config: TpmsConfig = TpmsConfig(),
        ownVehicleCandidate: Boolean = false
    ): TpmsFollowingAssessment {
        val places = record.places.size
        val episodes = record.episodeStarts.size.coerceAtLeast(1)
        val days = record.days.size.coerceAtLeast(1)
        val currentEpisodeMs = (record.lastSeen - (record.episodeStarts.lastOrNull() ?: record.firstSeen))
            .coerceAtLeast(0)

        val isFollowing = places >= config.minLocationsForFollowing || (places >= 2 && episodes >= 2)

        val reasons = mutableListOf<String>()
        var score = when {
            places < 2 -> 0
            places == 2 -> 25
            places == 3 -> 50
            places == 4 -> 55
            else -> 60
        }
        if (places >= 2) reasons.add("Seen at $places places at least ${config.placeRadiusMeters.toInt()} m apart")
        when {
            episodes >= 3 -> {
                score += 30
                reasons.add("Met again on $episodes separate occasions")
            }
            episodes == 2 -> {
                score += 20
                reasons.add("Met again after more than ${config.episodeGapMs / 60_000} minutes apart")
            }
        }
        if (days >= 2) {
            score += 10
            reasons.add("Seen on $days different days")
        }
        if (places >= 3 && currentEpisodeMs >= LONG_ENCOUNTER_MS) {
            score += 5
            reasons.add("Stayed near you for ${currentEpisodeMs / 60_000} minutes")
        }

        // 30-89: the LOW..HIGH bands of ThreatScoring. Circumstantial evidence of a tail is
        // never CRITICAL on its own.
        score = if (isFollowing) score.coerceIn(30, 89) else score.coerceIn(0, 29)

        val level = when {
            !isFollowing -> ThreatLevel.INFO
            ownVehicleCandidate -> ThreatLevel.LOW
            score >= 70 -> ThreatLevel.HIGH
            score >= 50 -> ThreatLevel.MEDIUM
            else -> ThreatLevel.LOW
        }
        if (isFollowing && ownVehicleCandidate) {
            reasons.add("Heard when you set off: probably a tyre sensor of the vehicle you are in")
        }

        return TpmsFollowingAssessment(
            distinctLocations = places,
            episodes = episodes,
            days = days,
            sightings = record.sightingCount,
            currentEpisodeMs = currentEpisodeMs,
            score = if (isFollowing && ownVehicleCandidate) score.coerceAtMost(49) else score,
            isFollowing = isFollowing,
            threatLevel = level,
            ownVehicleCandidate = isFollowing && ownVehicleCandidate,
            reasons = reasons
        )
    }

    private const val MAX_EPISODES = 40
    private const val MAX_DAYS = 31
}
