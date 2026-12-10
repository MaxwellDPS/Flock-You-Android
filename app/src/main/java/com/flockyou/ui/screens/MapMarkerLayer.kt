package com.flockyou.ui.screens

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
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
import org.osmdroid.views.overlay.Polygon
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.cos

/**
 * The MapView side of the detection map: the detection marker layer (diffed against the one
 * MapView, never cleared and rebuilt), the GPS accuracy circle, view fitting, the tile source,
 * and the sheet a tapped detection marker opens. MapScreen.kt holds the screen scaffold.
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
    private val markers = HashMap<String, DetectionClusterMarker>()
    private val iconCache = HashMap<Int, Drawable>()
    private var accuracyCircle: Polygon? = null
    private var accuracyKey: Triple<Double, Double, Float>? = null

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
            marker.title = point.title
            marker.snippet = point.snippet
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            marker.icon = icon(point.threatLevel, SINGLE_SIZE_PX)
        } else {
            marker.title = "${cluster.count} detections"
            marker.snippet = "Tap to zoom in"
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            marker.icon = icon(cluster.highestThreatLevel, clusterSizePx(cluster.count))
        }
    }

    /**
     * Show the GPS accuracy circle at ([latitude], [longitude]) or remove it when any is null.
     * Rebuilt only when the inputs change; kept at the bottom so markers draw over it.
     */
    fun setAccuracyCircle(latitude: Double?, longitude: Double?, accuracyMeters: Float?) {
        val key = if (latitude != null && longitude != null && accuracyMeters != null) {
            Triple(latitude, longitude, accuracyMeters)
        } else null
        if (key == accuracyKey) return
        accuracyKey = key
        accuracyCircle?.let { map.overlays.remove(it) }
        accuracyCircle = key?.let {
            createAccuracyCircle(GeoPoint(it.first, it.second), it.third.toDouble(), colors).also { circle ->
                map.overlays.add(0, circle)
            }
        }
        map.invalidate()
    }

    /** Remove everything this layer added. */
    fun clear() {
        markers.values.forEach { map.overlays.remove(it) }
        markers.clear()
        accuracyCircle?.let { map.overlays.remove(it) }
        accuracyCircle = null
        accuracyKey = null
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

/**
 * Create GPS accuracy circle overlay. Coloured with the info accent of [colors] (the "your
 * position" blue), at the token tint / muted opacities.
 */
private fun createAccuracyCircle(center: GeoPoint, radiusMeters: Double, colors: FlockColors): Polygon {
    val circle = Polygon()
    val points = mutableListOf<GeoPoint>()

    // Convert meters to degrees (rough approximation)
    // 1 degree latitude ~ 111km
    // 1 degree longitude ~ 111km * cos(latitude)
    val radiusLatDegrees = radiusMeters / 111000.0
    val radiusLonDegrees = radiusMeters / (111000.0 * cos(Math.toRadians(center.latitude)))

    // Create circle points
    for (i in 0..36) {
        val angle = Math.toRadians(i * 10.0)
        val lat = center.latitude + radiusLatDegrees * kotlin.math.sin(angle)
        val lon = center.longitude + radiusLonDegrees * kotlin.math.cos(angle)
        points.add(GeoPoint(lat, lon))
    }

    val accent: Color = colors.threatInfo.accent
    circle.points = points
    circle.fillPaint.color = accent.copy(alpha = DesignTokens.Opacity.tint).toArgb()
    circle.outlinePaint.color = accent.copy(alpha = DesignTokens.Opacity.muted).toArgb()
    circle.outlinePaint.strokeWidth = 3f

    return circle
}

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
        map.zoomToBoundingBox(boundingBox, true, 50)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapDetectionSheet(
    detection: Detection,
    onDismiss: () -> Unit,
    onCopyCoordinates: ((Double, Double) -> Unit)? = null,
    onViewFullDetails: ((String) -> Unit)? = null
) {
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.getDefault()) }
    val advancedMode = LocalAdvancedMode.current
    var showCopiedToast by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            // Header with device info
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = detection.deviceType.toIcon(),
                    contentDescription = null,
                    modifier = Modifier.size(32.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = detection.deviceType.name.replace("_", " "),
                        style = MaterialTheme.typography.titleMedium
                    )
                    detection.manufacturer?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                ThreatBadge(threatLevel = detection.threatLevel)
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Detection statistics
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {
                    // Seen count
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Seen ${detection.seenCount} time${if (detection.seenCount > 1) "s" else ""}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // First seen timestamp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "First seen",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = dateFormat.format(Date(detection.timestamp)),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Last seen timestamp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Update,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Last seen",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = dateFormat.format(Date(detection.lastSeenTimestamp)),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Device identifiers
            detection.macAddress?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Bluetooth,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        "MAC: $it",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            detection.ssid?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Wifi,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        "SSID: $it",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.SignalCellularAlt,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "Signal: ${detection.signalReading().label}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // Location with copy button
            if (detection.latitude != null && detection.longitude != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Location",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "%.6f, %.6f".format(detection.latitude, detection.longitude),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        if (onCopyCoordinates != null) {
                            IconButton(
                                onClick = {
                                    onCopyCoordinates(detection.latitude, detection.longitude)
                                    showCopiedToast = true
                                }
                            ) {
                                Icon(
                                    imageVector = if (showCopiedToast) Icons.Default.Check else Icons.Default.ContentCopy,
                                    contentDescription = "Copy coordinates",
                                    tint = if (showCopiedToast) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // Reset copied toast after delay
                LaunchedEffect(showCopiedToast) {
                    if (showCopiedToast) {
                        kotlinx.coroutines.delay(2000)
                        showCopiedToast = false
                    }
                }
            }

            // Advanced mode: the raw detection fields the simple sheet summarises
            if (advancedMode) {
                Spacer(modifier = Modifier.height(12.dp))
                CollapsibleSection(
                    title = "Technical details",
                    icon = Icons.Default.Code,
                    defaultExpanded = true
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        MapSheetKeyValueRow("Threat score", "${detection.threatScore} / 100")
                        MapSheetKeyValueRow("Protocol", detection.protocol.name)
                        MapSheetKeyValueRow("Detection method", detection.detectionMethod.name)
                        MapSheetKeyValueRow("RSSI", "${detection.rssi} dBm")
                        MapSheetKeyValueRow("Detection ID", detection.id)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // View Full Details button
                if (onViewFullDetails != null) {
                    OutlinedButton(
                        onClick = {
                            onViewFullDetails(detection.id)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.OpenInFull,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Full Details")
                    }
                }

                // Close button
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Close")
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

/** One label / monospace value line of the sheet's technical details. */
@Composable
private fun MapSheetKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.6f)
        )
    }
}

/**
 * GPS Status Indicator component
 */
@Composable
internal fun GpsStatusIndicator(
    status: MapGpsStatus,
    accuracyMeters: Float?,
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
            "Disabled"
        )
    }

    Card(
        modifier = modifier,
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
                if (status == MapGpsStatus.ACTIVE && accuracyMeters != null) {
                    Text(
                        text = "+/- ${accuracyMeters.toInt()}m",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Empty state for the map screen
 */
@Composable
internal fun MapEmptyState(
    hasDetections: Boolean,
    onRequestPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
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
                    imageVector = if (hasDetections) Icons.Default.LocationOff else Icons.Default.Map,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = if (hasDetections)
                        "No Location Data"
                    else
                        "No Detections Yet",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = if (hasDetections)
                        "Detections were found but none have location data. Enable GPS permission to see detections on the map."
                    else
                        "Start scanning to detect surveillance devices. They will appear on the map when found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onRequestPermissions
                ) {
                    Icon(
                        imageVector = if (hasDetections) Icons.Default.LocationOn else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (hasDetections)
                            "Enable Location"
                        else
                            "Start Scanning"
                    )
                }
            }
        }
    }
}

