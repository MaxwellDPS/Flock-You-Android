package com.flockyou.ui.components

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.remoteid.LiveDrone
import com.flockyou.detection.remoteid.LiveDrones
import com.flockyou.ui.theme.FlockTheme
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Live drone layer of the map: for every drone being received over Remote ID its position,
 * flight track, operator / take-off position and a label, plus the phone's own position.
 *
 * Takes plain state and holds no view model: give it the map and a list of [LiveDrone]
 * (see [LiveDrones.from]) and it keeps the overlay in step. Extends the static Remote ID
 * overlays of [RemoteIdMapOverlays] (same colours and ring-shaped markers); those show where a
 * stored detection's drone was, this shows what is in the air now.
 */

/** Colours of the live layer, taken from the theme by [DroneMapLayer]. */
internal data class LiveDroneOverlayStyle(
    val drone: Int,
    val operator: Int,
    /** Drone flying a pattern around / towards the user. */
    val alert: Int,
    val outline: Int,
    val phone: Int,
    val labelBackground: Int,
    val labelText: Int,
    val labelSecondaryText: Int
)

/**
 * Draws all drones straight onto the map canvas. A plain [Overlay] (not Markers), so it is left
 * alone when the map screen clears and rebuilds its detection Markers, and labels are always
 * visible without tapping.
 */
internal class LiveDroneOverlay(
    private val density: Float,
    private val style: LiveDroneOverlayStyle,
    private val onTap: (LiveDrone) -> Unit
) : Overlay() {

    @Volatile
    var drones: List<LiveDrone> = emptyList()

    /** Draw the phone's stored position; off where the screen draws the current one itself. */
    @Volatile
    var showPhone: Boolean = true

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density
        isFakeBoldText = true
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * density }
    private val dash = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    private val staleDash = DashPathEffect(floatArrayOf(2f * density, 5f * density), 0f)
    private val geo = GeoPoint(0.0, 0.0)
    private val pixel = Point()
    private val other = Point()
    private val path = Path()
    private val rect = RectF()
    /** Label boxes already drawn in this frame, so close drones' labels do not cover each other. */
    private val placed = ArrayList<RectF>()
    private var placedCount = 0

    private fun toPixel(projection: Projection, latitude: Double, longitude: Double, out: Point): Point {
        geo.setCoords(latitude, longitude)
        return projection.toPixels(geo, out)
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val list = drones
        placedCount = 0
        // Bottom to top: tracks and lines, operators, the phone, drones, labels
        for (drone in list) drawTrack(canvas, projection, drone)
        for (drone in list) drawOperator(canvas, projection, drone)
        if (showPhone) LiveDrones.phonePosition(list)?.let { (lat, lon) -> drawPhone(canvas, projection, lat, lon) }
        for (drone in list) drawDrone(canvas, projection, drone)
        for (drone in list) drawLabel(canvas, projection, drone)
    }

    private fun colorOf(drone: LiveDrone): Int = if (drone.flightPattern != null) style.alert else style.drone

    private fun drawTrack(canvas: Canvas, projection: Projection, drone: LiveDrone) {
        if (drone.track.size < 2) return
        path.rewind()
        drone.track.forEachIndexed { index, point ->
            toPixel(projection, point.latitude, point.longitude, pixel)
            if (index == 0) path.moveTo(pixel.x.toFloat(), pixel.y.toFloat()) else path.lineTo(pixel.x.toFloat(), pixel.y.toFloat())
        }
        stroke.color = colorOf(drone)
        stroke.alpha = if (drone.stale) 90 else 200
        stroke.strokeWidth = 3f * density
        stroke.pathEffect = if (drone.stale) staleDash else null
        canvas.drawPath(path, stroke)
        stroke.pathEffect = null
    }

    private fun drawOperator(canvas: Canvas, projection: Projection, drone: LiveDrone) {
        if (!drone.hasOperatorPosition) return
        toPixel(projection, drone.operatorLatitude!!, drone.operatorLongitude!!, pixel)
        if (drone.hasPosition) {
            toPixel(projection, drone.latitude!!, drone.longitude!!, other)
            stroke.color = style.operator
            stroke.alpha = if (drone.stale) 90 else 180
            stroke.strokeWidth = 2f * density
            stroke.pathEffect = dash
            canvas.drawLine(pixel.x.toFloat(), pixel.y.toFloat(), other.x.toFloat(), other.y.toFloat(), stroke)
            stroke.pathEffect = null
        }
        // Ring, like the static operator marker
        ring(canvas, pixel.x.toFloat(), pixel.y.toFloat(), 6f * density, style.operator, if (drone.stale) 120 else 255)
    }

    private fun drawPhone(canvas: Canvas, projection: Projection, latitude: Double, longitude: Double) {
        toPixel(projection, latitude, longitude, pixel)
        val x = pixel.x.toFloat()
        val y = pixel.y.toFloat()
        fill.color = style.phone
        fill.alpha = 60
        canvas.drawCircle(x, y, 14f * density, fill)
        fill.alpha = 255
        canvas.drawCircle(x, y, 6f * density, fill)
        stroke.color = style.outline
        stroke.alpha = 255
        stroke.strokeWidth = 2f * density
        canvas.drawCircle(x, y, 6f * density, stroke)
        label(canvas, x, y + 10f * density, "You", null, null, style.phone, below = true)
    }

    private fun drawDrone(canvas: Canvas, projection: Projection, drone: LiveDrone) {
        if (!drone.hasPosition) return
        toPixel(projection, drone.latitude!!, drone.longitude!!, pixel)
        val x = pixel.x.toFloat()
        val y = pixel.y.toFloat()
        val color = colorOf(drone)
        val alpha = if (drone.stale) 120 else 255
        // Heading tick (direction of travel) when the drone reports one and is moving
        val direction = drone.directionDeg
        if (direction != null && (drone.speedMps ?: 0.0) >= 1.0 && !drone.stale) {
            val length = 18f * density
            val rad = Math.toRadians(direction)
            stroke.color = color
            stroke.alpha = alpha
            stroke.strokeWidth = 3f * density
            canvas.drawLine(x, y, x + (length * sin(rad)).toFloat(), y - (length * cos(rad)).toFloat(), stroke)
        }
        if (drone.flightPattern != null) {
            // Second cue besides colour: a halo around a drone flying a pattern
            fill.color = color
            fill.alpha = 60
            canvas.drawCircle(x, y, 16f * density, fill)
        }
        fill.color = color
        fill.alpha = alpha
        canvas.drawCircle(x, y, 8f * density, fill)
        stroke.color = style.outline
        stroke.alpha = alpha
        stroke.strokeWidth = 2f * density
        canvas.drawCircle(x, y, 8f * density, stroke)
    }

    private fun drawLabel(canvas: Canvas, projection: Projection, drone: LiveDrone) {
        if (!drone.hasPosition) return
        toPixel(projection, drone.latitude!!, drone.longitude!!, pixel)
        label(
            canvas,
            pixel.x.toFloat() + 12f * density,
            pixel.y.toFloat(),
            drone.shortTitle,
            drone.statusLine.takeIf { it.isNotEmpty() },
            drone.flightSummary?.takeIf { drone.flightPattern != null },
            colorOf(drone),
            below = false,
            dimmed = drone.stale,
            anchorX = pixel.x.toFloat(),
            anchorY = pixel.y.toFloat()
        )
    }

    /** Text box with a coloured edge. [below]: centred under (x, y); otherwise to the right of it. */
    private fun label(
        canvas: Canvas,
        x: Float,
        y: Float,
        title: String,
        line2: String?,
        line3: String?,
        edgeColor: Int,
        below: Boolean,
        dimmed: Boolean = false,
        anchorX: Float = x,
        anchorY: Float = y
    ) {
        val pad = 4f * density
        val titleHeight = titlePaint.descent() - titlePaint.ascent()
        val lineHeight = textPaint.descent() - textPaint.ascent()
        // (text, emphasised): the pattern line is the important one and gets the full text colour
        val lines = listOfNotNull(line2?.let { it to false }, line3?.let { it to true })
        val width = maxOf(titlePaint.measureText(title), lines.maxOfOrNull { textPaint.measureText(it.first) } ?: 0f) + 2 * pad
        val height = titleHeight + lines.size * lineHeight + 2 * pad
        val baseLeft = if (below) x - width / 2 else x
        val baseTop = if (below) y else y - height / 2
        // First free spot: as asked, then on the other side of the marker, then stepped up and
        // down; when every spot is taken the label goes where it was asked for.
        val gap = 2f * density
        val otherLeft = if (below) baseLeft else anchorX - (x - anchorX) - width
        var left = baseLeft
        var top = baseTop
        search@ for (step in 0..6) {
            val dy = if (step == 0) 0f else ((step + 1) / 2) * (height + gap) * (if (step % 2 == 1) 1 else -1)
            for (candidateLeft in floatArrayOf(baseLeft, otherLeft)) {
                rect.set(candidateLeft, baseTop + dy, candidateLeft + width, baseTop + dy + height)
                if (isFree(rect)) {
                    left = candidateLeft
                    top = baseTop + dy
                    break@search
                }
            }
        }
        rect.set(left, top, left + width, top + height)
        reserve(rect)
        // Leader line when the label had to move off its marker
        if (!below && (top > anchorY || top + height < anchorY)) {
            stroke.color = edgeColor
            stroke.alpha = if (dimmed) 90 else 160
            stroke.strokeWidth = 1f * density
            val edgeX = if (left >= anchorX) left else left + width
            canvas.drawLine(anchorX, anchorY, edgeX, top + height / 2, stroke)
        }
        fill.color = style.labelBackground
        fill.alpha = if (dimmed) 170 else 230
        canvas.drawRoundRect(rect, pad, pad, fill)
        stroke.color = edgeColor
        stroke.alpha = if (dimmed) 120 else 255
        stroke.strokeWidth = 1.5f * density
        canvas.drawRoundRect(rect, pad, pad, stroke)

        titlePaint.color = style.labelText
        titlePaint.alpha = if (dimmed) 150 else 255
        var baseline = top + pad - titlePaint.ascent()
        canvas.drawText(title, left + pad, baseline, titlePaint)
        baseline += titlePaint.descent()
        for ((line, emphasised) in lines) {
            textPaint.color = if (emphasised) style.labelText else style.labelSecondaryText
            textPaint.isFakeBoldText = emphasised
            textPaint.alpha = if (dimmed) 150 else 255
            baseline -= textPaint.ascent()
            canvas.drawText(line, left + pad, baseline, textPaint)
            baseline += textPaint.descent()
        }
    }

    private fun isFree(candidate: RectF): Boolean {
        for (i in 0 until placedCount) if (RectF.intersects(placed[i], candidate)) return false
        return true
    }

    private fun reserve(box: RectF) {
        if (placedCount == placed.size) placed.add(RectF())
        placed[placedCount++].set(box)
    }

    private fun ring(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int, alpha: Int) {
        fill.color = style.outline
        fill.alpha = alpha
        canvas.drawCircle(x, y, radius, fill)
        stroke.color = color
        stroke.alpha = alpha
        stroke.strokeWidth = 3f * density
        canvas.drawCircle(x, y, radius, stroke)
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val projection = mapView.projection
        val reach = 24f * density
        var best: LiveDrone? = null
        var bestDistance = Float.MAX_VALUE
        for (drone in drones) {
            if (!drone.hasPosition) continue
            toPixel(projection, drone.latitude!!, drone.longitude!!, pixel)
            val d = hypot(e.x - pixel.x, e.y - pixel.y)
            if (d <= reach && d < bestDistance) {
                best = drone
                bestDistance = d
            }
        }
        best?.let(onTap)
        return best != null
    }
}

/**
 * Attaches the live drone layer to [mapView] and keeps it in step with [drones]. With an empty
 * list (or [visible] false) nothing is attached.
 *
 * @param drones from [LiveDrones.from]; pass a fresh list as time passes so ages and the stale
 *   state stay current
 * @param onDroneClick a drone's marker was tapped
 * @param showPhone draw the phone's position stored with the detections (false where the
 *   screen draws the current position itself, see [UserPositionMapLayer])
 */
@Composable
fun DroneMapLayer(
    mapView: MapView?,
    drones: List<LiveDrone>,
    onDroneClick: (LiveDrone) -> Unit,
    visible: Boolean = true,
    showPhone: Boolean = true
) {
    val density = LocalDensity.current.density
    val style = LiveDroneOverlayStyle(
        drone = FlockTheme.colors.mapRemoteIdDrone.toArgb(),
        operator = FlockTheme.colors.mapRemoteIdOperator.toArgb(),
        alert = FlockTheme.colors.threat(ThreatLevel.HIGH).accent.toArgb(),
        outline = FlockTheme.colors.mapMarkerOutline.toArgb(),
        phone = MaterialTheme.colorScheme.primary.toArgb(),
        labelBackground = MaterialTheme.colorScheme.surface.toArgb(),
        labelText = MaterialTheme.colorScheme.onSurface.toArgb(),
        labelSecondaryText = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    )
    val click by rememberUpdatedState(onDroneClick)
    var overlay by remember { mutableStateOf<LiveDroneOverlay?>(null) }
    val attach = visible && drones.isNotEmpty()

    DisposableEffect(mapView, attach, style) {
        val map = mapView
        if (map == null || !attach) {
            overlay = null
            return@DisposableEffect onDispose { }
        }
        val layer = LiveDroneOverlay(density, style) { click(it) }
        map.overlays.add(layer)
        overlay = layer
        onDispose {
            map.overlays.remove(layer)
            map.invalidate()
        }
    }

    LaunchedEffect(drones, overlay, mapView, showPhone) {
        overlay?.let {
            it.drones = drones
            it.showPhone = showPhone
            // Markers added later by the screen would cover the labels: keep this layer on top
            mapView?.let { map ->
                if (map.overlays.lastOrNull() !== it && map.overlays.remove(it)) map.overlays.add(it)
                map.invalidate()
            }
        }
    }
}

/**
 * Moves the live drone layer back to the top of [map]'s overlays. Call after adding markers
 * (detections, stored Remote ID positions), which osmdroid appends above everything else.
 */
fun raiseLiveDroneLayer(map: MapView) {
    val layer = map.overlays.lastOrNull { it is LiveDroneOverlay } ?: return
    if (map.overlays.lastOrNull() !== layer && map.overlays.remove(layer)) map.overlays.add(layer)
}

/** Every position of [drones] worth having in view: drones, their tracks' ends, operators, the phone. */
fun liveDroneMapPoints(drones: List<LiveDrone>): List<GeoPoint> = buildList {
    for (drone in drones) {
        if (drone.hasPosition) add(GeoPoint(drone.latitude!!, drone.longitude!!))
        if (drone.hasOperatorPosition) add(GeoPoint(drone.operatorLatitude!!, drone.operatorLongitude!!))
        drone.track.firstOrNull()?.let { add(GeoPoint(it.latitude, it.longitude)) }
    }
    LiveDrones.phonePosition(drones)?.let { (lat, lon) -> add(GeoPoint(lat, lon)) }
}
