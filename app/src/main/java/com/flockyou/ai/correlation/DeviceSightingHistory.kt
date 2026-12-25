package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stable id for a correlated threat: the same correlation type over the same set of
 * detections always yields the same id, so a dismissed banner stays dismissed, expanded
 * state survives the next analysis pass, and repeat alerts can be suppressed.
 */
internal fun stableCorrelationId(prefix: String, memberIds: Collection<String>): String {
    val key = prefix + "|" + memberIds.distinct().sorted().joinToString("|")
    return "$prefix-${UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8))}"
}

/**
 * Per-device sighting history (place + time) used for following detection.
 *
 * Keyed by stored row. BLE rows are one per address (a rotating tracker has one row per
 * address; CrossDomainAnalyzer joins them through the TrackerFollowingLedger), and the history
 * is recorded on every sighting. Each
 * device keeps a list of "stops": consecutive sightings within [mergeRadiusMeters] of the
 * last stop only extend that stop's time span, a sighting further away starts a new stop.
 *
 * Bounded: at most [maxStopsPerDevice] stops per device, at most [maxDevices] devices
 * (least recently seen evicted first), and stops older than [maxAgeMs] are pruned.
 * Thread-safe.
 */
internal class DeviceSightingHistory(
    private val maxStopsPerDevice: Int = 50,
    private val maxDevices: Int = 1_000,
    private val maxAgeMs: Long = 4 * 60 * 60 * 1000L,
    private val mergeRadiusMeters: Double = 50.0
) {
    data class Stop(
        val latitude: Double,
        val longitude: Double,
        val firstSeen: Long,
        val lastSeen: Long,
        /** Horizontal accuracy of the fix in metres; null when not known (treated as exact). */
        val accuracyMeters: Float? = null,
        /** When the phone last really moved, as known at the latest sighting; null without the sensor. */
        val lastMotionAt: Long? = null
    )

    /**
     * [ownDevice]: the latest sighting was of a device the user marked as theirs (exact
     * address); it is kept in the history but raises no following pattern.
     */
    data class DeviceHistory(
        val deviceKey: String,
        val latest: Detection,
        val stops: List<Stop>,
        val ownDevice: Boolean = false
    )

    private class Entry(@Volatile var latest: Detection) {
        @Volatile var ownDevice: Boolean = false
        val stops = ArrayDeque<Stop>()
    }

    private val devices = ConcurrentHashMap<String, Entry>()

    val size: Int get() = devices.size

    /**
     * Record one sighting of [deviceKey]. [latest] is the stored detection for the device
     * (used to report it); [latitude]/[longitude] and [timestamp] describe this sighting.
     * Sightings without a location still refresh [latest] but add no stop.
     */
    fun record(
        deviceKey: String,
        latest: Detection,
        latitude: Double?,
        longitude: Double?,
        timestamp: Long,
        ownDevice: Boolean = false,
        accuracyMeters: Float? = null,
        lastMotionAt: Long? = null
    ) {
        val entry = devices.computeIfAbsent(deviceKey) { Entry(latest) }
        entry.latest = latest
        entry.ownDevice = ownDevice
        if (latitude != null && longitude != null) {
            synchronized(entry) {
                val last = entry.stops.lastOrNull()
                if (last != null && haversineMeters(last.latitude, last.longitude, latitude, longitude) < mergeRadiusMeters) {
                    entry.stops[entry.stops.size - 1] =
                        extend(last, latitude, longitude, timestamp, accuracyMeters, lastMotionAt)
                } else {
                    entry.stops.addLast(Stop(latitude, longitude, timestamp, timestamp, accuracyMeters, lastMotionAt))
                    while (entry.stops.size > maxStopsPerDevice) entry.stops.removeFirst()
                }
            }
        }
        if (devices.size > maxDevices) evictLeastRecent()
    }

    /**
     * [last] with one more sighting at it. A better fix replaces a coarse one: left coarse, the
     * stop's error circle would swallow a real place inside it (DistinctPlaces.COARSE_FIX_METERS).
     * The newest motion time is kept, so moving on within the stop still counts as having moved;
     * once it is not known it stays unknown.
     */
    private fun extend(
        last: Stop, latitude: Double, longitude: Double, timestamp: Long, accuracyMeters: Float?, lastMotionAt: Long?
    ): Stop {
        val coarse = last.accuracyMeters
        val better = coarse != null && accuracyMeters != null && accuracyMeters < coarse &&
            coarse > com.flockyou.detection.framework.DistinctPlaces.COARSE_FIX_METERS
        return last.copy(
            latitude = if (better) latitude else last.latitude,
            longitude = if (better) longitude else last.longitude,
            accuracyMeters = if (better) accuracyMeters else coarse,
            lastSeen = maxOf(last.lastSeen, timestamp),
            lastMotionAt = if (last.lastMotionAt == null || lastMotionAt == null) null
            else maxOf(last.lastMotionAt, lastMotionAt)
        )
    }

    /** Snapshot of every device with at least one stop newer than the age limit. */
    fun snapshot(now: Long = System.currentTimeMillis()): List<DeviceHistory> {
        val cutoff = now - maxAgeMs
        return devices.entries.mapNotNull { (key, entry) ->
            val stops = synchronized(entry) { entry.stops.filter { it.lastSeen >= cutoff } }
            if (stops.isEmpty()) null else DeviceHistory(key, entry.latest, stops, entry.ownDevice)
        }
    }

    /** Keys of the devices whose latest sighting was of one the user marked as theirs, located or not. */
    fun ownDeviceKeys(): Set<String> = devices.entries.filter { it.value.ownDevice }.mapTo(HashSet()) { it.key }

    /** Drop stops older than the age limit and devices left with nothing. */
    fun prune(now: Long = System.currentTimeMillis()) {
        val cutoff = now - maxAgeMs
        devices.values.forEach { entry ->
            synchronized(entry) { entry.stops.removeAll { it.lastSeen < cutoff } }
        }
        devices.entries.removeIf { (_, entry) ->
            synchronized(entry) { entry.stops.isEmpty() } && entry.latest.lastSeenTimestamp < cutoff
        }
    }

    fun clear() = devices.clear()

    private fun evictLeastRecent() {
        val excess = devices.size - maxDevices
        if (excess <= 0) return
        devices.entries
            .map { it.key to lastActivity(it.value) }
            .sortedBy { it.second }
            .take(excess)
            .forEach { devices.remove(it.first) }
    }

    private fun lastActivity(entry: Entry): Long =
        synchronized(entry) { entry.stops.lastOrNull()?.lastSeen } ?: entry.latest.lastSeenTimestamp

    companion object {
        private const val EARTH_RADIUS_METERS = 6371000.0

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return EARTH_RADIUS_METERS * 2 * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}
