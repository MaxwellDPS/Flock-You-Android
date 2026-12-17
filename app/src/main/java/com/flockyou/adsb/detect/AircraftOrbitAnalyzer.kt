package com.flockyou.adsb.detect

import com.flockyou.detection.config.DetectionConstants.Adsb
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One aircraft position with the phone's fix at the same moment (null when the phone had none),
 * for the orbit and speed-enforcement analysers.
 */
data class OrbitSample(
    val timeMs: Long,
    val latitude: Double,
    val longitude: Double,
    val phoneLatitude: Double?,
    val phoneLongitude: Double?,
    /** The aircraft's altitude as broadcast (barometric or GNSS), feet; null when not sent. */
    val altitudeFt: Int? = null,
    /** The aircraft's ground speed as broadcast, knots; null when not sent. */
    val groundSpeedKt: Double? = null,
    /** The phone's altitude in metres (Location altitude), null when the fix had none. */
    val phoneAltitudeM: Double? = null,
) {
    val hasPhonePosition: Boolean get() = phoneLatitude != null && phoneLongitude != null
}

/** An orbit found over the phone. */
data class OrbitFinding(
    /** Full circles flown (at least one). */
    val laps: Int,
    val radiusM: Double,
    /** Distance from the phone to the centre of the fitted circle. */
    val centreDistanceM: Double,
    val spanMs: Long,
) {
    /** "2 laps, radius about 1.4 km, centre 300 m from you". */
    val detail: String
        get() = "${lapsText()}, radius about ${distance(roundTo(radiusM, 100.0))}, " +
            "centre ${distance(roundTo(centreDistanceM, 100.0))} from you"

    /** "2 laps": what is stored when distances must not be (location storage off). */
    fun lapsText(): String = if (laps == 1) "1 lap" else "$laps laps"

    companion object {
        fun distance(m: Double): String =
            if (m < 1000) "${m.roundToInt()} m" else "${(m / 100).roundToInt() / 10.0} km"

        private fun roundTo(value: Double, step: Double): Double = (value / step).roundToInt() * step
    }
}

data class OrbitAssessment(val status: Status, val finding: OrbitFinding? = null) {
    enum class Status {
        /** Too few positions, or too short a time. */
        NOT_ENOUGH_DATA,
        /** The phone has no current fix: nothing relative to it is judged. */
        PHONE_POSITION_UNKNOWN,
        /** Judged: no orbit over the phone. */
        NO_ORBIT,
        ORBIT,
    }
}

/**
 * Judges whether an aircraft is flying repeated circles over the phone, from its broadcast
 * positions and the phone's own fixes. Pure geometry, no Android types, no state.
 *
 * Same approach as the drone analyser ([com.flockyou.detection.remoteid.DroneFlightPatternAnalyzer]):
 * every position is taken RELATIVE to the phone at the same moment, in a flat east/north frame
 * in metres (exact enough over the few kilometres involved), so a phone that moves is
 * handled, and a sample without a phone fix is never used or guessed at.
 *
 * An orbit needs all of:
 *  1. a run of samples without long gaps, long enough in time and count;
 *  2. the aircraft's course (relative to the phone) turned through [Adsb.ORBIT_MIN_TURN_DEG]
 *     net in one direction: repeated circles, not one turn onto a new heading. Back-and-forth
 *     flying cancels out; a racetrack still adds up;
 *  3. a circle fitted to those positions has a radius in the orbit band, fits well enough,
 *     and its centre is within [Config.maxCentreDistanceM] of the phone;
 *  4. the aircraft itself moved around the circle.
 */
object AircraftOrbitAnalyzer {

    /** Metres per degree of latitude (mean Earth radius 6,371 km). */
    private const val M_PER_DEG = 111_194.93

    data class Config(
        val maxCentreDistanceM: Double = Adsb.ORBIT_MAX_CENTRE_DISTANCE_M,
        val windowMs: Long = Adsb.ORBIT_WINDOW_MS,
        val minTurnDeg: Double = Adsb.ORBIT_MIN_TURN_DEG,
    )

    private class Point(val t: Long, val rx: Double, val ry: Double, val ax: Double, val ay: Double)

    fun assess(samples: List<OrbitSample>, nowMs: Long, config: Config = Config()): OrbitAssessment {
        val recent = samples.filter { it.timeMs in (nowMs - config.windowMs)..nowMs }
        if (recent.isEmpty()) return OrbitAssessment(OrbitAssessment.Status.NOT_ENOUGH_DATA)
        if (!recent.last().hasPhonePosition) return OrbitAssessment(OrbitAssessment.Status.PHONE_POSITION_UNKNOWN)
        if (nowMs - recent.last().timeMs > Adsb.ORBIT_MAX_SAMPLE_GAP_MS) {
            return OrbitAssessment(OrbitAssessment.Status.NOT_ENOUGH_DATA)
        }

        // The newest run of located samples without a long gap
        val located = recent.filter { it.hasPhonePosition }
        var start = located.size - 1
        while (start > 0 && located[start].timeMs - located[start - 1].timeMs <= Adsb.ORBIT_MAX_SAMPLE_GAP_MS) start--
        val run = project(located.subList(start, located.size))
        if (run.size < Adsb.ORBIT_MIN_SAMPLES || run.last().t - run.first().t < Adsb.ORBIT_MIN_SPAN_MS) {
            return OrbitAssessment(OrbitAssessment.Status.NOT_ENOUGH_DATA)
        }

        // Walk back from the newest sample until the course has turned far enough
        var turn = 0.0
        var previousCourse: Double? = null
        var anchor = run.size - 1
        var orbitStart = -1
        var i = run.size - 1
        while (i > 0) {
            val a = run[i - 1]
            val b = run[anchor]
            val dx = b.rx - a.rx
            val dy = b.ry - a.ry
            if (hypot(dx, dy) >= Adsb.ORBIT_MIN_STEP_M) {
                // Course of the step a -> b (degrees clockwise from north); walking backwards,
                // the turn from this step to the later one is later - earlier
                val course = Math.toDegrees(atan2(dx, dy))
                previousCourse?.let { later ->
                    val step = normalize(later - course)
                    if (abs(step) <= Adsb.ORBIT_MAX_TURN_STEP_DEG) turn += step
                }
                previousCourse = course
                anchor = i - 1
                if (abs(turn) >= config.minTurnDeg) {
                    orbitStart = i - 1
                    break
                }
            }
            i--
        }
        if (orbitStart < 0) return OrbitAssessment(OrbitAssessment.Status.NO_ORBIT)

        val orbit = run.subList(orbitStart, run.size)
        val circle = fitCircle(orbit) ?: return OrbitAssessment(OrbitAssessment.Status.NO_ORBIT)
        if (circle.r !in Adsb.ORBIT_MIN_RADIUS_M..Adsb.ORBIT_MAX_RADIUS_M) return OrbitAssessment(OrbitAssessment.Status.NO_ORBIT)
        if (circle.rms > Adsb.ORBIT_MAX_FIT_ERROR_FRACTION * circle.r) return OrbitAssessment(OrbitAssessment.Status.NO_ORBIT)
        // The phone is the origin of the relative frame
        val centreDistance = hypot(circle.cx, circle.cy)
        if (centreDistance > config.maxCentreDistanceM) return OrbitAssessment(OrbitAssessment.Status.NO_ORBIT)

        // The aircraft must be the one going round
        val mx = orbit.sumOf { it.ax } / orbit.size
        val my = orbit.sumOf { it.ay } / orbit.size
        val extent = orbit.maxOf { hypot(it.ax - mx, it.ay - my) }
        if (extent < Adsb.ORBIT_MIN_EXTENT_FRACTION * circle.r) return OrbitAssessment(OrbitAssessment.Status.NO_ORBIT)

        // Laps over the whole run (an orbit that went on longer than the minimum counts fully)
        val laps = maxOf(1, (abs(netTurn(run)) / 360.0).toInt())
        return OrbitAssessment(
            OrbitAssessment.Status.ORBIT,
            OrbitFinding(laps, circle.r, centreDistance, orbit.last().t - orbit.first().t)
        )
    }

    private fun project(points: List<OrbitSample>): List<Point> {
        if (points.isEmpty()) return emptyList()
        val lat0 = points.first().phoneLatitude!!
        val lon0 = points.first().phoneLongitude!!
        val mPerDegLon = M_PER_DEG * cos(Math.toRadians(lat0))
        return points.map { p ->
            val px = (p.phoneLongitude!! - lon0) * mPerDegLon
            val py = (p.phoneLatitude!! - lat0) * M_PER_DEG
            val ax = (p.longitude - lon0) * mPerDegLon
            val ay = (p.latitude - lat0) * M_PER_DEG
            Point(p.timeMs, ax - px, ay - py, ax, ay)
        }
    }

    /** Signed course change summed over the whole run (same step rules as the orbit walk). */
    private fun netTurn(run: List<Point>): Double {
        var total = 0.0
        var lastCourse: Double? = null
        var anchor = 0
        for (j in 1 until run.size) {
            val dx = run[j].rx - run[anchor].rx
            val dy = run[j].ry - run[anchor].ry
            if (hypot(dx, dy) < Adsb.ORBIT_MIN_STEP_M) continue
            val course = Math.toDegrees(atan2(dx, dy))
            lastCourse?.let { earlier ->
                val step = normalize(course - earlier)
                if (abs(step) <= Adsb.ORBIT_MAX_TURN_STEP_DEG) total += step
            }
            lastCourse = course
            anchor = j
        }
        return total
    }

    private class Circle(val cx: Double, val cy: Double, val r: Double, val rms: Double)

    /**
     * Algebraic least-squares circle (Kasa): x² + y² + D·x + E·y + F = 0, solved from its 3×3
     * normal equations. Coordinates are centred on their mean first for numerical stability.
     */
    private fun fitCircle(points: List<Point>): Circle? {
        val n = points.size
        if (n < 3) return null
        val mx = points.sumOf { it.rx } / n
        val my = points.sumOf { it.ry } / n
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        var sxz = 0.0; var syz = 0.0; var sz = 0.0; var sx = 0.0; var sy = 0.0
        for (p in points) {
            val x = p.rx - mx
            val y = p.ry - my
            val z = x * x + y * y
            sxx += x * x; syy += y * y; sxy += x * y
            sxz += x * z; syz += y * z; sz += z; sx += x; sy += y
        }
        // [sxx sxy sx; sxy syy sy; sx sy n] [D E F]^T = -[sxz syz sz]^T
        val m = arrayOf(
            doubleArrayOf(sxx, sxy, sx, -sxz),
            doubleArrayOf(sxy, syy, sy, -syz),
            doubleArrayOf(sx, sy, n.toDouble(), -sz)
        )
        val solution = solve3(m) ?: return null
        val (d, e, f) = solution
        val cx = -d / 2
        val cy = -e / 2
        val r2 = cx * cx + cy * cy - f
        if (r2 <= 0) return null
        val r = sqrt(r2)
        val rms = sqrt(points.sumOf { val dr = hypot(it.rx - mx - cx, it.ry - my - cy) - r; dr * dr } / n)
        return Circle(cx + mx, cy + my, r, rms)
    }

    /** Gaussian elimination with partial pivoting on an augmented 3×4 matrix. */
    private fun solve3(m: Array<DoubleArray>): DoubleArray? {
        for (col in 0 until 3) {
            val pivot = (col until 3).maxByOrNull { abs(m[it][col]) }!!
            if (abs(m[pivot][col]) < 1e-9) return null
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            for (row in 0 until 3) {
                if (row == col) continue
                val factor = m[row][col] / m[col][col]
                for (k in col until 4) m[row][k] -= factor * m[col][k]
            }
        }
        return DoubleArray(3) { m[it][3] / m[it][it] }
    }

    /** Into (-180, 180]. */
    private fun normalize(degrees: Double): Double {
        var d = degrees % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }
}
