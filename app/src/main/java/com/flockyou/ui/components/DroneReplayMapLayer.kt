package com.flockyou.ui.components

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import com.flockyou.detection.remoteid.DroneFlightReplay
import com.flockyou.detection.remoteid.DroneReplayState
import com.flockyou.ui.theme.FlockTheme
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.cos
import kotlin.math.sin

/**
 * Replay layer of the Drones map: the whole recorded path of one flight (faint), the part
 * flown up to the replay position (solid), the operator / take-off position and the drone at
 * the replay position with its course.
 *
 * Same colours and ring-shaped markers as the live layer ([DroneMapLayer]). A plain [Overlay]:
 * one path draw per frame, nothing rebuilt while the replay runs.
 */

internal data class DroneReplayOverlayStyle(
    val drone: Int,
    val operator: Int,
    val outline: Int,
    val start: Int
)

internal class DroneReplayOverlay(
    private val density: Float,
    private val style: DroneReplayOverlayStyle
) : Overlay() {

    @Volatile var replay: DroneFlightReplay? = null
    @Volatile var state: DroneReplayState? = null
    @Volatile var operator: Pair<Double, Double>? = null

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val dash = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    private val geo = GeoPoint(0.0, 0.0)
    private val pixel = Point()
    private val path = Path()

    private fun toPixel(projection: Projection, latitude: Double, longitude: Double): Point {
        geo.setCoords(latitude, longitude)
        return projection.toPixels(geo, pixel)
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val flight = replay ?: return
        val points = flight.points
        if (points.isEmpty()) return
        val now = state

        // Whole path, faint
        path.rewind()
        points.forEachIndexed { index, point ->
            val p = toPixel(projection, point.latitude, point.longitude)
            if (index == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat())
        }
        stroke.color = style.drone
        stroke.alpha = 70
        stroke.strokeWidth = 3f * density
        stroke.pathEffect = dash
        canvas.drawPath(path, stroke)
        stroke.pathEffect = null

        // Flown part, solid
        if (now != null) {
            path.rewind()
            val flown = now.pointsFlown.coerceIn(1, points.size)
            for (index in 0 until flown) {
                val p = toPixel(projection, points[index].latitude, points[index].longitude)
                if (index == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat())
            }
            val p = toPixel(projection, now.latitude, now.longitude)
            path.lineTo(p.x.toFloat(), p.y.toFloat())
            stroke.color = style.drone
            stroke.alpha = 230
            stroke.strokeWidth = 4f * density
            canvas.drawPath(path, stroke)
        }

        // Where the recording starts
        points.first().let { first ->
            val p = toPixel(projection, first.latitude, first.longitude)
            ring(canvas, p.x.toFloat(), p.y.toFloat(), 5f * density, style.start)
        }

        // Operator / take-off position, joined to the drone
        operator?.let { (latitude, longitude) ->
            val o = toPixel(projection, latitude, longitude)
            val ox = o.x.toFloat()
            val oy = o.y.toFloat()
            if (now != null) {
                val d = toPixel(projection, now.latitude, now.longitude)
                stroke.color = style.operator
                stroke.alpha = 150
                stroke.strokeWidth = 1.5f * density
                stroke.pathEffect = dash
                canvas.drawLine(ox, oy, d.x.toFloat(), d.y.toFloat(), stroke)
                stroke.pathEffect = null
            }
            ring(canvas, ox, oy, 7f * density, style.operator)
        }

        // The drone, with its course
        if (now != null) {
            val d = toPixel(projection, now.latitude, now.longitude)
            val x = d.x.toFloat()
            val y = d.y.toFloat()
            now.courseDeg?.let { course ->
                val angle = Math.toRadians(course)
                val length = 20f * density
                stroke.color = style.drone
                stroke.alpha = 255
                stroke.strokeWidth = 3f * density
                canvas.drawLine(x, y, x + (sin(angle) * length).toFloat(), y - (cos(angle) * length).toFloat(), stroke)
            }
            ring(canvas, x, y, 10f * density, style.drone)
        }
    }

    private fun ring(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        fill.color = style.outline
        canvas.drawCircle(x, y, radius + 2f * density, fill)
        fill.color = color
        canvas.drawCircle(x, y, radius, fill)
        fill.color = style.outline
        canvas.drawCircle(x, y, radius * 0.4f, fill)
    }
}

/**
 * Attaches the replay layer to [mapView] while [replay] is not null and keeps it in step with
 * the replay position [state].
 *
 * @param operator operator / take-off position stored with the flight, if any
 */
@Composable
fun DroneReplayMapLayer(
    mapView: MapView?,
    replay: DroneFlightReplay?,
    state: DroneReplayState?,
    operator: Pair<Double, Double>?
) {
    val density = LocalDensity.current.density
    val style = DroneReplayOverlayStyle(
        drone = FlockTheme.colors.mapRemoteIdDrone.toArgb(),
        operator = FlockTheme.colors.mapRemoteIdOperator.toArgb(),
        outline = FlockTheme.colors.mapMarkerOutline.toArgb(),
        start = MaterialTheme.colorScheme.outline.toArgb()
    )
    var overlay by remember { mutableStateOf<DroneReplayOverlay?>(null) }
    val attach = replay != null

    DisposableEffect(mapView, attach, style) {
        val map = mapView
        if (map == null || !attach) {
            overlay = null
            return@DisposableEffect onDispose { }
        }
        val layer = DroneReplayOverlay(density, style)
        map.overlays.add(layer)
        overlay = layer
        onDispose {
            map.overlays.remove(layer)
            map.invalidate()
        }
    }

    LaunchedEffect(overlay, replay, state, operator, mapView) {
        overlay?.let {
            it.replay = replay
            it.state = state
            it.operator = operator
            mapView?.invalidate()
        }
    }
}

/** Every position of a recorded flight worth having in view. */
fun droneReplayMapPoints(replay: DroneFlightReplay, operator: Pair<Double, Double>?): List<GeoPoint> = buildList {
    replay.points.forEach { add(GeoPoint(it.latitude, it.longitude)) }
    operator?.let { add(GeoPoint(it.first, it.second)) }
}
