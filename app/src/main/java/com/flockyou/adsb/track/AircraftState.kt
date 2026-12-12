package com.flockyou.adsb.track

import com.flockyou.adsb.decode.AltitudeSource
import com.flockyou.adsb.decode.GeoPoint
import java.util.Locale

/** A decoded position with the time it was received. */
data class TrackPoint(val position: GeoPoint, val altitudeFt: Int?, val atMs: Long)

/**
 * What is currently known about one aircraft, built only from what it broadcast.
 * Immutable: the tracker replaces the whole object on every update.
 */
data class AircraftState(
    /** 24-bit ICAO address. */
    val icao: Int,
    val callsign: String? = null,
    val category: String? = null,
    val position: GeoPoint? = null,
    val positionAtMs: Long? = null,
    val onGround: Boolean = false,
    val altitudeFt: Int? = null,
    val altitudeSource: AltitudeSource? = null,
    val groundSpeedKt: Double? = null,
    val trackDeg: Double? = null,
    val headingDeg: Double? = null,
    val verticalRateFpm: Int? = null,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val messageCount: Int = 0,
    /** Recent positions, oldest first, at most [AircraftTracker.Config.trailLength]. */
    val trail: List<TrackPoint> = emptyList(),
) {
    /** ICAO address as six upper-case hex digits, as aircraft registries print it. */
    val icaoHex: String get() = String.format(Locale.ROOT, "%06X", icao)
}
