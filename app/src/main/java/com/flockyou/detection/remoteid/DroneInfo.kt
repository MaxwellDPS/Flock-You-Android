package com.flockyou.detection.remoteid

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * What the Drones map says about a drone, as label / value pairs: built here so the wording and
 * the arithmetic are tested without the UI. A value that is not known is left out, never shown
 * as zero. Everything comes from the drone's own broadcast and this phone's position.
 */
data class DroneFact(val label: String, val value: String)

/** A position on the ground: the phone, an operator. */
data class GroundPosition(val latitude: Double, val longitude: Double)

object DroneInfo {

    private val COMPASS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    /** "NW" for 315 degrees; eight points. */
    fun compass(degrees: Double): String {
        val normal = ((degrees % 360.0) + 360.0) % 360.0
        return COMPASS[((normal + 22.5) / 45.0).toInt() % 8]
    }

    /** "270° W". */
    fun formatHeading(degrees: Double): String {
        val normal = (((degrees % 360.0) + 360.0) % 360.0).roundToInt() % 360
        return "$normal° ${compass(normal.toDouble())}"
    }

    /** "11 m/s · 40 km/h". */
    fun formatSpeed(mps: Double): String =
        "%.0f m/s · %.0f km/h".format(Locale.US, mps, mps * 3.6)

    /** "+2.0 m/s" climbing, "−1.5 m/s" descending, "level" within 0.2 m/s. */
    fun formatClimb(mps: Double): String = when {
        abs(mps) < 0.2 -> "level"
        mps > 0 -> "+%.1f m/s".format(Locale.US, mps)
        else -> "−%.1f m/s".format(Locale.US, -mps)
    }

    /** Initial bearing from the first position to the second, degrees clockwise from north. */
    fun bearingDeg(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Double {
        val lat1 = Math.toRadians(fromLat)
        val lat2 = Math.toRadians(toLat)
        val dLon = Math.toRadians(toLon - fromLon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** "240 m NW of you": distance and direction of a position as seen from [from]. */
    fun relativeTo(from: GroundPosition, latitude: Double, longitude: Double): String {
        val distance = RemoteIdSnapshot.distanceMeters(from.latitude, from.longitude, latitude, longitude)
        if (distance < 5.0) return "here"
        val bearing = bearingDeg(from.latitude, from.longitude, latitude, longitude)
        return "${RemoteIdSnapshot.formatDistance(distance)} ${compass(bearing)}"
    }

    /**
     * The facts of a drone being received now. [user] is the phone's current position when the
     * screen has one; otherwise the distance stored with the detection is used.
     */
    fun liveFacts(drone: LiveDrone, user: GroundPosition? = null): List<DroneFact> = buildList {
        val lat = drone.latitude
        val lon = drone.longitude
        when {
            user != null && lat != null && lon != null -> add(DroneFact("From you", relativeTo(user, lat, lon)))
            drone.distanceM != null -> add(DroneFact("From you", RemoteIdSnapshot.formatDistance(drone.distanceM)))
        }
        drone.heightM?.let {
            add(DroneFact(if (drone.heightIsAboveGround == true) "Above ground" else "Above take-off", "${it.roundToInt()} m"))
        } ?: drone.altitudeM?.let { add(DroneFact("Altitude", "${it.roundToInt()} m")) }
        drone.speedMps?.let { add(DroneFact("Speed", formatSpeed(it))) }
        drone.directionDeg?.let { add(DroneFact("Heading", formatHeading(it))) }
        drone.verticalSpeedMps?.let { add(DroneFact("Climb", formatClimb(it))) }
        val oLat = drone.operatorLatitude
        val oLon = drone.operatorLongitude
        when {
            user != null && oLat != null && oLon != null ->
                add(DroneFact(drone.operatorLabel ?: "Operator", relativeTo(user, oLat, oLon)))
            drone.operatorDistanceM != null ->
                add(DroneFact(drone.operatorLabel ?: "Operator", RemoteIdSnapshot.formatDistance(drone.operatorDistanceM)))
        }
        drone.rssi?.let { add(DroneFact("Signal", "$it dBm")) }
        add(DroneFact("Last heard", "${LiveDrone.formatAge(drone.heardAgeS)} ago"))
    }

    /** Identity and reception details of a live drone, for the expanded card. */
    fun liveIdentity(drone: LiveDrone, now: Long): List<DroneFact> = buildList {
        drone.aircraftType?.let { add(DroneFact("Aircraft", it)) }
        drone.flightStatus?.let { add(DroneFact("Status", it)) }
        drone.idKind?.let { add(DroneFact("ID type", it)) }
        drone.operatorId?.let { add(DroneFact("Operator ID", it)) }
        drone.selfId?.let { add(DroneFact("Description", it)) }
        if (drone.transports.isNotEmpty()) add(DroneFact("Received by", drone.transports.joinToString(", ")))
        if (drone.firstSeenAt in 1..now) {
            add(DroneFact("In range for", DroneFlightReplay.formatElapsed(now - drone.firstSeenAt)))
        }
    }

    /**
     * The facts at one moment of a replay. [verticalIsAltitude]: the flight has altitudes, not
     * heights. [user] is where the phone is now, which is not where it was during the flight;
     * the label says so.
     */
    fun replayFacts(
        state: DroneReplayState,
        verticalIsAltitude: Boolean,
        operator: GroundPosition?,
        user: GroundPosition?
    ): List<DroneFact> = buildList {
        state.heightM?.let { add(DroneFact(if (verticalIsAltitude) "Altitude" else "Height", "${it.roundToInt()} m")) }
        state.speedMps?.let { add(DroneFact("Speed", formatSpeed(it))) }
        state.courseDeg?.let { add(DroneFact("Heading", formatHeading(it))) }
        operator?.let {
            add(
                DroneFact(
                    "From operator",
                    RemoteIdSnapshot.formatDistance(
                        RemoteIdSnapshot.distanceMeters(it.latitude, it.longitude, state.latitude, state.longitude)
                    )
                )
            )
        }
        user?.let { add(DroneFact("From where you are now", relativeTo(it, state.latitude, state.longitude))) }
        if (state.inGap) add(DroneFact("Reception", "not received here"))
    }

    /** Fastest ground speed between two recorded positions that are at least a second apart. */
    fun maxSpeedMps(points: List<RemoteIdTrackPoint>): Double? {
        var best: Double? = null
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val dt = (b.timeMs - a.timeMs) / 1000.0
            if (dt < 1.0 || dt > 30.0) continue
            val v = RemoteIdSnapshot.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) / dt
            // A jump no drone can fly is a bad fix, not a speed
            if (v > MAX_PLAUSIBLE_MPS) continue
            if (best == null || v > best) best = v
        }
        return best
    }

    /** Greatest distance of the flight from [from] (the operator, usually). */
    fun farthestFromM(points: List<RemoteIdTrackPoint>, from: GroundPosition): Double? = points.maxOfOrNull {
        RemoteIdSnapshot.distanceMeters(from.latitude, from.longitude, it.latitude, it.longitude)
    }

    private const val MAX_PLAUSIBLE_MPS = 90.0
}
