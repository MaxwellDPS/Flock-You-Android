package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import kotlin.math.floor

/**
 * Grid clustering of the detection markers on the map. Pure Kotlin (no Android types) so it
 * runs on [kotlinx.coroutines.Dispatchers.Default] and in plain unit tests.
 *
 * Grouping thresholds are the ones the map used before: below zoom [MAP_INDIVIDUAL_ZOOM]
 * detections closer than about [MAP_CLUSTER_CELL_DEGREES] (roughly 100 m) share one marker;
 * from [MAP_INDIVIDUAL_ZOOM] up every detection has its own marker. The old pairwise search
 * (O(n^2)) is replaced by fixed-size grid buckets (O(n)). The cell size is fixed in degrees,
 * as the old radius was, so the on-screen radius at zoom z is
 * `MAP_CLUSTER_CELL_DEGREES * 256 * 2^z / 360` pixels.
 */

/** From this zoom level up every detection gets its own marker (same threshold as before). */
internal const val MAP_INDIVIDUAL_ZOOM = 15

/** Grid cell edge in degrees; the old cluster radius (about 100 m at the equator). */
internal const val MAP_CLUSTER_CELL_DEGREES = 0.001

/** One detection with a position, reduced to what a marker needs. */
@Immutable
data class MapPoint(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val threatLevel: ThreatLevel,
    /** Marker title (device type). */
    val title: String,
    /** Marker snippet (MAC, else SSID, else "Unknown"). */
    val snippet: String
)

/**
 * One marker on the map: a single detection or a group of nearby ones.
 *
 * [id] is stable: a single detection keeps its own id ("p:<detection id>"), a group is keyed by
 * its grid cell ("c:<row>:<col>"), so adding a point elsewhere does not change it.
 */
@Immutable
data class MapCluster(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val highestThreatLevel: ThreatLevel,
    val members: List<MapPoint>
) {
    val count: Int get() = members.size
    val isSingle: Boolean get() = members.size == 1
}

/** Map a detection to a marker point; null when it has no position. */
internal fun Detection.toMapPoint(): MapPoint? {
    val lat = latitude ?: return null
    val lon = longitude ?: return null
    return MapPoint(
        id = id,
        latitude = lat,
        longitude = lon,
        threatLevel = threatLevel,
        title = deviceType.name.replace("_", " "),
        snippet = macAddress ?: ssid ?: "Unknown"
    )
}

/**
 * The clustering output only depends on whether [zoom] is below [MAP_INDIVIDUAL_ZOOM] (the grid
 * is fixed in degrees), so callers can collapse zoom levels to this value and skip recomputing
 * when the zoom changes on the same side of the threshold.
 */
internal fun effectiveClusterZoom(zoom: Int): Int =
    if (zoom >= MAP_INDIVIDUAL_ZOOM) MAP_INDIVIDUAL_ZOOM else MAP_INDIVIDUAL_ZOOM - 1

/**
 * Group [points] into markers for [zoom]. O(n): each point goes into the grid cell of
 * [cellDegrees] that contains it. The group's position is the mean of its members and its
 * colour the highest threat level among them (compared by [ThreatLevel.severity]).
 * Output order follows the first appearance of each cell in [points].
 */
internal fun clusterMarkers(
    points: List<MapPoint>,
    zoom: Int,
    cellDegrees: Double = MAP_CLUSTER_CELL_DEGREES
): List<MapCluster> {
    if (points.isEmpty()) return emptyList()
    if (zoom >= MAP_INDIVIDUAL_ZOOM || cellDegrees <= 0.0) {
        return points.map { single(it) }
    }

    val buckets = LinkedHashMap<Long, MutableList<MapPoint>>(points.size * 2)
    for (point in points) {
        val row = floor(point.latitude / cellDegrees).toLong()
        val col = floor(point.longitude / cellDegrees).toLong()
        val key = (row shl 32) or (col and 0xFFFF_FFFFL)
        buckets.getOrPut(key) { ArrayList(2) }.add(point)
    }

    val result = ArrayList<MapCluster>(buckets.size)
    for ((key, members) in buckets) {
        if (members.size == 1) {
            result.add(single(members[0]))
            continue
        }
        var latSum = 0.0
        var lonSum = 0.0
        var highest = members[0].threatLevel
        for (m in members) {
            latSum += m.latitude
            lonSum += m.longitude
            if (m.threatLevel.severity > highest.severity) highest = m.threatLevel
        }
        val row = key shr 32
        val col = key.toInt()
        result.add(
            MapCluster(
                id = "c:$row:$col",
                latitude = latSum / members.size,
                longitude = lonSum / members.size,
                highestThreatLevel = highest,
                members = members
            )
        )
    }
    return result
}

private fun single(point: MapPoint) = MapCluster(
    id = "p:${point.id}",
    latitude = point.latitude,
    longitude = point.longitude,
    highestThreatLevel = point.threatLevel,
    members = listOf(point)
)
