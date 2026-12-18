package com.flockyou.ui.components

import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

/**
 * The one way to fit a map to a set of positions.
 *
 * `MapView.zoomToBoundingBox` must not be given a box without extent, or be called on a view
 * without size: the zoom it computes is then infinite and osmdroid's projection loops for
 * ever on the main thread (`Projection.getCloserPixel`). That froze the app on 2026-12-18:
 * the detail screen of a tracker whose sightings were all recorded at the same position,
 * with the phone lying on a desk.
 */
object MapFit {
    /** About 11 m of latitude. A smaller box is one place: centre on it. */
    const val MIN_SPAN_DEGREES = 1e-4
    /** Zoom used for one place. */
    const val POINT_ZOOM = 17.0

    /** True when a box of these spans is one place and must not be fitted. */
    fun isOnePlace(latitudeSpan: Double, longitudeSpan: Double): Boolean =
        !(latitudeSpan >= MIN_SPAN_DEGREES || longitudeSpan >= MIN_SPAN_DEGREES)

    /** True when the view has room for a fit with [paddingPx] on each side. */
    fun hasRoom(width: Int, height: Int, paddingPx: Int): Boolean =
        width > 2 * paddingPx && height > 2 * paddingPx
}

/**
 * Shows [box] with [paddingPx] around it; a box without extent is centred at [pointZoom].
 * Waits for the first layout when the view has no size yet, and does nothing on a view too
 * small for the padding. Call on the main thread.
 */
fun MapView.fitBoxSafely(
    box: BoundingBox,
    animated: Boolean = false,
    paddingPx: Int = 0,
    pointZoom: Double = MapFit.POINT_ZOOM
) {
    val action = {
        if (MapFit.isOnePlace(box.latitudeSpan, box.longitudeSpanWithDateLine)) {
            controller.setZoom(pointZoom)
            controller.setCenter(GeoPoint(box.centerLatitude, box.centerLongitude))
        } else if (MapFit.hasRoom(width, height, paddingPx)) {
            zoomToBoundingBox(box, animated, paddingPx)
        }
    }
    if (isLayoutOccurred && width > 0 && height > 0) action()
    else addOnFirstLayoutListener { _, _, _, _, _ -> action() }
}
