package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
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
    /** Marker snippet; see [mapMarkerSnippet]. */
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
        snippet = mapMarkerSnippet(macAddress, ssid, deviceName)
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

// ---------------------------------------------------------------------------------------------
// Identifier labels. The macAddress column is not always a hardware address (see
// [DetectionAddress]): raw-frame and sniffer findings store a synthetic key, cellular rows an
// internal UUID, Wi-Fi Aware Remote ID a peer token. These helpers name what it holds.
// ---------------------------------------------------------------------------------------------

private val UUID_SHAPE = Regex("^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$")

/**
 * Label and value for the macAddress column of a detection: "MAC" for a hardware address,
 * "Source key" for a synthetic row key, "ID" for a UUID or any other token; null when blank.
 */
internal fun mapIdentifierLabel(value: String?): Pair<String, String>? {
    val trimmed = value?.trim()
    if (trimmed.isNullOrEmpty()) return null
    val label = when {
        DetectionAddress.isDeviceAddress(trimmed) -> "MAC"
        DetectionAddress.isSyntheticKey(trimmed) -> "Source key"
        UUID_SHAPE.matches(trimmed) -> "ID"
        else -> "ID"
    }
    return label to trimmed
}

/**
 * Marker snippet. A hardware address is shown as before; otherwise the SSID or device name comes
 * before a synthetic key / UUID, and the key is shown with its label when nothing else is left.
 * "Unknown" only when there is no identifier at all.
 */
internal fun mapMarkerSnippet(macAddress: String?, ssid: String?, deviceName: String?): String {
    DetectionAddress.deviceAddressOrNull(macAddress)?.let { return it }
    ssid?.takeIf { it.isNotBlank() }?.let { return it }
    deviceName?.takeIf { it.isNotBlank() }?.let { return it }
    mapIdentifierLabel(macAddress)?.let { (label, value) -> return "$label $value" }
    return "Unknown"
}

/**
 * One-line identifier for a detection row (map chrome, group sheet).
 *
 * Advanced mode: every identifier, labelled ("MAC aa:bb:..", "Source key probe-for:..",
 * "SSID home"). Simple mode: a hardware address, else the SSID before a synthetic key or UUID,
 * else the labelled key; null when the detection has no identifier.
 */
internal fun mapIdentifierLine(macAddress: String?, ssid: String?, advanced: Boolean): String? {
    val key = mapIdentifierLabel(macAddress)
    val ssidValue = ssid?.takeIf { it.isNotBlank() }
    if (advanced) {
        return listOfNotNull(key?.let { "${it.first} ${it.second}" }, ssidValue?.let { "SSID $it" })
            .joinToString(" · ")
            .ifEmpty { null }
    }
    if (key != null && key.first == "MAC") return "MAC ${key.second}"
    ssidValue?.let { return "SSID $it" }
    return key?.let { "${it.first} ${it.second}" }
}
