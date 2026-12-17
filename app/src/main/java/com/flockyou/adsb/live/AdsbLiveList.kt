package com.flockyou.adsb.live

/**
 * Order and filter of the aircraft list and the map layer. Pure.
 *
 * Order: aircraft that are detections first (most severe first), then aircraft with a
 * position, then those without; inside each group by callsign, then address. Not by "last
 * heard", so rows do not jump every second.
 */
object AdsbLiveList {
    fun ordered(aircraft: List<LiveAircraft>): List<LiveAircraft> =
        aircraft.sortedWith(
            compareByDescending<LiveAircraft> { it.flaggedLevel?.severity ?: -1 }
                .thenBy { !it.hasPosition }
                .thenBy { it.callsign == null }
                .thenBy { it.callsign ?: "" }
                .thenBy { it.icaoHex }
        )

    /**
     * The optional range limit: filters what is drawn and listed, not what is received.
     * Aircraft that sent no position stay, and so do detections; without a phone position every
 * aircraft stays.
     */
    fun withinRange(
        aircraft: List<LiveAircraft>, limitKm: Int?, userLat: Double?, userLon: Double?
    ): List<LiveAircraft> {
        if (limitKm == null || userLat == null || userLon == null) return aircraft
        val limitM = limitKm * 1000.0
        return aircraft.filter {
            val lat = it.latitude; val lon = it.longitude
            it.flaggedLevel != null || lat == null || lon == null || AdsbText.distanceM(userLat, userLon, lat, lon) <= limitM
        }
    }
}
