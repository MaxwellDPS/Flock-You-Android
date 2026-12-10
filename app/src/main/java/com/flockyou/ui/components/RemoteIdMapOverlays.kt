package com.flockyou.ui.components

import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.drawable.GradientDrawable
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

    private val DRONE_COLOR = Color.parseColor("#6A1B9A")
    private val OPERATOR_COLOR = Color.parseColor("#00838F")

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

        if (drone != null && operator != null) {
            map.overlays.add(DroneOperatorLine().apply {
                setPoints(listOf(operator, drone))
                outlinePaint.color = DRONE_COLOR
                outlinePaint.strokeWidth = 4f
                outlinePaint.pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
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
                icon = dot(DRONE_COLOR, 36)
            })
        }
        if (operator != null) {
            map.overlays.add(OperatorMarker(map).apply {
                position = operator
                title = "Drone operator (Remote ID)"
                snippet = label + (snapshot.operatorLocationTypeEnum?.let { "\n${it.displayName}" } ?: "")
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = dot(OPERATOR_COLOR, 30)
            })
        }
        return listOfNotNull(drone, operator)
    }

    /** Ring-shaped dot, visually distinct from the filled threat-level detection markers. */
    private fun dot(color: Int, sizePx: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
        setStroke(8, color)
        setSize(sizePx, sizePx)
    }
}
