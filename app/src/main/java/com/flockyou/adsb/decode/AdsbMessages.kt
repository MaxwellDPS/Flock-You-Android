package com.flockyou.adsb.decode

/** The CPR format bit F: even (0) or odd (1). */
enum class CprFormat { EVEN, ODD }

/** Where a reported altitude comes from. */
enum class AltitudeSource {
    /** Pressure altitude, type codes 9-18. */
    BAROMETRIC,

    /** GNSS height, type codes 20-22. */
    GNSS,
}

/** Source of a vertical rate (VrSrc bit). */
enum class VerticalRateSource { GNSS, BAROMETRIC }

/** Kind of airspeed in velocity subtypes 3 and 4. */
enum class AirspeedType { INDICATED, TRUE }

/** CPR-encoded position, 17 bits each, as fractions of a zone (0 ≤ value < 1). */
data class CprPosition(val format: CprFormat, val latCpr: Int, val lonCpr: Int) {
    val latFraction: Double get() = latCpr / CPR_SCALE
    val lonFraction: Double get() = lonCpr / CPR_SCALE

    companion object {
        /** 2^17: CPR fields are 17-bit fractions. */
        const val CPR_SCALE = 131072.0
    }
}

/** A decoded ADS-B extended squitter (DF 17, or DF 18 with an ICAO address). */
sealed class AdsbMessage {
    /** 24-bit ICAO aircraft address. */
    abstract val icao: Int

    /** Type code, ME bits 1-5. */
    abstract val typeCode: Int

    /** Type codes 1-4: callsign and emitter category. */
    data class Identification(
        override val icao: Int,
        override val typeCode: Int,
        /** Emitter category such as "A3" (set A-D from the type code, number from CA); "A0" etc. mean no information. */
        val category: String,
        /** Callsign with trailing spaces removed; may be empty. */
        val callsign: String,
    ) : AdsbMessage()

    /** Type codes 9-18 and 20-22. */
    data class AirbornePosition(
        override val icao: Int,
        override val typeCode: Int,
        /** Altitude in feet; null when the aircraft sent none or it is in a form not decoded here. */
        val altitudeFt: Int?,
        val altitudeSource: AltitudeSource,
        /** Surveillance status, 0-3 (3 = SPI). */
        val surveillanceStatus: Int,
        val cpr: CprPosition,
    ) : AdsbMessage()

    /** Type codes 5-8: on the ground. */
    data class SurfacePosition(
        override val icao: Int,
        override val typeCode: Int,
        /** Ground speed in knots; null when not available. Above 175 kt is reported as 175. */
        val groundSpeedKt: Double?,
        /** Ground track in degrees from true north; null when the status bit says invalid. */
        val trackDeg: Double?,
        val cpr: CprPosition,
    ) : AdsbMessage()

    /** Type code 19. */
    data class Velocity(
        override val icao: Int,
        override val typeCode: Int,
        /** 1-2 ground speed, 3-4 airspeed (2 and 4 are the supersonic scales). */
        val subtype: Int,
        val groundSpeedKt: Double?,
        /** Track over ground, degrees from true north (subtypes 1-2). */
        val trackDeg: Double?,
        /** Heading, degrees from magnetic north (subtypes 3-4), when available. */
        val headingDeg: Double?,
        val airspeedKt: Int?,
        val airspeedType: AirspeedType?,
        /** Feet per minute, negative when descending; null when not available. */
        val verticalRateFpm: Int?,
        val verticalRateSource: VerticalRateSource,
        /** GNSS height minus barometric altitude in feet; null when not available. */
        val gnssBaroDifferenceFt: Int?,
    ) : AdsbMessage()

    /** Type code 28, subtype 1: emergency / priority status and the Mode A code. */
    data class AircraftStatus(
        override val icao: Int,
        override val typeCode: Int,
        /**
         * Emergency state, 0-7 (DO-260B 2.2.3.2.7.8.1.1): 0 none, 1 general, 2 lifeguard / medical,
         * 3 minimum fuel, 4 no communications, 5 unlawful interference, 6 downed aircraft, 7 reserved.
         */
        val emergencyState: Int,
        /** Mode A code ("squawk") as four octal digits, e.g. "7500". */
        val squawk: String,
    ) : AdsbMessage()

    /** A valid ADS-B frame of a type code this decoder does not interpret yet. */
    data class Other(override val icao: Int, override val typeCode: Int) : AdsbMessage()
}
