package com.flockyou.detection.gnss

import kotlin.math.max
import kotlin.math.min

/**
 * Compares the satellite receiver's position with the platform's network-derived position
 * (cell towers and Wi-Fi access points), which does not depend on the GNSS signals.
 *
 * A spoofer moves the GNSS position; it does not move the cell towers and access points the
 * phone can hear. When the two positions disagree by far more than both stated accuracies
 * allow, and keep disagreeing, one of them is wrong - and counterfeit satellite signals are
 * the way to make the GNSS one wrong.
 *
 * Rule for one comparison (all distances in metres, times monotonic milliseconds):
 *
 *     allowance = ACCURACY_SIGMAS * (gnssAccuracy + networkAccuracy)      stated accuracies
 *               + max(speed, ASSUMED_SPEED_MPS) * |tGnss - tNetwork|      travel between the two fixes
 *     excess    = distance - allowance
 *     divergent = excess >= minDivergenceM
 *
 * Android accuracies are 68 % radii, so three times their sum is "well beyond" both. Fixes
 * are only paired when taken within [MAX_PAIR_GAP_MS] of each other, a network fix worse than
 * [MAX_NETWORK_ACCURACY_M] or a GNSS fix worse than [MAX_GNSS_ACCURACY_M] is not compared at
 * all, and a mock network fix is never used (it is not an independent witness).
 *
 * Grading:
 *  - [State.DIVERGENT]: the latest comparison(s) diverge, not yet sustained. One wrong
 *    network fix does this, so it is weak evidence.
 *  - [State.SUSTAINED]: at least [SUSTAINED_MIN_COMPARISONS] consecutive network fixes over at
 *    least [SUSTAINED_MIN_MS] all diverge. [Assessment.agreedBefore] tells whether the two
 *    positions agreed shortly before ([AGREEMENT_MAX_AGE_MS] before the divergence began) at
 *    the place where the divergence is seen (the agreed position is within
 *    [AGREEMENT_MAX_DISTANCE_M] of the current GNSS or the current network position, i.e.
 *    one of the two has not moved since): if they did, the place itself is not the
 *    explanation. Agreeing hours earlier, or somewhere neither position is now, says nothing
 *    about this place: the session-wide flag it replaces made a relocated access point at a
 *    café count as "after agreement" because the two had agreed at home in the morning.
 *
 * Known innocent cause: the network position is looked up from a database of access-point
 * and cell locations. An access point that was moved (a router taken to a new home, a
 * hotspot on a train) is reported at its old place until the database catches up, with a
 * confident accuracy. That error is there from the first comparison at that place, which is
 * why a divergence that began after the two agreed is graded higher than one that was there
 * from the start.
 *
 * Network fixes are only those the platform delivers passively (caused by other apps or the
 * system); this check never asks for one. With no network fix of acceptable accuracy close
 * in time to a GNSS fix, or none within [RESULT_FRESH_MS], the state is
 * [State.NOT_ASSESSABLE]: no finding and no "agrees" either.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssPositionCrossCheck {

    companion object {
        const val ACCURACY_SIGMAS = 3.0
        const val MAX_NETWORK_ACCURACY_M = 3_000.0
        const val MAX_GNSS_ACCURACY_M = 200.0
        const val UNKNOWN_GNSS_ACCURACY_M = 100.0
        const val MAX_PAIR_GAP_MS = 15_000L

        /** Speed assumed between the two fixes when the receiver reports less (126 km/h). */
        const val ASSUMED_SPEED_MPS = 35.0

        /** Excess over the allowance that counts as a divergence. */
        const val DEFAULT_MIN_DIVERGENCE_M = 500.0

        const val SUSTAINED_MIN_COMPARISONS = 3
        const val SUSTAINED_MIN_MS = 60_000L

        /** A comparison older than this says nothing about the present. */
        const val RESULT_FRESH_MS = 180_000L

        /** An agreement older than this, at the start of the divergence, does not count. */
        const val AGREEMENT_MAX_AGE_MS = 10 * 60_000L

        /**
         * Largest distance between the network positions of the agreement and of the latest
         * divergent comparison for the agreement to be "at the same place".
         */
        const val AGREEMENT_MAX_DISTANCE_M = 1_000.0

        /** How long a GNSS fix is kept for pairing. */
        const val GNSS_HISTORY_MS = 60_000L
    }

    data class Fix(
        /** Monotonic milliseconds (elapsed realtime of the fix). */
        val timeMs: Long,
        val latitude: Double,
        val longitude: Double,
        /** 68 % horizontal accuracy radius in metres; null when not reported. */
        val accuracyM: Float?,
        val speedMps: Float? = null
    )

    enum class State { NOT_ASSESSABLE, CONSISTENT, DIVERGENT, SUSTAINED }

    /** One GNSS fix against one network fix. */
    data class Comparison(
        val timeMs: Long,
        val distanceM: Double,
        val allowanceM: Double,
        val gnssAccuracyM: Double,
        val networkAccuracyM: Double,
        val pairGapMs: Long,
        val divergent: Boolean,
        /** The network fix of the comparison (the position that does not depend on GNSS). */
        val networkLatitude: Double = 0.0,
        val networkLongitude: Double = 0.0,
        /** The GNSS fix of the comparison. */
        val gnssLatitude: Double = 0.0,
        val gnssLongitude: Double = 0.0
    ) {
        val excessM: Double get() = distanceM - allowanceM
    }

    data class Assessment(
        val state: State,
        /** The latest comparison; null when [state] is NOT_ASSESSABLE. */
        val latest: Comparison?,
        /** Consecutive divergent comparisons up to the latest one. */
        val divergentComparisons: Int,
        /** Time from the first to the latest comparison of the divergent run. */
        val divergentForMs: Long,
        /**
         * When divergent: the two positions agreed recently and at the place of the divergence
         * (see [AGREEMENT_MAX_AGE_MS], [AGREEMENT_MAX_DISTANCE_M]). True when they agree now,
         * false when nothing is assessed.
         */
        val agreedBefore: Boolean
    )

    /** Excess (m) over the allowance that counts as a divergence. */
    var minDivergenceM: Double = DEFAULT_MIN_DIVERGENCE_M

    private val gnssFixes = ArrayDeque<Fix>()
    private var lastNetworkFixMs: Long? = null
    private var latest: Comparison? = null
    private var divergentRunStartMs: Long? = null
    private var divergentRunCount = 0
    /** The latest agreeing comparison. */
    private var lastAgreement: Comparison? = null

    fun onGnssFix(fix: Fix) {
        gnssFixes.addLast(fix)
        while (gnssFixes.isNotEmpty() && fix.timeMs - gnssFixes.first().timeMs > GNSS_HISTORY_MS) {
            gnssFixes.removeFirst()
        }
    }

    /**
     * Take one network-derived fix. Returns the comparison made with the GNSS fix nearest in
     * time, or null when the fix cannot be compared (too inaccurate, a repeat of the previous
     * one, or no GNSS fix close enough in time).
     */
    fun onNetworkFix(fix: Fix): Comparison? {
        val previous = lastNetworkFixMs
        if (previous != null && fix.timeMs <= previous) return null   // the same fix delivered twice
        lastNetworkFixMs = fix.timeMs

        val networkAccuracy = fix.accuracyM?.toDouble()?.takeIf { it > 0 } ?: return null
        if (networkAccuracy > MAX_NETWORK_ACCURACY_M) return null

        val gnss = gnssFixes.minByOrNull { kotlin.math.abs(it.timeMs - fix.timeMs) } ?: return null
        val gap = kotlin.math.abs(gnss.timeMs - fix.timeMs)
        if (gap > MAX_PAIR_GAP_MS) return null
        val gnssAccuracy = gnss.accuracyM?.toDouble()?.takeIf { it > 0 } ?: UNKNOWN_GNSS_ACCURACY_M
        if (gnssAccuracy > MAX_GNSS_ACCURACY_M) return null

        val speed = min(
            max(gnss.speedMps?.toDouble() ?: 0.0, ASSUMED_SPEED_MPS),
            GnssPositionJumpDetector.MAX_SPEED_MPS
        )
        val allowance = ACCURACY_SIGMAS * (gnssAccuracy + networkAccuracy) + speed * gap / 1000.0
        val distance = GnssPositionJumpDetector.haversineMeters(
            gnss.latitude, gnss.longitude, fix.latitude, fix.longitude
        )
        val comparison = Comparison(
            timeMs = fix.timeMs,
            distanceM = distance,
            allowanceM = allowance,
            gnssAccuracyM = gnssAccuracy,
            networkAccuracyM = networkAccuracy,
            pairGapMs = gap,
            divergent = distance - allowance >= minDivergenceM,
            networkLatitude = fix.latitude,
            networkLongitude = fix.longitude,
            gnssLatitude = gnss.latitude,
            gnssLongitude = gnss.longitude
        )
        latest = comparison
        if (comparison.divergent) {
            if (divergentRunStartMs == null) divergentRunStartMs = fix.timeMs
            divergentRunCount++
        } else {
            divergentRunStartMs = null
            divergentRunCount = 0
            lastAgreement = comparison
        }
        return comparison
    }

    /** Whether the latest agreement was recent and local relative to the divergent run. */
    private fun agreedRecentlyHere(last: Comparison): Boolean {
        val agreement = lastAgreement ?: return false
        val runStart = divergentRunStartMs ?: return false
        if (runStart - agreement.timeMs !in 0..AGREEMENT_MAX_AGE_MS) return false
        // When they agreed the two positions were one place; take the network one
        val toNetwork = GnssPositionJumpDetector.haversineMeters(
            agreement.networkLatitude, agreement.networkLongitude, last.networkLatitude, last.networkLongitude
        )
        val toGnss = GnssPositionJumpDetector.haversineMeters(
            agreement.networkLatitude, agreement.networkLongitude, last.gnssLatitude, last.gnssLongitude
        )
        return minOf(toNetwork, toGnss) <= AGREEMENT_MAX_DISTANCE_M
    }

    fun assess(nowMs: Long): Assessment {
        val last = latest
        if (last == null || nowMs - last.timeMs > RESULT_FRESH_MS || nowMs < last.timeMs - MAX_PAIR_GAP_MS) {
            return Assessment(State.NOT_ASSESSABLE, null, 0, 0L, false)
        }
        if (!last.divergent) return Assessment(State.CONSISTENT, last, 0, 0L, true)
        val runMs = last.timeMs - (divergentRunStartMs ?: last.timeMs)
        val sustained = divergentRunCount >= SUSTAINED_MIN_COMPARISONS && runMs >= SUSTAINED_MIN_MS
        return Assessment(
            state = if (sustained) State.SUSTAINED else State.DIVERGENT,
            latest = last,
            divergentComparisons = divergentRunCount,
            divergentForMs = runMs,
            agreedBefore = agreedRecentlyHere(last)
        )
    }

    fun reset() {
        gnssFixes.clear()
        lastNetworkFixMs = null
        latest = null
        divergentRunStartMs = null
        divergentRunCount = 0
        lastAgreement = null
    }
}
