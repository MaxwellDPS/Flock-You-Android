package com.flockyou.detection.handler

import com.flockyou.service.RogueWifiMonitor.NetworkSighting
import com.flockyou.service.VehicleWifiRules
import com.flockyou.service.WifiFollowingScorer
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers where (the phone's position) each fleet-router BSSID was heard, so
 * [WifiDetectionHandler] can tell a router travelling with the user (a vehicle) from a fixed
 * one in a shop or kiosk. See [VehicleWifiRules] for why that matters. Bounded in both the
 * number of BSSIDs and the sightings kept per BSSID. [spreadMeters] looks at the newest
 * [maxPointsPerBssid] sightings of [windowMs]; [travelsWithUser] needs a longer history, because
 * "still there after 30 minutes" cannot be seen in a 30-minute window.
 */
internal class WifiApMobilityTracker(
    private val windowMs: Long = WINDOW_MS,
    private val maxBssids: Int = MAX_BSSIDS,
    private val maxPointsPerBssid: Int = MAX_POINTS_PER_BSSID
) {
    private data class Point(val timeMs: Long, val latitude: Double, val longitude: Double)

    private val points = ConcurrentHashMap<String, MutableList<Point>>()

    fun record(bssid: String, latitude: Double?, longitude: Double?, nowMs: Long) {
        if (latitude == null || longitude == null) return
        val key = bssid.uppercase()
        if (points.size >= maxBssids && !points.containsKey(key)) evictOldest()
        val list = points.getOrPut(key) { mutableListOf() }
        synchronized(list) {
            list.add(Point(nowMs, latitude, longitude))
            list.removeAll { nowMs - it.timeMs > TRAVEL_WINDOW_MS }
            while (list.size > MAX_TRAVEL_POINTS) list.removeAt(0)
        }
    }

    /**
     * How far apart [bssid] has been heard within the window, in metres, counting only
     * sightings at least [VehicleWifiRules.MOBILE_MIN_SPAN_MS] apart in time (justification
     * there: at freeway speed any car is a kilometre from itself within a minute).
     */
    fun spreadMeters(bssid: String, nowMs: Long): Double {
        val list = points[bssid.uppercase()] ?: return 0.0
        val recent = synchronized(list) {
            list.filter { nowMs - it.timeMs <= windowMs }
                .takeLast(maxPointsPerBssid)
                .map { VehicleWifiRules.TimedPoint(it.latitude, it.longitude, it.timeMs) }
        }
        return VehicleWifiRules.timedSpreadMeters(recent)
    }

    /** Whether [bssid] stayed with the user for longer than a shared road explains ([WifiFollowingScorer.vehicleTravelsWithUser]). */
    fun travelsWithUser(bssid: String, nowMs: Long): Boolean {
        val list = points[bssid.uppercase()] ?: return false
        val sightings = synchronized(list) {
            list.filter { nowMs - it.timeMs <= TRAVEL_WINDOW_MS }
                .map { NetworkSighting(timestamp = it.timeMs, latitude = it.latitude, longitude = it.longitude, rssi = 0) }
        }
        return WifiFollowingScorer.vehicleTravelsWithUser(sightings)
    }

    fun clear() = points.clear()

    private fun evictOldest() {
        val oldest = points.entries.minByOrNull { e -> synchronized(e.value) { e.value.lastOrNull()?.timeMs ?: 0L } }
        oldest?.let { points.remove(it.key) }
    }

    companion object {
        /** A vehicle is judged on the last half hour of sightings. */
        const val WINDOW_MS = 30 * 60_000L
        const val MAX_BSSIDS = 256
        const val MAX_POINTS_PER_BSSID = 60
        /** History for [travelsWithUser]: an hour, at one sighting every 10 s. */
        const val TRAVEL_WINDOW_MS = 60 * 60_000L
        const val MAX_TRAVEL_POINTS = 360
    }
}
