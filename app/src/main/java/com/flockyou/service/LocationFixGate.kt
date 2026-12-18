package com.flockyou.service

import android.location.Location
import com.flockyou.detection.framework.DistinctPlaces

/**
 * Decides where the phone is when a new location fix arrives.
 *
 * A fix that is less precise than the position held, and lies within the two fixes' combined
 * uncertainty of it, says nothing about movement: the phone is kept at the held position, with
 * the new fix's time and its (larger) accuracy. A fix that is at least as precise, or lies
 * further away than both uncertainties together, is taken as it is.
 *
 * Why: every fix used to replace the position. Seen on a Pixel 8 lying on a desk, 2026-12-18:
 * GPS indoors went quiet for 25 minutes and a network fix with 1509 m accuracy, centred 767 m
 * away, became the position. The tracker ledger and the WiFi place memory recorded it as a
 * second place, and 34 trackers and home routers were reported as following (HIGH / CRITICAL)
 * after each restart. A movement smaller than the fix's own error is not evidence of movement;
 * a real journey (beyond the error) still moves the position, so following is not masked.
 */
internal object LocationFixGate {

    /** What to do with a new fix. */
    sealed class Decision {
        /** Use the new fix as the position. */
        object Accept : Decision()
        /** Stay at the held position; the new fix only refreshes time and accuracy. */
        object KeepPosition : Decision()
    }

    /**
     * @param heldLat / heldLon / heldAccuracy the position held now (null when none); accuracy
     *   null when the held fix has none
     * @param newAccuracy accuracy of the new fix in metres; null when it has none (taken as exact,
     *   as before)
     */
    fun decide(
        heldLat: Double?, heldLon: Double?, heldAccuracy: Float?,
        newLat: Double, newLon: Double, newAccuracy: Float?
    ): Decision {
        if (heldLat == null || heldLon == null) return Decision.Accept
        if (newAccuracy == null || heldAccuracy == null) return Decision.Accept
        if (newAccuracy <= heldAccuracy) return Decision.Accept
        val distance = DistinctPlaces.haversineMeters(heldLat, heldLon, newLat, newLon)
        return if (distance > newAccuracy + heldAccuracy) Decision.Accept else Decision.KeepPosition
    }

    /** Last fix taken as it is; new fixes are judged against it. One service per process. */
    @Volatile private var anchor: Location? = null

    /**
     * The location to use: [new] itself, or [new] moved to the coordinates of the last fix taken
     * as it is. Judged against that fix, not against the position last returned: a kept position
     * carries the coarse fix's accuracy, and the next coarse fix must not slip through on it.
     */
    @Synchronized
    fun apply(new: Location): Location {
        val held = anchor
        val decision = decide(
            held?.latitude, held?.longitude, held?.takeIf { it.hasAccuracy() }?.accuracy,
            new.latitude, new.longitude, new.takeIf { it.hasAccuracy() }?.accuracy
        )
        if (decision == Decision.Accept || held == null) {
            anchor = new
            return new
        }
        return Location(new).apply {
            latitude = held.latitude
            longitude = held.longitude
        }
    }

    /** Forget the held fix (service start). */
    @Synchronized
    fun reset() { anchor = null }
}
