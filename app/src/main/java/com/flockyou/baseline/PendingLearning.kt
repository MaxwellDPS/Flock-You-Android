package com.flockyou.baseline

/**
 * Observations collected by the scanning service between two writes of the place store.
 * Thread-safe; pure (no Android types). Bounded, so a store that cannot be written (no key
 * yet, wiped) never makes this grow.
 */
class PendingLearning(private val maxSightings: Int = 500) {

    private val lock = Any()
    private val sightings = LinkedHashMap<String, SightingObservation>()
    private val presence = HashMap<String, PresenceObservation>()
    private val away = HashMap<String, Long>()
    private val dwell = ArrayList<DwellObservation>()

    /** Several sightings of one identity between two writes collapse into the latest one. */
    fun addSighting(observation: SightingObservation) {
        val first = observation.keys.firstOrNull() ?: return
        synchronized(lock) {
            val slot = "${observation.placeId}|$first"
            val previous = sightings[slot]
            if (previous == null && sightings.size >= maxSightings) return
            sightings[slot] = if (previous != null && observation.detectionId == null) {
                observation.copy(detectionId = previous.detectionId)
            } else observation
        }
    }

    fun addPresence(placeId: String, timestamp: Long) {
        synchronized(lock) { presence[placeId] = PresenceObservation(placeId, timestamp) }
    }

    fun addAway(keys: Collection<String>, timestamp: Long) {
        if (keys.isEmpty()) return
        synchronized(lock) {
            if (away.size >= maxSightings) return
            keys.forEach { away[it] = timestamp }
        }
    }

    fun addDwell(observation: DwellObservation) {
        synchronized(lock) { if (dwell.size < 64) dwell.add(observation) }
    }

    fun clear() {
        synchronized(lock) {
            sightings.clear(); presence.clear(); away.clear(); dwell.clear()
        }
    }

    /** Take everything collected so far. */
    fun drain(): LearningBatch = synchronized(lock) {
        val batch = LearningBatch(
            sightings = sightings.values.toList(),
            presence = presence.values.toList(),
            away = HashMap(away),
            dwell = dwell.toList()
        )
        sightings.clear(); presence.clear(); away.clear(); dwell.clear()
        batch
    }
}
