package com.flockyou.ui.components

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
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
import com.flockyou.detection.remoteid.GroundPosition
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.StateFlow
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.roundToInt

/**
 * Map layers of the Drones screen that are not the live drone layer ([DroneMapLayer]):
 *
 * - [DroneReplayOverlay]: one recorded flight. The whole path (faint, dashed), the part flown up
 *   to the replay position (solid), where the recording starts and ends, the operator / take-off
 *   position, and the drone at the replay position as an arrow pointing along its course, with
 *   its height and speed next to it.
 * - [UserPositionOverlay]: the phone's own position ("You").
 *
 * Same colours and outlined markers as the live layer. Plain [Overlay]s: the replay position is
 * pushed into the overlay and the map is invalidated, so a playing replay costs one overlay
 * draw per frame and no recomposition.
 */

internal data class DroneReplayOverlayStyle(
    val drone: Int,
    val operator: Int,
    val outline: Int,
    val muted: Int,
    val labelBackground: Int,
    val labelText: Int
)

/** Text labels on the map: a rounded box in the surface colour, like the live layer's. */
private class MapLabelPainter(private val density: Float, background: Int, text: Int) {
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = text
        textSize = 12f * density
        isFakeBoldText = true
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = background
        alpha = 225
        style = Paint.Style.FILL
    }
    private val box = RectF()

    /** Draw [text] centred on [x], its top at [top] (or its bottom at [top] when [above]). */
    fun draw(canvas: Canvas, x: Float, top: Float, text: String, above: Boolean = false) {
        val width = textPaint.measureText(text)
        val padX = 6f * density
        val padY = 3f * density
        val height = textPaint.textSize + 2 * padY
        val y0 = if (above) top - height else top
        box.set(x - width / 2 - padX, y0, x + width / 2 + padX, y0 + height)
        canvas.drawRoundRect(box, 6f * density, 6f * density, boxPaint)
        canvas.drawText(text, x - width / 2, y0 + padY + textPaint.textSize * 0.82f, textPaint)
    }
}

internal class DroneReplayOverlay(
    private val density: Float,
    private val style: DroneReplayOverlayStyle
) : Overlay() {

    @Volatile var replay: DroneFlightReplay? = null
    @Volatile var elapsedMs: Long = 0L
    @Volatile var operator: GroundPosition? = null
    @Volatile var operatorLabel: String = "Operator"
    @Volatile var verticalIsAltitude: Boolean = false

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val dash = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    private val labels = MapLabelPainter(density, style.labelBackground, style.labelText)
    private val geo = GeoPoint(0.0, 0.0)
    private val pixel = Point()
    private val path = Path()
    private val arrow = Path()

    private fun toPixel(projection: Projection, latitude: Double, longitude: Double): Point {
        geo.setCoords(latitude, longitude)
        return projection.toPixels(geo, pixel)
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val flight = replay ?: return
        val points = flight.points
        if (points.isEmpty()) return
        val now = flight.stateAt(elapsedMs)

        // Whole path, faint
        path.rewind()
        for (index in points.indices) {
            val p = toPixel(projection, points[index].latitude, points[index].longitude)
            if (index == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat())
        }
        stroke.color = style.drone
        stroke.alpha = 90
        stroke.strokeWidth = 3f * density
        stroke.pathEffect = dash
        canvas.drawPath(path, stroke)
        stroke.pathEffect = null

        // Flown part: an outline under the line keeps it readable on any map colour
        if (now != null) {
            path.rewind()
            val flown = now.pointsFlown.coerceIn(1, points.size)
            for (index in 0 until flown) {
                val p = toPixel(projection, points[index].latitude, points[index].longitude)
                if (index == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat())
            }
            val p = toPixel(projection, now.latitude, now.longitude)
            path.lineTo(p.x.toFloat(), p.y.toFloat())
            stroke.color = style.outline
            stroke.alpha = 255
            stroke.strokeWidth = 7f * density
            canvas.drawPath(path, stroke)
            stroke.color = style.drone
            stroke.strokeWidth = 4f * density
            canvas.drawPath(path, stroke)
        }

        // Where the recording starts and ends
        endpoint(canvas, projection, points.first().latitude, points.first().longitude, "Start")
        if (points.size > 1) endpoint(canvas, projection, points.last().latitude, points.last().longitude, "End")

        // Operator / take-off position, joined to the drone
        operator?.let { position ->
            val o = toPixel(projection, position.latitude, position.longitude)
            val ox = o.x.toFloat()
            val oy = o.y.toFloat()
            if (now != null) {
                val d = toPixel(projection, now.latitude, now.longitude)
                stroke.color = style.operator
                stroke.alpha = 170
                stroke.strokeWidth = 1.5f * density
                stroke.pathEffect = dash
                canvas.drawLine(ox, oy, d.x.toFloat(), d.y.toFloat(), stroke)
                stroke.pathEffect = null
            }
            // A square, as in the map legend: not the drone's shape
            val half = 7f * density
            fill.color = style.outline
            canvas.drawRoundRect(ox - half - 2 * density, oy - half - 2 * density, ox + half + 2 * density, oy + half + 2 * density, 4 * density, 4 * density, fill)
            fill.color = style.operator
            canvas.drawRoundRect(ox - half, oy - half, ox + half, oy + half, 3 * density, 3 * density, fill)
            labels.draw(canvas, ox, oy + half + 5f * density, operatorLabel)
        }

        // The drone: an arrow along its course, or a dot when the course is not known
        if (now != null) {
            val d = toPixel(projection, now.latitude, now.longitude)
            val x = d.x.toFloat()
            val y = d.y.toFloat()
            fill.color = style.drone
            fill.alpha = 50
            canvas.drawCircle(x, y, 22f * density, fill)
            fill.alpha = 255
            val course = now.courseDeg
            if (course != null) {
                val size = 13f * density
                arrow.rewind()
                arrow.moveTo(0f, -size)
                arrow.lineTo(size * 0.75f, size * 0.85f)
                arrow.lineTo(0f, size * 0.4f)
                arrow.lineTo(-size * 0.75f, size * 0.85f)
                arrow.close()
                canvas.save()
                canvas.translate(x, y)
                canvas.rotate(course.toFloat())
                stroke.color = style.outline
                stroke.alpha = 255
                stroke.strokeWidth = 3f * density
                canvas.drawPath(arrow, stroke)
                fill.color = style.drone
                canvas.drawPath(arrow, fill)
                canvas.restore()
            } else {
                fill.color = style.outline
                canvas.drawCircle(x, y, 10f * density, fill)
                fill.color = style.drone
                canvas.drawCircle(x, y, 8f * density, fill)
            }
            val text = listOfNotNull(
                now.heightM?.let { if (verticalIsAltitude) "alt ${it.roundToInt()} m" else "${it.roundToInt()} m" },
                now.speedMps?.let { "${it.roundToInt()} m/s" }
            ).joinToString(" · ")
            if (text.isNotEmpty()) labels.draw(canvas, x, y - 20f * density, text, above = true)
        }
    }

    private fun endpoint(canvas: Canvas, projection: Projection, latitude: Double, longitude: Double, text: String) {
        val p = toPixel(projection, latitude, longitude)
        val x = p.x.toFloat()
        val y = p.y.toFloat()
        fill.color = style.outline
        fill.alpha = 255
        canvas.drawCircle(x, y, 6f * density, fill)
        fill.color = style.muted
        canvas.drawCircle(x, y, 4f * density, fill)
        labels.draw(canvas, x, y + 8f * density, text)
    }
}

/** The phone's own position: a dot with a halo and "You", as on the live layer. */
internal class UserPositionOverlay(
    private val density: Float,
    private val color: Int,
    private val outline: Int,
    labelBackground: Int,
    labelText: Int
) : Overlay() {

    @Volatile var position: GroundPosition? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labels = MapLabelPainter(density, labelBackground, labelText)
    private val geo = GeoPoint(0.0, 0.0)
    private val pixel = Point()

    override fun draw(canvas: Canvas, projection: Projection) {
        val at = position ?: return
        geo.setCoords(at.latitude, at.longitude)
        projection.toPixels(geo, pixel)
        val x = pixel.x.toFloat()
        val y = pixel.y.toFloat()
        fill.color = color
        fill.alpha = 60
        canvas.drawCircle(x, y, 16f * density, fill)
        fill.alpha = 255
        canvas.drawCircle(x, y, 7f * density, fill)
        stroke.color = outline
        stroke.strokeWidth = 2.5f * density
        canvas.drawCircle(x, y, 7f * density, stroke)
        labels.draw(canvas, x, y + 11f * density, "You")
    }
}

/**
 * Attaches the replay layer to [mapView] while [replay] is not null. The replay position is
 * collected from [positionMs] here, outside composition.
 *
 * @param operator operator / take-off position stored with the flight, if any
 */
@Composable
fun DroneReplayMapLayer(
    mapView: MapView?,
    replay: DroneFlightReplay?,
    positionMs: StateFlow<Long>,
    operator: GroundPosition?,
    verticalIsAltitude: Boolean
) {
    val density = LocalDensity.current.density
    val style = DroneReplayOverlayStyle(
        drone = FlockTheme.colors.mapRemoteIdDrone.toArgb(),
        operator = FlockTheme.colors.mapRemoteIdOperator.toArgb(),
        outline = FlockTheme.colors.mapMarkerOutline.toArgb(),
        muted = MaterialTheme.colorScheme.outline.toArgb(),
        labelBackground = MaterialTheme.colorScheme.surface.toArgb(),
        labelText = MaterialTheme.colorScheme.onSurface.toArgb()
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

    LaunchedEffect(overlay, replay, operator, verticalIsAltitude, mapView) {
        val layer = overlay ?: return@LaunchedEffect
        layer.replay = replay
        layer.operator = operator
        layer.verticalIsAltitude = verticalIsAltitude
        positionMs.collect { position ->
            layer.elapsedMs = position
            mapView?.postInvalidate()
        }
    }
}

/** Attaches the "You" marker to [mapView] while [position] is known and [visible]. Drawn above the other layers. */
@Composable
fun UserPositionMapLayer(mapView: MapView?, position: GroundPosition?, visible: Boolean = true) {
    val density = LocalDensity.current.density
    val color = MaterialTheme.colorScheme.primary.toArgb()
    val outline = FlockTheme.colors.mapMarkerOutline.toArgb()
    val labelBackground = MaterialTheme.colorScheme.surface.toArgb()
    val labelText = MaterialTheme.colorScheme.onSurface.toArgb()
    var overlay by remember { mutableStateOf<UserPositionOverlay?>(null) }
    val attach = visible && position != null

    DisposableEffect(mapView, attach, color, outline, labelBackground, labelText) {
        val map = mapView
        if (map == null || !attach) {
            overlay = null
            return@DisposableEffect onDispose { }
        }
        val layer = UserPositionOverlay(density, color, outline, labelBackground, labelText)
        map.overlays.add(layer)
        overlay = layer
        onDispose {
            map.overlays.remove(layer)
            map.invalidate()
        }
    }

    LaunchedEffect(overlay, position, mapView) {
        overlay?.let {
            it.position = position
            mapView?.invalidate()
        }
    }
}

/** Every position of a recorded flight worth having in view. */
fun droneReplayMapPoints(replay: DroneFlightReplay, operator: GroundPosition?): List<GeoPoint> = buildList {
    replay.points.forEach { add(GeoPoint(it.latitude, it.longitude)) }
    operator?.let { add(GeoPoint(it.latitude, it.longitude)) }
}
