package com.flockyou.detection.remoteid

import kotlin.math.cos
import kotlin.math.sin

/**
 * Synthetic flight tracks for the flight-pattern tests. Positions are given in metres east /
 * north of an invented reference point and converted to coordinates; nothing here is a real
 * place, aircraft or identifier.
 */
object FlightTrackFixtures {

    /** Invented reference point (the phone, unless a test moves it). */
    const val REF_LAT = 12.3400
    const val REF_LON = 45.6700
    const val T0 = 1_700_000_000_000L

    private const val M_PER_DEG = 111_194.93

    fun lat(northM: Double): Double = REF_LAT + northM / M_PER_DEG
    fun lon(eastM: Double): Double = REF_LON + eastM / (M_PER_DEG * cos(Math.toRadians(REF_LAT)))

    /**
     * @param drone drone position (east, north) in metres at a time in seconds
     * @param phone phone position at that time, or null for "no phone fix"
     */
    fun track(
        durationS: Int,
        stepS: Int = 1,
        phone: (Double) -> Pair<Double, Double>? = { 0.0 to 0.0 },
        drone: (Double) -> Pair<Double, Double>
    ): List<RemoteIdTrackPoint> = (0..durationS step stepS).map { s ->
        val t = s.toDouble()
        val (east, north) = drone(t)
        val p = phone(t)
        RemoteIdTrackPoint(
            timeMs = T0 + s * 1000L,
            latitude = lat(north),
            longitude = lon(east),
            altitudeM = 120.0,
            heightM = 60.0,
            phoneLatitude = p?.let { lat(it.second) },
            phoneLongitude = p?.let { lon(it.first) }
        )
    }

    /** Circle of [radiusM] around ([centreEast], [centreNorth]) flown at [speedMps], clockwise. */
    fun orbit(centreEast: Double, centreNorth: Double, radiusM: Double, speedMps: Double): (Double) -> Pair<Double, Double> = { t ->
        val angle = speedMps * t / radiusM
        (centreEast + radiusM * sin(angle)) to (centreNorth + radiusM * cos(angle))
    }

    /**
     * Lawnmower survey: legs of [legM] metres, [spacingM] apart, starting at ([east0], [north0]).
     * @param legsNorthSouth true: legs run north-south and the pattern advances east;
     *   false: legs run east-west and the pattern advances north
     */
    fun surveyGrid(
        east0: Double,
        north0: Double,
        legM: Double,
        spacingM: Double,
        speedMps: Double,
        legsNorthSouth: Boolean
    ): (Double) -> Pair<Double, Double> = { t ->
        val period = legM + spacingM
        val travelled = speedMps * t
        val leg = (travelled / period).toInt()
        val within = travelled - leg * period
        val along = if (within <= legM) within else legM
        val across = leg * spacingM + if (within > legM) within - legM else 0.0
        // Odd legs are flown back
        val alongPos = if (leg % 2 == 0) along else legM - along
        if (legsNorthSouth) (east0 + across) to (north0 + alongPos) else (east0 + alongPos) to (north0 + across)
    }

    /** The assessment after every point of [points], as if the track were arriving live. */
    fun assessEachStep(
        points: List<RemoteIdTrackPoint>,
        enabled: Set<DroneFlightPattern> = DroneFlightPattern.values().toSet()
    ): List<DroneFlightAssessment> = points.indices.map { i ->
        DroneFlightPatternAnalyzer.assess(points.subList(0, i + 1), now = points[i].timeMs, enabled = enabled)
    }
}
