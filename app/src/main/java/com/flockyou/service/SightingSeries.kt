package com.flockyou.service

/**
 * One sighting of a detection: when, how strong, and (when the position may be kept) where the
 * phone was. Pure types shared by the scanning service, which records them, and the UI
 * process, which shows them on the detail screen.
 *
 * @param latitude position of the phone at the sighting; null when it was not known or
 *   positions are not stored with detections
 * @param rssi measured signal in dBm; null when the sighting had no measurement
 */
data class SightingPoint(
    val timestamp: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val rssi: Int? = null
) {
    val hasLocation: Boolean get() = latitude != null && longitude != null
}

/**
 * The sightings of one detection as the service answers a request for them.
 *
 * @param points oldest first, at most [SightingSeries.MAX_REPLY_POINTS]
 * @param recorded sightings the service holds for the detection before thinning; 0 when it
 *   holds none (never seen by this service instance, or its memory was cleared)
 * @param locationsWithheld the service holds positions for some of the sightings but did not
 *   send them, because positions are not stored with detections
 */
data class SightingSeriesReply(
    val points: List<SightingPoint> = emptyList(),
    val recorded: Int = 0,
    val locationsWithheld: Boolean = false
)

/** Ordering, merging and thinning of sighting series. Pure, unit tested. */
object SightingSeries {
    /** Most points in one reply (about 8 KB as primitive arrays). */
    const val MAX_REPLY_POINTS = 300

    /** Two sources reporting the same sighting are at most this far apart in time. */
    const val SAME_SIGHTING_MS = 2_000L

    /**
     * One series from several sources (the service's own log, the tracker ledger, the WiFi
     * following history), oldest first. Points closer than [sameSightingMs] to the point kept
     * before them are the same sighting seen by two sources: one is kept, completed with the
     * other's position or signal.
     */
    fun merge(sources: List<List<SightingPoint>>, sameSightingMs: Long = SAME_SIGHTING_MS): List<SightingPoint> {
        val all = sources.flatten().sortedBy { it.timestamp }
        val out = ArrayList<SightingPoint>(all.size)
        for (point in all) {
            val last = out.lastOrNull()
            if (last != null && point.timestamp - last.timestamp < sameSightingMs) {
                out[out.size - 1] = last.copy(
                    latitude = if (last.hasLocation) last.latitude else point.latitude,
                    longitude = if (last.hasLocation) last.longitude else point.longitude,
                    rssi = last.rssi ?: point.rssi
                )
            } else {
                out.add(point)
            }
        }
        return out
    }

    /**
     * At most [max] points of [points] (oldest first), spread evenly over time rather than
     * over the count, so an hour with a sighting every few seconds does not crowd out a later
     * hour with a few. The first and the last point are always kept; of the points that fall
     * into one time slot the strongest is kept (the closest pass).
     */
    fun thin(points: List<SightingPoint>, max: Int): List<SightingPoint> {
        if (max <= 0) return emptyList()
        if (points.size <= max) return points
        if (max == 1) return listOf(points.last())
        if (max == 2) return listOf(points.first(), points.last())
        val first = points.first()
        val last = points.last()
        val span = (last.timestamp - first.timestamp).coerceAtLeast(1L)
        val slots = max - 2
        val best = arrayOfNulls<SightingPoint>(slots)
        for (i in 1 until points.size - 1) {
            val p = points[i]
            val slot = (((p.timestamp - first.timestamp).toDouble() / span) * slots).toInt().coerceIn(0, slots - 1)
            val held = best[slot]
            if (held == null || (p.rssi ?: Int.MIN_VALUE) > (held.rssi ?: Int.MIN_VALUE)) best[slot] = p
        }
        val out = ArrayList<SightingPoint>(max)
        out.add(first)
        best.filterNotNullTo(out)
        out.add(last)
        // The strongest of a slot can be older than the strongest of the slot before it only
        // across a slot border, never inside one; sorting keeps the contract simple
        out.sortBy { it.timestamp }
        return out
    }

    fun withoutLocations(points: List<SightingPoint>): List<SightingPoint> =
        points.map { if (it.hasLocation) it.copy(latitude = null, longitude = null) else it }
}

/**
 * Sightings per stored detection, in memory only, bounded.
 *
 * A stored detection is one row per device: it has a first and a last time and a count, not
 * the sightings in between, so the detail screen could show two dots for a device seen for
 * two hours. This log keeps the series for as long as the service runs. Nothing is written to
 * disk, so it is the same in ephemeral mode, and it is empty after a service restart.
 *
 * Positions: a point holds what the stored row would hold. The caller passes the sighting
 * after the privacy settings were applied, so with "store location with detections" off the
 * log never receives a position.
 *
 * Bounds: at most [maxDetections] detections (the one recorded longest ago goes first) and
 * [maxPointsPerDetection] points each. A full series is halved, keeping every second point,
 * and from then on records at most one point per doubled interval; the newest sighting is
 * always the last point. Thread-safe.
 */
class DetectionSightingLog(
    private val maxPointsPerDetection: Int = 240,
    private val maxDetections: Int = 1_500
) {
    private class Series {
        val points = ArrayList<SightingPoint>()
        /** Least time between two kept points; grows each time the series is halved. */
        var minGapMs = 0L
    }

    // Access order: a recorded detection moves to the end, the eldest is evicted first
    private val series = object : LinkedHashMap<String, Series>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Series>?): Boolean = size > maxDetections
    }

    val size: Int @Synchronized get() = series.size

    @Synchronized
    fun record(detectionId: String, timestamp: Long, latitude: Double?, longitude: Double?, rssi: Int?) {
        val located = latitude != null && longitude != null
        val point = SightingPoint(timestamp, if (located) latitude else null, if (located) longitude else null, rssi)
        val entry = series.getOrPut(detectionId) { Series() }
        val points = entry.points
        val last = points.lastOrNull()
        if (last != null && timestamp < last.timestamp) return // out of order: the series stays sorted
        val beforeLast = if (points.size >= 2) points[points.size - 2] else null
        if (last != null && beforeLast != null && timestamp - beforeLast.timestamp < entry.minGapMs) {
            // Inside the interval of the point before: the newest sighting replaces the last one
            points[points.size - 1] = point
            return
        }
        points.add(point)
        if (points.size > maxPointsPerDetection) halve(entry)
    }

    /** The sightings of [detectionId], oldest first; empty when none are held. */
    @Synchronized
    fun series(detectionId: String): List<SightingPoint> = series[detectionId]?.points?.toList() ?: emptyList()

    @Synchronized
    fun forget(detectionId: String) {
        series.remove(detectionId)
    }

    /** Drop the detections whose newest sighting is older than [cutoff] (retention). */
    @Synchronized
    fun pruneOlderThan(cutoff: Long) {
        series.entries.removeIf { (_, s) -> (s.points.lastOrNull()?.timestamp ?: Long.MIN_VALUE) < cutoff }
    }

    /** Positions are no longer to be kept: remove them from every point held. */
    @Synchronized
    fun dropLocations() {
        for (s in series.values) {
            for (i in s.points.indices) {
                val p = s.points[i]
                if (p.hasLocation) s.points[i] = p.copy(latitude = null, longitude = null)
            }
        }
    }

    @Synchronized
    fun clear() = series.clear()

    private fun halve(entry: Series) {
        val points = entry.points
        val kept = ArrayList<SightingPoint>(points.size / 2 + 2)
        for (i in points.indices) {
            if (i % 2 == 0 || i == points.size - 1) kept.add(points[i])
        }
        val span = points.last().timestamp - points.first().timestamp
        // The average spacing of what was kept, twice the spacing before
        val spacing = if (kept.size > 1) span / (kept.size - 1) else 0L
        entry.minGapMs = maxOf(entry.minGapMs * 2, spacing, 1L)
        points.clear()
        points.addAll(kept)
    }
}
