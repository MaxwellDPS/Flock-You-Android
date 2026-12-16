package com.flockyou.adsb.track

import com.flockyou.adsb.decode.AirspeedType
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
    /** Airspeed in knots and its kind, from velocity messages that carry airspeed instead of ground speed. */
    val airspeedKt: Int? = null,
    val airspeedType: AirspeedType? = null,
    /** Mode A code as four octal digits, when the aircraft sent a status message. */
    val squawk: String? = null,
    /** Emergency state 0-7 from the same message (0 = none); see [com.flockyou.adsb.decode.AdsbMessage.AircraftStatus]. */
    val emergencyState: Int? = null,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val messageCount: Int = 0,
    /**
     * True once [AircraftTracker.Config.minMessagesToConfirm] messages have been heard. Until
     * then the address may be a decoding error and the aircraft is left out of
     * [AircraftTracker.snapshot] unless asked for.
     */
    val confirmed: Boolean = false,
    /** Recent positions, oldest first, at most [AircraftTracker.Config.trailLength]. */
    val trail: List<TrackPoint> = emptyList(),
) {
    /** ICAO address as six upper-case hex digits, as aircraft registries print it. */
    val icaoHex: String get() = String.format(Locale.ROOT, "%06X", icao)
}
