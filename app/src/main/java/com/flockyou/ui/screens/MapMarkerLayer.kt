package com.flockyou.ui.screens

import com.flockyou.ui.components.fitBoxSafely
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.config.NetworkConfig
import com.flockyou.data.model.*
import com.flockyou.ui.components.*
import com.flockyou.ui.theme.*
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

/**
 * The MapView side of the detection map: the detection marker layer (diffed against the one
 * MapView, never cleared and rebuilt), view fitting, the tile source,
 * and the map chrome (GPS chip, empty state). MapScreen.kt holds the screen scaffold and
 * MapSheets.kt the one bottom sheet.
 */

/** A detection marker; [cluster] is the data it currently shows (updated in place). */
internal class DetectionClusterMarker(map: MapView, var cluster: MapCluster) : Marker(map)

/**
 * Keeps one [DetectionClusterMarker] per [MapCluster.id] on [map]. [submit] removes markers whose
 * cluster vanished, adds new ones and updates changed ones in place, then invalidates the map
 * once. Icons are cached by (threat level, size), so a refresh builds no drawables.
 * Main thread only (it touches the MapView's overlays).
 */
internal class MapMarkerLayer(
    private val map: MapView,
    private val onPointClick: (MapPoint) -> Unit,
    private val onClusterClick: (MapCluster) -> Unit,
    /**
     * Severity palette of the markers. The OSM tiles are light in both app themes, so the default is
     * the light-theme threat accents (designed for 3:1 against light surfaces), outlined with
     * [FlockColors.mapMarkerOutline]. Same tokens as every other severity colour in the app.
     */
    private val colors: FlockColors = LightFlockColors
) {
    /** Advanced mode: marker titles add the raw device type name. Set with [setAdvanced]. */
    private var advanced = false
    private val markers = HashMap<String, DetectionClusterMarker>()
    private val iconCache = HashMap<Int, Drawable>()

    /** Apply [clusters] to the map. @return true when anything changed. */
    fun submit(clusters: List<MapCluster>): Boolean {
        var changed = false
        val wanted = HashSet<String>(clusters.size * 2)
        clusters.forEach { wanted.add(it.id) }

        val iterator = markers.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in wanted) {
                entry.value.closeInfoWindow()
                map.overlays.remove(entry.value)
                iterator.remove()
                changed = true
            }
        }

        for (cluster in clusters) {
            val existing = markers[cluster.id]
            if (existing == null) {
                val marker = DetectionClusterMarker(map, cluster)
                apply(marker, cluster, previous = null)
                marker.setOnMarkerClickListener { m, _ ->
                    val current = (m as DetectionClusterMarker).cluster
                    if (current.isSingle) onPointClick(current.members.first()) else onClusterClick(current)
                    true
                }
                markers[cluster.id] = marker
                map.overlays.add(marker)
                changed = true
            } else if (existing.cluster != cluster) {
                apply(existing, cluster, previous = existing.cluster)
                existing.cluster = cluster
                changed = true
            }
        }
        if (changed) map.invalidate()
        return changed
    }

    private fun apply(marker: DetectionClusterMarker, cluster: MapCluster, previous: MapCluster?) {
        if (previous == null ||
            previous.latitude != cluster.latitude ||
            previous.longitude != cluster.longitude
        ) {
            marker.position = GeoPoint(cluster.latitude, cluster.longitude)
        }
        if (cluster.isSingle) {
            val point = cluster.members.first()
            marker.title = mapMarkerTitleFor(point.title, advanced)
            marker.snippet = point.snippet
            // Info windows are not opened (the tap opens the sheet); the texts are what osmdroid
            // exposes of a marker, so the threat level is there as text too
            marker.subDescription = mapMarkerThreatText(point.threatLevel)
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            marker.icon = icon(point.threatLevel, SINGLE_SIZE_PX)
        } else {
            marker.title = "${cluster.count} detections"
            marker.snippet = mapClusterMarkerSnippet(cluster)
            marker.subDescription = mapMarkerThreatText(cluster.highestThreatLevel)
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            marker.icon = icon(cluster.highestThreatLevel, clusterSizePx(cluster.count))
        }
    }

    /** Switch marker titles between simple and advanced mode; re-titles the existing markers. */
    fun setAdvanced(value: Boolean) {
        if (value == advanced) return
        advanced = value
        markers.values.forEach { marker ->
            val cluster = marker.cluster
            if (cluster.isSingle) marker.title = mapMarkerTitleFor(cluster.members.first().title, value)
        }
    }

    /** Remove everything this layer added. */
    fun clear() {
        markers.values.forEach { map.overlays.remove(it) }
        markers.clear()
        map.invalidate()
    }

    private fun icon(level: ThreatLevel, sizePx: Int): Drawable =
        iconCache.getOrPut(level.severity * 1000 + sizePx) { SeverityMarkerDrawable(level, sizePx, colors) }

    private companion object {
        const val SINGLE_SIZE_PX = 48

        // Larger circles for clusters (unchanged sizes)
        fun clusterSizePx(count: Int): Int = when {
            count >= 10 -> 72
            count >= 5 -> 64
            else -> 56
        }
    }
}

/**
 * A severity marker drawn from the FlockTheme threat tokens. Severity is carried by shape and glyph
 * as well as colour, following [ThreatLevel.toIcon]: octagon "!!" (critical), triangle "!" (high),
 * filled circle "!" (medium), filled circle "i" (low), outlined circle "i" (info).
 */
private class SeverityMarkerDrawable(
    private val level: ThreatLevel,
    private val sizePx: Int,
    colors: FlockColors
) : Drawable() {
    private val accent = colors.threat(level).accent.toArgb()
    private val outline = colors.mapMarkerOutline.toArgb()
    private val outlined = level == ThreatLevel.INFO
    private val strokeWidthPx = (sizePx / 12f).coerceAtLeast(3f)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = if (outlined) outline else accent
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeJoin = Paint.Join.ROUND
        color = if (outlined) accent else outline
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (outlined) accent else outline
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = sizePx * if (level == ThreatLevel.HIGH) 0.42f else 0.5f
    }
    private val glyph = when (level) {
        ThreatLevel.CRITICAL -> "!!"
        ThreatLevel.HIGH, ThreatLevel.MEDIUM -> "!"
        ThreatLevel.LOW, ThreatLevel.INFO -> "i"
    }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val inset = strokeWidthPx / 2f
        val left = b.left + inset
        val top = b.top + inset
        val right = b.right - inset
        val bottom = b.bottom - inset
        val cx = b.exactCenterX()
        var glyphCy = b.exactCenterY()
        path.reset()
        when (level) {
            ThreatLevel.CRITICAL -> {
                val w = right - left
                val h = bottom - top
                // Regular octagon: each corner cut is w / (2 + sqrt 2) = 0.2929 w
                val cut = 0.2929f
                val dx = w * cut
                val dy = h * cut
                path.moveTo(left + dx, top)
                path.lineTo(right - dx, top)
                path.lineTo(right, top + dy)
                path.lineTo(right, bottom - dy)
                path.lineTo(right - dx, bottom)
                path.lineTo(left + dx, bottom)
                path.lineTo(left, bottom - dy)
                path.lineTo(left, top + dy)
                path.close()
            }
            ThreatLevel.HIGH -> {
                path.moveTo(cx, top)
                path.lineTo(right, bottom)
                path.lineTo(left, bottom)
                path.close()
                glyphCy = top + (bottom - top) * 0.62f
            }
            else -> path.addOval(left, top, right, bottom, Path.Direction.CW)
        }
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
        val baseline = glyphCy - (glyphPaint.descent() + glyphPaint.ascent()) / 2f
        canvas.drawText(glyph, cx, baseline, glyphPaint)
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        glyphPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        glyphPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// map-accuracy fix: createAccuracyCircle() removed with its only caller

internal fun zoomToFitPoints(map: MapView, points: List<GeoPoint>, minZoom: Double? = null) {
    if (points.isEmpty()) return

    if (points.size == 1) {
        // Single point - just center and zoom
        val zoom = minZoom ?: 16.0
        map.controller.animateTo(points.first(), zoom, 500L)
        return
    }

    // Calculate bounding box for all points
    var north = -90.0
    var south = 90.0
    var east = -180.0
    var west = 180.0

    for (point in points) {
        if (point.latitude > north) north = point.latitude
        if (point.latitude < south) south = point.latitude
        if (point.longitude > east) east = point.longitude
        if (point.longitude < west) west = point.longitude
    }

    // Add padding (10%)
    val latPadding = (north - south) * 0.1
    val lonPadding = (east - west) * 0.1

    val boundingBox = BoundingBox(
        north + latPadding,
        east + lonPadding,
        south - latPadding,
        west - lonPadding
    )

    // Zoom to bounding box
    map.post {
        // Detections at one position give a box without extent: fitBoxSafely
        map.fitBoxSafely(boundingBox, animated = true, paddingPx = 50, pointZoom = minZoom ?: 16.0)
        // Ensure minimum zoom level if specified
        minZoom?.let {
            if (map.zoomLevelDouble < it) {
                map.controller.setZoom(it)
            }
        }
    }
}

/**
 * HTTPS tile source for OpenStreetMap.
 * Uses HTTPS to prevent MITM attacks on map tile requests.
 * Tile server URLs are configurable via NetworkConfig for OEM customization.
 */
internal val HTTPS_MAPNIK: OnlineTileSourceBase by lazy {
    object : OnlineTileSourceBase(
        "Mapnik-HTTPS",
        0,
        19,
        256,
        ".png",
        NetworkConfig.MAP_TILE_SERVERS.toTypedArray(),
        "(c) OpenStreetMap contributors"
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return baseUrl + zoom + "/" + x + "/" + y + mImageFilenameEnding
        }
    }
}

/** Location status chip of the map ([MapGpsStatus]). */
@Composable
internal fun GpsStatusIndicator(
    status: MapGpsStatus,
    modifier: Modifier = Modifier
) {
    val (statusColor, statusIcon, statusText) = when (status) {
        MapGpsStatus.ACTIVE -> Triple(
            FlockTheme.colors.statusActive,
            Icons.Default.GpsFixed,
            "GPS Active"
        )
        MapGpsStatus.SEARCHING -> Triple(
            FlockTheme.colors.statusWarning,
            Icons.Default.GpsNotFixed,
            "Searching..."
        )
        MapGpsStatus.DISABLED -> Triple(
            FlockTheme.colors.statusError,
            Icons.Default.GpsOff,
            "Location off"
        )
        MapGpsStatus.NOT_SCANNING -> Triple(
            FlockTheme.colors.statusInactive,
            Icons.Default.GpsOff,
            "Not scanning"
        )
    }

    Card(
        // One node: the status word is spoken, the dot and icon are decorative
        modifier = modifier.semantics(mergeDescendants = true) {},
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = statusColor
            )
            Spacer(modifier = Modifier.width(4.dp))
            Column {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = statusColor
                )
                // map-accuracy fix: no accuracy figure (it was estimated from signal strength)
            }
        }
    }
}

/** Texts and button of one map empty state; [actionLabel] null = no button. */
internal data class MapEmptyContent(
    val title: String,
    val body: String,
    val actionLabel: String?
)

internal fun mapEmptyContent(kind: MapEmptyKind): MapEmptyContent = when (kind) {
    MapEmptyKind.LOCATION_NOT_SAVED -> MapEmptyContent(
        title = "Locations Are Not Saved",
        body = "\"Store location with detections\" is off in Privacy settings, so detections " +
            "have no position to show on the map. Switch it on to place new detections; " +
            "the ones already found stay without a position.",
        actionLabel = "Save Locations"
    )
    MapEmptyKind.NO_POSITIONS -> MapEmptyContent(
        title = "No Location Data",
        body = "Detections were found but none has a position. Allow location access and " +
            "new detections will appear on the map once the phone has a fix.",
        actionLabel = "Enable Location"
    )
    MapEmptyKind.SCANNING -> MapEmptyContent(
        title = "No Detections Yet",
        body = "Scanning. Surveillance devices will appear on the map when found.",
        actionLabel = null
    )
    MapEmptyKind.NOT_SCANNING -> MapEmptyContent(
        title = "No Detections Yet",
        body = "Start scanning to detect surveillance devices. They will appear on the map when found.",
        actionLabel = "Start Scanning"
    )
}

/**
 * Empty state for the map screen
 */
@Composable
internal fun MapEmptyState(
    kind: MapEmptyKind,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val content = mapEmptyContent(kind)
    val noPosition = kind == MapEmptyKind.LOCATION_NOT_SAVED || kind == MapEmptyKind.NO_POSITIONS
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .padding(32.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = if (noPosition) Icons.Default.LocationOff else Icons.Default.Map,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = content.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = content.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                if (content.actionLabel != null) {
                    Spacer(modifier = Modifier.height(24.dp))

                    Button(onClick = onAction) {
                        Icon(
                            imageVector = if (noPosition) Icons.Default.LocationOn else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = content.actionLabel)
                    }
                }
            }
        }
    }
}

