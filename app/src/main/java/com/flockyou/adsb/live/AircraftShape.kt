package com.flockyou.adsb.live

/**
 * Which symbol an aircraft gets on the map. Taken from what the aircraft says it is (the
 * ADS-B emitter category) and, when it sent none, from the type in the built-in registry
 * list. Never guessed from speed or altitude: an aircraft that says nothing keeps the
 * plain symbol ([UNKNOWN]).
 */
enum class AircraftShape(
    /** Size of the symbol relative to the plain one. */
    val scale: Float,
    /** For the legend and screen readers. */
    val label: String,
) {
    HELICOPTER(1.05f, "Helicopter"),
    SMALL_PLANE(0.85f, "Small plane"),
    AIRLINER(1.25f, "Airliner or other large aircraft"),
    UNKNOWN(1f, "Type not sent");

    /**
     * Right half of the symbol seen from above, nose up and first, in units of the symbol's
     * radius (x to the right, y down); mirrored for the left half.
     */
    val outline: Array<FloatArray>
        get() = when (this) {
            // Rounded cabin, thin tail boom, a short stabiliser at its end; the rotor is drawn over it
            HELICOPTER -> arrayOf(
                floatArrayOf(0f, -0.66f), floatArrayOf(0.22f, -0.5f), floatArrayOf(0.28f, -0.12f), floatArrayOf(0.2f, 0.2f),
                floatArrayOf(0.07f, 0.34f), floatArrayOf(0.06f, 0.82f), floatArrayOf(0.3f, 0.82f), floatArrayOf(0.3f, 1f),
                floatArrayOf(0f, 1f),
            )
            // Straight wing set forward, narrow body, small tailplane: a light single
            SMALL_PLANE -> arrayOf(
                floatArrayOf(0f, -1f), floatArrayOf(0.13f, -0.8f), floatArrayOf(0.15f, -0.42f), floatArrayOf(1f, -0.38f),
                floatArrayOf(1f, -0.1f), floatArrayOf(0.15f, -0.04f), floatArrayOf(0.1f, 0.62f), floatArrayOf(0.42f, 0.68f),
                floatArrayOf(0.42f, 0.88f), floatArrayOf(0f, 0.94f),
            )
            // Long body, swept wing with an engine ahead of it, swept tailplane
            AIRLINER -> arrayOf(
                floatArrayOf(0f, -1f), floatArrayOf(0.11f, -0.84f), floatArrayOf(0.13f, -0.26f), floatArrayOf(0.34f, -0.12f),
                floatArrayOf(0.34f, -0.34f), floatArrayOf(0.48f, -0.34f), floatArrayOf(0.48f, -0.02f), floatArrayOf(1f, 0.34f),
                floatArrayOf(1f, 0.52f), floatArrayOf(0.13f, 0.2f), floatArrayOf(0.11f, 0.68f), floatArrayOf(0.44f, 0.92f),
                floatArrayOf(0.44f, 1f), floatArrayOf(0f, 0.9f),
            )
            // The plain symbol: a swept wing without detail
            UNKNOWN -> arrayOf(
                floatArrayOf(0f, -1f), floatArrayOf(0.16f, -0.4f), floatArrayOf(1f, 0.2f), floatArrayOf(1f, 0.42f),
                floatArrayOf(0.16f, 0.18f), floatArrayOf(0.13f, 0.68f), floatArrayOf(0.42f, 0.9f), floatArrayOf(0.42f, 1f),
                floatArrayOf(0f, 0.86f),
            )
        }

    companion object {
        /** Centre of the helicopter's rotor (y, in radii) and the length of a blade. */
        const val ROTOR_HUB_Y = -0.12f
        const val ROTOR_REACH = 0.95f

        /**
         * @param category emitter category as decoded ("A1".."C7"; RTCA DO-260B table 2-14, the
         *   names are in [AdsbText.category]): A1 light (under 15,500 lb), A2 small (15,500 to
         *   75,000 lb), A3 large, A4 large with high wake vortex, A5 heavy (over 300,000 lb),
         *   A7 rotorcraft, B1 glider, B4 ultralight. "A0" and the like mean "no information".
         * @param registryType FAA type of the aircraft from the built-in list ("Rotorcraft",
         *   "Fixed wing single engine", ...); null when the aircraft is not on it.
         */
        fun of(category: String?, registryType: String? = null): AircraftShape {
            when (category?.trim()?.uppercase()) {
                "A7" -> return HELICOPTER
                "A1", "A2", "B1", "B4" -> return SMALL_PLANE
                "A3", "A4", "A5" -> return AIRLINER
            }
            return when (registryType?.trim()?.lowercase()) {
                "rotorcraft", "gyroplane" -> HELICOPTER
                "fixed wing single engine", "glider", "weight-shift-control", "powered parachute" -> SMALL_PLANE
                // A multi-engine fixed wing is anything from a light twin to an airliner
                else -> UNKNOWN
            }
        }
    }
}
