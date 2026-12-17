package com.flockyou.adsb.detect

import com.flockyou.detection.config.DetectionConstants.Adsb
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A speed-enforcement pattern found near the phone. */
data class SpeedEnforcementFinding(
    /** Passes along the line (at least [Adsb.SPEED_MIN_PASSES]). */
    val passes: Int,
    /** Length of the stretch flown. */
    val segmentM: Double,
    /** Direction of the line, degrees from north in 0..180. */
    val axisDeg: Double,
    /** True when the phone moved along the line, false when it stayed where it was. */
    val phoneMoving: Boolean,
    val spanMs: Long,
) {
    /** "4 passes over a 3.2 km stretch, along your direction of travel". Places nothing: no distance from the phone. */
    val detail: String
        get() = "$passes passes over a ${OrbitFinding.distance((segmentM / 100).roundToInt() * 100.0)} stretch, " +
            (if (phoneMoving) ALONG_YOUR_TRAVEL else YOU_WERE_NOT_MOVING)

    companion object {
        const val ALONG_YOUR_TRAVEL = "along your direction of travel"
        const val YOU_WERE_NOT_MOVING = "you were not moving"
    }
}

data class SpeedEnforcementAssessment(val status: Status, val finding: SpeedEnforcementFinding? = null) {
    enum class Status {
        /** Too few positions. */
        NOT_ENOUGH_DATA,
        /** The phone has no current fix: nothing is judged. */
        PHONE_POSITION_UNKNOWN,
        /** Judged: no speed-enforcement pattern near the phone. */
        NO_PATTERN,
        PATTERN,
    }
}

/**
 * Judges whether an aircraft is flying a speed-enforcement pattern near the phone: repeated
 * passes back and forth (course reversed by about 180°) along roughly the same line over a few
 * km, low and slow, near the phone, and, when the phone is moving, along the phone's own
 * direction of travel (the road). Some US state patrols time vehicles from the air this way,
 * between marks painted on the road. Pure geometry, no Android types, no state.
 *
 * Unlike the orbit ([AircraftOrbitAnalyzer]), positions are taken on the ground (metres from
 * the phone's current fix), not relative to the phone: the road stays where it is while the
 * phone drives along it. The phone's fix is still required: the latest sample must have one,
 * or nothing is judged.
 *
 * Passes are straight legs of at least [Adsb.SPEED_MIN_LEG_M] (every step within
 * [Adsb.SPEED_LEG_COURSE_TOLERANCE_DEG] of the leg's first). A circle has none, so an orbit is
 * never a speed pattern. The newest legs must form a chain of reversals over the same line
 * (spacing, overlap, turn time), at least [Adsb.SPEED_MIN_PASSES] long.
 */
object AircraftSpeedEnforcementAnalyzer {

    private const val M_PER_DEG = 111_194.93
    private const val FT_PER_M = 3.28084
    private const val KT_PER_MPS = 1.0 / 0.514444

    data class Config(
        val windowMs: Long = Adsb.SPEED_WINDOW_MS,
        val minPasses: Int = Adsb.SPEED_MIN_PASSES,
        val maxPhoneDistanceM: Double = Adsb.SPEED_MAX_PHONE_DISTANCE_M,
    )

    private class Point(val x: Double, val y: Double, val sample: OrbitSample) {
        val t: Long get() = sample.timeMs
    }

    private class Leg(val points: List<Point>) {
        val from: Point get() = points.first()
        val to: Point get() = points.last()
        val dx: Double get() = to.x - from.x
        val dy: Double get() = to.y - from.y
        val length: Double get() = hypot(dx, dy)
        /** Course, degrees clockwise from north. */
        val course: Double get() = Math.toDegrees(atan2(dx, dy))
        val midX: Double get() = (from.x + to.x) / 2
        val midY: Double get() = (from.y + to.y) / 2
    }

    fun assess(samples: List<OrbitSample>, nowMs: Long, config: Config = Config()): SpeedEnforcementAssessment {
        val recent = samples.filter { it.timeMs in (nowMs - config.windowMs)..nowMs }
        if (recent.isEmpty()) return result(SpeedEnforcementAssessment.Status.NOT_ENOUGH_DATA)
        val latest = recent.last()
        if (!latest.hasPhonePosition) return result(SpeedEnforcementAssessment.Status.PHONE_POSITION_UNKNOWN)
        if (nowMs - latest.timeMs > Adsb.ORBIT_MAX_SAMPLE_GAP_MS) return result(SpeedEnforcementAssessment.Status.NOT_ENOUGH_DATA)

        // The newest run of positions without a long gap
        var start = recent.size - 1
        while (start > 0 && recent[start].timeMs - recent[start - 1].timeMs <= Adsb.ORBIT_MAX_SAMPLE_GAP_MS) start--
        val run = recent.subList(start, recent.size)
        if (run.size < 3) return result(SpeedEnforcementAssessment.Status.NOT_ENOUGH_DATA)

        // Ground frame, metres east / north of the phone's current fix
        val lat0 = latest.phoneLatitude!!
        val lon0 = latest.phoneLongitude!!
        val mPerDegLon = M_PER_DEG * cos(Math.toRadians(lat0))
        fun east(lon: Double) = (lon - lon0) * mPerDegLon
        fun north(lat: Double) = (lat - lat0) * M_PER_DEG
        val points = run.map { Point(east(it.longitude), north(it.latitude), it) }

        val legs = legs(points)
        val chain = chain(legs)
        if (chain.size < config.minPasses) return result(SpeedEnforcementAssessment.Status.NO_PATTERN)
        // Still going on: the last pass ended at most two turns ago
        if (latest.timeMs - chain.last().to.t > 2 * Adsb.SPEED_MAX_TURN_MS) return result(SpeedEnforcementAssessment.Status.NO_PATTERN)

        // The line: mean of the passes' axes (doubled angles, so opposite courses agree)
        val axis = axialMean(chain.map { it.course })
        val ux = sin(Math.toRadians(axis))
        val uy = cos(Math.toRadians(axis))
        val along = chain.flatMap { listOf(it.from, it.to) }.map { it.x * ux + it.y * uy }
        val sMin = along.minOrNull()!!
        val sMax = along.maxOrNull()!!
        val segment = sMax - sMin
        if (segment !in Adsb.SPEED_MIN_SEGMENT_M..Adsb.SPEED_MAX_SEGMENT_M) return result(SpeedEnforcementAssessment.Status.NO_PATTERN)

        // Low and slow, holding its altitude, over the passes
        val flown = chain.flatMap { it.points }.map { it.sample }
        if (!lowSteadyAndSlow(flown, chain)) return result(SpeedEnforcementAssessment.Status.NO_PATTERN)

        // Near the phone (the origin): distance to the centre line of the stretch
        val crossMean = chain.map { it.midX * uy - it.midY * ux }.average()
        val alongOutside = when {
            0.0 < sMin -> sMin
            0.0 > sMax -> -sMax
            else -> 0.0
        }
        if (hypot(alongOutside, crossMean) > config.maxPhoneDistanceM) return result(SpeedEnforcementAssessment.Status.NO_PATTERN)

        // A moving phone must travel along the line (the road under the passes)
        val motion = phoneMotion(run, nowMs, east = ::east, north = ::north)
        if (motion != null && axialDifference(motion, axis) > Adsb.SPEED_MAX_ROAD_ANGLE_DEG) {
            return result(SpeedEnforcementAssessment.Status.NO_PATTERN)
        }

        return SpeedEnforcementAssessment(
            SpeedEnforcementAssessment.Status.PATTERN,
            SpeedEnforcementFinding(
                passes = chain.size,
                segmentM = segment,
                axisDeg = axis,
                phoneMoving = motion != null,
                spanMs = chain.last().to.t - chain.first().from.t,
            )
        )
    }

    private fun result(status: SpeedEnforcementAssessment.Status) = SpeedEnforcementAssessment(status)

    /** Straight legs of at least [Adsb.SPEED_MIN_LEG_M], oldest first. */
    private fun legs(points: List<Point>): List<Leg> {
        val legs = ArrayList<Leg>()
        var current = ArrayList<Point>()
        var legCourse: Double? = null
        var anchor = points.first()
        fun close() {
            if (current.size >= 2 && Leg(current).length >= Adsb.SPEED_MIN_LEG_M) legs += Leg(current)
        }
        for (p in points.drop(1)) {
            val dx = p.x - anchor.x
            val dy = p.y - anchor.y
            if (hypot(dx, dy) < Adsb.SPEED_MIN_STEP_M) continue
            val course = Math.toDegrees(atan2(dx, dy))
            val c = legCourse
            if (c != null && abs(normalize(course - c)) <= Adsb.SPEED_LEG_COURSE_TOLERANCE_DEG) {
                current += p
            } else {
                close()
                current = arrayListOf(anchor, p)
                legCourse = course
            }
            anchor = p
        }
        close()
        return legs
    }

    /** The newest legs that reverse one another over the same line, oldest first. */
    private fun chain(legs: List<Leg>): List<Leg> {
        if (legs.isEmpty()) return emptyList()
        val chain = ArrayDeque<Leg>()
        chain.addFirst(legs.last())
        for (k in legs.size - 2 downTo 0) {
            val older = legs[k]
            val newer = chain.first()
            if (!reverses(older, newer)) break
            chain.addFirst(older)
        }
        return chain.toList()
    }

    private fun reverses(older: Leg, newer: Leg): Boolean {
        // Course turned round by about 180°
        if (abs(180.0 - abs(normalize(newer.course - older.course))) > Adsb.SPEED_REVERSAL_TOLERANCE_DEG) return false
        // Within one turn of each other
        if (newer.from.t - older.to.t !in 0..Adsb.SPEED_MAX_TURN_MS) return false
        // Over the same line: the older pass's middle close to the newer pass's line
        val ux = newer.dx / newer.length
        val uy = newer.dy / newer.length
        val offset = abs((older.midX - newer.from.x) * uy - (older.midY - newer.from.y) * ux)
        if (offset > Adsb.SPEED_MAX_LEG_SPACING_M) return false
        // Along the same stretch: the two passes overlap along that line
        val a1 = (older.from.x - newer.from.x) * ux + (older.from.y - newer.from.y) * uy
        val a2 = (older.to.x - newer.from.x) * ux + (older.to.y - newer.from.y) * uy
        val overlap = min(max(a1, a2), newer.length) - max(min(a1, a2), 0.0)
        return overlap >= Adsb.SPEED_MIN_LEG_OVERLAP_FRACTION * min(older.length, newer.length)
    }

    private fun lowSteadyAndSlow(flown: List<OrbitSample>, chain: List<Leg>): Boolean {
        // Height above the phone when the phone has an altitude, else above sea level
        val altitudes = flown.mapNotNull { it.altitudeFt }
        if (altitudes.size * 2 < flown.size) return false
        val heights = flown.mapNotNull { s ->
            s.altitudeFt?.let { alt -> s.phoneAltitudeM?.let { alt - it * FT_PER_M } ?: alt.toDouble() }
        }
        if (median(heights) > Adsb.SPEED_MAX_HEIGHT_FT) return false
        // Spread without the highest and lowest tenth (single bad altitude decodes)
        val sorted = altitudes.sorted()
        val trim = sorted.size / 10
        if (sorted[sorted.size - 1 - trim] - sorted[trim] > Adsb.SPEED_MAX_ALTITUDE_SPREAD_FT) return false
        val speeds = flown.mapNotNull { it.groundSpeedKt }
        val speedKt = if (speeds.size * 2 >= flown.size) {
            median(speeds)
        } else {
            // Not sent: from the passes themselves
            val metres = chain.sumOf { it.length }
            val seconds = chain.sumOf { (it.to.t - it.from.t) / 1000.0 }
            if (seconds <= 0) return false
            metres / seconds * KT_PER_MPS
        }
        return speedKt <= Adsb.SPEED_MAX_GROUND_SPEED_KT
    }

    /**
     * The phone's course over the last [Adsb.SPEED_PHONE_MOTION_WINDOW_MS] in degrees, or null
     * when it moved less than [Adsb.SPEED_PHONE_MOVING_MIN_M] (not moving).
     */
    private fun phoneMotion(
        run: List<OrbitSample>,
        nowMs: Long,
        east: (Double) -> Double,
        north: (Double) -> Double,
    ): Double? {
        val fixes = run.filter { it.hasPhonePosition && nowMs - it.timeMs <= Adsb.SPEED_PHONE_MOTION_WINDOW_MS }
        if (fixes.size < 2) return null
        val a = fixes.first()
        val b = fixes.last()
        val dx = east(b.phoneLongitude!!) - east(a.phoneLongitude!!)
        val dy = north(b.phoneLatitude!!) - north(a.phoneLatitude!!)
        if (hypot(dx, dy) < Adsb.SPEED_PHONE_MOVING_MIN_M) return null
        return Math.toDegrees(atan2(dx, dy))
    }

    /** Mean of axial directions (a course and its reverse are the same axis), in 0..180. */
    private fun axialMean(courses: List<Double>): Double {
        val sx = courses.sumOf { cos(Math.toRadians(2 * it)) }
        val sy = courses.sumOf { sin(Math.toRadians(2 * it)) }
        val mean = Math.toDegrees(atan2(sy, sx)) / 2
        return (mean + 180.0) % 180.0
    }

    /** Angle between two axes, 0..90. */
    private fun axialDifference(a: Double, b: Double): Double {
        val d = abs(normalize(a - b)) % 180.0
        return min(d, 180.0 - d)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }

    /** Into (-180, 180]. */
    private fun normalize(degrees: Double): Double {
        var d = degrees % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }
}
