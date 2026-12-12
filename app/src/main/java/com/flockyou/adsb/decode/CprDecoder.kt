package com.flockyou.adsb.decode

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor

/** A latitude / longitude in degrees (WGS 84). */
data class GeoPoint(val lat: Double, val lon: Double)

/**
 * Compact Position Reporting (CPR) decoding, airborne and surface, global and local.
 *
 * Formulas from J. Sun, "The 1090 Megahertz Riddle", 2nd ed., TU Delft OPEN, 2021,
 * chapters "Airborne position" and "Surface position"
 * (https://mode-s.org/1090mhz/content/ads-b/3-airborne-position.html,
 * https://mode-s.org/1090mhz/content/ads-b/4-surface-position.html); DO-260B A.1.7.
 *
 * Airborne zones span 360°, surface zones 90°: a surface position needs a reference
 * (receiver or last known position) to pick the right quadrant even when decoded globally.
 */
object CprDecoder {

    /** Number of latitude zones between the equator and a pole. */
    private const val NZ = 15

    /** Number of longitude zones at [lat] (the NL function). */
    fun numberOfLongitudeZones(lat: Double): Int {
        if (lat == 0.0) return 59
        if (abs(lat) == 87.0) return 2
        if (abs(lat) > 87.0) return 1
        val a = 1.0 - cos(PI / (2.0 * NZ))
        val b = cos(PI / 180.0 * abs(lat))
        return floor(2.0 * PI / acos(1.0 - a / (b * b))).toInt()
    }

    private fun mod(x: Double, y: Double): Double = x - y * floor(x / y)

    private fun mod(x: Int, y: Int): Int = ((x % y) + y) % y

    /**
     * Global airborne decoding from an even and an odd message of the same aircraft.
     * [latestIsOdd] says which of the two arrived last; its latitude is used.
     * Returns null when the two lie in different longitude zone bands (wait for a new pair),
     * or when a latitude falls outside -90..90 (a corrupt or mismatched pair: the raw
     * latitudes span 0..360, and only 0..90 and 270..360 are real positions).
     */
    fun globalAirborne(even: CprPosition, odd: CprPosition, latestIsOdd: Boolean): GeoPoint? {
        val candidate = globalLatitudes(even, odd, zoneSpan = 360.0) ?: return null
        val (latEven, latOdd) = normaliseAirborne(candidate.first) to normaliseAirborne(candidate.second)
        if (!isValidLatitude(latEven) || !isValidLatitude(latOdd)) return null
        if (numberOfLongitudeZones(latEven) != numberOfLongitudeZones(latOdd)) return null
        val lat = if (latestIsOdd) latOdd else latEven
        val lon = globalLongitude(even, odd, lat, latestIsOdd, zoneSpan = 360.0)
        return GeoPoint(lat, normaliseLongitude(lon))
    }

    /**
     * Global surface decoding. [reference] (receiver or last known position) picks the
     * northern or southern latitude and the longitude quadrant nearest to it.
     *
     * The hemisphere is chosen once and applied to both the even and the odd latitude, so the
     * longitude zone check compares NL at the latitudes actually decoded: NL depends on |lat|,
     * and a southern latitude (lat - 90) has a different NL from its northern twin.
     */
    fun globalSurface(even: CprPosition, odd: CprPosition, latestIsOdd: Boolean, reference: GeoPoint): GeoPoint? {
        val (latEvenNorth, latOddNorth) = globalLatitudes(even, odd, zoneSpan = 90.0) ?: return null
        val latNorth = if (latestIsOdd) latOddNorth else latEvenNorth
        val offset = listOf(0.0, -90.0).minBy { abs(latNorth + it - reference.lat) }
        val latEven = latEvenNorth + offset
        val latOdd = latOddNorth + offset
        if (!isValidLatitude(latEven) || !isValidLatitude(latOdd)) return null
        if (numberOfLongitudeZones(latEven) != numberOfLongitudeZones(latOdd)) return null
        val lat = if (latestIsOdd) latOdd else latEven
        val lonBase = globalLongitude(even, odd, lat, latestIsOdd, zoneSpan = 90.0)
        val lon = (0 until 4)
            .map { normaliseLongitude(lonBase + 90.0 * it) }
            .minBy { angularDistance(it, reference.lon) }
        return GeoPoint(lat, lon)
    }

    private fun globalLatitudes(even: CprPosition, odd: CprPosition, zoneSpan: Double): Pair<Double, Double>? {
        if (even.format != CprFormat.EVEN || odd.format != CprFormat.ODD) return null
        val dLatEven = zoneSpan / (4 * NZ)
        val dLatOdd = zoneSpan / (4 * NZ - 1)
        val j = floor(59.0 * even.latFraction - 60.0 * odd.latFraction + 0.5).toInt()
        val latEven = dLatEven * (mod(j, 60) + even.latFraction)
        val latOdd = dLatOdd * (mod(j, 59) + odd.latFraction)
        return latEven to latOdd
    }

    private fun globalLongitude(even: CprPosition, odd: CprPosition, lat: Double, latestIsOdd: Boolean, zoneSpan: Double): Double {
        val nl = numberOfLongitudeZones(lat)
        val f = if (latestIsOdd) 1 else 0
        val ni = maxOf(nl - f, 1)
        val m = floor(even.lonFraction * (nl - 1) - odd.lonFraction * nl + 0.5).toInt()
        val lonFraction = if (latestIsOdd) odd.lonFraction else even.lonFraction
        return (zoneSpan / ni) * (mod(m, ni) + lonFraction)
    }

    /**
     * Local decoding of one message against a [reference] that is known to be within half a
     * zone: about 180 NM airborne, 45 NM on the surface. The caller decides whether the
     * reference is close enough; a wrong reference gives a wrong position, not an error.
     * Returns null when the decoded latitude falls outside -90..90.
     */
    fun local(cpr: CprPosition, reference: GeoPoint, surface: Boolean): GeoPoint? {
        val zoneSpan = if (surface) 90.0 else 360.0
        val f = if (cpr.format == CprFormat.ODD) 1 else 0
        val dLat = zoneSpan / (4 * NZ - f)
        val j = floor(reference.lat / dLat) +
            floor(mod(reference.lat, dLat) / dLat - cpr.latFraction + 0.5)
        val lat = dLat * (j + cpr.latFraction)
        if (!isValidLatitude(lat)) return null
        val dLon = zoneSpan / maxOf(numberOfLongitudeZones(lat) - f, 1)
        val m = floor(reference.lon / dLon) +
            floor(mod(reference.lon, dLon) / dLon - cpr.lonFraction + 0.5)
        val lon = dLon * (m + cpr.lonFraction)
        return GeoPoint(lat, normaliseLongitude(lon))
    }

    private fun normaliseAirborne(lat: Double): Double = if (lat >= 270.0) lat - 360.0 else lat

    private fun isValidLatitude(lat: Double): Boolean = lat in -90.0..90.0

    private fun normaliseLongitude(lon: Double): Double {
        val l = mod(lon + 180.0, 360.0) - 180.0
        return if (l == -180.0) 180.0 else l
    }

    private fun angularDistance(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }
}
