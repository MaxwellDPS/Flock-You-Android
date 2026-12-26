package com.flockyou.adsb.live

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Wording of the aircraft screens (design-system cards "aircraft on the map", "aircraft
 * sheet", "aircraft receiver"). Pure, so every phrase and empty state is unit tested. A value
 * that was not sent is never shown as 0 or a dash: the caller gets null and prints the words
 * the card gives for that row.
 */
object AdsbText {
    const val NOT_SENT = "not sent"
    const val ALTITUDE_UNKNOWN = "altitude unknown"
    const val COVERAGE =
        "Shows only aircraft that broadcast ADS-B on 1090 MHz. An empty map does not mean an empty sky."
    const val COVERAGE_MORE =
        "Many light aircraft and helicopters use other systems this receiver cannot hear. Reception also " +
            "needs a clear view of the sky: try a window or go outside."
    const val NOT_AUTHENTICATED =
        "ADS-B is not authenticated and can be faked. Treat what you see here as an indication, not proof."
    const val PRIVACY =
        "Everything here comes from the aircraft's own broadcast, and a registrant from the law-enforcement list " +
            "built into the app. Nothing is looked up online unless you tap \"Load picture\", " +
            "which sends that aircraft's address to public aircraft sites. Your position is not stored with it."
    const val NO_POSITION_ROW = "No position sent. Not on the map."
    const val NO_POSITION_NOTE =
        "This aircraft has not broadcast a position. Flock You does not guess one from signal strength."
    const val DEMO_NOTE = "Demo traffic made up by the app. These are not real aircraft."

    private const val FT_TO_M = 0.3048
    private const val KT_TO_KMH = 1.852

    fun grouped(n: Long): String = String.format(Locale.US, "%,d", n)
    fun grouped(n: Int): String = grouped(n.toLong())

    /** "1 aircraft", "5 aircraft", "1 message", "3 messages". */
    fun count(n: Int, noun: String): String = when {
        noun == "aircraft" -> "${grouped(n)} aircraft"
        n == 1 -> "1 $noun"
        else -> "${grouped(n)} ${noun}s"
    }

    /** "3 s", "2 min", "1 h 5 min". */
    fun duration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "${s / 3600} h ${(s % 3600) / 60} min"
        }
    }

    fun ago(seconds: Long): String = "${duration(seconds)} ago"

    /** Map label and list row, line 2: "34,000 ft · 450 kt", "on ground · 12 kt", "altitude unknown". */
    fun altitudeAndSpeed(aircraft: LiveAircraft, withUnknownAltitude: Boolean = true): String = listOfNotNull(
        when {
            aircraft.onGround == true -> "on ground"
            aircraft.altitudeFt != null -> "${grouped(aircraft.altitudeFt)} ft"
            withUnknownAltitude -> ALTITUDE_UNKNOWN
            else -> null
        },
        aircraft.groundSpeedKt?.let { "${it.roundToInt()} kt" },
    ).joinToString(" · ")

    /** Line 3 of the map label: "2 s ago", or "Position 45 s old" once it is stale. */
    fun positionAgeLine(ageS: Long): String =
        if (ageS >= LiveAircraft.STALE_POSITION_S) "Position ${duration(ageS)} old" else ago(ageS)

    /** The age chip of the sheet: "Position 1 s ago" / "Position 45 s old". */
    fun positionChip(ageS: Long): String =
        if (ageS >= LiveAircraft.STALE_POSITION_S) "Position ${duration(ageS)} old" else "Position ${ago(ageS)}"

    /** Second line of a list row: "000A01 · 34,000 ft · 450 kt"; says when no callsign was sent. */
    fun rowDetail(aircraft: LiveAircraft): String {
        val lead = if (aircraft.callsign != null) aircraft.icaoHex else "callsign not sent"
        val rest = altitudeAndSpeed(aircraft, withUnknownAltitude = aircraft.callsign == null || aircraft.hasPosition)
        return if (rest.isEmpty()) lead else "$lead · $rest"
    }

    fun altitude(aircraft: LiveAircraft): Pair<String, String?>? = when {
        aircraft.onGround == true -> "on the ground" to null
        aircraft.altitudeFt == null -> null
        else -> "${grouped(aircraft.altitudeFt)} ft · ${grouped((aircraft.altitudeFt * FT_TO_M / 10).roundToInt() * 10)} m" to
            when (aircraft.altitudeSource) { "BAROMETRIC" -> "barometric"; "GNSS" -> "GNSS"; else -> null }
    }

    fun speed(knots: Double?): String? = knots?.let { "${it.roundToInt()} kt · ${(it * KT_TO_KMH).roundToInt()} km/h" }

    /** "180° S". */
    fun direction(degrees: Double?): String? = degrees?.let {
        val d = ((it % 360) + 360) % 360
        "${d.roundToInt() % 360}° ${compass(d)}"
    }

    fun compass(degrees: Double): String {
        val points = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return points[(((degrees % 360) + 360) % 360 / 45.0).roundToInt() % 8]
    }

    /** "−800 ft/min · descending", "+1,200 ft/min · climbing", "0 ft/min · level". */
    fun verticalRate(fpm: Int?): String? = fpm?.let {
        when {
            it > 0 -> "+${grouped(it)} ft/min · climbing"
            it < 0 -> "−${grouped(abs(it))} ft/min · descending"
            else -> "0 ft/min · level"
        }
    }

    /**
     * Emitter category with its name (ICAO Doc 9871 table A-2-8, as listed in "The 1090 MHz
     * Riddle", J. Sun, chapter "Aircraft identification and category": set A-D from the type
     * code, number from the category field).
     */
    fun category(code: String?): String? {
        if (code == null) return null
        val name = when (code) {
            "A1" -> "light aircraft"
            "A2" -> "small aircraft"
            "A3" -> "large aircraft"
            "A4" -> "large aircraft, high vortex"
            "A5" -> "heavy aircraft"
            "A6" -> "high performance aircraft"
            "A7" -> "rotorcraft"
            "B1" -> "glider or sailplane"
            "B2" -> "lighter than air"
            "B3" -> "parachutist or skydiver"
            "B4" -> "ultralight, hang glider or paraglider"
            "B6" -> "unmanned aircraft"
            "B7" -> "space vehicle"
            "C1" -> "emergency surface vehicle"
            "C2" -> "service surface vehicle"
            "C3" -> "point obstacle"
            "C4" -> "cluster obstacle"
            "C5" -> "line obstacle"
            else -> if (code.length == 2 && code[1] == '0') "no category information" else "reserved"
        }
        return "$code · $name"
    }

    /** Emergency state of the aircraft status message (DO-260B 2.2.3.2.7.8.1.1); null for none. */
    fun emergency(state: Int?): String? = when (state) {
        null, 0 -> null
        1 -> "general emergency"
        2 -> "medical emergency"
        3 -> "minimum fuel"
        4 -> "no communications"
        5 -> "unlawful interference"
        6 -> "downed aircraft"
        else -> "reserved"
    }

    /** "14 km NE", "800 m S" from the phone to the aircraft. */
    fun fromYou(userLat: Double, userLon: Double, lat: Double, lon: Double): String {
        val m = distanceM(userLat, userLon, lat, lon)
        val distance = if (m < 1000) "${(m / 10).roundToLong() * 10} m" else "${(m / 1000).roundToLong()} km"
        return "$distance ${compass(bearingDeg(userLat, userLon, lat, lon))}"
    }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2); val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** One sentence for a screen reader: callsign or address, state, altitude, speed, position age. */
    fun spoken(aircraft: LiveAircraft, extraS: Long = 0L): String = buildString {
        // "Helicopter N881SD", "Small plane ...": the map symbol in words; "Aircraft" when it sent no type
        val kind = when (AircraftShape.of(aircraft.category, aircraft.leAircraftType)) {
            AircraftShape.HELICOPTER -> "Helicopter"
            AircraftShape.SMALL_PLANE -> "Small plane"
            AircraftShape.AIRLINER -> "Large aircraft"
            AircraftShape.UNKNOWN -> "Aircraft"
        }
        append(if (aircraft.callsign != null) "$kind ${aircraft.callsign}" else "$kind address ${aircraft.icaoHex}")
        append(", ")
        append(
            when (aircraft.onGround) { true -> "on the ground"; false -> "in the air"; null -> "no position sent" }
        )
        if (aircraft.onGround != true) append(", ").append(aircraft.altitudeFt?.let { "${grouped(it)} feet" } ?: ALTITUDE_UNKNOWN)
        aircraft.groundSpeedKt?.let { append(", ${it.roundToInt()} knots") }
        aircraft.positionAgeS?.let { append(", position ${duration(it + extraS)} old") }
    }

    private const val EARTH_RADIUS_M = 6_371_000.0
}
