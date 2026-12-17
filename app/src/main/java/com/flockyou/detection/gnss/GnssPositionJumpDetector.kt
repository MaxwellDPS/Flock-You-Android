package com.flockyou.detection.gnss

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds position and velocity discontinuities in the receiver's own GNSS fixes that no
 * physical movement explains (the POSITION_JUMP pattern).
 *
 * Only fixes from the satellite receiver are fed in (not fused or network fixes, which jump
 * for ordinary reasons). Every fix carries a monotonic timestamp. Three checks:
 *
 *  1. **Teleport.** The distance between two consecutive fixes, less the stated uncertainty
 *     of both ([ACCURACY_SIGMAS] x accuracy), is compared with the farthest the receiver
 *     could have travelled in the elapsed time. For fixes up to [KINEMATIC_MAX_GAP_S] apart
 *     that both report speed, that is `max(speed) * dt + a * dt^2 / 2` with
 *     a = [MAX_ACCELERATION_MPS2]; the receiver's speed comes from Doppler, not from
 *     differencing positions, so it is an independent witness. Otherwise (no speed, or a
 *     longer gap such as a tunnel) only the ceiling [MAX_SPEED_MPS] x dt applies. A jump is
 *     reported when the excess is above the user's threshold (default 100 m).
 *  2. **Speed step.** Reported speed changing by more than [MAX_SPEED_STEP_MPS2] per second
 *     between fixes up to [SPEED_STEP_MAX_GAP_S] apart, after allowing for the stated speed
 *     accuracy.
 *  3. **Moving while at rest.** When the accelerometer says the device has been lying still
 *     ([InertialStillnessTracker]), the fixes must stay where they were when the stillness
 *     began. Displacement beyond the stated uncertainty plus the threshold is reported. This
 *     is the sound form of "gradual drift" detection: a slow lead-away spoof looks like
 *     ordinary travel unless something independent says the device is not travelling.
 *
 * Not detected: a spoofer that moves the position smoothly at a plausible speed with
 * matching Doppler while the device really is moving or being carried.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssPositionJumpDetector {

    companion object {
        const val DEFAULT_THRESHOLD_M = 100.0
        const val ACCURACY_SIGMAS = 2.0
        const val UNKNOWN_ACCURACY_M = 100.0
        const val UNKNOWN_SPEED_ACCURACY_MPS = 1.0
        const val KINEMATIC_MAX_GAP_S = 30.0
        const val MAX_GAP_S = 600.0
        const val MIN_GAP_S = 0.2

        /** 1 g sustained: more than any road vehicle or airliner manoeuvre. */
        const val MAX_ACCELERATION_MPS2 = 10.0

        /** Above airliner ground speed (about 250-300 m/s with tailwind). */
        const val MAX_SPEED_MPS = 350.0

        const val SPEED_STEP_MAX_GAP_S = 3.0
        const val MAX_SPEED_STEP_MPS2 = 40.0

        /** Stillness must have lasted this long before check 3 applies. */
        const val REST_MIN_DURATION_MS = 15_000L

        /** Check 3 only trusts fixes at least this good. */
        const val REST_MAX_ACCURACY_M = 50.0

        const val HISTORY = 60
        private const val EARTH_RADIUS_M = 6_371_000.0

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
        }
    }

    data class Fix(
        /** Monotonic milliseconds (elapsed realtime of the fix). */
        val timeMs: Long,
        val latitude: Double,
        val longitude: Double,
        val accuracyM: Float?,
        val speedMps: Float?,
        val speedAccuracyMps: Float?,
        val isMock: Boolean = false
    )

    enum class JumpKind { TELEPORT, SPEED_STEP, MOVING_WHILE_AT_REST }

    data class Jump(
        val kind: JumpKind,
        val timeMs: Long,
        /** Distance between the fixes (m), or the speed change (m/s) for a speed step. */
        val magnitude: Double,
        /** How far beyond the physically possible (m, or m/s^2 for a speed step). */
        val excess: Double,
        val intervalS: Double,
        val fromMock: Boolean
    )

    /** User-tunable: excess distance (m) that counts as a jump. */
    var thresholdM: Double = DEFAULT_THRESHOLD_M

    private val fixes = ArrayDeque<Fix>()
    private var restAnchor: Fix? = null
    private var restSinceMs: Long? = null

    /**
     * @param stillSinceMs monotonic time since which the accelerometer has shown the device
     *        at rest; null when it is moving or no accelerometer data is available
     */
    fun onFix(fix: Fix, stillSinceMs: Long? = null): Jump? {
        val prev = fixes.lastOrNull()
        fixes.addLast(fix)
        while (fixes.size > HISTORY) fixes.removeFirst()

        var jump: Jump? = null
        if (prev != null) {
            val dt = (fix.timeMs - prev.timeMs) / 1000.0
            if (dt >= MIN_GAP_S && dt <= MAX_GAP_S) {
                jump = teleport(prev, fix, dt) ?: speedStep(prev, fix, dt)
            }
        }
        val rest = movingWhileAtRest(fix, stillSinceMs)
        return jump ?: rest
    }

    private fun accuracy(f: Fix): Double = f.accuracyM?.toDouble()?.takeIf { it > 0 } ?: UNKNOWN_ACCURACY_M

    private fun teleport(prev: Fix, fix: Fix, dt: Double): Jump? {
        val distance = haversineMeters(prev.latitude, prev.longitude, fix.latitude, fix.longitude)
        val uncertainty = ACCURACY_SIGMAS * (accuracy(prev) + accuracy(fix))
        val ceiling = MAX_SPEED_MPS * dt
        val v1 = prev.speedMps
        val v2 = fix.speedMps
        val reachable = if (dt <= KINEMATIC_MAX_GAP_S && v1 != null && v2 != null) {
            minOf(ceiling, max(v1, v2).toDouble().coerceAtLeast(0.0) * dt + MAX_ACCELERATION_MPS2 * dt * dt / 2)
        } else ceiling
        val excess = distance - uncertainty - reachable
        return if (excess > thresholdM) {
            Jump(JumpKind.TELEPORT, fix.timeMs, distance, excess, dt, fix.isMock || prev.isMock)
        } else null
    }

    private fun speedStep(prev: Fix, fix: Fix, dt: Double): Jump? {
        if (dt > SPEED_STEP_MAX_GAP_S) return null
        val v1 = prev.speedMps ?: return null
        val v2 = fix.speedMps ?: return null
        val slack = ACCURACY_SIGMAS * (
            (prev.speedAccuracyMps?.toDouble() ?: UNKNOWN_SPEED_ACCURACY_MPS) +
                (fix.speedAccuracyMps?.toDouble() ?: UNKNOWN_SPEED_ACCURACY_MPS)
            )
        val change = abs(v2 - v1).toDouble() - slack
        val accel = change / dt
        return if (accel > MAX_SPEED_STEP_MPS2) {
            Jump(JumpKind.SPEED_STEP, fix.timeMs, abs(v2 - v1).toDouble(), accel, dt, fix.isMock || prev.isMock)
        } else null
    }

    private fun movingWhileAtRest(fix: Fix, stillSinceMs: Long?): Jump? {
        if (stillSinceMs == null) {
            restAnchor = null
            restSinceMs = null
            return null
        }
        if (restSinceMs != stillSinceMs) {
            // A new period of rest: anchor on the first good fix inside it
            restSinceMs = stillSinceMs
            restAnchor = null
        }
        if (fix.timeMs < stillSinceMs || accuracy(fix) > REST_MAX_ACCURACY_M) return null
        val anchor = restAnchor
        if (anchor == null) {
            restAnchor = fix
            return null
        }
        if (fix.timeMs - stillSinceMs < REST_MIN_DURATION_MS) return null
        val distance = haversineMeters(anchor.latitude, anchor.longitude, fix.latitude, fix.longitude)
        val excess = distance - ACCURACY_SIGMAS * (accuracy(anchor) + accuracy(fix))
        if (excess <= thresholdM) return null
        // Re-anchor so a continuing drift is reported per further threshold, not per fix
        restAnchor = fix
        return Jump(
            JumpKind.MOVING_WHILE_AT_REST, fix.timeMs, distance, excess,
            (fix.timeMs - anchor.timeMs) / 1000.0, fix.isMock || anchor.isMock
        )
    }

    /**
     * Reported speeds of the last [count] fixes with a speed in the [windowMs] before
     * [timeMs], oldest first (fewer when fewer are there).
     */
    fun recentSpeeds(timeMs: Long, windowMs: Long, count: Int): List<Double> =
        fixes.filter { timeMs - it.timeMs in 0..windowMs }
            .mapNotNull { it.speedMps?.toDouble() }
            .takeLast(count)

    val lastFix: Fix? get() = fixes.lastOrNull()

    fun reset() {
        fixes.clear()
        restAnchor = null
        restSinceMs = null
    }
}

/**
 * Decides from accelerometer samples whether the device is lying still.
 *
 * The magnitude of the acceleration vector is constant (gravity) for a device at rest and its
 * standard deviation over a couple of seconds is sensor noise, around 0.01-0.03 m/s^2. Held
 * in a hand, in a pocket or in a moving vehicle it is several times that. A bucket of
 * [bucketMs] whose standard deviation is at most [stillStdDev] counts as still; the first
 * bucket that is not ends the period of rest. A very smooth vehicle or vessel could pass as
 * still, which is why the check built on this is graded below the other position checks.
 *
 * Not thread-safe; the owner serialises access.
 */
class InertialStillnessTracker(
    private val bucketMs: Long = 2_000L,
    private val stillStdDev: Double = 0.05,
    private val minSamplesPerBucket: Int = 5,
    private val staleAfterMs: Long = 6_000L
) {
    private var bucketStartMs: Long = -1L
    private var n = 0
    private var sum = 0.0
    private var sumSq = 0.0
    private var stillSince: Long? = null
    private var lastSampleMs: Long = -1L

    fun addSample(timeMs: Long, x: Float, y: Float, z: Float) {
        if (lastSampleMs >= 0 && (timeMs < lastSampleMs || timeMs - lastSampleMs > staleAfterMs)) {
            // Out of order or a gap in the data: what happened in between is unknown
            stillSince = null
            bucketStartMs = -1L
        }
        lastSampleMs = timeMs
        if (bucketStartMs < 0) startBucket(timeMs)
        if (timeMs - bucketStartMs >= bucketMs) {
            closeBucket()
            startBucket(timeMs)
        }
        val magnitude = sqrt((x * x + y * y + z * z).toDouble())
        n++
        sum += magnitude
        sumSq += magnitude * magnitude
    }

    private fun startBucket(timeMs: Long) {
        bucketStartMs = timeMs
        n = 0
        sum = 0.0
        sumSq = 0.0
    }

    private fun closeBucket() {
        if (n < minSamplesPerBucket) {
            stillSince = null
            return
        }
        val mean = sum / n
        val variance = (sumSq / n - mean * mean).coerceAtLeast(0.0)
        if (sqrt(variance) <= stillStdDev) {
            if (stillSince == null) stillSince = bucketStartMs
        } else {
            stillSince = null
        }
    }

    /** True while accelerometer samples are arriving (the last one is not stale). */
    fun isReporting(nowMs: Long): Boolean = lastSampleMs >= 0 && nowMs - lastSampleMs in 0..staleAfterMs

    /** Monotonic time since which the device has been at rest, or null (moving / no data). */
    fun stillSinceMs(nowMs: Long): Long? {
        if (lastSampleMs < 0 || nowMs - lastSampleMs > staleAfterMs) return null
        return stillSince
    }

    fun reset() {
        bucketStartMs = -1L
        n = 0
        sum = 0.0
        sumSq = 0.0
        stillSince = null
        lastSampleMs = -1L
    }
}
