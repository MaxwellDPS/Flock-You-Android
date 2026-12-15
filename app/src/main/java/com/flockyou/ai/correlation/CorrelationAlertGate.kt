package com.flockyou.ai.correlation

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What the alert decision needs to know about a correlation: its type, its id, who is in it
 * and, when its members have positions, where it is.
 */
internal data class CorrelationAlertCandidate(
    val type: CorrelationType,
    val id: String,
    val memberIds: Set<String>,
    val latitude: Double? = null,
    val longitude: Double? = null
)

/**
 * Decides whether a correlation is a pattern the user has not been alerted to yet.
 *
 * Correlation ids are hashes of the member detection ids, so an id alone is new on every
 * analysis pass (one per minute) while the user moves or devices come and go. An alert keyed
 * on the id repeated every pass. The rule here, in order:
 *
 * 1. Same id as an earlier alert: never again (as before; the last [MAX_REMEMBERED_IDS] ids).
 * 2. Same pattern as an earlier alert of the same type: no alert. "Same pattern" is
 *    - at least [MIN_MEMBER_OVERLAP] of the smaller member set is shared with the members
 *      of that alert, or
 *    - for the co-presence types ([CO_PRESENCE_TYPES], whose subject is a place or a moment,
 *      not particular devices): both have a position and the centres are within
 *      [SAME_PLACE_METERS] (twice the default 200 m cluster radius, so two clusters that can
 *      share a device are one place).
 *    The comparison is always against the alert as it was raised, not against later passes,
 *    so a pattern cannot drift arbitrarily far and stay "the same".
 *    An alert is forgotten [FORGET_AFTER_UNSEEN_MS] after its pattern was last seen: a pattern
 *    that went away for that long and returns in a new shape alerts again.
 * 3. A new pattern of a co-presence type within [CO_PRESENCE_COOLDOWN_MS] of the last alert
 *    of that type: held, not recorded. Membership of these churns completely from pass to
 *    pass on a drive, and the analysis looks at the last 10 minutes of detections, so a new
 *    one inside that time is drawn from the same pool. It alerts on the first pass after the
 *    cooldown if it is still there and still new.
 * 4. Anything else alerts: another type, a new IMSI-catcher combination or a new following
 *    device at any time (these two have no cooldown), or a co-presence pattern with other
 *    members at another place once the cooldown has passed.
 *
 * Net effect on a drive through a dense area: at most one alert per co-presence type per
 * 10 minutes instead of one per minute; standing still: one alert.
 *
 * Pure (no Android types); the clock is injected for tests. Thread-safe.
 */
internal class CorrelationAlertGate(private val clock: () -> Long = System::currentTimeMillis) {

    companion object {
        const val CO_PRESENCE_COOLDOWN_MS = 10 * 60_000L
        const val SAME_PLACE_METERS = 400.0
        const val MIN_MEMBER_OVERLAP = 0.5
        const val FORGET_AFTER_UNSEEN_MS = 60 * 60_000L
        const val MAX_REMEMBERED_IDS = 500
        const val MAX_ALERTS_PER_TYPE = 32

        /** Types that describe devices being near each other, not a particular device. */
        val CO_PRESENCE_TYPES: Set<CorrelationType> = setOf(
            CorrelationType.COORDINATED_SURVEILLANCE,
            CorrelationType.TRACKER_NETWORK,
            CorrelationType.TIMING_CORRELATION,
            CorrelationType.SPATIAL_CLUSTERING
        )

        private const val EARTH_RADIUS_METERS = 6_371_000.0

        internal fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return EARTH_RADIUS_METERS * 2 * atan2(sqrt(a), sqrt(1 - a))
        }
    }

    private class Alerted(
        val memberIds: Set<String>,
        val latitude: Double?,
        val longitude: Double?,
        var lastSeenAt: Long
    )

    private val alertedIds = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) =
            size > MAX_REMEMBERED_IDS
    }
    private val alertedByType = HashMap<CorrelationType, ArrayDeque<Alerted>>()
    private val lastAlertAt = HashMap<CorrelationType, Long>()

    /** True when [candidate] should raise an alert now; the alert is then remembered. */
    @Synchronized
    fun shouldAlert(candidate: CorrelationAlertCandidate): Boolean {
        val now = clock()
        val alerted = alertedByType.getOrPut(candidate.type) { ArrayDeque() }
        // A clock that moved backwards must not keep an alert alive (or a cooldown running)
        alerted.removeAll { now - it.lastSeenAt !in 0..FORGET_AFTER_UNSEEN_MS }

        val known = alerted.firstOrNull { isSamePattern(candidate, it) }
        if (known != null) {
            known.lastSeenAt = now
            return false
        }
        if (candidate.id in alertedIds) return false

        if (candidate.type in CO_PRESENCE_TYPES) {
            val last = lastAlertAt[candidate.type]
            if (last != null && now - last in 0 until CO_PRESENCE_COOLDOWN_MS) return false
        }

        alertedIds[candidate.id] = true
        lastAlertAt[candidate.type] = now
        alerted.addLast(Alerted(candidate.memberIds, candidate.latitude, candidate.longitude, now))
        while (alerted.size > MAX_ALERTS_PER_TYPE) alerted.removeFirst()
        return true
    }

    @Synchronized
    fun clear() {
        alertedIds.clear()
        alertedByType.clear()
        lastAlertAt.clear()
    }

    private fun isSamePattern(candidate: CorrelationAlertCandidate, alerted: Alerted): Boolean {
        val smaller = minOf(candidate.memberIds.size, alerted.memberIds.size)
        if (smaller > 0) {
            val shared = candidate.memberIds.count { it in alerted.memberIds }
            if (shared.toDouble() / smaller >= MIN_MEMBER_OVERLAP) return true
        }
        if (candidate.type !in CO_PRESENCE_TYPES) return false
        val lat = candidate.latitude ?: return false
        val lon = candidate.longitude ?: return false
        val alertedLat = alerted.latitude ?: return false
        val alertedLon = alerted.longitude ?: return false
        return distanceMeters(lat, lon, alertedLat, alertedLon) <= SAME_PLACE_METERS
    }
}

/**
 * The alert candidate of a correlated threat. The place is the cluster centre when the
 * analyzer computed one, otherwise the mean position of the members that have one.
 */
internal fun CorrelatedThreat.toAlertCandidate(): CorrelationAlertCandidate {
    var lat = metadata?.clusterCenterLat
    var lon = metadata?.clusterCenterLon
    if (lat == null || lon == null) {
        val located = detections.filter { it.latitude != null && it.longitude != null }
        if (located.isNotEmpty()) {
            lat = located.sumOf { it.latitude!! } / located.size
            lon = located.sumOf { it.longitude!! } / located.size
        } else {
            lat = null
            lon = null
        }
    }
    return CorrelationAlertCandidate(
        type = correlationType,
        id = id,
        memberIds = detections.mapTo(HashSet()) { it.id },
        latitude = lat,
        longitude = lon
    )
}
