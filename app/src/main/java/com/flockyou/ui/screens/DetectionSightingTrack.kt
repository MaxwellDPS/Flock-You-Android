package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.service.SightingPoint
import com.flockyou.service.SightingSeries
import com.flockyou.service.SightingSeriesReply
import com.flockyou.ui.components.TimelineEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The sighting series of a detection as the detail screen shows it: one timeline dot per
// sighting and the track on the mini map. Pure functions (unit tested); the series itself comes
// from the scanning service's memory (MainViewModelDetail.kt, SightingSeries.kt).

/** Most dots drawn on the timeline; more sightings are thinned evenly over time. */
internal const val TIMELINE_MAX_DOTS = 60

/** Sightings closer together than this are one place on the track. */
internal const val TRACK_MIN_STEP_METERS = 5.0

/** A series that starts this long after the row was first seen does not cover its beginning. */
internal const val SERIES_START_SLACK_MS = 60_000L

/** One point of the track on the detail map. */
internal data class TrackPoint(val latitude: Double, val longitude: Double, val timestamp: Long)

/** True when [reply] holds a real series for the row: at least two sightings. */
internal fun hasSightingSeries(reply: SightingSeriesReply?): Boolean = reply != null && reply.points.size >= 2

/**
 * Timeline events of [detection]: one per sighting when the service holds the series (thinned
 * to [maxDots]), otherwise the first / last pair built from the stored row. Never invented:
 * with no series there are no dots in between.
 */
internal fun sightingTimelineEvents(
    detection: Detection,
    reply: SightingSeriesReply?,
    maxDots: Int = TIMELINE_MAX_DOTS
): List<TimelineEvent> {
    if (reply == null || !hasSightingSeries(reply)) return detectionTimelineEvents(detection)
    val points = SightingSeries.thin(reply.points.sortedBy { it.timestamp }, maxDots)
    return points.mapIndexed { index, point ->
        TimelineEvent(
            timestamp = point.timestamp,
            signalStrength = point.rssi,
            isActive = detection.isActive && index == points.lastIndex
        )
    }
}

/**
 * The located sightings in time order, as a track. Consecutive sightings at the same place
 * (within [minStepMeters]) are one point, so a parked hour is not sixty points. Empty when
 * fewer than two distinct places are known: one place is a marker, not a track.
 */
internal fun sightingTrack(reply: SightingSeriesReply?, minStepMeters: Double = TRACK_MIN_STEP_METERS): List<TrackPoint> {
    if (reply == null) return emptyList()
    val out = ArrayList<TrackPoint>()
    for (point in reply.points.sortedBy { it.timestamp }) {
        val lat = point.latitude ?: continue
        val lon = point.longitude ?: continue
        val last = out.lastOrNull()
        if (last != null && trackDistanceMeters(last.latitude, last.longitude, lat, lon) < minStepMeters) continue
        out.add(TrackPoint(lat, lon, point.timestamp))
    }
    return if (out.size >= 2) out else emptyList()
}

/**
 * What to tell the user about the series under the timeline, or null when the timeline shows
 * every sighting of the row.
 *
 * @param reply null: the service did not answer
 * @param loaded false while the request is still running (nothing is said yet)
 */
internal fun sightingHistoryNote(detection: Detection, reply: SightingSeriesReply?, loaded: Boolean): String? {
    if (!loaded || detection.seenCount <= 1) return null
    if (reply == null) {
        return "The individual sightings could not be read from the scanning service. Showing first and last seen."
    }
    val notes = ArrayList<String>(2)
    if (!hasSightingSeries(reply)) {
        notes += "The individual sightings are kept in memory only and are gone since scanning last restarted. " +
            "Showing first and last seen."
    } else {
        val first = reply.points.minOf { it.timestamp }
        if (first - detection.timestamp > SERIES_START_SLACK_MS) {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(first))
            notes += "Individual sightings are kept in memory only: those before $time are gone since scanning restarted."
        }
        if (reply.recorded > reply.points.size || reply.points.size > TIMELINE_MAX_DOTS) {
            val shown = minOf(reply.points.size, TIMELINE_MAX_DOTS)
            notes += "Showing $shown of ${maxOf(reply.recorded, reply.points.size)} recorded sightings, spread evenly over time."
        }
    }
    if (reply.locationsWithheld) {
        notes += "Where each sighting happened is not shown, because \"Store location with detections\" is off."
    }
    return notes.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/** "Track of 14 places, 09:12 to 10:47" under the detail map; null without a track. */
internal fun sightingTrackSummary(track: List<TrackPoint>): String? {
    if (track.size < 2) return null
    val format = SimpleDateFormat("HH:mm", Locale.getDefault())
    return "Track of ${track.size} places where it was seen, " +
        "${format.format(Date(track.first().timestamp))} to ${format.format(Date(track.last().timestamp))}"
}

private fun trackDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
        Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return 6_371_000.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
}
