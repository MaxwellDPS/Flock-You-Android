package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.decode.AltitudeSource
import com.flockyou.adsb.decode.CprEncoder
import com.flockyou.adsb.decode.CprFormat
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.decode.VerticalRateSource
import com.flockyou.adsb.live.AdsbSourceKind
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

/**
 * Made-up traffic around a centre, for looking at the aircraft screens without a receiver.
 * It produces the same message objects the decoder would, so the tracker, the snapshot and
 * every screen run as they do with a real receiver. Addresses 000A01-000A0B are in a block
 * ICAO has not allocated to any state; callsigns start with TEST.
 *
 * One aircraft of each state the screens distinguish: in the air, descending, position going
 * stale with no callsign and no altitude, low and circling, on the ground, altitude but no
 * position, almost nothing sent, and two that are heard too rarely to be shown. Two more fly
 * the patterns the surveillance-aircraft rules look for, so demo traffic raises those
 * detections end to end (stored as test data, never alerted; AdsbDetections.kt):
 *  - 000A0A orbits over the centre (the phone) at low altitude: an orbit detection after about
 *    four minutes (1.5 laps of a 1.2 km circle at 90 kt);
 *  - 000A0B flies low, slow passes back and forth along a 4 km line next to the centre, the
 *    speed-enforcement pattern: a detection after about five and a half minutes (four passes).
 */
class DemoAdsbSource(
    private val centre: () -> GeoPoint,
    private val tickMs: Long = 500L,
) : AdsbMessageSource {
    override val kind = AdsbSourceKind.DEMO

    private class Flight(
        val icao: Int,
        val callsign: String?,
        val category: String,
        var north: Double, // metres from the centre
        var east: Double,
        var trackDeg: Double,
        val speedKt: Double,
        var altitudeFt: Int?,
        val altitudeSource: AltitudeSource = AltitudeSource.BAROMETRIC,
        val verticalRateFpm: Int = 0,
        val turnDegPerS: Double = 0.0,
        val onGround: Boolean = false,
        /** Sends positions for this many seconds, then none for the same time, and again. */
        val positionOnOffS: Int = 0,
        /** Back and forth along a line (speed-enforcement pattern) instead of flying on. */
        val shuttle: Shuttle? = null,
    ) {
        /** Heading the shuttle is turning to; null while flying straight. */
        var turningTo: Double? = null
    }

    /**
     * Passes along a line through ([centreNorth], [centreEast]) on [axisDeg], turning round
     * (to the right, at [turnDegPerS]) once more than [halfLengthM] past the centre.
     */
    private class Shuttle(
        val centreNorth: Double,
        val centreEast: Double,
        val axisDeg: Double,
        val halfLengthM: Double,
        val turnDegPerS: Double,
    )

    override suspend fun run(onMessage: (message: AdsbMessage, repaired: Boolean) -> Unit) {
        val origin = centre()
        val flights = listOf(
            Flight(0x000A01, "TEST123", "A3", -30_000.0, -40_000.0, 60.0, 450.0, 34_000),
            Flight(0x000A02, "TEST456", "A3", 25_000.0, 8_000.0, 180.0, 280.0, 12_500, verticalRateFpm = -800),
            Flight(0x000A03, null, "A0", -5_000.0, 30_000.0, 300.0, 310.0, null, positionOnOffS = 45),
            Flight(0x000A04, "TEST789", "A7", 3_000.0, -2_000.0, 0.0, 95.0, 2_400, AltitudeSource.GNSS, turnDegPerS = 3.0),
            Flight(0x000A05, "TEST321", "A3", -8_000.0, -6_000.0, 90.0, 12.0, null, onGround = true),
            // Orbit over the phone: circle of about 1.2 km round a point 300 m north of it
            // (starts due east of that point heading south, turning right)
            Flight(
                0x000A0A, "TEST987", "A1", ORBIT_CENTRE_NORTH_M, ORBIT_RADIUS_M, 180.0, ORBIT_SPEED_KT, 1_500,
                turnDegPerS = Math.toDegrees(ORBIT_SPEED_KT * KT_TO_MPS / ORBIT_RADIUS_M)
            ),
            // Speed-enforcement pattern: passes north and south along a 4 km line 400 m east of
            // the phone, low and slow, turning round at each end
            Flight(
                0x000A0B, "TEST246", "A1", -SHUTTLE_HALF_LENGTH_M, SHUTTLE_EAST_M, 0.0, 95.0, 1_200,
                shuttle = Shuttle(0.0, SHUTTLE_EAST_M, 0.0, SHUTTLE_HALF_LENGTH_M, turnDegPerS = 9.0)
            ),
        )
        var tick = 0L
        while (true) {
            val seconds = tick * tickMs / 1000.0
            val odd = tick % 2 == 1L
            for (f in flights) {
                advance(f, tickMs / 1000.0)
                val position = offset(origin, f.north, f.east)
                val format = if (odd) CprFormat.ODD else CprFormat.EVEN
                val sendsPosition = f.positionOnOffS == 0 || (seconds.toLong() / f.positionOnOffS) % 2 == 0L
                if (f.onGround) {
                    onMessage(AdsbMessage.SurfacePosition(f.icao, 7, f.speedKt, f.trackDeg, CprEncoder.surface(position, format)), false)
                } else {
                    if (sendsPosition) {
                        onMessage(
                            AdsbMessage.AirbornePosition(
                                f.icao, if (f.altitudeSource == AltitudeSource.GNSS) 20 else 11,
                                f.altitudeFt, f.altitudeSource, 0, CprEncoder.airborne(position, format)
                            ), false
                        )
                    }
                    if (odd) onMessage(velocity(f), false)
                }
                if (f.callsign != null && tick % 10 == 0L) {
                    onMessage(AdsbMessage.Identification(f.icao, 4, f.category, f.callsign), false)
                }
            }
            // Altitude but never a usable position: only even position messages get through
            if (!odd) {
                onMessage(
                    AdsbMessage.AirbornePosition(
                        0x000A06, 11, 8_000, AltitudeSource.BAROMETRIC, 0,
                        CprEncoder.airborne(offset(origin, 60_000.0, 60_000.0), CprFormat.EVEN)
                    ), false
                )
            }
            if (tick % 10 == 0L) onMessage(AdsbMessage.Identification(0x000A06, 4, "A1", "TEST654"), false)
            // Heard, but nothing it sends is decoded
            if (tick % 6 == 0L) onMessage(AdsbMessage.Other(0x000A07, 31), false)
            // Heard once in a long while: never confirmed, counted as held back
            if (tick % 100 == 0L) onMessage(AdsbMessage.Other(0x000A08, 31), false)
            if (tick % 100 == 50L) onMessage(AdsbMessage.Other(0x000A09, 31), false)
            tick++
            delay(tickMs)
        }
    }

    /** Turns a shuttle round past each end of its line, then flies straight along the line again. */
    private fun shuttle(f: Flight, s: Shuttle, dtS: Double) {
        val target = f.turningTo
        if (target != null) {
            val left = (target - f.trackDeg + 360.0) % 360.0
            val step = s.turnDegPerS * dtS
            if (left <= step || left > 359.0) {
                f.trackDeg = target
                f.turningTo = null
            } else {
                f.trackDeg = (f.trackDeg + step) % 360.0
            }
            return
        }
        val rad = Math.toRadians(s.axisDeg)
        val along = (f.north - s.centreNorth) * cos(rad) + (f.east - s.centreEast) * sin(rad)
        val outbound = Math.abs(((f.trackDeg - s.axisDeg + 540.0) % 360.0) - 180.0) < 90.0
        if (outbound && along > s.halfLengthM) f.turningTo = (s.axisDeg + 180.0) % 360.0
        if (!outbound && along < -s.halfLengthM) f.turningTo = s.axisDeg % 360.0
    }

    private fun velocity(f: Flight) = AdsbMessage.Velocity(
        icao = f.icao, typeCode = 19, subtype = 1,
        groundSpeedKt = f.speedKt, trackDeg = f.trackDeg, headingDeg = null,
        airspeedKt = null, airspeedType = null,
        verticalRateFpm = f.verticalRateFpm, verticalRateSource = VerticalRateSource.BAROMETRIC,
        gnssBaroDifferenceFt = null,
    )

    private fun advance(f: Flight, dtS: Double) {
        f.shuttle?.let { shuttle(f, it, dtS) }
        f.trackDeg = (f.trackDeg + f.turnDegPerS * dtS + 360.0) % 360.0
        val metres = f.speedKt * KT_TO_MPS * dtS
        val rad = Math.toRadians(f.trackDeg)
        f.north += metres * cos(rad)
        f.east += metres * sin(rad)
        // Turn back before leaving the area, so the traffic never runs out
        if (f.turnDegPerS == 0.0 && f.shuttle == null && f.north * f.north + f.east * f.east > AREA_RADIUS_M * AREA_RADIUS_M) {
            val inbound = (Math.toDegrees(Math.atan2(-f.east, -f.north)) + 360.0) % 360.0
            f.trackDeg = inbound
        }
        // A descending flight starts again from the top; level flights keep their altitude
        if (f.verticalRateFpm != 0) {
            f.altitudeFt = f.altitudeFt?.let { altitude ->
                val next = altitude + (f.verticalRateFpm * dtS / 60.0).toInt()
                if (next < 3_000) 12_500 else next
            }
        }
    }

    companion object {
        private const val KT_TO_MPS = 0.514444
        private const val AREA_RADIUS_M = 60_000.0
        private const val METRES_PER_DEGREE = 111_320.0
        private const val ORBIT_CENTRE_NORTH_M = 300.0
        private const val ORBIT_RADIUS_M = 1_200.0
        private const val ORBIT_SPEED_KT = 90.0
        private const val SHUTTLE_EAST_M = 400.0
        private const val SHUTTLE_HALF_LENGTH_M = 2_000.0

        fun offset(origin: GeoPoint, northM: Double, eastM: Double): GeoPoint = GeoPoint(
            lat = (origin.lat + northM / METRES_PER_DEGREE).coerceIn(-85.0, 85.0),
            lon = origin.lon + eastM / (METRES_PER_DEGREE * cos(Math.toRadians(origin.lat)).coerceAtLeast(0.1)),
        )
    }
}
