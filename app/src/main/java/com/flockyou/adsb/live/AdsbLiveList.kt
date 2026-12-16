package com.flockyou.adsb.live

/**
 * Order and filter of the aircraft list and the map layer. Pure.
 *
 * Order: aircraft with a position first, then those without; inside each group by callsign,
 * then address. Not by "last heard", so rows do not jump every second.
 */
object AdsbLiveList {
    fun ordered(aircraft: List<LiveAircraft>): List<LiveAircraft> =
        aircraft.sortedWith(
            compareBy<LiveAircraft> { !it.hasPosition }
                .thenBy { it.callsign == null }
                .thenBy { it.callsign ?: "" }
                .thenBy { it.icaoHex }
        )

    /**
     * The optional range limit: filters what is drawn and listed, not what is received.
     * Aircraft that sent no position stay; without a phone position every aircraft stays.
     */
    fun withinRange(
        aircraft: List<LiveAircraft>, limitKm: Int?, userLat: Double?, userLon: Double?
    ): List<LiveAircraft> {
        if (limitKm == null || userLat == null || userLon == null) return aircraft
        val limitM = limitKm * 1000.0
        return aircraft.filter {
            val lat = it.latitude; val lon = it.longitude
            lat == null || lon == null || AdsbText.distanceM(userLat, userLon, lat, lon) <= limitM
        }
    }
}
