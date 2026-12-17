package com.flockyou.adsb.detect

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Synthetic flights for the speed-enforcement analyser, around a phone at
 * [OrbitTestData.PHONE_LAT] / [OrbitTestData.PHONE_LON] (positions in metres east / north).
 */
internal object SpeedTestData {
    private const val KT = 0.514444

    /** Where the phone is at second t (east, north); stationary by default. */
    fun interface PhonePath {
        fun at(tS: Int): Pair<Double, Double>
    }

    val STILL = PhonePath { 0.0 to 0.0 }

    /**
     * Passes back and forth along a line on [axisDeg] through ([eastM], [northM]), [halfLengthM]
     * either side, turning right at [turnDegPerS] past each end. Simulated each second, sampled
     * every [stepS] like the rules do.
     */
    fun racetrack(
        eastM: Double = 300.0,
        northM: Double = 0.0,
        axisDeg: Double = 0.0,
        halfLengthM: Double = 2_000.0,
        speedKt: Double = 95.0,
        turnDegPerS: Double = 9.0,
        durationS: Int = 900,
        altitudeFt: (Int) -> Int = { 1_200 },
        sendSpeed: Boolean = true,
        phone: PhonePath = STILL,
        stepS: Int = 5,
    ): List<OrbitSample> {
        val rad = Math.toRadians(axisDeg)
        var x = eastM - halfLengthM * sin(rad)
        var y = northM - halfLengthM * cos(rad)
        var track = axisDeg
        var turningTo: Double? = null
        val out = ArrayList<OrbitSample>()
        for (t in 0..durationS) {
            if (t % stepS == 0) out += sample(t, x, y, altitudeFt(t), if (sendSpeed) speedKt else null, phone)
            val target = turningTo
            if (target != null) {
                val left = (target - track + 360.0) % 360.0
                if (left <= turnDegPerS || left > 359.0) { track = target; turningTo = null } else track = (track + turnDegPerS) % 360.0
            } else {
                val along = (x - eastM) * sin(rad) + (y - northM) * cos(rad)
                val outbound = abs(((track - axisDeg + 540.0) % 360.0) - 180.0) < 90.0
                if (outbound && along > halfLengthM) turningTo = (axisDeg + 180.0) % 360.0
                if (!outbound && along < -halfLengthM) turningTo = axisDeg % 360.0
            }
            val m = speedKt * KT
            x += m * sin(Math.toRadians(track))
            y += m * cos(Math.toRadians(track))
        }
        return out
    }

    /** Circle of [radiusM] round ([eastM], [northM]) at [speedKt], low. */
    fun circle(eastM: Double, northM: Double, radiusM: Double, durationS: Int, speedKt: Double = 95.0, stepS: Int = 5): List<OrbitSample> {
        val omega = speedKt * KT / radiusM
        return (0..durationS step stepS).map { t ->
            sample(t, eastM + radiusM * sin(omega * t), northM + radiusM * cos(omega * t), 1_200, speedKt, STILL)
        }
    }

    /**
     * Survey lines: passes on [axisDeg] of [lengthM], each next one [spacingM] further over
     * (a lawnmower pattern), joined by a turn.
     */
    fun lawnmower(lines: Int, lengthM: Double, spacingM: Double, speedKt: Double = 95.0, stepS: Int = 5): List<OrbitSample> {
        val v = speedKt * KT
        val out = ArrayList<OrbitSample>()
        var t = 0
        for (i in 0 until lines) {
            val x = -spacingM * lines / 2 + i * spacingM
            val north = i % 2 == 0
            val legS = (lengthM / v).toInt()
            for (s in 0 until legS step stepS) {
                val y = if (north) -lengthM / 2 + v * s else lengthM / 2 - v * s
                out += sample(t + s, x, y, 1_200, speedKt, STILL)
            }
            t += legS + 40 - (legS % stepS) // 40 s turn, no samples during it
        }
        return out
    }

    fun sample(tS: Int, eastM: Double, northM: Double, altitudeFt: Int?, speedKt: Double?, phone: PhonePath): OrbitSample {
        val (pe, pn) = phone.at(tS)
        return OrbitSample(
            timeMs = OrbitTestData.T0 + tS * 1000L,
            latitude = OrbitTestData.toLat(northM),
            longitude = OrbitTestData.toLon(eastM),
            phoneLatitude = OrbitTestData.toLat(pn),
            phoneLongitude = OrbitTestData.toLon(pe),
            altitudeFt = altitudeFt,
            groundSpeedKt = speedKt,
        )
    }
}
