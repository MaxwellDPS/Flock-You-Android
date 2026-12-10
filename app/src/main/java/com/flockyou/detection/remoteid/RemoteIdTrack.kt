package com.flockyou.detection.remoteid

import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight

/**
 * One position of a drone's flight track, as received in a Remote ID Location message.
 *
 * [phoneLatitude] / [phoneLongitude] are the phone's own fix when the message arrived. They
 * exist only in the scanning service's memory, for the flight-pattern analysis: they are never
 * written with the detection ([RemoteIdTrackCodec] drops them), because a list of the phone's
 * positions next to the drone's would be a location history of the user.
 */
data class RemoteIdTrackPoint(
    val timeMs: Long,
    val latitude: Double,
    val longitude: Double,
    /** Geodetic altitude, or barometric when the drone sends no geodetic one. */
    val altitudeM: Double? = null,
    /** Height above ground or take-off point, as broadcast. */
    val heightM: Double? = null,
    val speedMps: Double? = null,
    val directionDeg: Double? = null,
    val phoneLatitude: Double? = null,
    val phoneLongitude: Double? = null
) {
    val hasPhonePosition: Boolean get() = phoneLatitude != null && phoneLongitude != null
}

/**
 * Bounded position history of one drone: at most [maxPoints] points, none older than
 * [maxAgeMs], at least [minIntervalMs] apart. Oldest points go first.
 *
 * Not thread safe: [RemoteIdTracker] calls it under its own lock.
 */
class RemoteIdTrack(
    private val maxPoints: Int = RemoteIdFlight.TRACK_MAX_POINTS,
    private val maxAgeMs: Long = RemoteIdFlight.TRACK_MAX_AGE_MS,
    private val minIntervalMs: Long = RemoteIdFlight.TRACK_MIN_INTERVAL_MS
) {
    private val points = ArrayDeque<RemoteIdTrackPoint>()

    val size: Int get() = points.size

    /** The track, oldest point first. */
    fun points(): List<RemoteIdTrackPoint> = points.toList()

    /**
     * Append [point]. A point closer than the minimum interval to the newest one (or older than
     * it: the same position heard again on a second transport) is dropped.
     * @return true when the point was stored
     */
    fun add(point: RemoteIdTrackPoint): Boolean {
        val last = points.lastOrNull()
        if (last != null && point.timeMs - last.timeMs < minIntervalMs) return false
        points.addLast(point)
        prune(point.timeMs)
        return true
    }

    /**
     * Fold the track of a second record of the same drone (heard under another transmitter
     * address) into this one. The result is in time order and obeys the same bounds.
     */
    fun mergeFrom(other: RemoteIdTrack) {
        if (other.points.isEmpty()) return
        val all = (points + other.points).sortedBy { it.timeMs }
        points.clear()
        for (point in all) {
            val last = points.lastOrNull()
            if (last == null || point.timeMs - last.timeMs >= minIntervalMs) points.addLast(point)
        }
        prune(points.last().timeMs)
    }

    /** Drop points older than the age limit (relative to [now]) and beyond the count limit. */
    fun prune(now: Long) {
        while (points.isNotEmpty() && now - points.first().timeMs > maxAgeMs) points.removeFirst()
        while (points.size > maxPoints) points.removeFirst()
    }

    fun clear() = points.clear()
}

/**
 * Compact text form of a track for the stored snapshot (`RemoteIdSnapshot.track`), so the map
 * in the UI process can draw the trail of a drone from its detection row alone.
 *
 * Format: `1;` then points separated by `;`, each `dt,dLat,dLon,alt` with dt in tenths of a
 * second and the coordinates in millionths of a degree, all as differences from the previous
 * point (the first point from zero, i.e. absolute, with its time in milliseconds). `alt` is
 * whole metres or empty. Only the drone's own positions are written.
 */
object RemoteIdTrackCodec {

    private const val VERSION = "1"
    private const val E6 = 1_000_000.0

    /** Null for an empty track. Longer tracks are thinned evenly to [maxPoints], keeping both ends. */
    fun encode(points: List<RemoteIdTrackPoint>, maxPoints: Int = RemoteIdFlight.STORED_TRACK_MAX_POINTS): String? {
        if (points.isEmpty() || maxPoints < 1) return null
        val chosen = thin(points, maxPoints)
        val out = StringBuilder(VERSION)
        var prevTime = 0L
        var prevLat = 0L
        var prevLon = 0L
        chosen.forEachIndexed { index, p ->
            val lat = Math.round(p.latitude * E6)
            val lon = Math.round(p.longitude * E6)
            // First point: absolute milliseconds. Later points: tenths of a second since the last.
            val time = if (index == 0) p.timeMs else prevTime + ((p.timeMs - prevTime) / 100L) * 100L
            out.append(';')
            out.append(if (index == 0) time else (time - prevTime) / 100L)
            out.append(',').append(lat - prevLat)
            out.append(',').append(lon - prevLon)
            out.append(',')
            (p.heightM ?: p.altitudeM)?.let { out.append(Math.round(it)) }
            prevTime = time
            prevLat = lat
            prevLon = lon
        }
        return out.toString()
    }

    /** Empty for null, an unknown version or damaged text (never throws). */
    fun decode(text: String?): List<RemoteIdTrackPoint> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            val parts = text.split(';')
            if (parts.first() != VERSION) return emptyList()
            val out = ArrayList<RemoteIdTrackPoint>(parts.size - 1)
            var time = 0L
            var lat = 0L
            var lon = 0L
            for (i in 1 until parts.size) {
                val fields = parts[i].split(',')
                if (fields.size < 3) return emptyList()
                time = if (i == 1) fields[0].toLong() else time + fields[0].toLong() * 100L
                lat += fields[1].toLong()
                lon += fields[2].toLong()
                val latitude = lat / E6
                val longitude = lon / E6
                if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return emptyList()
                out += RemoteIdTrackPoint(
                    timeMs = time,
                    latitude = latitude,
                    longitude = longitude,
                    heightM = fields.getOrNull(3)?.takeIf { it.isNotEmpty() }?.toDouble()
                )
            }
            out
        } catch (e: NumberFormatException) {
            emptyList()
        }
    }

    private fun thin(points: List<RemoteIdTrackPoint>, maxPoints: Int): List<RemoteIdTrackPoint> {
        if (points.size <= maxPoints) return points
        if (maxPoints == 1) return listOf(points.last())
        val last = points.size - 1
        return (0 until maxPoints).map { i -> points[(i.toLong() * last / (maxPoints - 1)).toInt()] }
    }
}
