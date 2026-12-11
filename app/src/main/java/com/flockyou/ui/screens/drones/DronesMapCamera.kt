package com.flockyou.ui.screens.drones

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Camera arithmetic of the Drones map, kept free of Android and osmdroid so it can be unit
 * tested.
 *
 * The map is full-bleed: the floating header covers its top and the bottom sheet its bottom.
 * osmdroid centres and fits on the whole MapView, so a drone, the phone or a flight brought
 * "into view" ended up at the middle of the screen, which is the sheet's top edge or under the
 * sheet. These helpers move the camera so the target sits in the middle of the part of the map
 * that can be seen.
 */
internal object DronesMapCamera {

    /** The part of the map that is left visible at least, whatever the chrome covers. */
    const val MIN_VISIBLE_FRACTION = 0.3

    /** Web Mercator limit, as osmdroid's TileSystemWebMercator. */
    private const val MAX_LATITUDE = 85.05112877980659

    /**
     * Covered top and bottom of a map [mapHeightPx] high, scaled down together when they would
     * leave less than [MIN_VISIBLE_FRACTION] of it visible.
     */
    fun coveredPx(mapHeightPx: Int, topPx: Int, bottomPx: Int): Pair<Double, Double> {
        if (mapHeightPx <= 0) return 0.0 to 0.0
        val top = topPx.coerceAtLeast(0).toDouble()
        val bottom = bottomPx.coerceAtLeast(0).toDouble()
        val maxCovered = mapHeightPx * (1 - MIN_VISIBLE_FRACTION)
        val covered = top + bottom
        if (covered <= maxCovered) return top to bottom
        val scale = maxCovered / covered
        return top * scale to bottom * scale
    }

    /** Height of the visible band of the map, in pixels (at least 1). */
    fun visibleHeightPx(mapHeightPx: Int, topPx: Int, bottomPx: Int): Int {
        val (top, bottom) = coveredPx(mapHeightPx, topPx, bottomPx)
        return max(1, (mapHeightPx - top - bottom).roundToInt())
    }

    /**
     * How far the middle of the visible band lies above the middle of the map, in pixels
     * (negative when more is covered at the top than at the bottom).
     */
    fun visibleCentreShiftPx(mapHeightPx: Int, topPx: Int, bottomPx: Int): Double {
        val (top, bottom) = coveredPx(mapHeightPx, topPx, bottomPx)
        return (bottom - top) / 2
    }

    /**
     * Latitude to give the map centre so that [latitude] is drawn [shiftPx] pixels above it, on a
     * world [worldSizePx] pixels high (osmdroid's TileSystem.MapSize at the target zoom).
     */
    fun centreLatitude(latitude: Double, shiftPx: Double, worldSizePx: Double): Double {
        if (worldSizePx <= 0 || shiftPx == 0.0) return latitude
        val y = y01(latitude) + shiftPx / worldSizePx
        return latitudeOf(y.coerceIn(0.0, 1.0))
    }

    /** Latitude half way between [north] and [south] on the map (Mercator, not degrees). */
    fun mercatorMidLatitude(north: Double, south: Double): Double = latitudeOf((y01(north) + y01(south)) / 2)

    /** 0 at the top of the Web Mercator world, 1 at the bottom. */
    internal fun y01(latitude: Double): Double {
        val lat = Math.toRadians(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
        return 0.5 - ln(tan(PI / 4 + lat / 2)) / (2 * PI)
    }

    internal fun latitudeOf(y01: Double): Double =
        Math.toDegrees(2 * atan(exp(PI * (1 - 2 * y01))) - PI / 2)
}
