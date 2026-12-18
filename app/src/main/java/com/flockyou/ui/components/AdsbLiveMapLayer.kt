package com.flockyou.ui.components

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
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
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.live.AircraftShape
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.ui.theme.FlockTheme
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.hypot

/**
 * Live aircraft layer of the map (design-system card "aircraft on the map"): every aircraft
 * the receiver hears that broadcast a position, drawn from its own ADS-B messages.
 *
 * Takes plain state and holds no view model, like the live drone layer. Each state differs by
 * shape or words, not only by colour: a helicopter, a small plane and an airliner have their
 * own glyph ([AircraftShape]; the plain glyph when the aircraft does not say what it is), the
 * glyph is turned to the track in the air, a smaller glyph
 * in the ground colour on the ground, a dashed ring and a dotted trail once the position is
 * over 30 s old, a round dot when no direction was sent (the glyph is never pointed north as
 * a guess), and a white disc with a ring for the selected aircraft.
 */
internal data class AdsbOverlayStyle(
    val aircraft: Int,
    val ground: Int,
    val outline: Int,
    val labelBackground: Int,
    val labelText: Int,
    val labelSecondaryText: Int,
    val selectedBackground: Int,
    val selectedText: Int,
    val warningText: Int,
    /** ThreatBadge colours by level (container, on-container), for an aircraft that is a detection. */
    val threatContainer: Map<com.flockyou.data.model.ThreatLevel, Int> = emptyMap(),
    val threatOnContainer: Map<com.flockyou.data.model.ThreatLevel, Int> = emptyMap(),
)

internal class AdsbOverlay(
    private val density: Float,
    private val fontScale: Float,
    private val style: AdsbOverlayStyle,
    private val onTap: (LiveAircraft) -> Unit
) : Overlay() {
    @Volatile
    var aircraft: List<LiveAircraft> = emptyList()

    @Volatile
    var selectedIcao: String? = null

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density * fontScale
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density * fontScale
        typeface = Typeface.MONOSPACE
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10f * density * fontScale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val dotted = DashPathEffect(floatArrayOf(2f * density, 6f * density), 0f)
    private val dashedRing = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    private val geo = GeoPoint(0.0, 0.0)
    private val pixel = Point()
    private val path = Path()
    private val glyph = Path()
    private val box = RectF()
    private val placed = ArrayList<RectF>()

    private fun toPixel(projection: Projection, latitude: Double, longitude: Double, out: Point): Point {
        geo.setCoords(latitude, longitude)
        return projection.toPixels(geo, out)
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val list = aircraft.filter { it.hasPosition }
        val selected = selectedIcao
        // Bottom to top: trails, markers (the selected one last), labels
        for (a in list) drawTrail(canvas, projection, a)
        for (a in list) if (a.icaoHex != selected) drawMarker(canvas, projection, a, false)
        list.firstOrNull { it.icaoHex == selected }?.let { drawMarker(canvas, projection, it, true) }

        // Labels that would overlap are dropped (the marker stays and a tap still opens the
        // sheet): the selected aircraft first, then detections, then the nearest to the middle of the map
        placed.clear()
        val cx = canvas.width / 2f
        val cy = canvas.height / 2f
        val order = list.sortedBy {
            when {
                it.icaoHex == selected -> -2f
                it.flaggedLevel != null -> -1f
                else -> {
                    toPixel(projection, it.latitude!!, it.longitude!!, pixel)
                    hypot(pixel.x - cx, pixel.y - cy)
                }
            }
        }
        for (a in order) drawLabel(canvas, projection, a, a.icaoHex == selected)
    }

    private fun drawTrail(canvas: Canvas, projection: Projection, a: LiveAircraft) {
        if (a.onGround == true || a.trail.size < 4) return
        path.rewind()
        var i = 0
        while (i + 1 < a.trail.size) {
            toPixel(projection, a.trail[i], a.trail[i + 1], pixel)
            if (i == 0) path.moveTo(pixel.x.toFloat(), pixel.y.toFloat()) else path.lineTo(pixel.x.toFloat(), pixel.y.toFloat())
            i += 2
        }
        val stale = a.positionStale()
        stroke.pathEffect = if (stale) dotted else null
        stroke.color = style.outline
        stroke.alpha = if (stale) 160 else 255
        stroke.strokeWidth = 6f * density
        canvas.drawPath(path, stroke)
        stroke.color = style.aircraft
        stroke.alpha = if (stale) 160 else 255
        stroke.strokeWidth = 3f * density
        canvas.drawPath(path, stroke)
        stroke.pathEffect = null
    }

    private fun drawMarker(canvas: Canvas, projection: Projection, a: LiveAircraft, selected: Boolean) {
        toPixel(projection, a.latitude!!, a.longitude!!, pixel)
        val x = pixel.x.toFloat()
        val y = pixel.y.toFloat()
        val ground = a.onGround == true
        val stale = a.positionStale()
        val color = if (ground) style.ground else style.aircraft
        val alpha = if (stale) 130 else 255
        val shape = AircraftShape.of(a.category, a.leAircraftType)
        val size = (if (ground) 10f else 14f) * density * (if (selected) 1.25f else 1f) * shape.scale

        if (selected) {
            fill.color = style.outline
            fill.alpha = 255
            canvas.drawCircle(x, y, size + 6f * density, fill)
            stroke.color = color
            stroke.alpha = 255
            stroke.strokeWidth = 2.5f * density
            canvas.drawCircle(x, y, size + 6f * density, stroke)
        }
        if (stale) {
            stroke.color = color
            stroke.alpha = 220
            stroke.strokeWidth = 1.5f * density
            stroke.pathEffect = dashedRing
            canvas.drawCircle(x, y, size + 4f * density, stroke)
            stroke.pathEffect = null
        }
        val track = a.trackDeg
        if (track == null) {
            // Direction not sent: a round dot
            fill.color = color
            fill.alpha = alpha
            canvas.drawCircle(x, y, size * 0.55f, fill)
            stroke.color = style.outline
            stroke.alpha = alpha
            stroke.strokeWidth = 2f * density
            canvas.drawCircle(x, y, size * 0.55f, stroke)
            return
        }
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(track.toFloat())
        glyph(size, shape)
        stroke.color = style.outline
        stroke.alpha = alpha
        stroke.strokeWidth = 3f * density
        canvas.drawPath(glyph, stroke)
        fill.color = color
        fill.alpha = alpha
        canvas.drawPath(glyph, fill)
        if (shape == AircraftShape.HELICOPTER) drawRotor(canvas, size, color, alpha)
        canvas.restore()
    }

    /**
     * The main rotor of a helicopter, over the body: two crossed blades and the disc they
     * sweep, each on the outline colour so it reads on any map.
     */
    private fun drawRotor(canvas: Canvas, r: Float, color: Int, alpha: Int) {
        val hubY = AircraftShape.ROTOR_HUB_Y * r
        val reach = AircraftShape.ROTOR_REACH * r
        val d = reach * 0.7071f
        for (pass in 0..1) {
            stroke.color = if (pass == 0) style.outline else color
            stroke.alpha = alpha
            stroke.strokeWidth = (if (pass == 0) 3.5f else 1.5f) * density
            canvas.drawLine(-d, hubY - d, d, hubY + d, stroke)
            canvas.drawLine(-d, hubY + d, d, hubY - d, stroke)
        }
        stroke.color = color
        stroke.alpha = alpha
        stroke.strokeWidth = 1f * density
        canvas.drawCircle(0f, hubY, reach, stroke)
    }

    /** An aircraft of [shape] seen from above, nose up, about [r] from the centre to the nose. */
    private fun glyph(r: Float, shape: AircraftShape) {
        val half = shape.outline
        glyph.rewind()
        var first = true
        for (side in intArrayOf(1, -1)) {
            val points = if (side == 1) half else half.reversedArray()
            for (p in points) {
                val px = p[0] * r * side
                val py = p[1] * r
                if (first) { glyph.moveTo(px, py); first = false } else glyph.lineTo(px, py)
            }
        }
        glyph.close()
    }

    private fun drawLabel(canvas: Canvas, projection: Projection, a: LiveAircraft, selected: Boolean) {
        toPixel(projection, a.latitude!!, a.longitude!!, pixel)
        val age = a.positionAgeS ?: 0L
        val stale = a.positionStale()
        val lines = listOf(AdsbText.altitudeAndSpeed(a), AdsbText.positionAgeLine(age))
        val pad = 4f * density
        val titleHeight = titlePaint.descent() - titlePaint.ascent()
        val lineHeight = textPaint.descent() - textPaint.ascent()
        val level = a.flaggedLevel
        val badgePad = 3f * density
        val glyphSize = textPaint.textSize * 0.8f
        val badgeWidth = level?.let { badgePaint.measureText(it.name) + glyphSize + 3 * badgePad } ?: 0f
        val badgeHeight = if (level != null) badgePaint.descent() - badgePaint.ascent() + 2 * badgePad else 0f
        val width = maxOf(titlePaint.measureText(a.title), lines.maxOf { textPaint.measureText(it) }, badgeWidth) + 2 * pad
        val height = titleHeight + lines.size * lineHeight + 2 * pad + (if (level != null) badgeHeight + pad / 2 else 0f)
        // To the right of the marker; on its left when that would leave the map
        val offset = 20f * density
        var left = pixel.x + offset
        if (left + width > canvas.width) left = pixel.x - offset - width
        val top = (pixel.y - height / 2).coerceIn(0f, (canvas.height - height).coerceAtLeast(0f))
        box.set(left, top, left + width, top + height)
        if (!selected && placed.any { RectF.intersects(it, box) }) return
        placed.add(RectF(box))

        fill.color = if (selected) style.selectedBackground else style.labelBackground
        fill.alpha = if (selected) 255 else 235
        canvas.drawRoundRect(box, 4f * density, 4f * density, fill)
        var baseline = top + pad - titlePaint.ascent()
        titlePaint.color = if (selected) style.selectedText else style.labelText
        canvas.drawText(a.title, left + pad, baseline, titlePaint)
        baseline += titlePaint.descent() - textPaint.ascent()
        lines.forEachIndexed { index, line ->
            textPaint.color = when {
                selected -> style.selectedText
                index == 1 && stale -> style.warningText
                else -> style.labelSecondaryText
            }
            canvas.drawText(line, left + pad, baseline, textPaint)
            baseline += lineHeight
        }
        // ThreatBadge (compact) last when the aircraft is a detection: glyph shape + word on the
        // level's container colour, so severity does not rest on colour alone
        if (level != null) {
            // `baseline` is now where a next text line would sit: its top is baseline + ascent
            val badgeTop = baseline + textPaint.ascent() + pad / 2
            box.set(left + pad, badgeTop, left + pad + badgeWidth, badgeTop + badgeHeight)
            fill.color = style.threatContainer[level] ?: style.labelBackground
            fill.alpha = 255
            canvas.drawRoundRect(box, 2f * density, 2f * density, fill)
            val on = style.threatOnContainer[level] ?: style.labelText
            drawSeverityGlyph(canvas, level, box.left + badgePad + glyphSize / 2, box.centerY(), glyphSize / 2, on)
            badgePaint.color = on
            canvas.drawText(level.name, box.left + 2 * badgePad + glyphSize, box.top + badgePad - badgePaint.ascent(), badgePaint)
        }
    }

    /** Triangle for High and Critical, filled disc for Medium, ring for Low and Info. */
    private fun drawSeverityGlyph(canvas: Canvas, level: com.flockyou.data.model.ThreatLevel, cx: Float, cy: Float, r: Float, color: Int) {
        fill.color = color
        stroke.pathEffect = null
        when {
            level.severity >= com.flockyou.data.model.ThreatLevel.HIGH.severity -> {
                path.rewind()
                path.moveTo(cx, cy - r)
                path.lineTo(cx + r, cy + r * 0.85f)
                path.lineTo(cx - r, cy + r * 0.85f)
                path.close()
                canvas.drawPath(path, fill)
            }
            level.severity == com.flockyou.data.model.ThreatLevel.MEDIUM.severity -> canvas.drawCircle(cx, cy, r * 0.9f, fill)
            else -> {
                stroke.color = color
                stroke.strokeWidth = 1.5f * density
                canvas.drawCircle(cx, cy, r * 0.8f, stroke)
            }
        }
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val projection = mapView.projection
        val reach = 24f * density // 48dp tap area
        var best: LiveAircraft? = null
        var bestDistance = Float.MAX_VALUE
        for (a in aircraft) {
            if (!a.hasPosition) continue
            toPixel(projection, a.latitude!!, a.longitude!!, pixel)
            val d = hypot(e.x - pixel.x, e.y - pixel.y)
            if (d <= reach && d < bestDistance) {
                best = a
                bestDistance = d
            }
        }
        best?.let(onTap)
        return best != null
    }

}

/**
 * Attaches the live aircraft layer to [mapView] and keeps it in step with [aircraft]. With
 * [visible] false, or no aircraft with a position, nothing is attached.
 */
@Composable
fun AdsbLiveMapLayer(
    mapView: MapView?,
    aircraft: List<LiveAircraft>,
    selectedIcao: String?,
    onAircraftClick: (LiveAircraft) -> Unit,
    visible: Boolean = true,
) {
    val density = LocalDensity.current
    val style = AdsbOverlayStyle(
        aircraft = FlockTheme.colors.mapAdsbAircraft.toArgb(),
        ground = FlockTheme.colors.mapAdsbGround.toArgb(),
        outline = FlockTheme.colors.mapMarkerOutline.toArgb(),
        labelBackground = MaterialTheme.colorScheme.surface.toArgb(),
        labelText = MaterialTheme.colorScheme.onSurface.toArgb(),
        labelSecondaryText = MaterialTheme.colorScheme.onSurfaceVariant.toArgb(),
        selectedBackground = MaterialTheme.colorScheme.inverseSurface.toArgb(),
        selectedText = MaterialTheme.colorScheme.inverseOnSurface.toArgb(),
        warningText = FlockTheme.colors.statusWarning.toArgb(),
        threatContainer = com.flockyou.data.model.ThreatLevel.values().associateWith { FlockTheme.colors.threat(it).container.toArgb() },
        threatOnContainer = com.flockyou.data.model.ThreatLevel.values().associateWith { FlockTheme.colors.threat(it).onContainer.toArgb() },
    )
    val click by rememberUpdatedState(onAircraftClick)
    var overlay by remember { mutableStateOf<AdsbOverlay?>(null) }
    val attach = visible && aircraft.any { it.hasPosition }

    DisposableEffect(mapView, attach, style, density.density, density.fontScale) {
        val map = mapView
        if (map == null || !attach) {
            overlay = null
            return@DisposableEffect onDispose { }
        }
        val layer = AdsbOverlay(density.density, density.fontScale, style) { click(it) }
        map.overlays.add(layer)
        overlay = layer
        onDispose {
            map.overlays.remove(layer)
            map.invalidate()
        }
    }

    LaunchedEffect(aircraft, selectedIcao, overlay, mapView) {
        overlay?.let {
            it.aircraft = aircraft
            it.selectedIcao = selectedIcao
            mapView?.invalidate()
        }
    }
}

/**
 * The map symbol of [shape], nose up, for the aircraft list and the map key: the same outline
 * the map draws, so a row and its marker look alike.
 */
@Composable
fun AircraftGlyph(shape: AircraftShape, color: androidx.compose.ui.graphics.Color, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val r = minOf(size.width, size.height) / 2f * 0.95f
        val cx = size.width / 2f
        val cy = size.height / 2f
        val outline = androidx.compose.ui.graphics.Path()
        var first = true
        for (side in intArrayOf(1, -1)) {
            val points = if (side == 1) shape.outline else shape.outline.reversedArray()
            for (p in points) {
                val x = cx + p[0] * r * side
                val y = cy + p[1] * r
                if (first) { outline.moveTo(x, y); first = false } else outline.lineTo(x, y)
            }
        }
        outline.close()
        drawPath(outline, color)
        if (shape == AircraftShape.HELICOPTER) {
            val hubY = cy + AircraftShape.ROTOR_HUB_Y * r
            val d = AircraftShape.ROTOR_REACH * r * 0.7071f
            val width = (r / 8f).coerceAtLeast(1f)
            drawLine(color, androidx.compose.ui.geometry.Offset(cx - d, hubY - d), androidx.compose.ui.geometry.Offset(cx + d, hubY + d), width)
            drawLine(color, androidx.compose.ui.geometry.Offset(cx - d, hubY + d), androidx.compose.ui.geometry.Offset(cx + d, hubY - d), width)
        }
    }
}

/** Every aircraft position worth having in view. */
fun adsbMapPoints(aircraft: List<LiveAircraft>): List<GeoPoint> =
    aircraft.filter { it.hasPosition }.map { GeoPoint(it.latitude!!, it.longitude!!) }
