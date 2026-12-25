package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.Detection
import com.flockyou.detection.framework.DistinctPlaces
import com.flockyou.service.SightingSeriesReply
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.util.CopyText
import java.time.ZoneId

// "Where your phone was" on the linked-pattern page. A stored position is the phone's, so every
// text here says so. Pure functions (LinkedPatternPlacesTest). Nothing is logged or saved.

/** One place; [id] is its number in the list and holds no position. */
@Immutable
data class PatternPlace(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val label: String,
    val detail: String
)

/** @property note what the places do not cover, or why there are none */
@Immutable
data class PatternPlaces(val places: List<PatternPlace> = emptyList(), val note: String? = null)

internal const val NO_POSITIONS_NOTE =
    "No positions are stored for this pattern, so there is no map. Positions are kept when " +
        "\"Store location with detections\" is on (Settings, Data and retention)."

/** Stored positions of the members, joined when they are within 50 m of the first one of a place. */
internal fun memberPlaces(members: List<Detection>): PatternPlaces {
    val groups = ArrayList<MutableList<Detection>>()
    for (d in members) {
        val lat = d.latitude ?: continue
        val lon = d.longitude ?: continue
        val group = groups.firstOrNull { g ->
            DistinctPlaces.haversineMeters(g[0].latitude!!, g[0].longitude!!, lat, lon) <= DistinctPlaces.DEFAULT_RADIUS_METERS
        }
        if (group != null) group.add(d) else groups.add(mutableListOf(d))
    }
    if (groups.isEmpty()) return PatternPlaces(note = if (members.isEmpty()) null else NO_POSITIONS_NOTE)
    val without = members.size - groups.sumOf { it.size }
    return PatternPlaces(
        places = groups.mapIndexed { i, g ->
            place(i, g[0].latitude!!, g[0].longitude!!, memberKindsLine(g))
        },
        note = if (without > 0) "${CopyText.count(without, "detection")} ${if (without == 1) "has" else "have"} no stored position." else null
    )
}

/**
 * The places of a following pattern. The pattern itself only carries how many there were, so they
 * are worked out again from the sightings the scanning service still holds, with the same rule
 * ([DistinctPlaces]). When that gives another number, the note says so.
 *
 * @param loaded false while the service has not answered yet
 * @param reply null when it did not answer
 */
internal fun followingPlaces(
    member: Detection,
    countedPlaces: Int?,
    reply: SightingSeriesReply?,
    loaded: Boolean,
    zone: ZoneId = ZoneId.systemDefault()
): PatternPlaces {
    if (!loaded) return PatternPlaces(note = "Loading places...")
    val points = reply?.points.orEmpty().filter { it.hasLocation }.sortedBy { it.timestamp }
        .map { DistinctPlaces.Point(it.timestamp, it.latitude!!, it.longitude!!) }
    val found = DistinctPlaces
        .anchorIndices(points, DistinctPlaces.DEFAULT_RADIUS_METERS, DistinctPlaces.DEFAULT_MIN_INTERVAL_MS)
        .map { points[it] }
    if (found.isNotEmpty()) {
        return PatternPlaces(
            places = found.mapIndexed { i, p ->
                place(i, p.latitude, p.longitude, "First seen here ${UiTimeFormat.format(p.timestamp, "MMM d, HH:mm", zone = zone)}")
            },
            note = if (countedPlaces != null && countedPlaces != found.size) {
                "The pattern counted ${CopyText.count(countedPlaces, "place")}. " +
                    "${found.size} can be worked out from the sightings still in memory."
            } else null
        )
    }
    val why = when {
        reply == null -> "The scanning service did not answer, so the separate places can't be shown."
        reply.locationsWithheld ->
            "The separate places are not shown, because \"Store location with detections\" is off."
        else -> "The separate places are kept in memory only and are no longer there."
    }
    val lat = member.latitude
    val lon = member.longitude
    if (lat == null || lon == null) return PatternPlaces(note = why)
    return PatternPlaces(listOf(place(0, lat, lon, "The one position stored with this detection")), why)
}

private fun place(index: Int, lat: Double, lon: Double, detail: String) =
    PatternPlace("place_${index + 1}", lat, lon, "Place ${index + 1}", detail)
