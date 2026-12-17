package com.flockyou.detection.gnss

import com.flockyou.detection.gnss.GnssSignalTimeline.ConstellationState
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dilution of precision computed from the directions of the satellites used in the fix.
 *
 * Android does not expose the receiver's own DOP, so the HDOP / VDOP / PDOP fields used to
 * stay null for ever. These are the textbook geometric values: with unit line-of-sight rows
 * `[cosE sinA, cosE cosA, sinE, 1]` (east, north, up, clock) and `Q = (H^T H)^-1`,
 * `HDOP = sqrt(Qee + Qnn)`, `VDOP = sqrt(Quu)`, `PDOP = sqrt(Qee + Qnn + Quu)`.
 *
 * One receiver clock term is used for all constellations. A real multi-constellation solution
 * estimates an extra inter-system bias per constellation, so the receiver's own DOP is
 * slightly higher than this; the values describe the sky geometry, not the receiver's filter.
 */
object GnssDop {

    data class Dop(val hdop: Float, val vdop: Float, val pdop: Float)

    /** Values above this mean the geometry is degenerate; nothing useful to show. */
    const val MAX_REPORTED_DOP = 99.0

    /**
     * @param azimuthElevationDeg one entry per satellite used in the fix (each satellite once,
     *        even when it is tracked on two frequencies)
     * @return null with fewer than four satellites or a degenerate geometry
     */
    fun compute(azimuthElevationDeg: List<Pair<Double, Double>>): Dop? {
        if (azimuthElevationDeg.size < 4) return null
        val n = Array(4) { DoubleArray(4) }
        for ((azDeg, elDeg) in azimuthElevationDeg) {
            val az = Math.toRadians(azDeg)
            val el = Math.toRadians(elDeg)
            val h = doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el), 1.0)
            for (i in 0 until 4) for (j in 0 until 4) n[i][j] += h[i] * h[j]
        }
        val q = invert4(n) ?: return null
        val h2 = q[0][0] + q[1][1]
        val v2 = q[2][2]
        if (h2 <= 0.0 || v2 <= 0.0) return null
        val pdop = sqrt(h2 + v2)
        if (!pdop.isFinite() || pdop > MAX_REPORTED_DOP) return null
        return Dop(sqrt(h2).toFloat(), sqrt(v2).toFloat(), pdop.toFloat())
    }

    /** Gauss-Jordan inverse with partial pivoting; null when singular. */
    private fun invert4(m: Array<DoubleArray>): Array<DoubleArray>? {
        val size = 4
        val a = Array(size) { i -> DoubleArray(2 * size) { j -> if (j < size) m[i][j] else if (j - size == i) 1.0 else 0.0 } }
        for (col in 0 until size) {
            var pivot = col
            for (row in col + 1 until size) if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
            if (abs(a[pivot][col]) < 1e-9) return null
            val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            val p = a[col][col]
            for (j in 0 until 2 * size) a[col][j] /= p
            for (row in 0 until size) {
                if (row == col) continue
                val f = a[row][col]
                if (f == 0.0) continue
                for (j in 0 until 2 * size) a[row][j] -= f * a[col][j]
            }
        }
        return Array(size) { i -> DoubleArray(size) { j -> a[i][j + size] } }
    }
}

/**
 * Finds a whole constellation that stopped being received while another one carried on.
 *
 * An obstruction removes the satellites behind it whatever system they belong to, and each
 * constellation's satellites are spread over the whole sky, so a structure cannot take away
 * one constellation and leave another untouched. Interference can: the constellations do not
 * all share a frequency (GLONASS G1 is at 1602 MHz, BeiDou B1I at 1561 MHz, GPS L1 / Galileo
 * E1 at 1575.42 MHz), and a spoofer that captures the receiver on one system often leaves it
 * unable to track the rest.
 *
 * A receiver may also drop a constellation by itself to save power, which is why this is
 * graded MEDIUM unless receiver gain fell as well.
 */
object GnssConstellationDropout {

    /** Tracked satellites a constellation must have had for its disappearance to mean anything. */
    const val MIN_TRACKED_BEFORE = 4

    /** Mean C/N0 (dB-Hz) it must have had: weak signals come and go on their own. */
    const val MIN_CN0_BEFORE = 28.0

    /** At most this many still tracked afterwards counts as gone. */
    const val MAX_TRACKED_AFTER = 1

    /** A witness constellation must keep this share of its satellites ... */
    const val WITNESS_MIN_SHARE = 0.75

    /** ... and lose no more than this much signal strength (dB). */
    const val WITNESS_MAX_CN0_LOSS_DB = 3.0

    private val ignored = setOf(ConstellationType.SBAS, ConstellationType.UNKNOWN)

    data class Dropout(
        val constellation: ConstellationType,
        val trackedBefore: Int,
        val trackedAfter: Int,
        val cn0Before: Double,
        val witnesses: Set<ConstellationType>
    )

    fun detect(
        before: Map<ConstellationType, ConstellationState>,
        after: Map<ConstellationType, ConstellationState>
    ): List<Dropout> {
        val witnesses = before.filter { (c, b) ->
            val a = after[c]
            c !in ignored && b.tracked >= MIN_TRACKED_BEFORE && a != null &&
                a.tracked >= b.tracked * WITNESS_MIN_SHARE &&
                a.meanCn0DbHz >= b.meanCn0DbHz - WITNESS_MAX_CN0_LOSS_DB
        }.keys
        if (witnesses.isEmpty()) return emptyList()
        return before.mapNotNull { (c, b) ->
            val a = after[c]
            val gone = c !in ignored && b.tracked >= MIN_TRACKED_BEFORE && b.meanCn0DbHz >= MIN_CN0_BEFORE &&
                (a?.tracked ?: 0) <= MAX_TRACKED_AFTER
            if (gone) Dropout(c, b.tracked, a?.tracked ?: 0, b.meanCn0DbHz, witnesses) else null
        }
    }
}
