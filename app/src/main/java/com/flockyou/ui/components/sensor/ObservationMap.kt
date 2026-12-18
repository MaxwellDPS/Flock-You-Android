package com.flockyou.ui.components.sensor

import com.flockyou.ui.components.fitBoxSafely
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.viewinterop.AndroidView
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.components.PrivateMapGate
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.createPrivateMapView
import com.flockyou.ui.screens.DETAIL_SHEET_TILE_SOURCE
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

/** One location on an [ObservationMap]. [id] must be stable: markers are diffed by it. */
@Immutable
data class MapPoint(val id: String, val lat: Double, val lon: Double, val tone: StatusTone, val label: String)

/**
 * Spoken description of the map: "Map with 3 locations. Selected: Tower 48211." The markers are not separate
 * accessibility nodes, so the same places must be reachable in the screen's list. Pure, for tests.
 */
internal fun observationMapDescription(points: List<MapPoint>, selectedId: String?): String {
    val count = if (points.size == 1) "1 location" else "${points.size} locations"
    val selected = selectedId?.let { id -> points.firstOrNull { it.id == id } }?.label?.takeIf { it.isNotBlank() }
    return if (selected == null) "Map with $count" else "Map with $count. Selected: $selected"
}

private const val SINGLE_POINT_ZOOM = 16.0
private const val FIT_SCALE = 1.3f
private const val DEFAULT_ZOOM = 3.0

/** Marker colours and sizes, resolved from the theme tokens in composition and handed to osmdroid as ints. */
@Immutable
internal data class ObservationMarkerStyle(
    val fillByTone: Map<StatusTone, Int>,
    val outline: Int,
    val selectedOutline: Int,
    val sizePx: Int,
    val selectedSizePx: Int,
    val strokePx: Int,
    val selectedStrokePx: Int,
    val fitPaddingPx: Int
)

/**
 * Map of where a sensor saw something (cell towers, networks, beacons...), one marker per [MapPoint].
 *
 * - Builds without the map feature ([OemFeatureFlags.MAP_ENABLED] false) get a small "Map not available in this
 *   build" placeholder and load nothing.
 * - Tiles only through [PrivateMapGate] (one-time third-party notice, Tor when enabled), with the same tile source as
 *   the detection detail map. No other network access.
 * - The MapView is created once; markers are updated in the AndroidView update block, diffed by [MapPoint.id].
 * - The [selectedId] marker is drawn larger with a primary outline, on top, and the map animates to it. Tapping a
 *   marker calls [onSelect]. The first non-empty set of points is zoomed to fit.
 * - Until the first point arrives no map (and no tile) is loaded; [emptyText] is shown instead.
 *
 * Give it a height through [modifier] (e.g. `Modifier.fillMaxWidth().height(220.dp)`).
 */
@Composable
fun ObservationMap(
    points: List<MapPoint>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    emptyText: String = "No locations recorded"
) {
    if (!OemFeatureFlags.MAP_ENABLED) {
        MapNotice(text = "Map not available in this build", modifier = modifier)
        return
    }
    // Once a map has been shown it is kept (never recreated) even if the points go empty again.
    var hadPoints by rememberSaveable { mutableStateOf(false) }
    val showMap = hadPoints || points.isNotEmpty()
    SideEffect { if (points.isNotEmpty()) hadPoints = true }
    if (!showMap) {
        MapNotice(text = emptyText, modifier = modifier)
        return
    }

    val style = rememberObservationMarkerStyle()
    Box(
        modifier = modifier
            .clip(FlockTheme.shapes.md)
            .semantics { contentDescription = observationMapDescription(points, selectedId) }
    ) {
        PrivateMapGate(modifier = Modifier.fillMaxSize()) { client ->
            val markerSync = remember { ObservationMapController() }
            markerSync.onSelect = onSelect
            key(client) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        markerSync.reset()
                        createPrivateMapView(ctx, client, DETAIL_SHEET_TILE_SOURCE).apply {
                            setMultiTouchControls(true)
                            controller.setZoom(DEFAULT_ZOOM)
                        }
                    },
                    update = { map -> markerSync.sync(map, points, selectedId, style) },
                    onRelease = { map -> map.onDetach() }
                )
            }
        }
        if (points.isEmpty()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(FlockTheme.spacing.sm),
                shape = FlockTheme.shapes.sm,
                color = MaterialTheme.colorScheme.surface
            ) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs)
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
private fun rememberObservationMarkerStyle(): ObservationMarkerStyle {
    val fills = StatusTone.entries.associateWith { it.color().toArgb() }
    val outline = FlockTheme.colors.mapMarkerOutline.toArgb()
    val selectedOutline = MaterialTheme.colorScheme.primary.toArgb()
    val sizes = FlockTheme.sizes
    val spacing = FlockTheme.spacing
    val density = LocalDensity.current
    return remember(fills, outline, selectedOutline, density, sizes, spacing) {
        with(density) {
            ObservationMarkerStyle(
                fillByTone = fills,
                outline = outline,
                selectedOutline = selectedOutline,
                sizePx = sizes.iconMd.roundToPx(),
                selectedSizePx = sizes.iconLg.roundToPx(),
                strokePx = spacing.xxs.roundToPx().coerceAtLeast(1),
                selectedStrokePx = spacing.xs.roundToPx().coerceAtLeast(2),
                fitPaddingPx = sizes.touchTarget.roundToPx()
            )
        }
    }
}

/**
 * Keeps the osmdroid markers in step with the composable's points, outside composition. Not thread-safe: used only
 * from the AndroidView factory / update blocks on the main thread.
 */
private class ObservationMapController {
    var onSelect: (String) -> Unit = {}

    private val markers = LinkedHashMap<String, Marker>()
    private val shown = HashMap<String, MapPoint>()
    private val drawables = HashMap<Pair<Int, Boolean>, Drawable>()
    private var style: ObservationMarkerStyle? = null
    private var selected: String? = null
    private var centeredOn: String? = null
    private var fitted = false

    /** A new MapView was created (e.g. the tile client changed): forget the old view's markers. */
    fun reset() {
        markers.clear()
        shown.clear()
        selected = null
        centeredOn = null
        fitted = false
    }

    fun sync(map: MapView, points: List<MapPoint>, selectedId: String?, newStyle: ObservationMarkerStyle) {
        val styleChanged = newStyle != style
        if (styleChanged) {
            style = newStyle
            drawables.clear()
        }
        val previousSelected = selected
        selected = selectedId

        // Remove markers whose point is gone.
        val ids = points.mapTo(HashSet(points.size)) { it.id }
        val iterator = markers.entries.iterator()
        while (iterator.hasNext()) {
            val (id, marker) = iterator.next()
            if (id !in ids) {
                map.overlays.remove(marker)
                shown.remove(id)
                iterator.remove()
            }
        }

        // Add new markers, update changed ones.
        for (point in points) {
            val isSelected = point.id == selectedId
            val selectionChanged = isSelected != (point.id == previousSelected)
            val existing = markers[point.id]
            if (existing == null) {
                val marker = Marker(map).apply {
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    // The click listener consumes taps, so osmdroid's info bubble never opens.
                    val id = point.id
                    setOnMarkerClickListener { _, _ ->
                        onSelect(id)
                        true
                    }
                }
                applyPoint(marker, point, isSelected, newStyle)
                markers[point.id] = marker
                map.overlays.add(marker)
            } else if (styleChanged || selectionChanged || shown[point.id] != point) {
                applyPoint(existing, point, isSelected, newStyle)
            }
            shown[point.id] = point
        }

        // Selected marker drawn last (on top).
        val selectedMarker = selectedId?.let { markers[it] }
        if (selectedMarker != null && map.overlays.lastOrNull() !== selectedMarker) {
            map.overlays.remove(selectedMarker)
            map.overlays.add(selectedMarker)
        }

        if (!fitted && points.isNotEmpty()) {
            fitted = true
            fitTo(map, points, newStyle.fitPaddingPx)
        }
        if (selectedMarker != null && selectedId != centeredOn) {
            centeredOn = selectedId
            map.controller.animateTo(selectedMarker.position)
        } else if (selectedId == null) {
            centeredOn = null
        }
        map.invalidate()
    }

    private fun applyPoint(marker: Marker, point: MapPoint, isSelected: Boolean, s: ObservationMarkerStyle) {
        marker.position = GeoPoint(point.lat, point.lon)
        marker.title = point.label
        val fill = s.fillByTone[point.tone] ?: s.outline
        marker.icon = drawables.getOrPut(fill to isSelected) { markerDrawable(fill, isSelected, s) }
    }

    private fun fitTo(map: MapView, points: List<MapPoint>, paddingPx: Int) {
        val geo = points.map { GeoPoint(it.lat, it.lon) }
        val distinct = geo.distinctBy { it.latitude to it.longitude }
        val action = {
            if (distinct.size == 1) {
                map.controller.setZoom(SINGLE_POINT_ZOOM)
                map.controller.setCenter(distinct.first())
            } else {
                map.fitBoxSafely(
                    BoundingBox.fromGeoPoints(distinct).increaseByScale(FIT_SCALE), animated = false,
                    paddingPx = paddingPx, pointZoom = SINGLE_POINT_ZOOM
                )
            }
        }
        if (map.isLayoutOccurred) {
            action()
        } else {
            map.addOnFirstLayoutListener { _, _, _, _, _ -> action() }
        }
    }
}

/** Round marker; the selected one is larger with a primary outline. Colours are token ARGB ints. */
private fun markerDrawable(fillArgb: Int, selected: Boolean, s: ObservationMarkerStyle): Drawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillArgb)
        if (selected) {
            setStroke(s.selectedStrokePx, s.selectedOutline)
            setSize(s.selectedSizePx, s.selectedSizePx)
        } else {
            setStroke(s.strokePx, s.outline)
            setSize(s.sizePx, s.sizePx)
        }
    }

@Composable
private fun MapNotice(text: String, modifier: Modifier) {
    Row(
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .clip(FlockTheme.shapes.md)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(FlockTheme.spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Decorative: the text next to it says why there is no map.
        Icon(
            imageVector = Icons.Filled.LocationOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

// region Previews
// The live map needs tiles and a Hilt entry point, so previews show the placeholder states only.

@Composable
private fun ObservationMapPreviewContent() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        MapNotice(text = "No locations recorded", modifier = Modifier.fillMaxWidth())
        MapNotice(text = "Map not available in this build", modifier = Modifier.fillMaxWidth())
    }
}

@Preview(name = "ObservationMap - dark", widthDp = 390)
@Composable
private fun ObservationMapDarkPreview() {
    FlockYouTheme { ObservationMapPreviewContent() }
}

@Preview(name = "ObservationMap - light", widthDp = 390)
@Composable
private fun ObservationMapLightPreview() {
    FlockYouTheme(darkTheme = false) { ObservationMapPreviewContent() }
}

@Preview(name = "ObservationMap - advanced", widthDp = 390)
@Composable
private fun ObservationMapAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { ObservationMapPreviewContent() } }
}

@Preview(name = "ObservationMap - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun ObservationMapLargeFontPreview() {
    FlockYouTheme { ObservationMapPreviewContent() }
}

// endregion
