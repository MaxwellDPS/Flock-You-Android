package com.flockyou.ui.components

import android.graphics.DashPathEffect
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import com.flockyou.R
import com.flockyou.data.model.Detection
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

/**
 * Map overlays for drones identified by Remote ID: the drone's broadcast position, its
 * operator's position and a dashed line between the two. The detection's own marker stays
 * where the phone was when it heard the drone; these show where the drone says it is.
 */
object RemoteIdMapOverlays {

    /** Marker subclasses so the overlays can be told apart from detection markers. */
    class DroneMarker(map: MapView) : Marker(map)
    class OperatorMarker(map: MapView) : Marker(map)
    class DroneOperatorLine : Polyline()

    // Sizes are screen pixels at density 1 and are scaled by the display density below, so the
    // markers are the same physical size on every screen (they were raw pixels before).
    private const val DRONE_DOT_DP = 14f
    private const val OPERATOR_DOT_DP = 12f
    private const val RING_DP = 3f
    private const val LINE_DP = 2f

    /**
     * Replace the Remote ID overlays of [map] with those of [detections].
     * @return the positions added, so the caller can include them when fitting the view
     */
    fun update(map: MapView, detections: List<Detection>): List<GeoPoint> {
        map.overlays.removeAll { it is DroneOperatorLine }
        // Detection-marker rebuilds remove every Marker, including ours; this covers the
        // case where they did not
        map.overlays.removeAll { it is DroneMarker || it is OperatorMarker }

        val points = mutableListOf<GeoPoint>()
        for (detection in detections) {
            val snapshot = RemoteIdSnapshot.fromRawData(detection.rawData) ?: continue
            points += add(map, snapshot)
        }
        return points
    }

    /** Add the overlays of one drone. */
    fun add(map: MapView, snapshot: RemoteIdSnapshot): List<GeoPoint> {
        val drone = if (snapshot.hasDronePosition) GeoPoint(snapshot.droneLatitude!!, snapshot.droneLongitude!!) else null
        val operator =
            if (snapshot.hasOperatorPosition) GeoPoint(snapshot.operatorLatitude!!, snapshot.operatorLongitude!!) else null
        val label = snapshot.uasId ?: "no ID received"
        // Category colours from the design tokens (map.remoteId*), read as colour resources because
        // osmdroid overlays are drawn outside Compose
        val context = map.context
        val density = context.resources.displayMetrics.density
        val droneColor = ContextCompat.getColor(context, R.color.map_remote_id_drone)
        val operatorColor = ContextCompat.getColor(context, R.color.map_remote_id_operator)
        val fillColor = ContextCompat.getColor(context, R.color.map_marker_outline)

        if (drone != null && operator != null) {
            map.overlays.add(DroneOperatorLine().apply {
                setPoints(listOf(operator, drone))
                outlinePaint.color = droneColor
                outlinePaint.strokeWidth = LINE_DP * density
                outlinePaint.pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
                infoWindow = null
            })
        }
        if (drone != null) {
            map.overlays.add(DroneMarker(map).apply {
                position = drone
                title = "Drone (Remote ID)"
                snippet = buildString {
                    append(label)
                    snapshot.heightM?.let { append("\nHeight ${it.toInt()} m") }
                    snapshot.speedMps?.let { append("\nSpeed ${"%.1f".format(java.util.Locale.US, it)} m/s") }
                }
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = dot(droneColor, fillColor, DRONE_DOT_DP, density)
            })
        }
        if (operator != null) {
            map.overlays.add(OperatorMarker(map).apply {
                position = operator
                title = "Drone operator (Remote ID)"
                snippet = label + (snapshot.operatorLocationTypeEnum?.let { "\n${it.displayName}" } ?: "")
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = dot(operatorColor, fillColor, OPERATOR_DOT_DP, density)
            })
        }
        return listOfNotNull(drone, operator)
    }

    /** Ring-shaped dot, visually distinct from the filled threat-level detection markers. */
    private fun dot(color: Int, fill: Int, sizeDp: Float, density: Float): GradientDrawable =
        GradientDrawable().apply {
            val sizePx = (sizeDp * density).toInt()
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke((RING_DP * density).toInt(), color)
            setSize(sizePx, sizePx)
        }
}
