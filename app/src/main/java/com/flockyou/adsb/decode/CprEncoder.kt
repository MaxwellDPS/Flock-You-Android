package com.flockyou.adsb.decode

import kotlin.math.floor

/**
 * Compact Position Reporting, encoding side (RTCA DO-260B A.1.7.3). The receiver never needs
 * it; it exists for the demo source and for tests, which must produce positions the decoder
 * accepts.
 */
object CprEncoder {
    fun airborne(position: GeoPoint, format: CprFormat): CprPosition = encode(position, format, 360.0)

    fun surface(position: GeoPoint, format: CprFormat): CprPosition = encode(position, format, 90.0)

    private fun encode(position: GeoPoint, format: CprFormat, span: Double): CprPosition {
        val i = if (format == CprFormat.ODD) 1 else 0
        val dLat = span / (60 - i)
        val yz = floor(CprPosition.CPR_SCALE * mod(position.lat, dLat) / dLat + 0.5)
        val rLat = dLat * (yz / CprPosition.CPR_SCALE + floor(position.lat / dLat))
        val zones = (CprDecoder.numberOfLongitudeZones(rLat) - i).coerceAtLeast(1)
        val dLon = span / zones
        val xz = floor(CprPosition.CPR_SCALE * mod(position.lon, dLon) / dLon + 0.5)
        return CprPosition(format, yz.toInt() and MASK, xz.toInt() and MASK)
    }

    private fun mod(x: Double, y: Double): Double = x - y * floor(x / y)

    private const val MASK = 0x1FFFF
}
