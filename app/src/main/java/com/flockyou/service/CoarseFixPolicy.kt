package com.flockyou.service

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Which position fixes the service passes on, and which fixes may stand as evidence that
 * the phone is somewhere else.
 *
 * On a phone without Play services every enabled provider is registered
 * ([LocationUpdatesController]), so cell-tower fixes of the network provider arrive between
 * satellite fixes. Seen on a Pixel 8 lying at home, 2026-12-18: at two starts of the service
 * the first fix was a network fix with 1,509 m accuracy, 762 and 767 m from the satellite
 * fix (10 m accuracy) held before. Every detector took it as the phone's position: five
 * trackers in the room became CRITICAL "following" (a second place), and about thirty
 * neighbouring WiFi networks were reported as "Network Following You", again every ten
 * minutes.
 *
 * A fix whose error circle contains the position already held says nothing new: the phone
 * can be exactly where the precise fix put it. It is dropped. A coarse fix whose circle does
 * not contain the held position is passed on (the phone has gone somewhere without satellite
 * reception), and so is any fix when nothing precise is held.
 *
 * Pure, for tests.
 */
internal object CoarseFixPolicy {

    /**
     * Horizontal accuracy (m) above which a fix is coarse. Satellite and WiFi-based fixes are
     * well below it; cell-tower fixes are several hundred metres to kilometres. The same
     * value as DistinctPlaces.MAX_ACCURACY_ALLOWANCE_METERS.
     */
    const val COARSE_ACCURACY_M = 100f

    data class Fix(val latitude: Double, val longitude: Double, val accuracyM: Float?)

    /** A fix without a reported accuracy is not coarse (treated as exact, as everywhere else). */
    fun isCoarse(accuracyM: Float?): Boolean = accuracyM != null && accuracyM > COARSE_ACCURACY_M

    /** Whether [candidate] replaces [held] (the fix last passed on; null when there is none). */
    fun accepts(held: Fix?, candidate: Fix): Boolean {
        if (held == null || !isCoarse(candidate.accuracyM) || isCoarse(held.accuracyM)) return true
        val accuracy = candidate.accuracyM ?: return true
        return distanceMeters(held, candidate) > accuracy
    }

    /**
     * The first value out of the providers' cached fixes ([newestFirst]): the newest, unless
     * it is coarse and a precise cached fix lies inside its error circle.
     */
    fun <T> firstOf(newestFirst: List<T>, fix: (T) -> Fix): T? {
        val newest = newestFirst.firstOrNull() ?: return null
        val newestFix = fix(newest)
        if (!isCoarse(newestFix.accuracyM)) return newest
        return newestFirst.firstOrNull { !isCoarse(fix(it).accuracyM) && !accepts(fix(it), newestFix) } ?: newest
    }

    fun distanceMeters(a: Fix, b: Fix): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2) * sin(dLon / 2)
        return 6_371_000.0 * 2 * atan2(sqrt(h), sqrt(1 - h))
    }
}
