package com.flockyou.ui.screens

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.cameras.KnownCamera
import com.flockyou.data.cameras.KnownCameraBinner
import com.flockyou.data.cameras.KnownCameraCluster
import com.flockyou.data.cameras.KnownCameraGeo
import com.flockyou.data.cameras.KnownCameraRepository
import com.flockyou.data.cameras.KnownCameraSettingsRepository
import com.flockyou.data.cameras.KnownCameraType
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Map layer for the imported camera dataset (see KnownCameraRepository). Lives in its own
 * file and view model so MapScreen.kt / MapViewModel.kt only carry the few lines that hook
 * it in.
 *
 * Clustering follows the detection markers: grouped below zoom 15, individual from 15 up.
 * Unlike the detection markers the layer is viewport-driven, because a dataset can hold
 * hundreds of thousands of points: only what is on screen is read from the store.
 */

/** Same threshold MapScreen uses for detection markers. */
private const val INDIVIDUAL_ZOOM = 15.0

/** Wider than this (degrees of latitude) the layer is drawn from the grid index alone. */
private const val INDEX_ONLY_LAT_SPAN = 0.3
private const val CLUSTER_CELL_DP = 72f
private const val MAX_INDIVIDUAL = 1_500
private const val MAX_POINTS_TO_CLUSTER = 5_000

private data class CameraViewport(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val zoom: Double,
    val rows: Int,
    val cols: Int
)

@HiltViewModel
class KnownCameraMapViewModel @Inject constructor(
    private val repository: KnownCameraRepository,
    private val settingsRepository: KnownCameraSettingsRepository
) : ViewModel() {

    /** A dataset is stored (the toggle is only offered then). */
    val hasData: StateFlow<Boolean> = repository.info
        .map { it != null && it.totalCount > 0 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val showOnMap: StateFlow<Boolean> = settingsRepository.settings
        .map { it.showOnMap }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** The layer is drawn: map feature compiled in, dataset present, toggle on. */
    val layerVisible: StateFlow<Boolean> = combine(hasData, showOnMap) { data, show ->
        OemFeatureFlags.MAP_ENABLED && data && show
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val viewport = MutableStateFlow<CameraViewport?>(null)
    private val _items = MutableStateFlow<List<KnownCameraCluster>>(emptyList())
    val items: StateFlow<List<KnownCameraCluster>> = _items.asStateFlow()

    init {
        viewModelScope.launch { repository.refreshInfo() }
        viewModelScope.launch {
            // repository.info changes after an import or clear in this process
            combine(viewport, layerVisible, repository.info) { v, visible, _ -> v.takeIf { visible } }
                .collectLatest { v ->
                    if (v == null) {
                        _items.value = emptyList()
                        return@collectLatest
                    }
                    delay(120) // settle while the map is being dragged
                    _items.value = withContext(Dispatchers.IO) { load(v) }
                }
        }
    }

    fun toggleShowOnMap() {
        viewModelScope.launch {
            settingsRepository.setShowOnMap(!settingsRepository.settings.first().showOnMap)
        }
    }

    internal fun onViewport(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        zoom: Double,
        widthPx: Int,
        heightPx: Int,
        density: Float
    ) {
        if (widthPx <= 0 || heightPx <= 0) return
        val cell = CLUSTER_CELL_DP * density
        viewport.value = CameraViewport(
            south = south,
            west = west,
            north = north,
            east = east,
            zoom = zoom,
            rows = ceil(heightPx / cell).toInt().coerceIn(1, 64),
            cols = ceil(widthPx / cell).toInt().coerceIn(1, 64)
        )
    }

    private fun load(v: CameraViewport): List<KnownCameraCluster> {
        if (v.zoom >= INDIVIDUAL_ZOOM) {
            return repository.queryBounds(v.south, v.west, v.north, v.east, MAX_INDIVIDUAL).cameras
                .map { KnownCameraCluster(it.latitude, it.longitude, 1, it) }
        }
        if (v.north - v.south <= INDEX_ONLY_LAT_SPAN) {
            val result = repository.queryBounds(v.south, v.west, v.north, v.east, MAX_POINTS_TO_CLUSTER)
            if (!result.truncated) {
                val binner = KnownCameraBinner(v.south, v.west, v.north, v.east, v.rows, v.cols)
                result.cameras.forEach { binner.add(it.latitude, it.longitude, 1, it) }
                return binner.clusters()
            }
        }
        return repository.clusterCells(v.south, v.west, v.north, v.east, v.rows, v.cols)
    }
}

/**
 * Draws camera markers and cluster bubbles straight onto the map canvas. A plain [Overlay]
 * (not one Marker per camera) so it is cheap with many points and is untouched by the
 * detection marker diffing in MapMarkerLayer. New data replaces [items] in place (no overlay
 * is removed or re-added), followed by a single invalidate.
 */
private class KnownCameraOverlay(
    private val density: Float,
    // Category colours (FlockTheme.colors.mapKnown*): categories, not severities. The marker shape
    // (rounded square with a lens dot) differs from the round detection markers and the legend names
    // both, so colour is not the only cue.
    private val alprColor: Int,
    private val genericColor: Int,
    private val outlineColor: Int,
    private val onTap: (KnownCameraCluster) -> Unit
) : Overlay() {

    @Volatile
    var items: List<KnownCameraCluster> = emptyList()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = outlineColor
        strokeWidth = 2f * density
    }
    private val lens = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = outlineColor
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = outlineColor
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        isFakeBoldText = true
    }
    private val geo = GeoPoint(0.0, 0.0)
    private val pixel = Point()
    private val rect = RectF()

    private fun clusterRadius(count: Int): Float = when {
        count >= 1000 -> 22f
        count >= 100 -> 19f
        count >= 10 -> 16f
        else -> 14f
    } * density

    private fun countLabel(count: Int): String = when {
        count >= 10_000 -> "${count / 1000}k"
        count >= 1000 -> "${count / 1000}.${(count % 1000) / 100}k"
        else -> count.toString()
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val width = canvas.width
        val height = canvas.height
        val margin = (40f * density).toInt()
        for (item in items) {
            geo.setCoords(item.latitude, item.longitude)
            projection.toPixels(geo, pixel)
            if (pixel.x < -margin || pixel.y < -margin || pixel.x > width + margin || pixel.y > height + margin) {
                continue
            }
            val x = pixel.x.toFloat()
            val y = pixel.y.toFloat()
            val camera = item.camera
            if (camera == null || item.count > 1) {
                val r = clusterRadius(item.count)
                fill.color = alprColor
                fill.alpha = 225
                canvas.drawCircle(x, y, r, fill)
                canvas.drawCircle(x, y, r, outline)
                canvas.drawText(countLabel(item.count), x, y - (text.descent() + text.ascent()) / 2, text)
            } else {
                drawCamera(canvas, x, y, camera)
            }
        }
    }

    private fun drawCamera(canvas: Canvas, x: Float, y: Float, camera: KnownCamera) {
        val color = if (camera.type == KnownCameraType.ALPR) alprColor else genericColor
        camera.directionDeg?.let { direction ->
            // Field-of-view wedge. Canvas angles start at east and run clockwise; compass
            // bearings start at north.
            val r = 34f * density
            rect.set(x - r, y - r, x + r, y + r)
            fill.color = color
            fill.alpha = 70
            canvas.drawArc(rect, direction - 90f - 30f, 60f, true, fill)
        }
        // Rounded square with a lens dot: detection markers are plain circles
        val half = 9f * density
        rect.set(x - half, y - half, x + half, y + half)
        fill.color = color
        fill.alpha = 255
        canvas.drawRoundRect(rect, 4f * density, 4f * density, fill)
        canvas.drawRoundRect(rect, 4f * density, 4f * density, outline)
        canvas.drawCircle(x, y, 3f * density, lens)
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val projection = mapView.projection
        var best: KnownCameraCluster? = null
        var bestDistance = Float.MAX_VALUE
        for (item in items) {
            geo.setCoords(item.latitude, item.longitude)
            projection.toPixels(geo, pixel)
            val reach = if (item.camera == null || item.count > 1) clusterRadius(item.count) else 16f * density
            val d = hypot(e.x - pixel.x, e.y - pixel.y)
            if (d <= reach && d < bestDistance) {
                best = item
                bestDistance = d
            }
        }
        best?.let(onTap)
        return best != null
    }
}

/**
 * Attaches the camera layer to [mapView] while it is switched on, keeps it in step with the
 * viewport, and shows the details of a tapped camera.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnownCameraMapLayer(mapView: MapView?, viewModel: KnownCameraMapViewModel) {
    val visible by viewModel.layerVisible.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val density = LocalDensity.current.density
    val alprColor = FlockTheme.colors.mapKnownAlpr.toArgb()
    val genericColor = FlockTheme.colors.mapKnownCamera.toArgb()
    val outlineColor = FlockTheme.colors.mapMarkerOutline.toArgb()
    var overlay by remember { mutableStateOf<KnownCameraOverlay?>(null) }
    var selected by remember { mutableStateOf<KnownCamera?>(null) }

    DisposableEffect(mapView, visible) {
        val map = mapView
        if (map == null || !visible) {
            overlay = null
            return@DisposableEffect onDispose { }
        }
        val layer = KnownCameraOverlay(density, alprColor, genericColor, outlineColor) { cluster ->
            val camera = cluster.camera
            if (camera != null && cluster.count == 1) {
                selected = camera
            } else {
                map.controller.animateTo(
                    GeoPoint(cluster.latitude, cluster.longitude),
                    (map.zoomLevelDouble + 2.0).coerceAtMost(18.0),
                    400L
                )
            }
        }
        val report = {
            val box = map.boundingBox
            viewModel.onViewport(
                south = box.latSouth,
                west = box.lonWest,
                north = box.latNorth,
                east = box.lonEast,
                zoom = map.zoomLevelDouble,
                widthPx = map.width,
                heightPx = map.height,
                density = density
            )
        }
        val listener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                report()
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean {
                report()
                return false
            }
        }
        map.overlays.add(layer)
        map.addMapListener(listener)
        // The view may not be laid out yet; report once it is
        map.post { report() }
        overlay = layer
        onDispose {
            map.removeMapListener(listener)
            map.overlays.remove(layer)
            map.invalidate()
        }
    }

    LaunchedEffect(items, overlay, mapView) {
        overlay?.let {
            it.items = items
            mapView?.invalidate()
        }
    }

    selected?.let { camera ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            KnownCameraDetails(camera)
        }
    }
}

@Composable
private fun KnownCameraDetails(camera: KnownCamera) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = FlockTheme.spacing.xl,
                end = FlockTheme.spacing.xl,
                bottom = FlockTheme.spacing.xxl
            ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Text(
            text = camera.label,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "From the camera dataset you imported. This is a mapped location, not a live detection.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
        KnownCameraDetailRow("Type", camera.type.displayName)
        camera.manufacturer?.let { KnownCameraDetailRow("Manufacturer", it) }
        camera.operator?.let { KnownCameraDetailRow("Operator", it) }
        camera.directionDeg?.let {
            KnownCameraDetailRow("Facing", "${KnownCameraGeo.compassPoint(it.toDouble())} ($it°)")
        }
        camera.sourceId?.let { KnownCameraDetailRow("Source ID", it, isData = true) }
        KnownCameraDetailRow(
            "Position",
            String.format(java.util.Locale.US, "%.5f, %.5f", camera.latitude, camera.longitude),
            isData = true
        )
    }
}

@Composable
private fun KnownCameraDetailRow(label: String, value: String, isData: Boolean = false) {
    // Weights, not a fixed label width: both columns wrap at large font scales. Merged so a screen
    // reader announces "Type, ALPR" as one item.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = if (isData) FlockTheme.typography.dataMedium else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(2f)
        )
    }
}

/** Top bar toggle for the layer; nothing is shown until a dataset has been imported. */
@Composable
fun KnownCameraLayerToggle(viewModel: KnownCameraMapViewModel) {
    val hasData by viewModel.hasData.collectAsStateWithLifecycle()
    val show by viewModel.showOnMap.collectAsStateWithLifecycle()
    if (!hasData || !OemFeatureFlags.MAP_ENABLED) return
    IconButton(onClick = { viewModel.toggleShowOnMap() }) {
        Icon(
            imageVector = if (show) Icons.Default.Videocam else Icons.Default.VideocamOff,
            contentDescription = if (show) "Hide known cameras" else "Show known cameras",
            tint = if (show) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Legend rows for the layer (same layout as MapScreen's threat-level legend rows). */
@Composable
fun KnownCameraLegend() {
    KnownCameraLegendRow("Known ALPR (imported)", FlockTheme.colors.mapKnownAlpr)
    KnownCameraLegendRow("Known camera (imported)", FlockTheme.colors.mapKnownCamera)
}

@Composable
private fun KnownCameraLegendRow(label: String, color: Color) {
    val swatchInset = FlockTheme.spacing.xxs
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = FlockTheme.spacing.xxs)
    ) {
        // Decorative swatch (rounded square, like the marker); the label carries the meaning
        Box(modifier = Modifier.size(FlockTheme.spacing.md).padding(swatchInset)) {
            androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                drawRoundRect(color = color, cornerRadius = CornerRadius(swatchInset.toPx()))
            }
        }
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(text = label, style = MaterialTheme.typography.labelSmall)
    }
}
