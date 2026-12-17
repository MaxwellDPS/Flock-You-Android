package com.flockyou.adsb.detect

import kotlin.math.cos
import kotlin.math.sin

/** Synthetic tracks around a phone at [PHONE_LAT] / [PHONE_LON], in metres east / north of it. */
internal object OrbitTestData {
    const val PHONE_LAT = 47.0
    const val PHONE_LON = 8.0
    private const val M_PER_DEG = 111_194.93
    const val T0 = 1_700_000_000_000L

    fun toLat(northM: Double) = PHONE_LAT + northM / M_PER_DEG
    fun toLon(eastM: Double) = PHONE_LON + eastM / (M_PER_DEG * cos(Math.toRadians(PHONE_LAT)))

    /** Circle of [radiusM] centred [centreEastM] / [centreNorthM] from the phone, flown at [speedMps]. */
    fun orbit(
        centreEastM: Double, centreNorthM: Double, radiusM: Double,
        durationS: Int, speedMps: Double = 50.0, stepS: Int = 5, withPhone: Boolean = true,
    ): List<OrbitSample> {
        val omega = speedMps / radiusM
        return (0..durationS step stepS).map { t ->
            val a = omega * t
            sample(t, centreEastM + radiusM * sin(a), centreNorthM + radiusM * cos(a), withPhone)
        }
    }

    /** Straight line from (x0, y0) along (dx, dy) per second. */
    fun straight(x0: Double, y0: Double, dxPerS: Double, dyPerS: Double, durationS: Int, stepS: Int = 5): List<OrbitSample> =
        (0..durationS step stepS).map { t -> sample(t, x0 + dxPerS * t, y0 + dyPerS * t, true) }

    fun sample(tS: Int, eastM: Double, northM: Double, withPhone: Boolean) = OrbitSample(
        timeMs = T0 + tS * 1000L,
        latitude = toLat(northM),
        longitude = toLon(eastM),
        phoneLatitude = if (withPhone) PHONE_LAT else null,
        phoneLongitude = if (withPhone) PHONE_LON else null,
    )
}
