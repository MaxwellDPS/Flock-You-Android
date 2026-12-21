package com.flockyou.detection.handler

import com.flockyou.service.VehicleWifiRules
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers where (the phone's position) each fleet-router BSSID was heard, so
 * [WifiDetectionHandler] can tell a router travelling with the user (a vehicle) from a fixed
 * one in a shop or kiosk. See [VehicleWifiRules] for why that matters. Bounded in both the
 * number of BSSIDs and the sightings kept per BSSID.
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
            list.removeAll { nowMs - it.timeMs > windowMs }
            while (list.size > maxPointsPerBssid) list.removeAt(0)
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
                .map { VehicleWifiRules.TimedPoint(it.latitude, it.longitude, it.timeMs) }
        }
        return VehicleWifiRules.timedSpreadMeters(recent)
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
    }
}
