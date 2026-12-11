package com.flockyou.detection.remoteid

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Where the drone was at one moment of a replay. */
data class DroneReplayState(
    /** Milliseconds since the start of the flight. */
    val elapsedMs: Long,
    /** Phone clock time of this moment, ms. */
    val timeMs: Long,
    val latitude: Double,
    val longitude: Double,
    /**
     * Height above ground / take-off as broadcast, or the altitude for a flight whose drone
     * sent no height ([DroneFlightReplay.verticalIsAltitude]); null when unknown.
     */
    val heightM: Double?,
    /** Ground speed over the current leg of the path, from the positions and their times. */
    val speedMps: Double?,
    /** Course over the current leg, degrees clockwise from north; null while the drone does not move. */
    val courseDeg: Double?,
    /** Number of recorded points at or before this moment (the part of the path already flown). */
    val pointsFlown: Int,
    /** True where the recording has a gap: the position is a straight line between two fixes far apart in time. */
    val inGap: Boolean
)

/**
 * Replay of one recorded flight: the drone's position at any moment between the first and the
 * last recorded position, interpolated on a straight line between the two fixes around it.
 *
 * Pure and immutable; unit tested. Points must be oldest first (as recorded).
 */
class DroneFlightReplay(points: List<RemoteIdTrackPoint>, private val gapAfterMs: Long = GAP_AFTER_MS) {

    /** Time ordered, one point per timestamp. */
    val points: List<RemoteIdTrackPoint> = points.sortedBy { it.timeMs }.distinctBy { it.timeMs }

    /**
     * True when the drone sent no height during the flight, only an altitude: the vertical
     * value of every state is then that altitude. The two are never mixed in one replay.
     */
    val verticalIsAltitude: Boolean =
        this.points.none { it.heightM != null } && this.points.any { it.altitudeM != null }

    private fun vertical(point: RemoteIdTrackPoint): Double? = if (verticalIsAltitude) point.altitudeM else point.heightM

    val isEmpty: Boolean get() = points.isEmpty()
    val startMs: Long get() = points.firstOrNull()?.timeMs ?: 0L
    val endMs: Long get() = points.lastOrNull()?.timeMs ?: 0L
    val durationMs: Long get() = endMs - startMs

    /** State at [elapsedMs] since the start (clamped to the flight); null for an empty flight. */
    fun stateAt(elapsedMs: Long): DroneReplayState? {
        if (points.isEmpty()) return null
        val clamped = elapsedMs.coerceIn(0L, durationMs)
        val time = startMs + clamped
        // Index of the last point at or before `time`
        var low = 0
        var high = points.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (points[mid].timeMs <= time) low = mid else high = mid - 1
        }
        val a = points[low]
        val b = points.getOrNull(low + 1)
        if (b == null) {
            val before = points.getOrNull(low - 1)
            return DroneReplayState(
                clamped, time, a.latitude, a.longitude, vertical(a),
                speedMps = before?.let { speed(it, a) },
                courseDeg = before?.let { course(it, a) },
                pointsFlown = low + 1,
                inGap = false
            )
        }
        val span = (b.timeMs - a.timeMs).coerceAtLeast(1L)
        val f = (time - a.timeMs).toDouble() / span
        val heightA = vertical(a)
        val heightB = vertical(b)
        return DroneReplayState(
            elapsedMs = clamped,
            timeMs = time,
            latitude = a.latitude + (b.latitude - a.latitude) * f,
            longitude = a.longitude + (b.longitude - a.longitude) * f,
            heightM = when {
                heightA != null && heightB != null -> heightA + (heightB - heightA) * f
                else -> heightA ?: heightB
            },
            speedMps = speed(a, b),
            courseDeg = course(a, b),
            pointsFlown = low + 1,
            inGap = span > gapAfterMs
        )
    }

    /** The path flown up to [state], oldest first, ending at the interpolated position. */
    fun pathUntil(state: DroneReplayState): List<Pair<Double, Double>> =
        points.take(state.pointsFlown).map { it.latitude to it.longitude } + (state.latitude to state.longitude)

    private fun speed(a: RemoteIdTrackPoint, b: RemoteIdTrackPoint): Double? {
        val seconds = (b.timeMs - a.timeMs) / 1000.0
        if (seconds <= 0.0) return null
        return RemoteIdSnapshot.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) / seconds
    }

    private fun course(a: RemoteIdTrackPoint, b: RemoteIdTrackPoint): Double? {
        if (RemoteIdSnapshot.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) < MIN_MOVE_M) return null
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    companion object {
        /** Two fixes further apart than this are a gap in reception, not a leg flown in view. */
        const val GAP_AFTER_MS = 30_000L
        private const val MIN_MOVE_M = 0.5

        /** Playback speeds offered, times real time. */
        val SPEEDS: List<Int> = listOf(1, 4, 16, 60)

        /** "4:05" or "1:02:03". */
        fun formatElapsed(ms: Long): String {
            val total = (ms / 1000).coerceAtLeast(0)
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(java.util.Locale.US, h, m, s)
            else "%d:%02d".format(java.util.Locale.US, m, s)
        }
    }
}
