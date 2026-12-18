@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import com.flockyou.ui.components.fitBoxSafely
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.location.Location
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditLocation
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.viewinterop.AndroidView
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DangerZone
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.PrivateMapGate
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.createPrivateMapView
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.util.UUID
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/*
 * Danger zone editor of the Emergency wipe screen.
 *
 * - With OemFeatureFlags.MAP_ENABLED: [DangerZonePicker], a full-screen OSMDroid map. Tiles only through
 *   PrivateMapGate (one-time third-party notice, Tor when enabled) with the detail-sheet tile source, exactly like
 *   ObservationMap; no other network access. Tap or long-press places the centre, the radius slider (saved on
 *   release) sizes the circle, then name and Save. Existing zones are drawn as circles; tapping inside one offers
 *   Edit / Delete. "Enter coordinates" in the top bar opens the text form as well.
 * - Without the map feature: [DangerZoneCoordinatesDialog], latitude / longitude text entry with validation.
 */

/**
 * Full-screen danger zone picker.
 *
 * @param zones all saved zones (drawn as circles; the one being edited is drawn as the draft instead)
 * @param editing the zone being edited, or null to add a new one
 * @param onSave saves the new / edited zone; the caller closes the picker
 * @param onEditZone switch the picker to editing another (tapped) zone
 * @param onRequestDelete asks the caller to confirm and delete a zone
 */
@Composable
fun DangerZonePicker(
    zones: List<DangerZone>,
    editing: DangerZone?,
    onSave: (DangerZone) -> Unit,
    onEditZone: (DangerZone) -> Unit,
    onRequestDelete: (DangerZone) -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)
    val advanced = LocalAdvancedMode.current
    val editKey = editing?.id ?: "new"
    var lat by rememberSaveable(editKey) { mutableStateOf(editing?.latitude ?: Double.NaN) }
    var lon by rememberSaveable(editKey) { mutableStateOf(editing?.longitude ?: Double.NaN) }
    var radius by rememberSaveable(editKey) { mutableStateOf(editing?.radiusMeters ?: DEFAULT_RADIUS_M) }
    var name by rememberSaveable(editKey) { mutableStateOf(editing?.name ?: "Zone ${zones.size + 1}") }
    var error by remember(editKey) { mutableStateOf<String?>(null) }
    var tappedZone by remember { mutableStateOf<DangerZone?>(null) }
    var showCoordinates by remember { mutableStateOf(false) }

    val others = remember(zones, editing?.id) { zones.filter { it.id != editing?.id } }
    val placed = !lat.isNaN() && !lon.isNaN()
    val sliderMax = maxOf(NukeArmingPolicy.PICKER_MAX_RADIUS_M, editing?.radiusMeters ?: 0f)

    fun save() {
        val err = when {
            name.isBlank() -> "Name is required"
            !placed -> "Tap the map to place the centre"
            else -> NukeArmingPolicy.validateDangerZone(lat, lon, radius)
        }
        error = err
        if (err == null) {
            onSave(
                DangerZone(
                    id = editing?.id ?: UUID.randomUUID().toString(),
                    name = name.trim(),
                    latitude = lat,
                    longitude = lon,
                    radiusMeters = radius,
                    enabled = editing?.enabled ?: true
                )
            )
        }
    }

    Scaffold(
        topBar = {
            FlockTopBar(
                title = if (editing == null) "Add danger zone" else "Edit danger zone",
                onBack = onClose,
                actions = {
                    IconButton(onClick = { showCoordinates = true }) {
                        Icon(Icons.Filled.EditLocation, contentDescription = "Enter coordinates")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                DangerZoneMap(
                    zones = others,
                    draft = if (placed) DraftZone(lat, lon, radius) else null,
                    onPlace = { la, lo ->
                        lat = la
                        lon = lo
                        error = null
                    },
                    onZoneTap = { tappedZone = it },
                    modifier = Modifier.fillMaxSize()
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(vertical = FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Text(
                    text = when {
                        !placed -> "Tap or long-press the map to place the centre. Tap a zone to edit it."
                        advanced -> "Centre ${String.format(java.util.Locale.US, "%.4f, %.4f", lat, lon)}"
                        else -> "Centre placed. Tap elsewhere to move it."
                    },
                    style = if (placed && advanced) FlockTheme.typography.dataSmall else MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Announces "Centre placed" when a tap on the map places the centre
                    modifier = Modifier
                        .padding(horizontal = FlockTheme.spacing.lg)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                SliderRow(
                    title = "Radius",
                    value = radius.coerceIn(NukeArmingPolicy.PICKER_MIN_RADIUS_M, sliderMax),
                    onValueChangeFinished = { radius = roundRadius(it) },
                    valueRange = NukeArmingPolicy.PICKER_MIN_RADIUS_M..sliderMax,
                    steps = 0,
                    valueLabel = { NukeArmingPolicy.formatRadius(roundRadius(it)) },
                    spokenValueLabel = { NukeArmingPolicy.spokenRadius(roundRadius(it)) }
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    label = { Text("Zone name") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FlockTheme.spacing.lg)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FlockTheme.spacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm, Alignment.End)
                ) {
                    if (editing != null) {
                        TextButton(
                            onClick = { onRequestDelete(editing) },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) { Text("Delete") }
                    }
                    TextButton(onClick = onClose) { Text("Cancel") }
                    Button(onClick = { save() }) { Text("Save") }
                }
            }
        }
    }

    tappedZone?.let { zone ->
        AlertDialog(
            onDismissRequest = { tappedZone = null },
            icon = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
            title = { Text(zone.name) },
            text = {
                Text(
                    text = NukeArmingPolicy.formatRadius(zone.radiusMeters) +
                        (if (advanced) " · ${NukeArmingPolicy.zoneCoordinates(zone)}" else "") +
                        (if (zone.enabled) "" else " · switched off"),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Row {
                    TextButton(
                        onClick = {
                            tappedZone = null
                            onRequestDelete(zone)
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Delete") }
                    TextButton(onClick = {
                        tappedZone = null
                        onEditZone(zone)
                    }) { Text("Edit") }
                }
            },
            dismissButton = { TextButton(onClick = { tappedZone = null }) { Text("Cancel") } }
        )
    }

    if (showCoordinates) {
        DangerZoneCoordinatesDialog(
            initial = DangerZone(
                id = editing?.id ?: "",
                name = name,
                latitude = lat,
                longitude = lon,
                radiusMeters = radius,
                enabled = editing?.enabled ?: true
            ).takeIf { placed || editing != null },
            initialName = name,
            onDismiss = { showCoordinates = false },
            onSave = { zone ->
                showCoordinates = false
                onSave(zone.copy(id = editing?.id ?: zone.id, enabled = editing?.enabled ?: zone.enabled))
            }
        )
    }
}

private const val DEFAULT_RADIUS_M = 300f

/** Slider values snap to 10 m (below 1 km) or 50 m. */
private fun roundRadius(value: Float): Float {
    val step = if (value < 1000f) 10f else 50f
    return (Math.round(value / step) * step).coerceAtLeast(NukeArmingPolicy.PICKER_MIN_RADIUS_M)
}

/** Latitude / longitude text entry: the fallback without the map feature, and "Enter coordinates" in the picker. */
@Composable
fun DangerZoneCoordinatesDialog(
    initial: DangerZone?,
    onDismiss: () -> Unit,
    onSave: (DangerZone) -> Unit,
    initialName: String = initial?.name.orEmpty()
) {
    fun coord(v: Double?): String = v?.takeUnless { it.isNaN() }?.toString().orEmpty()
    var name by remember { mutableStateOf(initialName) }
    var latitude by remember { mutableStateOf(coord(initial?.latitude)) }
    var longitude by remember { mutableStateOf(coord(initial?.longitude)) }
    var radius by remember { mutableStateOf(initial?.radiusMeters?.toInt()?.toString() ?: "500") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
        title = { Text(if (initial?.id.isNullOrEmpty()) "Add danger zone" else "Edit danger zone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = null },
                    label = { Text("Zone name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                    OutlinedTextField(
                        value = latitude,
                        onValueChange = { latitude = it; error = null },
                        label = { Text("Latitude") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = longitude,
                        onValueChange = { longitude = it; error = null },
                        label = { Text("Longitude") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = radius,
                    onValueChange = { radius = it; error = null },
                    label = { Text("Radius (meters)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let {
                    Text(text = it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val lat = latitude.trim().toDoubleOrNull()
                val lon = longitude.trim().toDoubleOrNull()
                val rad = radius.trim().toFloatOrNull()
                val err = if (name.isBlank()) "Name is required" else NukeArmingPolicy.validateDangerZone(lat, lon, rad)
                error = err
                if (err == null && lat != null && lon != null && rad != null) {
                    onSave(
                        DangerZone(
                            id = initial?.id?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString(),
                            name = name.trim(),
                            latitude = lat,
                            longitude = lon,
                            radiusMeters = rad,
                            enabled = initial?.enabled ?: true
                        )
                    )
                }
            }) { Text("Save zone") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// region Map

/** The zone being placed: centre and radius. */
@Immutable
private data class DraftZone(val lat: Double, val lon: Double, val radiusMeters: Float)

/** Circle / marker colours and sizes resolved from theme tokens, handed to osmdroid as ints / px. */
@Immutable
private data class ZoneMapStyle(
    val zoneStroke: Int,
    val zoneFill: Int,
    val offStroke: Int,
    val offFill: Int,
    val draftStroke: Int,
    val draftFill: Int,
    val markerOutline: Int,
    val strokePx: Float,
    val markerSizePx: Int,
    val markerStrokePx: Int,
    val fitPaddingPx: Int
)

@Composable
private fun DangerZoneMap(
    zones: List<DangerZone>,
    draft: DraftZone?,
    onPlace: (Double, Double) -> Unit,
    onZoneTap: (DangerZone) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!OemFeatureFlags.MAP_ENABLED) {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Text(
                text = "Map not available in this build. Use Enter coordinates.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    val style = rememberZoneMapStyle()
    Box(
        modifier = modifier
            .clip(FlockTheme.shapes.xs)
            .semantics {
                contentDescription = "Map with ${zones.size} danger zones. Tap to place the zone centre, " +
                    "or use Enter coordinates in the top bar."
            }
    ) {
        PrivateMapGate(modifier = Modifier.fillMaxSize()) { client ->
            val controller = remember { DangerZoneMapController() }
            controller.onPlace = onPlace
            controller.onZoneTap = onZoneTap
            key(client) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        createPrivateMapView(ctx, client, DETAIL_SHEET_TILE_SOURCE).apply {
                            setMultiTouchControls(true)
                            controller.attach(this, zones, draft, style)
                        }
                    },
                    update = { map -> controller.sync(map, zones, draft, style) },
                    onRelease = { map -> map.onDetach() }
                )
            }
        }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(FlockTheme.spacing.xs),
            shape = FlockTheme.shapes.xs,
            color = MaterialTheme.colorScheme.surface.copy(alpha = FlockTheme.opacity.scrim)
        ) {
            Text(
                text = "© OpenStreetMap",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
            )
        }
    }
}

@Composable
private fun rememberZoneMapStyle(): ZoneMapStyle {
    val zone = FlockTheme.colors.statusError
    val off = FlockTheme.colors.statusInactive
    val draft = MaterialTheme.colorScheme.primary
    val outline = FlockTheme.colors.mapMarkerOutline
    val tint = FlockTheme.opacity.tint
    val sizes = FlockTheme.sizes
    val spacing = FlockTheme.spacing
    val density = LocalDensity.current
    return remember(zone, off, draft, outline, tint, sizes, spacing, density) {
        with(density) {
            ZoneMapStyle(
                zoneStroke = zone.toArgb(),
                zoneFill = zone.copy(alpha = tint).toArgb(),
                offStroke = off.toArgb(),
                offFill = off.copy(alpha = tint).toArgb(),
                draftStroke = draft.toArgb(),
                draftFill = draft.copy(alpha = tint).toArgb(),
                markerOutline = outline.toArgb(),
                strokePx = spacing.xxs.toPx().coerceAtLeast(2f),
                markerSizePx = sizes.iconSm.roundToPx(),
                markerStrokePx = spacing.xxs.roundToPx().coerceAtLeast(1),
                fitPaddingPx = sizes.touchTarget.roundToPx()
            )
        }
    }
}

/**
 * Keeps the osmdroid overlays in step with the picker state, outside composition (main thread only). The tap
 * overlay is kept last (on top) so it receives taps before the circles; zone hits are tested by distance.
 */
private class DangerZoneMapController {
    var onPlace: (Double, Double) -> Unit = { _, _ -> }
    var onZoneTap: (DangerZone) -> Unit = {}

    private var zones: List<DangerZone> = emptyList()
    private val circles = HashMap<String, Polygon>()
    private val shown = HashMap<String, DangerZone>()
    private var draftCircle: Polygon? = null
    private var draftMarker: Marker? = null
    private var shownDraft: DraftZone? = null
    private var shownStyle: ZoneMapStyle? = null
    private var events: MapEventsOverlay? = null

    fun attach(map: MapView, initialZones: List<DangerZone>, draft: DraftZone?, style: ZoneMapStyle) {
        circles.clear()
        shown.clear()
        draftCircle = null
        draftMarker = null
        shownDraft = null
        shownStyle = null
        zones = initialZones
        val overlay = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                val hit = zones.firstOrNull { distanceMeters(p.latitude, p.longitude, it.latitude, it.longitude) <= it.radiusMeters }
                if (hit != null) onZoneTap(hit) else onPlace(p.latitude, p.longitude)
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean {
                onPlace(p.latitude, p.longitude)
                return true
            }
        })
        events = overlay
        map.overlays.add(overlay)
        focus(map, initialZones, draft, style.fitPaddingPx)
    }

    fun sync(map: MapView, newZones: List<DangerZone>, draft: DraftZone?, style: ZoneMapStyle) {
        zones = newZones
        val styleChanged = style != shownStyle
        shownStyle = style

        val ids = newZones.mapTo(HashSet()) { it.id }
        val iterator = circles.entries.iterator()
        while (iterator.hasNext()) {
            val (id, polygon) = iterator.next()
            if (id !in ids) {
                map.overlays.remove(polygon)
                shown.remove(id)
                iterator.remove()
            }
        }
        for (zone in newZones) {
            val existing = circles[zone.id]
            if (existing == null) {
                val polygon = Polygon()
                styleCircle(polygon, zone.latitude, zone.longitude, zone.radiusMeters, zone.enabled, false, style)
                circles[zone.id] = polygon
                map.overlays.add(0, polygon)
            } else if (styleChanged || shown[zone.id] != zone) {
                styleCircle(existing, zone.latitude, zone.longitude, zone.radiusMeters, zone.enabled, false, style)
            }
            shown[zone.id] = zone
        }

        if (draft == null) {
            draftCircle?.let { map.overlays.remove(it) }
            draftMarker?.let { map.overlays.remove(it) }
            draftCircle = null
            draftMarker = null
        } else if (styleChanged || draft != shownDraft || draftCircle == null) {
            val circle = draftCircle ?: Polygon().also {
                draftCircle = it
                map.overlays.add(it)
            }
            styleCircle(circle, draft.lat, draft.lon, draft.radiusMeters, true, true, style)
            val marker = draftMarker ?: Marker(map).also {
                it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                it.setOnMarkerClickListener { _, _ -> true }
                draftMarker = it
                map.overlays.add(it)
            }
            marker.position = GeoPoint(draft.lat, draft.lon)
            marker.icon = centreDrawable(style)
        }
        shownDraft = draft

        // Tap overlay stays on top
        events?.let { overlay ->
            if (map.overlays.lastOrNull() !== overlay) {
                map.overlays.remove(overlay)
                map.overlays.add(overlay)
            }
        }
        map.invalidate()
    }

    private fun styleCircle(
        polygon: Polygon,
        lat: Double,
        lon: Double,
        radius: Float,
        enabled: Boolean,
        isDraft: Boolean,
        style: ZoneMapStyle
    ) {
        polygon.points = circlePoints(lat, lon, radius.toDouble())
        polygon.fillPaint.color = when {
            isDraft -> style.draftFill
            enabled -> style.zoneFill
            else -> style.offFill
        }
        polygon.outlinePaint.color = when {
            isDraft -> style.draftStroke
            enabled -> style.zoneStroke
            else -> style.offStroke
        }
        polygon.outlinePaint.strokeWidth = style.strokePx
    }

    private fun focus(map: MapView, zones: List<DangerZone>, draft: DraftZone?, fitPaddingPx: Int) {
        val action = {
            when {
                draft != null -> {
                    map.controller.setZoom(zoomForRadius(draft.radiusMeters))
                    map.controller.setCenter(GeoPoint(draft.lat, draft.lon))
                }
                zones.size == 1 -> {
                    map.controller.setZoom(zoomForRadius(zones[0].radiusMeters))
                    map.controller.setCenter(GeoPoint(zones[0].latitude, zones[0].longitude))
                }
                zones.size > 1 -> {
                    val box = BoundingBox.fromGeoPoints(zones.map { GeoPoint(it.latitude, it.longitude) })
                    map.fitBoxSafely(box.increaseByScale(FIT_SCALE), animated = false, paddingPx = fitPaddingPx)
                }
                else -> map.controller.setZoom(WORLD_ZOOM)
            }
        }
        if (map.isLayoutOccurred) action() else map.addOnFirstLayoutListener { _, _, _, _, _ -> action() }
    }
}

private const val FIT_SCALE = 1.5f
private const val WORLD_ZOOM = 3.0
private const val CIRCLE_SEGMENTS = 72
private const val METERS_PER_DEGREE_LAT = 111_320.0

/** Zoom that shows a circle of [radius] metres with some margin (300 m -> ~15). */
private fun zoomForRadius(radius: Float): Double {
    val r = radius.coerceAtLeast(10f).toDouble()
    return (16.0 - ln(r / 150.0) / ln(2.0)).coerceIn(3.0, 18.0)
}

private fun circlePoints(lat: Double, lon: Double, radius: Double): List<GeoPoint> {
    val latDeg = radius / METERS_PER_DEGREE_LAT
    val lonDeg = radius / (METERS_PER_DEGREE_LAT * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
    return (0..CIRCLE_SEGMENTS).map { i ->
        val angle = 2 * Math.PI * i / CIRCLE_SEGMENTS
        GeoPoint(lat + latDeg * sin(angle), lon + lonDeg * cos(angle))
    }
}

private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
    val out = FloatArray(1)
    Location.distanceBetween(lat1, lon1, lat2, lon2, out)
    return out[0]
}

private fun centreDrawable(style: ZoneMapStyle): Drawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(style.draftStroke)
    setStroke(style.markerStrokePx, style.markerOutline)
    setSize(style.markerSizePx, style.markerSizePx)
}

// endregion

// region Previews
// The live map needs tiles and a Hilt entry point, so the previews show the coordinate form.

@Preview(name = "Danger zone coordinates - dark")
@Composable
private fun DangerZoneCoordinatesDialogPreview() {
    FlockYouTheme {
        DangerZoneCoordinatesDialog(initial = null, onDismiss = {}, onSave = {})
    }
}

@Preview(name = "Danger zone coordinates - edit, light")
@Composable
private fun DangerZoneCoordinatesDialogEditPreview() {
    FlockYouTheme(darkTheme = false) {
        DangerZoneCoordinatesDialog(
            initial = DangerZone("a", "Border crossing", 48.9988, -122.7566, 300f),
            onDismiss = {},
            onSave = {}
        )
    }
}

// endregion
