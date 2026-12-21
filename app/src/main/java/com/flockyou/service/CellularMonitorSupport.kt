package com.flockyou.service

/**
 * Small, side-effect-free helpers used by [CellularMonitor], kept apart so they can be unit
 * tested without a Context or TelephonyManager.
 */

/**
 * Tracks the most recent location fix by the fix's own time, on the elapsedRealtime clock.
 *
 * The service re-pushes its cached location every few seconds whether or not a new fix has
 * arrived. Stamping each push with "now" made a fix that was minutes old look fresh, so with
 * GPS lost while driving the user was classed as stationary with movement "known". Here a
 * push only counts when it carries a newer fix, and freshness is the age of that fix.
 */
class LocationFixTracker(private val stalenessThresholdMs: Long) {

    data class Fix(val fixTimeMs: Long, val latitude: Double, val longitude: Double)

    @Volatile
    var lastFix: Fix? = null
        private set

    /** Speed estimate between the last two distinct fixes, in metres per second; null if unknown. */
    @Volatile
    var speedMps: Double? = null
        private set

    /** Time between the two fixes [speedMps] was measured over, ms; null with no estimate. */
    @Volatile
    var speedSpanMs: Long? = null
        private set

    /**
     * [speedMps] when it was measured over at most [maxSpanMs] (two distinct fixes at least
     * [MIN_SPEED_INTERVAL_MS] apart); null otherwise. Over a longer span the average says
     * little about the movement now.
     */
    fun speedMpsWithin(maxSpanMs: Long): Double? {
        val span = speedSpanMs ?: return null
        return if (span <= maxSpanMs) speedMps else null
    }

    /**
     * Record a fix. Returns false (and changes nothing) when it is not newer than the fix
     * already held, i.e. a re-push of the same cached location.
     */
    fun update(latitude: Double, longitude: Double, fixTimeMs: Long): Boolean {
        val last = lastFix
        if (last != null && fixTimeMs <= last.fixTimeMs) return false
        if (last != null) {
            val dtMs = fixTimeMs - last.fixTimeMs
            if (dtMs >= MIN_SPEED_INTERVAL_MS) {
                speedMps = haversineMeters(last.latitude, last.longitude, latitude, longitude) / (dtMs / 1000.0)
                speedSpanMs = dtMs
            }
        }
        lastFix = Fix(fixTimeMs, latitude, longitude)
        return true
    }

    /** True if the newest fix is younger than the staleness threshold at [nowMs]. */
    fun isFresh(nowMs: Long): Boolean {
        val fix = lastFix ?: return false
        val age = nowMs - fix.fixTimeMs
        return age in 0 until stalenessThresholdMs
    }

    fun clear() {
        lastFix = null
        speedMps = null
        speedSpanMs = null
    }

    companion object {
        /** Shortest interval between two fixes for a speed estimate (6 s, as before). */
        const val MIN_SPEED_INTERVAL_MS = 6_000L

        private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
                kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
            return 2 * r * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
        }
    }
}

/**
 * Trim an oldest-first anomaly list to [maxSize] by dropping the oldest entries that
 * [isHandled] reports as already processed. Unprocessed entries are kept, so a consumer that
 * has fallen behind never loses one; only above [hardLimit] (a memory safety valve for a dead
 * consumer) are the oldest entries dropped regardless. Returns the list to keep.
 */
fun <T> trimAnomalyList(
    list: List<T>,
    maxSize: Int,
    hardLimit: Int,
    isHandled: (T) -> Boolean
): List<T> {
    if (list.size <= maxSize) return list
    var excess = list.size - maxSize
    val kept = ArrayList<T>(list.size)
    for (item in list) {
        if (excess > 0 && isHandled(item)) {
            excess--
        } else {
            kept.add(item)
        }
    }
    return if (kept.size > hardLimit) kept.subList(kept.size - hardLimit, kept.size).toList() else kept
}

/**
 * Apply the user's cellular threshold sliders (signal spike, rapid switching while stationary /
 * moving, visits before a cell is trusted). Default sliders leave behaviour unchanged; see
 * [com.flockyou.detection.config.ThresholdMapping.cellular]. The "Anomaly Cooldown" slider is
 * not applied here: it is the report rate limit of CellularDetectionHandler.
 */
fun CellularMonitor.applyThresholds(thresholds: com.flockyou.data.CellularThresholds) {
    val effective = com.flockyou.detection.config.ThresholdMapping.cellular(thresholds)
    signalSpikeThresholdDbm = effective.signalSpikeDbm
    rapidSwitchCountStationary = effective.rapidSwitchCountStationary
    rapidSwitchCountMoving = effective.rapidSwitchCountMoving
    trustedCellThreshold = effective.trustedCellVisits
}
