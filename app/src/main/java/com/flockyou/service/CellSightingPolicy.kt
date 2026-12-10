package com.flockyou.service

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The last recorded sighting of one cell. [timestampMs] is on the same clock as the `nowMs`
 * passed to [shouldRecordSighting] (CellularMonitor uses the monotonic clock). The position is
 * the user's, never the tower's; null when no fix was available.
 */
data class LastSighting(
    val timestampMs: Long,
    val latitude: Double?,
    val longitude: Double?
)

/** Thresholds of the cell sighting history. Pure, unit tested without Android. */
object CellSightingPolicy {
    /** A cell the user stays on is recorded again after this long. */
    const val SAME_CELL_INTERVAL_MS = 15 * 60_000L

    /** A cell is recorded again once the user has moved this far from its last sighting. */
    const val MOVE_THRESHOLD_M = 200.0

    private const val EARTH_RADIUS_M = 6_371_000.0

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
    }
}

/**
 * Whether the serving cell [nowCellId] should get a new sighting row.
 *
 * True when the serving cell changed since the previous observation ([prevCellId]), when the
 * cell has no sighting yet, when [CellSightingPolicy.SAME_CELL_INTERVAL_MS] passed since its
 * last sighting [prev], or when the user moved at least [CellSightingPolicy.MOVE_THRESHOLD_M]
 * from it. The distance rule needs a position now and in [prev]; without one only the cell
 * and time rules apply.
 */
fun shouldRecordSighting(
    prevCellId: String?,
    prev: LastSighting?,
    nowCellId: String,
    nowMs: Long,
    lat: Double?,
    lon: Double?
): Boolean {
    if (prevCellId != nowCellId) return true
    if (prev == null) return true
    // A clock that went backwards (should not happen with elapsedRealtime) also re-records
    val elapsed = nowMs - prev.timestampMs
    if (elapsed < 0 || elapsed >= CellSightingPolicy.SAME_CELL_INTERVAL_MS) return true
    if (lat != null && lon != null && prev.latitude != null && prev.longitude != null) {
        val moved = CellSightingPolicy.haversineMeters(prev.latitude, prev.longitude, lat, lon)
        if (moved >= CellSightingPolicy.MOVE_THRESHOLD_M) return true
    }
    return false
}
