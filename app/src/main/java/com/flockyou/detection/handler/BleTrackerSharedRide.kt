package com.flockyou.detection.handler

import com.flockyou.detection.framework.DistinctPlaces
import com.flockyou.detection.framework.TrackerFollowingLedger
import com.flockyou.service.WifiFollowingScorer

/**
 * One shared ride. Pure; used by [createTrackerDetection].
 *
 * What was wrongly raised: on a train, a bus or in a shared car, the phones, laptops and tags of
 * the other passengers are heard at place after place, exactly as far as the user travels. Each
 * became TRACKER_FOLLOWING at HIGH or CRITICAL during the ride. So while the evidence is one ride,
 * the finding is held at MEDIUM (approved by the owner, 2026-12-25) for the two kinds of sender
 * that say something about themselves:
 *  - an Apple device (Find My class 0), which is somebody's phone, tablet, laptop or watch;
 *  - a tag whose own frame says its owner is near, so its owner is on the same ride.
 * A tag that says it is separated, or whose state is not known, is never held.
 *
 * Why it is safe: only the level is held. The row is stored as following, with its places, and
 * the hold ends with the first evidence that a ride does not explain ([outlasts]): still heard
 * after a stop of the user and then at a further place, still heard after ten minutes on foot
 * away from the ride, or heard on a second trip. The next sighting then has its full level and
 * alerts. On foot there is no ride and nothing is held. When the positions do not show whether
 * the ride has ended, nothing is held either.
 *
 * Remaining gap: a person who follows with their own phone, or with a tag they keep near them,
 * is at MEDIUM for the length of the first ride and until ten minutes after it. The same holds
 * for an online or offline iPhone hidden in the user's own car.
 *
 * Ride and stop use the numbers of the WiFi following rule ([WifiFollowingScorer]): a median
 * speed above [WifiFollowingScorer.VEHICLE_MIN_MEDIAN_KMH] is a ride, and a stop is
 * [WifiFollowingScorer.STOP_MIN_MS] within [WifiFollowingScorer.STOP_RADIUS_M].
 */
internal object SharedRide {
    /** Top of MEDIUM. */
    const val MAX_SCORE = 69

    /** Suffix of the "Detected at N distinct locations" line of a tracker held at [MAX_SCORE]. */
    const val NOTE =
        " - so far on one ride only as with a fellow passenger - held at medium until it is still with you after a stop or on another trip"

    private class Fix(val time: Long, val latitude: Double, val longitude: Double, val movedOn: Boolean)

    /** True while one shared ride explains [sightings] (any order) of a tracker that is following. */
    fun explains(sightings: List<TrackerFollowingLedger.Sighting>): Boolean {
        val sorted = sightings.sortedBy { it.timestamp }
        // A cell-tower position shows neither a speed nor a stop
        val located = sorted.filter {
            it.latitude != null && it.longitude != null &&
                (it.accuracyMeters ?: 0f) <= DistinctPlaces.COARSE_FIX_METERS
        }
        if (located.size < 2) return false
        // Heard on without a position for as long as a stop takes: the ride may be over
        if (sorted.last().timestamp - located.last().timestamp >= WifiFollowingScorer.STOP_MIN_MS) return false
        val track = track(located)
        return isRide(track) && !outlasts(track)
    }

    /** [located] with every stay within [DistinctPlaces.DEFAULT_RADIUS_METERS] cut to its first and last sighting. */
    private fun track(located: List<TrackerFollowingLedger.Sighting>): List<Fix> {
        fun fix(s: TrackerFollowingLedger.Sighting, movedOn: Boolean) =
            Fix(s.timestamp, s.latitude!!, s.longitude!!, movedOn)
        var stay = fix(located.first(), movedOn = false)
        var lastOfStay: Fix? = null
        val out = arrayListOf(stay)
        for (s in located.drop(1)) {
            val next = fix(s, movedOn = true)
            if (meters(stay, next) <= DistinctPlaces.DEFAULT_RADIUS_METERS) {
                lastOfStay = fix(s, movedOn = false)
            } else {
                lastOfStay?.let { out.add(it) }
                lastOfStay = null
                out.add(next)
                stay = next
            }
        }
        lastOfStay?.let { out.add(it) }
        return out
    }

    /** Where the user moved at all, they moved at vehicle speed (median). */
    private fun isRide(track: List<Fix>): Boolean {
        val moving = track.zipWithNext().filter { (_, b) -> b.movedOn }.map { (a, b) -> kmh(a, b) }.sorted()
        return moving.isNotEmpty() && moving[moving.size / 2] > WifiFollowingScorer.VEHICLE_MIN_MEDIAN_KMH
    }

    /**
     * After riding, the user did not ride for [WifiFollowingScorer.STOP_MIN_MS] or more (stayed,
     * walked, or the tracker was silent while they got no further than a walk), and the tracker
     * is heard more than [WifiFollowingScorer.STOP_RADIUS_M] from where that began. A stay before
     * the first ride does not count: a passenger picked up at home is still one ride.
     */
    private fun outlasts(track: List<Fix>): Boolean {
        var ridden = false
        var pauseStart = track.first()
        for ((a, b) in track.zipWithNext()) {
            if (meters(pauseStart, b) <= WifiFollowingScorer.STOP_RADIUS_M) continue
            // Over a long silence the average speed decides, as for a WiFi network
            val limit = if (b.time - a.time >= WifiFollowingScorer.STOP_MIN_MS) WifiFollowingScorer.SAME_TRIP_MIN_KMH
            else WifiFollowingScorer.VEHICLE_MIN_MEDIAN_KMH
            val riding = kmh(a, b) > limit
            val pauseMs = (if (riding) a.time else b.time) - pauseStart.time
            if (ridden && pauseMs >= WifiFollowingScorer.STOP_MIN_MS) return true
            if (riding) {
                ridden = true
                pauseStart = b
            }
        }
        return false
    }

    private fun meters(a: Fix, b: Fix): Double =
        DistinctPlaces.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)

    private fun kmh(a: Fix, b: Fix): Double {
        val hours = (b.time - a.time) / 3_600_000.0
        return if (hours > 0) meters(a, b) / 1000.0 / hours else 0.0
    }
}
