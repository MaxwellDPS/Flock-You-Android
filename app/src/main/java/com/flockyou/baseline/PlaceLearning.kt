package com.flockyou.baseline

import java.util.TimeZone

/** One sighting of an identity at a place, waiting to be written. */
data class SightingObservation(
    val placeId: String,
    val kind: IdentityKind,
    val keys: List<String>,
    val label: String,
    val deviceType: String?,
    val detectionId: String?,
    val timestamp: Long
)

/** The user was at a place at [timestamp]. */
data class PresenceObservation(val placeId: String, val timestamp: Long)

/** A stationary position sample, for place suggestions. */
data class DwellObservation(val latitude: Double, val longitude: Double, val timestamp: Long)

/** Everything the scanning service learned since the last write. */
data class LearningBatch(
    val sightings: List<SightingObservation> = emptyList(),
    val presence: List<PresenceObservation> = emptyList(),
    /** Identity key -> time a tracker with that identity was seen away from every place. */
    val away: Map<String, Long> = emptyMap(),
    val dwell: List<DwellObservation> = emptyList()
) {
    val isEmpty: Boolean
        get() = sightings.isEmpty() && presence.isEmpty() && away.isEmpty() && dwell.isEmpty()
}

/** The learned part of the store (everything the scanning service writes). */
data class LearnedState(
    val baselines: Map<String, PlaceBaseline> = emptyMap(),
    val away: Map<String, Long> = emptyMap(),
    val dwell: List<DwellCandidate> = emptyList()
)

/**
 * Pure reducers that turn observations into the stored baseline. No clock: every function
 * takes the time it should use, and the local day is derived from the timestamp and a UTC
 * offset.
 */
object PlaceLearning {

    const val MAX_ENTRIES_PER_PLACE = 300
    const val MAX_KEYS_PER_ENTRY = 4
    const val MAX_DETECTION_IDS_PER_ENTRY = 6
    const val MAX_AWAY_KEYS = 300

    const val MAX_DWELL_CANDIDATES = 20
    /** Samples within this distance belong to the same dwell spot. */
    const val DWELL_CLUSTER_M = 150.0
    /** Two samples of one spot closer in time than this count as continuous dwell. */
    const val DWELL_CONTINUITY_MS = 20 * 60_000L
    const val DWELL_FORGET_MS = 30L * 86_400_000L
    /** A spot is suggested after this many distinct days ... */
    const val SUGGEST_MIN_DAYS = 3
    /** ... and this much time spent there in total. */
    const val SUGGEST_MIN_DWELL_MINUTES = 6 * 60

    /** Local epoch day of [timestamp]. */
    fun localDay(timestamp: Long, zone: TimeZone = TimeZone.getDefault()): Long =
        Math.floorDiv(timestamp + zone.getOffset(timestamp), 86_400_000L)

    // ==================== Sightings ====================

    fun recordSighting(
        baseline: PlaceBaseline,
        observation: SightingObservation,
        day: Long = localDay(observation.timestamp)
    ): PlaceBaseline {
        if (observation.keys.isEmpty()) return baseline
        val now = observation.timestamp
        val index = baseline.entries.indexOfFirst { entry -> entry.keys.any { it in observation.keys } }
        if (index < 0) {
            val entry = BaselineEntry(
                keys = observation.keys.take(MAX_KEYS_PER_ENTRY),
                kind = observation.kind,
                label = observation.label,
                deviceType = observation.deviceType,
                firstSeen = now,
                lastSeen = now,
                sightings = 1,
                lastCounted = now,
                daysSeen = 1,
                lastDay = day,
                detectionIds = listOfNotNull(observation.detectionId)
            )
            return baseline.copy(entries = trim(baseline.entries + entry, now))
        }

        val existing = baseline.entries[index]
        // Out-of-order observations never move an entry back in time
        val newer = now >= existing.lastSeen
        val counted = now - existing.lastCounted >= PlaceBaselinePolicy.SIGHTING_MIN_INTERVAL_MS
        val newDay = day > existing.lastDay
        val updated = existing.copy(
            // The current sighting's keys first: when the list is full, the keys still in
            // use are the ones kept
            keys = (observation.keys + existing.keys).distinct().take(MAX_KEYS_PER_ENTRY),
            label = if (newer && observation.label.isNotBlank()) observation.label else existing.label,
            deviceType = if (newer) observation.deviceType ?: existing.deviceType else existing.deviceType,
            lastSeen = maxOf(existing.lastSeen, now),
            sightings = if (counted) existing.sightings + 1 else existing.sightings,
            lastCounted = if (counted) now else existing.lastCounted,
            daysSeen = if (newDay) existing.daysSeen + 1 else existing.daysSeen,
            lastDay = maxOf(existing.lastDay, day),
            detectionIds = observation.detectionId?.let { id ->
                (existing.detectionIds - id + id).takeLast(MAX_DETECTION_IDS_PER_ENTRY)
            } ?: existing.detectionIds
        )
        return baseline.copy(entries = baseline.entries.toMutableList().also { it[index] = updated })
    }

    /** Count a day of presence; the place matures on its [PlaceBaselinePolicy.PLACE_MATURE_DAYS]th day. */
    fun recordPresence(
        baseline: PlaceBaseline,
        timestamp: Long,
        day: Long = localDay(timestamp)
    ): PlaceBaseline {
        if (day <= baseline.lastPresentDay) return baseline
        val days = baseline.daysPresent + 1
        return baseline.copy(
            daysPresent = days,
            lastPresentDay = day,
            maturedAt = baseline.maturedAt
                ?: timestamp.takeIf { days >= PlaceBaselinePolicy.PLACE_MATURE_DAYS }
        )
    }

    /** Forget entries not seen for a long time. Excluded entries are kept (the user's decision). */
    fun prune(baseline: PlaceBaseline, now: Long): PlaceBaseline {
        val kept = baseline.entries.filter { it.excluded || now - it.lastSeen <= PlaceBaselinePolicy.ENTRY_FORGET_MS }
        return if (kept.size == baseline.entries.size) baseline else baseline.copy(entries = kept)
    }

    /** Keep the list bounded: drop the least recently seen entries that are neither baseline nor excluded first. */
    private fun trim(entries: List<BaselineEntry>, now: Long): List<BaselineEntry> {
        if (entries.size <= MAX_ENTRIES_PER_PLACE) return entries
        val overflow = entries.size - MAX_ENTRIES_PER_PLACE
        val drop = entries
            .sortedWith(
                compareBy<BaselineEntry> { it.excluded || PlaceBaselinePolicy.isBaseline(it, now) }
                    .thenBy { it.lastSeen }
            )
            .take(overflow)
            .toSet()
        return entries.filterNot { it in drop }
    }

    // ==================== Trackers seen away ====================

    fun recordAway(away: Map<String, Long>, observed: Map<String, Long>, now: Long): Map<String, Long> {
        if (observed.isEmpty()) return away
        val merged = away.toMutableMap()
        observed.forEach { (key, time) -> merged[key] = maxOf(merged[key] ?: 0L, time) }
        val fresh = merged.filterValues { now - it <= PlaceBaselinePolicy.AWAY_MEMORY_MS }
        return if (fresh.size <= MAX_AWAY_KEYS) fresh
        else fresh.entries.sortedByDescending { it.value }.take(MAX_AWAY_KEYS).associate { it.key to it.value }
    }

    // ==================== Dwell (place suggestions) ====================

    fun recordDwell(
        candidates: List<DwellCandidate>,
        observation: DwellObservation,
        places: List<Place>,
        day: Long = localDay(observation.timestamp)
    ): List<DwellCandidate> {
        val now = observation.timestamp
        val lat = observation.latitude
        val lon = observation.longitude
        if (!PlaceBaselinePolicy.isValidCoordinate(lat, lon)) return candidates
        val fresh = candidates.filter { it.dismissed || now - it.lastTick <= DWELL_FORGET_MS }
        // Already a place: nothing to suggest, and no reason to keep a location record
        if (PlaceBaselinePolicy.placeAt(places, lat, lon) != null) return fresh

        val nearest = fresh
            .map { it to PlaceBaselinePolicy.distanceMeters(it.latitude, it.longitude, lat, lon) }
            .filter { it.second <= DWELL_CLUSTER_M }
            .minByOrNull { it.second }
            ?.first
        if (nearest == null) {
            val created = DwellCandidate(
                id = BaselineIdentity.hash("dwell|$lat|$lon|$now"),
                latitude = lat,
                longitude = lon,
                samples = 1,
                dwellMinutes = 0,
                days = 1,
                lastDay = day,
                lastTick = now
            )
            val all = fresh + created
            return if (all.size <= MAX_DWELL_CANDIDATES) all
            else all.sortedByDescending { it.lastTick }.take(MAX_DWELL_CANDIDATES)
        }
        if (now <= nearest.lastTick) return fresh

        val gap = now - nearest.lastTick
        val addedMinutes = if (gap <= DWELL_CONTINUITY_MS) (gap / 60_000L).toInt() else 0
        val samples = nearest.samples + 1
        val updated = nearest.copy(
            // Running mean keeps the centre on where the device actually sits
            latitude = nearest.latitude + (lat - nearest.latitude) / samples,
            longitude = nearest.longitude + (lon - nearest.longitude) / samples,
            samples = samples,
            dwellMinutes = nearest.dwellMinutes + addedMinutes,
            days = if (day > nearest.lastDay) nearest.days + 1 else nearest.days,
            lastDay = maxOf(nearest.lastDay, day),
            lastTick = now
        )
        return fresh.map { if (it.id == nearest.id) updated else it }
    }

    /** Spots worth suggesting as a place: long, repeated dwell, not declined, not already a place. */
    fun suggestions(candidates: List<DwellCandidate>, places: List<Place>): List<DwellCandidate> =
        candidates.filter { candidate ->
            !candidate.dismissed &&
                candidate.days >= SUGGEST_MIN_DAYS &&
                candidate.dwellMinutes >= SUGGEST_MIN_DWELL_MINUTES &&
                PlaceBaselinePolicy.placeAt(places, candidate.latitude, candidate.longitude) == null
        }.sortedByDescending { it.dwellMinutes }

    // ==================== Batch ====================

    /**
     * Apply one batch from the scanning service. Observations for places that no longer exist
     * or whose learning is paused are dropped, as are baselines of deleted places, so a
     * wipe or a deleted place cannot be resurrected by a late write.
     */
    fun applyBatch(
        state: LearnedState,
        batch: LearningBatch,
        places: List<Place>,
        suggestPlaces: Boolean,
        now: Long,
        zone: TimeZone = TimeZone.getDefault()
    ): LearnedState {
        if (places.isEmpty()) {
            // Without places nothing is learned; dwell is only kept when the user asked for suggestions
            val dwell = if (suggestPlaces) {
                batch.dwell.fold(state.dwell) { acc, obs -> recordDwell(acc, obs, places, localDay(obs.timestamp, zone)) }
            } else emptyList()
            return LearnedState(dwell = dwell)
        }
        val learning = places.filterNot { it.learningPaused }.mapTo(HashSet()) { it.id }
        val existing = places.mapTo(HashSet()) { it.id }

        val baselines = state.baselines.filterKeys { it in existing }.toMutableMap()
        for (observation in batch.presence.sortedBy { it.timestamp }) {
            if (observation.placeId !in learning) continue
            val current = baselines[observation.placeId] ?: PlaceBaseline(placeId = observation.placeId)
            baselines[observation.placeId] =
                recordPresence(current, observation.timestamp, localDay(observation.timestamp, zone))
        }
        for (observation in batch.sightings.sortedBy { it.timestamp }) {
            if (observation.placeId !in learning) continue
            val current = baselines[observation.placeId] ?: PlaceBaseline(placeId = observation.placeId)
            baselines[observation.placeId] =
                recordSighting(current, observation, localDay(observation.timestamp, zone))
        }
        baselines.replaceAll { _, baseline -> prune(baseline, now) }

        val dwell = if (suggestPlaces) {
            batch.dwell.sortedBy { it.timestamp }
                .fold(state.dwell) { acc, obs -> recordDwell(acc, obs, places, localDay(obs.timestamp, zone)) }
        } else emptyList()

        return LearnedState(
            baselines = baselines,
            away = recordAway(state.away, batch.away, now),
            dwell = dwell
        )
    }
}
