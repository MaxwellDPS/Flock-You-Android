package com.flockyou.adsb.decode

import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Decodes ADS-B extended squitters (DF 17, and DF 18 with control field 0) into
 * [AdsbMessage]s. Pure Kotlin: no Android types, no clock, no state.
 *
 * Field layouts follow RTCA DO-260B as presented in J. Sun, "The 1090 Megahertz Riddle",
 * 2nd ed., TU Delft OPEN, 2021 (https://mode-s.org/1090mhz/), chapters "Aircraft
 * identification", "Airborne position", "Surface position" and "Airborne velocity".
 * Bit numbers below are 0-based frame bits; the ME field is bits 32-87.
 *
 * The decoder does not check parity: pass only frames whose [Crc24.remainder] is 0
 * (or that [Crc24.repairSingleBit] fixed). Frames of other formats return null.
 */
object AdsbDecoder {

    /** Callsign character set, 6 bits per character ('#' = not used). */
    private const val CALLSIGN_CHARS =
        "#ABCDEFGHIJKLMNOPQRSTUVWXYZ##### ###############0123456789######"

    private const val ME = 32

    fun decode(frame: ModeSFrame): AdsbMessage? {
        if (frame.bitLength != ModeSFrame.LONG_BITS) return null
        val df = frame.downlinkFormat
        // DF 18 control field 0 = ADS-B from a non-transponder device with a 24-bit ICAO address.
        // Other control fields carry anonymous or TIS-B addresses; not decoded here.
        if (df == 18 && frame.bits(5, 3) != 0L) return null
        if (df != 17 && df != 18) return null
        val icao = frame.bits(8, 24).toInt()
        val tc = frame.bits(ME, 5).toInt()
        return when (tc) {
            in 1..4 -> identification(frame, icao, tc)
            in 5..8 -> surfacePosition(frame, icao, tc)
            in 9..18 -> airbornePosition(frame, icao, tc, AltitudeSource.BAROMETRIC)
            19 -> velocity(frame, icao, tc)
            in 20..22 -> airbornePosition(frame, icao, tc, AltitudeSource.GNSS)
            28 -> aircraftStatus(frame, icao, tc)
            else -> AdsbMessage.Other(icao, tc)
        }
    }

    private fun identification(frame: ModeSFrame, icao: Int, tc: Int): AdsbMessage {
        val ca = frame.bits(ME + 5, 3).toInt()
        val set = 'A' + (4 - tc) // TC 4 = set A ... TC 1 = set D
        val callsign = buildString {
            for (i in 0 until 8) {
                val c = CALLSIGN_CHARS[frame.bits(ME + 8 + 6 * i, 6).toInt()]
                append(if (c == '#') ' ' else c)
            }
        }.trimEnd()
        return AdsbMessage.Identification(icao, tc, "$set$ca", callsign)
    }

    /**
     * Type code 28. Subtype 1: emergency state in ME bits 8-10, then the 13-bit Mode A identity
     * code in ME bits 11-23 in the order C1 A1 C2 A2 C4 A4 X B1 D1 B2 D2 B4 D4 (ICAO Annex 10
     * Vol IV, 3.1.2.6.7.1, the ID field of DF 5/21). Layout and the published test frame
     * (8DA2C1B6E112B600000000760759: state 0, code 6513) checked against pyModeS
     * (github.com/junzis/pyModeS, decoder/bds/bds61.py, _idcode.py, tests/test_bds61.py).
     * Subtype 2 (ACAS resolution advisory) is not decoded.
     */
    private fun aircraftStatus(frame: ModeSFrame, icao: Int, tc: Int): AdsbMessage {
        if (frame.bits(ME + 5, 3) != 1L) return AdsbMessage.Other(icao, tc)
        return AdsbMessage.AircraftStatus(
            icao = icao,
            typeCode = tc,
            emergencyState = frame.bits(ME + 8, 3).toInt(),
            squawk = squawk(frame.bits(ME + 11, 13).toInt()),
        )
    }

    /** 13-bit identity code (C1 A1 C2 A2 C4 A4 X B1 D1 B2 D2 B4 D4, first bit highest) to four octal digits ABCD. */
    internal fun squawk(idCode: Int): String {
        fun bit(position: Int) = (idCode ushr (12 - position)) and 1
        val a = (bit(5) shl 2) or (bit(3) shl 1) or bit(1)
        val b = (bit(11) shl 2) or (bit(9) shl 1) or bit(7)
        val c = (bit(4) shl 2) or (bit(2) shl 1) or bit(0)
        val d = (bit(12) shl 2) or (bit(10) shl 1) or bit(8)
        return "$a$b$c$d"
    }

    private fun cpr(frame: ModeSFrame): CprPosition = CprPosition(
        format = if (frame.bits(ME + 21, 1) == 1L) CprFormat.ODD else CprFormat.EVEN,
        latCpr = frame.bits(ME + 22, 17).toInt(),
        lonCpr = frame.bits(ME + 39, 17).toInt(),
    )

    private fun airbornePosition(frame: ModeSFrame, icao: Int, tc: Int, source: AltitudeSource): AdsbMessage {
        val altField = frame.bits(ME + 8, 12).toInt()
        val altitude = when (source) {
            AltitudeSource.BAROMETRIC -> barometricAltitude(altField)
            // GNSS height (HAE) is sent in metres for type codes 20-22.
            AltitudeSource.GNSS -> if (altField == 0) null else (altField * FEET_PER_METRE).roundToInt()
        }
        return AdsbMessage.AirbornePosition(
            icao = icao,
            typeCode = tc,
            altitudeFt = altitude,
            altitudeSource = source,
            surveillanceStatus = frame.bits(ME + 5, 2).toInt(),
            cpr = cpr(frame),
        )
    }

    /**
     * 12-bit altitude field: with the Q bit (fifth bit from the end, mask 0x10) set, the other
     * 11 bits are N and altitude = 25 * N - 1000 ft. With Q clear the value is in 100 ft Gillham
     * code, which is rare above 50 175 ft only and is not decoded here (null). 0 = no altitude.
     */
    internal fun barometricAltitude(field: Int): Int? {
        if (field == 0) return null
        if (field and 0x10 == 0) return null
        val n = ((field and 0xFE0) ushr 1) or (field and 0x0F)
        return 25 * n - 1000
    }

    private fun surfacePosition(frame: ModeSFrame, icao: Int, tc: Int): AdsbMessage {
        val movement = frame.bits(ME + 5, 7).toInt()
        val trackValid = frame.bits(ME + 12, 1) == 1L
        val track = frame.bits(ME + 13, 7).toInt()
        return AdsbMessage.SurfacePosition(
            icao = icao,
            typeCode = tc,
            groundSpeedKt = surfaceSpeed(movement),
            trackDeg = if (trackValid) track * 360.0 / 128.0 else null,
            cpr = cpr(frame),
        )
    }

    /** Movement field to knots (non-linear quantisation, DO-260B table 2-18). */
    internal fun surfaceSpeed(movement: Int): Double? = when (movement) {
        0 -> null
        1 -> 0.0
        in 2..8 -> 0.125 + 0.125 * (movement - 2)
        in 9..12 -> 1.0 + 0.25 * (movement - 9)
        in 13..38 -> 2.0 + 0.5 * (movement - 13)
        in 39..93 -> 15.0 + (movement - 39)
        in 94..108 -> 70.0 + 2.0 * (movement - 94)
        in 109..123 -> 100.0 + 5.0 * (movement - 109)
        124 -> 175.0
        else -> null
    }

    private fun velocity(frame: ModeSFrame, icao: Int, tc: Int): AdsbMessage {
        val subtype = frame.bits(ME + 5, 3).toInt()
        val scale = if (subtype == 2 || subtype == 4) 4 else 1
        var groundSpeed: Double? = null
        var track: Double? = null
        var heading: Double? = null
        var airspeed: Int? = null
        var airspeedType: AirspeedType? = null
        when (subtype) {
            1, 2 -> {
                val vew = frame.bits(ME + 14, 10).toInt()
                val vns = frame.bits(ME + 25, 10).toInt()
                if (vew != 0 && vns != 0) {
                    // Sign bit 1 = west (east-west) and south (north-south).
                    val east = (vew - 1) * scale * (if (frame.bits(ME + 13, 1) == 1L) -1 else 1)
                    val north = (vns - 1) * scale * (if (frame.bits(ME + 24, 1) == 1L) -1 else 1)
                    groundSpeed = sqrt((east * east + north * north).toDouble())
                    track = (Math.toDegrees(atan2(east.toDouble(), north.toDouble())) + 360.0) % 360.0
                }
            }
            3, 4 -> {
                if (frame.bits(ME + 13, 1) == 1L) {
                    heading = frame.bits(ME + 14, 10) * 360.0 / 1024.0
                }
                val as10 = frame.bits(ME + 25, 10).toInt()
                if (as10 != 0) {
                    airspeed = (as10 - 1) * scale
                    airspeedType = if (frame.bits(ME + 24, 1) == 1L) AirspeedType.TRUE else AirspeedType.INDICATED
                }
            }
            else -> return AdsbMessage.Other(icao, tc)
        }
        val vr = frame.bits(ME + 37, 9).toInt()
        val verticalRate = if (vr == 0) null else (vr - 1) * 64 * (if (frame.bits(ME + 36, 1) == 1L) -1 else 1)
        val dAlt = frame.bits(ME + 49, 7).toInt()
        val difference = if (dAlt == 0) null else (dAlt - 1) * 25 * (if (frame.bits(ME + 48, 1) == 1L) -1 else 1)
        return AdsbMessage.Velocity(
            icao = icao,
            typeCode = tc,
            subtype = subtype,
            groundSpeedKt = groundSpeed,
            trackDeg = track,
            headingDeg = heading,
            airspeedKt = airspeed,
            airspeedType = airspeedType,
            verticalRateFpm = verticalRate,
            verticalRateSource = if (frame.bits(ME + 35, 1) == 1L) VerticalRateSource.BAROMETRIC else VerticalRateSource.GNSS,
            gnssBaroDifferenceFt = difference,
        )
    }

    private const val FEET_PER_METRE = 3.28084
}
