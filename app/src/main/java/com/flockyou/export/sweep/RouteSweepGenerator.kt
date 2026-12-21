package com.flockyou.export.sweep

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal object GeoMath {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(a)))
    }
}

/** A time at which the user's position is known, because a detection was located then. */
private data class Fix(val timeMs: Long, val latitude: Double, val longitude: Double, val detectionId: String)

private fun List<Detection>.fixes(): List<Fix> = mapNotNull { d ->
    val lat = d.latitude
    val lon = d.longitude
    if (lat == null || lon == null) null else Fix(d.lastSeenTimestamp, lat, lon, d.id)
}.sortedBy { it.timeMs }

/** The time ranges a sweep can be run over. */
object TripWindows {
    const val DEFAULT_TRIP_GAP_MS = 20 * 60_000L
    const val DEFAULT_MIN_TRAVEL_METERS = 200.0

    /** Local midnight until now. */
    fun today(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): SweepWindow {
        val start = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        return SweepWindow(start, nowMs, "Today")
    }

    fun lastHours(nowMs: Long, hours: Int): SweepWindow =
        SweepWindow(nowMs - hours * 3_600_000L, nowMs, "Last $hours hours")

    fun custom(startMs: Long, endMs: Long): SweepWindow =
        SweepWindow(minOf(startMs, endMs), maxOf(startMs, endMs), "Custom range")

    /**
     * The most recent trip, found from the located detections alone (the app keeps no GPS track).
     *
     * Located sightings are put in time order and cut wherever two neighbours are more than
     * [gapMs] apart. The newest run in which the user moved at least [minTravelMeters] from where
     * the run began is the last trip. Returns null when no run shows movement.
     */
    fun lastTrip(
        detections: List<Detection>,
        nowMs: Long,
        gapMs: Long = DEFAULT_TRIP_GAP_MS,
        minTravelMeters: Double = DEFAULT_MIN_TRAVEL_METERS
    ): SweepWindow? {
        val fixes = detections.fixes().filter { it.timeMs <= nowMs }
        if (fixes.isEmpty()) return null

        var runEnd = fixes.lastIndex
        while (runEnd >= 0) {
            var runStart = runEnd
            while (runStart > 0 && fixes[runStart].timeMs - fixes[runStart - 1].timeMs <= gapMs) runStart--
            val origin = fixes[runStart]
            val travelled = (runStart..runEnd).maxOf {
                GeoMath.haversineMeters(origin.latitude, origin.longitude, fixes[it].latitude, fixes[it].longitude)
            }
            if (travelled >= minTravelMeters) {
                return SweepWindow(origin.timeMs, fixes[runEnd].timeMs, "Last trip")
            }
            runEnd = runStart - 1
        }
        return null
    }
}

/**
 * Builds a [RouteSweepReport] from detection rows. Pure Kotlin, no Android types.
 *
 * What a row can and cannot say: the database keeps one row per device with its first-seen time
 * ([Detection.timestamp]), last-seen time, sighting count, and the location of the most recent
 * located sighting only. There is no per-sighting history and no GPS track. So:
 *
 *  - A row is in the window when its first or last sighting falls inside it.
 *  - Its stored location is put on the trace only when the last sighting is inside the window.
 *  - Where the user was when a device was FIRST seen is estimated from other rows located at
 *    about that time. A WiFi/Bluetooth device whose first and last sightings are then further
 *    apart than radio range allows cannot be a fixed installation: it moved with the user.
 */
object RouteSweepGenerator {

    data class Options(
        /**
         * Beyond WiFi/BLE reception range on both sides of a device, so one fixed device cannot
         * explain both sightings. Was 300 m: on an out-and-back drive (Pixel 9 Pro XL,
         * 2026-12-18) three parked devices passed twice were listed at 328, 332 and 375 m.
         */
        val followerSeparationMeters: Double = 500.0,
        /**
         * Least time between the separated sightings. A device in a vehicle on the same road is
         * far apart within a minute or two (same drive: 545 m in 64 s, 653 m in 50 s, 1.8 km
         * in 129 s) and is then gone; that is traffic, not a follower.
         */
        val followerMinSpanMs: Long = 5 * 60_000L,
        /** How far in time another located detection may be and still stand in for the user's position. */
        val positionMaxSkewMs: Long = 3 * 60_000L,
        /**
         * A first-sighting position taken from a single fix on one side of it (no fix on the
         * other side to interpolate with) is used only this close in time. At motorway speed
         * the user covers 5 km in [positionMaxSkewMs]; a point that far off made a car passed
         * once "seen at points 5 km apart" (drive audit 2026-12-20). Between two fixes the
         * position is interpolated, which follows the route. One minute: at most 1.8 km off
         * at motorway speed instead of 5.4 km; the follower rule also needs five minutes between
         * the points, which a car passed once does not have.
         */
        val positionSingleFixSkewMs: Long = 60_000L,
        val topThreatLimit: Int = 10
    )

    private val FOLLOWING_METHODS = setOf(DetectionMethod.TRACKER_FOLLOWING, DetectionMethod.WIFI_FOLLOWING)
    private val SHORT_RANGE_PROTOCOLS = setOf(DetectionProtocol.WIFI, DetectionProtocol.BLUETOOTH_LE)

    fun generate(
        detections: List<Detection>,
        window: SweepWindow,
        nowMs: Long,
        options: Options = Options(),
        /** Devices the user registered as their own travel with them by design; never listed as followers. */
        isOwnDevice: (Detection) -> Boolean = { false }
    ): RouteSweepReport {
        val entries = detections
            .filter { it.timestamp in window || it.lastSeenTimestamp in window }
            .map { d ->
                val located = d.latitude != null && d.longitude != null && d.lastSeenTimestamp in window
                SweepEntry(
                    detection = d,
                    novelty = if (d.timestamp >= window.startMs) Novelty.NEW else Novelty.PREVIOUSLY_SEEN,
                    pointTimeMs = if (located) d.lastSeenTimestamp else null
                )
            }
            .sortedBy { it.pointTimeMs ?: it.detection.timestamp.coerceAtLeast(window.startMs) }

        val trace = entries
            .filter { it.hasPoint }
            .map { e ->
                TracePoint(
                    latitude = e.detection.latitude!!,
                    longitude = e.detection.longitude!!,
                    timeMs = e.pointTimeMs!!,
                    detectionId = e.detection.id,
                    label = labelOf(e.detection),
                    threatLevel = e.detection.threatLevel
                )
            }
            .sortedBy { it.timeMs }

        val pathLength = trace.zipWithNext().sumOf { (a, b) ->
            GeoMath.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        }

        val followers = findFollowers(
            entries.map { it.detection }.filterNot(isOwnDevice), detections.fixes(), options
        )

        val byProtocol = DetectionProtocol.values()
            .associateWith { p -> entries.count { it.detection.protocol == p } }
            .filterValues { it > 0 }
        val byThreat = ThreatLevel.values()
            .sortedByDescending { it.severity }
            .associateWith { level -> entries.count { it.detection.threatLevel == level } }
            .filterValues { it > 0 }

        val topThreats = entries.map { it.detection }
            .filter { it.threatLevel.severity > ThreatLevel.INFO.severity }
            .sortedWith(
                compareByDescending<Detection> { it.threatLevel.severity }
                    .thenByDescending { it.threatScore }
                    .thenByDescending { it.lastSeenTimestamp }
            )
            .take(options.topThreatLimit)

        val unlocated = entries.size - trace.size
        val caveats = buildList {
            add(
                "The app stores one record per device: first-seen time, last-seen time and the location of its " +
                    "most recent located sighting. It does not keep a GPS track. The trace joins detection " +
                    "locations in time order and is not the exact path travelled."
            )
            add(
                "Points marked estimated are where the user was when the device was first seen, taken from " +
                    "other detections located within ${options.positionMaxSkewMs / 60_000} minutes of that time."
            )
            if (unlocated > 0) {
                add(
                    "$unlocated of ${entries.size} detections have no location for this window (recorded " +
                        "without a GPS fix, location storage off, or seen again after the window ended) and " +
                        "are counted but not drawn."
                )
            }
            add("A device listed as a possible follower is a lead to check, not proof of surveillance.")
        }

        return RouteSweepReport(
            window = window,
            generatedAtMs = nowMs,
            entries = entries,
            trace = trace,
            pathLengthMeters = pathLength,
            countsByProtocol = byProtocol,
            countsByThreatLevel = byThreat,
            newCount = entries.count { it.novelty == Novelty.NEW },
            previouslySeenCount = entries.count { it.novelty == Novelty.PREVIOUSLY_SEEN },
            followers = followers,
            topThreats = topThreats,
            caveats = caveats
        )
    }

    /** Label for lists and map points: name, else SSID, else MAC, else the device type. */
    fun labelOf(d: Detection): String =
        d.deviceName?.takeIf { it.isNotBlank() }
            ?: d.ssid?.takeIf { it.isNotBlank() }
            ?: d.macAddress?.takeIf { it.isNotBlank() }
            ?: d.deviceType.displayName

    /** Rows that describe the same physical device share an identity. */
    internal fun identityOf(d: Detection): String =
        d.macAddress?.takeIf { it.isNotBlank() }?.let { "mac:${it.uppercase()}" }
            ?: d.ssid?.takeIf { it.isNotBlank() }?.let { "ssid:$it" }
            ?: "id:${d.id}"

    private fun findFollowers(inWindow: List<Detection>, fixes: List<Fix>, options: Options): List<FollowerFinding> {
        return inWindow.groupBy(::identityOf).mapNotNull { (identity, rows) ->
            val points = rows
                .filter { it.protocol in SHORT_RANGE_PROTOCOLS }
                .flatMap { sightingPoints(it, fixes, options) }
                .distinct()
                .sortedBy { it.timeMs }
            val separation = maxSeparation(points)

            val evidence = buildSet {
                val span = if (points.isEmpty()) 0L else points.last().timeMs - points.first().timeMs
                if (separation >= options.followerSeparationMeters && span >= options.followerMinSpanMs) {
                    add(FollowerEvidence.SEPARATED_SIGHTINGS)
                }
                if (rows.any { it.detectionMethod in FOLLOWING_METHODS }) add(FollowerEvidence.DETECTOR_FLAGGED)
            }
            if (evidence.isEmpty()) return@mapNotNull null

            val worst = rows.maxByOrNull { it.threatLevel.severity * 1000 + it.threatScore }!!
            FollowerFinding(
                identity = identity,
                label = labelOf(worst),
                deviceType = worst.deviceType,
                protocol = worst.protocol,
                threatLevel = worst.threatLevel,
                evidence = evidence,
                points = points,
                maxSeparationMeters = separation,
                firstSeenMs = rows.minOf { it.timestamp },
                lastSeenMs = rows.maxOf { it.lastSeenTimestamp },
                detectionIds = rows.map { it.id }
            )
        }.sortedWith(
            compareByDescending<FollowerFinding> { it.threatLevel.severity }
                .thenByDescending { it.maxSeparationMeters }
        )
    }

    private fun sightingPoints(d: Detection, fixes: List<Fix>, options: Options): List<SightingPoint> {
        val points = ArrayList<SightingPoint>(2)
        val lat = d.latitude
        val lon = d.longitude
        if (lat != null && lon != null) {
            points += SightingPoint(lat, lon, d.lastSeenTimestamp, estimated = false)
        }
        // The first sighting's own location was overwritten by later ones; recover it from where
        // the user was at that moment, according to some OTHER located detection.
        if (d.seenCount > 1 && d.lastSeenTimestamp > d.timestamp) {
            positionAt(fixes, d.timestamp, d.id, options)?.let { (lat0, lon0) ->
                points += SightingPoint(lat0, lon0, d.timestamp, estimated = true)
            }
        }
        return points
    }

    /**
     * Where the user was at [timeMs] according to other rows' fixes: interpolated between the
     * nearest fix before and after (each within [Options.positionMaxSkewMs]), or the nearest
     * single fix when it is within [Options.positionSingleFixSkewMs]; null otherwise.
     */
    private fun positionAt(fixes: List<Fix>, timeMs: Long, excludeId: String, options: Options): Pair<Double, Double>? {
        val near = fixes.filter { it.detectionId != excludeId && abs(it.timeMs - timeMs) <= options.positionMaxSkewMs }
        val before = near.filter { it.timeMs <= timeMs }.maxByOrNull { it.timeMs }
        val after = near.filter { it.timeMs >= timeMs }.minByOrNull { it.timeMs }
        if (before != null && after != null) {
            if (after.timeMs == before.timeMs) return before.latitude to before.longitude
            val f = (timeMs - before.timeMs).toDouble() / (after.timeMs - before.timeMs)
            return (before.latitude + (after.latitude - before.latitude) * f) to
                (before.longitude + (after.longitude - before.longitude) * f)
        }
        val single = before ?: after ?: return null
        return if (abs(single.timeMs - timeMs) <= options.positionSingleFixSkewMs) single.latitude to single.longitude else null
    }

    private fun maxSeparation(points: List<SightingPoint>): Double {
        var max = 0.0
        for (i in points.indices) {
            for (j in i + 1 until points.size) {
                val d = GeoMath.haversineMeters(
                    points[i].latitude, points[i].longitude, points[j].latitude, points[j].longitude
                )
                if (d > max) max = d
            }
        }
        return max
    }
}
