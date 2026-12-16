package com.flockyou.adsb.decode

import kotlin.math.floor

/**
 * CPR encoder for tests: builds the even or odd message of a known position, so decoder tests
 * can use positions the published vectors do not cover (southern hemisphere, NL boundaries).
 *
 * Encoding as in J. Sun, "The 1090 Megahertz Riddle", 2nd ed., TU Delft OPEN, 2021,
 * chapter "Airborne position" (https://mode-s.org/1090mhz/content/ads-b/3-airborne-position.html),
 * DO-260B A.1.7, with the 17-bit fraction taken over the zone sizes [CprDecoder] decodes with:
 * 360° zones airborne, 90° zones on the surface.
 */
object CprTestEncoder {
    private const val NZ = 15
    private const val SCALE = 131072.0

    private fun mod(x: Double, y: Double): Double = x - y * floor(x / y)

    fun encode(lat: Double, lon: Double, format: CprFormat, surface: Boolean): CprPosition {
        val span = if (surface) 90.0 else 360.0
        val i = if (format == CprFormat.ODD) 1 else 0
        val dLat = span / (4 * NZ - i)
        val yz = floor(SCALE * mod(lat, dLat) / dLat + 0.5)
        val rLat = dLat * (yz / SCALE + floor(lat / dLat))
        val dLon = span / maxOf(CprDecoder.numberOfLongitudeZones(rLat) - i, 1)
        val xz = floor(SCALE * mod(lon, dLon) / dLon + 0.5)
        return CprPosition(format, mod(yz, SCALE).toInt(), mod(xz, SCALE).toInt())
    }
}
