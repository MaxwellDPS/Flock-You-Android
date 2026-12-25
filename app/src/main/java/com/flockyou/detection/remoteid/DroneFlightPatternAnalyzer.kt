package com.flockyou.detection.remoteid

import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Judges what a drone is doing relative to the phone from its flight track. Pure geometry on
 * the positions the drone broadcasts and the phone's own fixes; no Android types, no state.
 *
 * Everything is computed on the drone's position RELATIVE to the phone at the same moment
 * (a flat east/north frame in metres, exact enough over the few hundred metres involved), so
 * a moving phone is handled: a drone orbiting a walking person still orbits, and a drone that
 * closes on a moving car still closes.
 *
 * Patterns (thresholds and their reasoning: [RemoteIdFlight]):
 *  - [DroneFlightPattern.INTERCEPT]: a straight-line fit of the last seconds gives the relative
 *    velocity; the drone must be closing, on a course that points at the phone, with a closest
 *    point of approach that is near and soon, and the range must really have been shrinking.
 *    The drone's own flight must account for a real share of the closing ([dronesOwnApproach]).
 *  - [DroneFlightPattern.CIRCLING]: the bearing from the phone to the drone has turned through
 *    roughly a full circle in one direction while the range stayed in a band, and the drone
 *    itself moved (not the phone walking around a hovering drone).
 *  - [DroneFlightPattern.FOLLOWING]: the phone travelled and the drone stayed within range the
 *    whole time, moving the same way.
 *
 * Positions received without a phone fix cannot be judged and are never guessed at: the
 * result then says [DroneFlightAssessment.Status.PHONE_POSITION_UNKNOWN].
 */
object DroneFlightPatternAnalyzer {

    /** Metres per degree of latitude (mean Earth radius 6,371 km). */
    private const val M_PER_DEG = 111_194.93

    /**
     * Smallest share of the closing speed that must be the drone's own flight towards the phone.
     * 0.2 means the drone flies at least a quarter as fast towards the user as the user moves
     * towards it: 3.5 m/s for a car at 50 km/h, 7.5 m/s at 108 km/h.
     */
    private const val INTERCEPT_MIN_DRONE_SHARE = 0.2

    /**
     * Smallest speed of the drone itself towards the phone (m/s). A hovering drone's broadcast
     * position wanders by a few metres, which a fit over 8 s or more turns into well under
     * 1 m/s. With a walking user (1.5 m/s) this is what the drone must add anyway to reach the
     * minimum closing speed.
     */
    private const val INTERCEPT_MIN_DRONE_SPEED_MPS = 1.5

    /** The drone's own way towards the phone within the window (m), above its position noise. */
    private const val INTERCEPT_MIN_DRONE_TRAVEL_M = 15.0

    /** One track point in the local frame. r = drone relative to phone, d = drone, p = phone. */
    private class Sample(
        val t: Long,
        val rx: Double, val ry: Double,
        val dx: Double, val dy: Double,
        val px: Double, val py: Double
    ) {
        val range: Double = hypot(rx, ry)
        /** Bearing from the phone to the drone, degrees clockwise from north. */
        val bearing: Double = Math.toDegrees(atan2(rx, ry))
    }

    /**
     * @param points the drone's track, oldest first
     * @param now time of the assessment (same clock as the points)
     * @param enabled patterns to look for; an empty set means nothing is judged
     * @param airborne false when the drone's latest status says it is on the ground
     */
    fun assess(
        points: List<RemoteIdTrackPoint>,
        now: Long,
        enabled: Set<DroneFlightPattern> = DroneFlightPattern.values().toSet(),
        airborne: Boolean = true
    ): DroneFlightAssessment {
        if (!airborne) return DroneFlightAssessment(DroneFlightAssessment.Status.NOT_FLYING)
        val oldest = now - maxOf(RemoteIdFlight.CIRCLE_WINDOW_MS, RemoteIdFlight.FOLLOW_WINDOW_MS)
        val recent = points.filter { it.timeMs in oldest..now }
        if (recent.isEmpty()) return DroneFlightAssessment(DroneFlightAssessment.Status.NOT_ENOUGH_DATA)
        if (!recent.last().hasPhonePosition) {
            return DroneFlightAssessment(DroneFlightAssessment.Status.PHONE_POSITION_UNKNOWN)
        }
        val samples = project(recent.filter { it.hasPhonePosition })
        if (samples.size < RemoteIdFlight.INTERCEPT_MIN_SAMPLES ||
            samples.last().t - samples.first().t < RemoteIdFlight.INTERCEPT_MIN_SPAN_MS
        ) {
            return DroneFlightAssessment(DroneFlightAssessment.Status.NOT_ENOUGH_DATA)
        }

        val findings = ArrayList<DroneFlightFinding>(1)
        if (DroneFlightPattern.INTERCEPT in enabled) intercept(samples, now)?.let { findings += it }
        if (DroneFlightPattern.CIRCLING in enabled) circling(samples, now)?.let { findings += it }
        if (DroneFlightPattern.FOLLOWING in enabled) following(samples, now)?.let { findings += it }
        return if (findings.isEmpty()) DroneFlightAssessment(DroneFlightAssessment.Status.NO_PATTERN)
        else DroneFlightAssessment(DroneFlightAssessment.Status.PATTERN, findings)
    }

    private fun project(points: List<RemoteIdTrackPoint>): List<Sample> {
        if (points.isEmpty()) return emptyList()
        val lat0 = points.first().phoneLatitude!!
        val lon0 = points.first().phoneLongitude!!
        val mPerDegLon = M_PER_DEG * cos(Math.toRadians(lat0))
        return points.map { p ->
            val px = (p.phoneLongitude!! - lon0) * mPerDegLon
            val py = (p.phoneLatitude!! - lat0) * M_PER_DEG
            val dx = (p.longitude - lon0) * mPerDegLon
            val dy = (p.latitude - lat0) * M_PER_DEG
            Sample(p.timeMs, dx - px, dy - py, dx, dy, px, py)
        }
    }

    // ==================== Intercept ====================

    private fun intercept(samples: List<Sample>, now: Long): DroneFlightFinding? {
        val last = samples.last()
        if (now - last.t > RemoteIdFlight.INTERCEPT_MAX_SAMPLE_AGE_MS) return null
        val window = samples.filter { it.t >= last.t - RemoteIdFlight.INTERCEPT_WINDOW_MS }
        if (window.size < RemoteIdFlight.INTERCEPT_MIN_SAMPLES) return null
        if (last.t - window.first().t < RemoteIdFlight.INTERCEPT_MIN_SPAN_MS) return null

        // Least-squares line through the relative positions: r(t) = r0 + v * t, t = 0 at the
        // newest sample. Averages position noise instead of trusting two endpoints.
        val n = window.size
        val times = DoubleArray(n) { (window[it].t - last.t) / 1000.0 }
        val tMean = times.average()
        val xMean = window.sumOf { it.rx } / n
        val yMean = window.sumOf { it.ry } / n
        var sTT = 0.0
        var sTX = 0.0
        var sTY = 0.0
        for (i in 0 until n) {
            val dt = times[i] - tMean
            sTT += dt * dt
            sTX += dt * (window[i].rx - xMean)
            sTY += dt * (window[i].ry - yMean)
        }
        if (sTT <= 0.0) return null
        val vx = sTX / sTT
        val vy = sTY / sTT
        val x0 = xMean - vx * tMean
        val y0 = yMean - vy * tMean

        val range = hypot(x0, y0)
        val speed = hypot(vx, vy)
        if (range < 1.0 || speed < RemoteIdFlight.INTERCEPT_MIN_CLOSING_SPEED_MPS) return null
        val closing = -(x0 * vx + y0 * vy) / range
        if (closing < RemoteIdFlight.INTERCEPT_MIN_CLOSING_SPEED_MPS) return null

        // Angle between the relative course and the line from the drone to the phone
        val offCourse = Math.toDegrees(acos((closing / speed).coerceIn(-1.0, 1.0)))
        if (offCourse > RemoteIdFlight.INTERCEPT_COURSE_TOLERANCE_DEG) return null

        // Closest point of approach if the drone holds this relative velocity
        val timeToCpa = -(x0 * vx + y0 * vy) / (speed * speed)
        val cpa = hypot(x0 + vx * timeToCpa, y0 + vy * timeToCpa)
        if (cpa > RemoteIdFlight.INTERCEPT_MAX_CPA_M) return null
        if (timeToCpa > RemoteIdFlight.INTERCEPT_MAX_TIME_TO_CPA_S) return null

        // "Decreasing steadily": the measured ranges themselves, not only the fitted line
        if (window.first().range - last.range < RemoteIdFlight.INTERCEPT_MIN_RANGE_DROP_M) return null
        var decreasing = 0
        for (i in 1 until n) if (window[i].range < window[i - 1].range) decreasing++
        if (decreasing.toDouble() / (n - 1) < RemoteIdFlight.INTERCEPT_MIN_DECREASING_FRACTION) return null

        // The drone's own ground velocity, fitted the same way, along the line to the phone
        val droneVx = (0 until n).sumOf { (times[it] - tMean) * window[it].dx } / sTT
        val droneVy = (0 until n).sumOf { (times[it] - tMean) * window[it].dy } / sTT
        val droneClosing = -(x0 * droneVx + y0 * droneVy) / range
        if (!dronesOwnApproach(droneClosing, closing, spanS = -times.first())) return null

        return DroneFlightFinding(
            DroneFlightPattern.INTERCEPT,
            "${formatMeters(range)}, closing at ${closing.roundToInt()} m/s"
        )
    }

    /**
     * True when the drone itself is flying at the phone, not only the phone at the drone.
     *
     * Detection-lowering: only the relative motion used to be judged, so driving or cycling
     * towards a drone that hovers over a field was reported as "Drone approaching your
     * position" (HIGH). It is safe because a drone flown at the user moves over the ground
     * towards them: with a still user all of the closing speed is the drone's, with a walking
     * user half or more, and a drone chasing a moving car is faster than the closing speed. The
     * drone is still stored and shown, and one within 100 m is still HIGH by its distance.
     *
     * Remaining gap: a drone that flies at a fast-moving user at less than a quarter of the
     * user's own speed, creeps along at under 1.5 m/s, or waits in the user's path, is not
     * called approaching.
     *
     * @param droneClosing the drone's own ground speed towards the phone, m/s
     * @param closing speed at which the range shrinks, m/s
     * @param spanS seconds covered by the fitted positions
     */
    internal fun dronesOwnApproach(droneClosing: Double, closing: Double, spanS: Double): Boolean =
        droneClosing >= INTERCEPT_MIN_DRONE_SPEED_MPS &&
            droneClosing >= INTERCEPT_MIN_DRONE_SHARE * closing &&
            droneClosing * spanS >= INTERCEPT_MIN_DRONE_TRAVEL_M

    // ==================== Circling ====================

    private fun circling(samples: List<Sample>, now: Long): DroneFlightFinding? {
        val last = samples.last()
        if (now - last.t > RemoteIdFlight.CIRCLE_MAX_SAMPLE_GAP_MS) return null
        val band = RemoteIdFlight.CIRCLE_MIN_RADIUS_M..RemoteIdFlight.CIRCLE_MAX_RADIUS_M
        if (last.range !in band) return null

        // Walk back from the newest sample for as long as the drone stays in one radius band
        // and the bearing can be followed without ambiguity, adding up the signed bearing
        // change. The sum is the net turn around the phone: jitter and back-and-forth flying
        // cancel out, only going round accumulates.
        var minRange = last.range
        var maxRange = last.range
        var sweep = 0.0
        var bestSweep = 0.0
        var bestStart = -1
        var i = samples.size - 1
        while (i > 0) {
            val cur = samples[i]
            val prev = samples[i - 1]
            if (cur.t - prev.t > RemoteIdFlight.CIRCLE_MAX_SAMPLE_GAP_MS) break
            if (last.t - prev.t > RemoteIdFlight.CIRCLE_WINDOW_MS) break
            if (prev.range !in band) break
            val step = normalizeDegrees(cur.bearing - prev.bearing)
            if (abs(step) > RemoteIdFlight.CIRCLE_MAX_BEARING_STEP_DEG) break
            val lo = minOf(minRange, prev.range)
            val hi = maxOf(maxRange, prev.range)
            if (hi / lo > RemoteIdFlight.CIRCLE_MAX_RADIUS_RATIO) break
            minRange = lo
            maxRange = hi
            sweep += step
            i--
            val count = samples.size - i
            if (count >= RemoteIdFlight.CIRCLE_MIN_SAMPLES &&
                last.t - prev.t >= RemoteIdFlight.CIRCLE_MIN_SPAN_MS &&
                abs(sweep) > abs(bestSweep)
            ) {
                bestSweep = sweep
                bestStart = i
            }
        }
        if (bestStart < 0 || abs(bestSweep) < RemoteIdFlight.CIRCLE_MIN_SWEEP_DEG) return null

        val orbit = samples.subList(bestStart, samples.size)
        val radius = orbit.map { it.range }.sorted()[orbit.size / 2]

        // The drone must be the one going round
        val cx = orbit.sumOf { it.dx } / orbit.size
        val cy = orbit.sumOf { it.dy } / orbit.size
        val extent = orbit.maxOf { hypot(it.dx - cx, it.dy - cy) }
        if (extent < RemoteIdFlight.CIRCLE_MIN_DRONE_EXTENT_FRACTION * radius) return null

        val laps = maxOf(1, (abs(bestSweep) / 360.0).roundToInt())
        return DroneFlightFinding(
            DroneFlightPattern.CIRCLING,
            "$laps ${if (laps == 1) "lap" else "laps"}, radius about ${formatMeters(roundTo(radius, 10))}"
        )
    }

    // ==================== Following ====================

    private fun following(samples: List<Sample>, now: Long): DroneFlightFinding? {
        val last = samples.last()
        if (now - last.t > RemoteIdFlight.FOLLOW_MAX_SAMPLE_GAP_MS) return null
        if (last.range > RemoteIdFlight.FOLLOW_MAX_RANGE_M) return null

        // Longest run up to now in which the drone never left the range
        var start = samples.size - 1
        var maxRange = last.range
        while (start > 0) {
            val cur = samples[start]
            val prev = samples[start - 1]
            if (cur.t - prev.t > RemoteIdFlight.FOLLOW_MAX_SAMPLE_GAP_MS) break
            if (last.t - prev.t > RemoteIdFlight.FOLLOW_WINDOW_MS) break
            if (prev.range > RemoteIdFlight.FOLLOW_MAX_RANGE_M) break
            maxRange = maxOf(maxRange, prev.range)
            start--
        }
        val first = samples[start]
        val spanMs = last.t - first.t
        if (samples.size - start < RemoteIdFlight.FOLLOW_MIN_SAMPLES || spanMs < RemoteIdFlight.FOLLOW_MIN_SPAN_MS) return null

        val phoneX = last.px - first.px
        val phoneY = last.py - first.py
        val travel = hypot(phoneX, phoneY)
        if (travel < RemoteIdFlight.FOLLOW_MIN_PHONE_TRAVEL_M) return null
        // How far the drone moved in the direction the phone moved
        val along = ((last.dx - first.dx) * phoneX + (last.dy - first.dy) * phoneY) / travel
        if (along < RemoteIdFlight.FOLLOW_MIN_ALONG_FRACTION * travel) return null

        return DroneFlightFinding(
            DroneFlightPattern.FOLLOWING,
            "within ${formatMeters(roundTo(maxRange, 10))} for ${formatDuration(spanMs)} " +
                "while you moved ${formatMeters(roundTo(travel, 10))}"
        )
    }

    // ==================== Helpers ====================

    /** Into (-180, 180]. */
    private fun normalizeDegrees(degrees: Double): Double {
        var d = degrees % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    private fun roundTo(value: Double, step: Int): Double = (value / step).roundToInt().toDouble() * step

    private fun formatMeters(meters: Double): String = RemoteIdSnapshot.formatDistance(maxOf(meters, 0.0))

    private fun formatDuration(ms: Long): String {
        val seconds = ms / 1000
        return if (seconds >= 120) "${seconds / 60} min" else "$seconds s"
    }
}
