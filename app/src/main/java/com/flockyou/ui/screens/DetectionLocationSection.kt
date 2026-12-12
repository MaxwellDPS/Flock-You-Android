package com.flockyou.ui.screens

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.flockyou.config.NetworkConfig
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.Detection
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.CollapsibleSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.PrivateMapGate
import com.flockyou.ui.components.RemoteIdMapOverlays
import com.flockyou.ui.components.createPrivateMapView
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Locale

/** Height of the embedded mini-map. */
private val DETAIL_MAP_HEIGHT = 200.dp

/** Coordinates as shown on the detail screen: six decimals (about 0.1 m), US locale. */
internal fun detectionCoordinatesText(latitude: Double, longitude: Double): String =
    "%.6f, %.6f".format(Locale.US, latitude, longitude)

/**
 * Location of a detection (manifest 3d): copyable coordinates, the OSMDroid mini-map (map builds only, tiles
 * through [PrivateMapGate]) with the Remote ID drone / operator overlay, and a navigate button when
 * [onNavigate] is non-null. Collapsed by default in simple mode, expanded by default in advanced mode.
 * Renders nothing when the detection has no position.
 */
@Composable
internal fun DetectionLocationSection(
    detection: Detection,
    onNavigate: (() -> Unit)?,
    modifier: Modifier = Modifier,
    track: List<TrackPoint> = emptyList()
) {
    val lat = detection.latitude ?: return
    val lon = detection.longitude ?: return
    val advanced = LocalAdvancedMode.current

    CollapsibleSection(
        title = "Location",
        icon = Icons.Default.LocationOn,
        defaultExpanded = advanced,
        // Separate saved state per mode, so advanced mode starts expanded
        persistKey = if (advanced) "detection_location_advanced" else "detection_location",
        modifier = modifier
    ) {
        Column {
            KeyValueRow(label = "Coordinates", value = detectionCoordinatesText(lat, lon), copyable = true)

            if (OemFeatureFlags.MAP_ENABLED) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                DetectionMiniMap(detection = detection, lat = lat, lon = lon, track = track)
                sightingTrackSummary(track)?.let { summary ->
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (onNavigate != null) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                OutlinedButton(onClick = onNavigate, modifier = Modifier.fillMaxWidth()) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text("Navigate")
                }
            }
        }
    }
}

/** Spoken name of the detail mini map: "Map of where Body camera was detected, High threat". */
internal fun detailMapContentDescription(detection: Detection): String =
    "Map of where ${detection.deviceType.displayName} was detected, ${mapMarkerThreatText(detection.threatLevel)}"

/** The embedded OSMDroid map with the detection marker and, if any, the Remote ID overlays. */
@Composable
private fun DetectionMiniMap(detection: Detection, lat: Double, lon: Double, track: List<TrackPoint>) {
    // Parsed once per rawData change instead of on every recomposition (Gson parse)
    val remoteIdSnapshot = remember(detection.rawData) { RemoteIdSnapshot.fromRawData(detection.rawData) }
    val markerFill = detection.threatLevel.toColor().toArgb()
    val markerOutline = FlockTheme.colors.mapMarkerOutline.toArgb()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(DETAIL_MAP_HEIGHT)
            .clip(FlockTheme.shapes.sm)
    ) {
        PrivateMapGate(modifier = Modifier.fillMaxSize()) { client ->
            // Keyed on the detection so the map and marker are rebuilt when the screen switches to a
            // related detection.
            // ... and when the track of sightings arrives or grows.
            key(detection.id, lat, lon, client, markerFill, markerOutline, track) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = detailMapContentDescription(detection) + detailMapTrackDescription(track) },
                    factory = { ctx ->
                        createPrivateMapView(ctx, client, DETAIL_SHEET_TILE_SOURCE).apply {
                            setMultiTouchControls(true)
                            controller.setZoom(16.0)
                            controller.setCenter(GeoPoint(lat, lon))

                            val marker = Marker(this).apply {
                                position = GeoPoint(lat, lon)
                                title = detection.deviceType.displayName
                                // Read by osmdroid's marker texts; the threat level is text too, not only colour
                                subDescription = mapMarkerThreatText(detection.threatLevel)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                icon = createDetailMapMarkerDrawable(markerFill, markerOutline)
                            }
                            // The places it was seen, in time order, under the marker of the latest one
                            addSightingTrack(this, track, markerFill, markerOutline)
                            overlays.add(marker)
                            // Drone / operator position from Remote ID, if any
                            remoteIdSnapshot?.let { RemoteIdMapOverlays.add(this, it) }
                        }
                    },
                    onRelease = { map -> map.onDetach() }
                )
            }
        }

        // OSM attribution overlay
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
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Spoken addition to the map description when a track is drawn. */
internal fun detailMapTrackDescription(track: List<TrackPoint>): String =
    if (track.size < 2) "" else ", with the track of ${track.size} places where it was seen"

/**
 * Draw [track] on [map]: a line through the sightings in time order with a small dot at each,
 * and fit the map to it. Nothing is drawn for fewer than two points.
 */
private fun addSightingTrack(map: org.osmdroid.views.MapView, track: List<TrackPoint>, fillArgb: Int, outlineArgb: Int) {
    if (track.size < 2) return
    val points = track.map { GeoPoint(it.latitude, it.longitude) }
    map.overlays.add(
        Polyline(map).apply {
            setPoints(points)
            outlinePaint.color = fillArgb
            outlinePaint.strokeWidth = 6f
            // The line is not a tap target; the marker keeps its info window
            infoWindow = null
        }
    )
    val dot = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillArgb)
        setStroke(2, outlineArgb)
        setSize(14, 14)
    }
    for (point in points.dropLast(1)) {
        map.overlays.add(
            Marker(map).apply {
                position = point
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = dot
                infoWindow = null
            }
        )
    }
    val box = BoundingBox.fromGeoPoints(points)
    // The view has no size until it is laid out
    map.post { map.zoomToBoundingBox(box, false, 48) }
}

/**
 * HTTPS tile source for OpenStreetMap embedded maps.
 * Tile server URLs are configurable via NetworkConfig for OEM customization.
 */
internal val DETAIL_SHEET_TILE_SOURCE: OnlineTileSourceBase by lazy {
    object : OnlineTileSourceBase(
        "Mapnik-HTTPS-Detail",
        0,
        19,
        256,
        ".png",
        NetworkConfig.MAP_TILE_SERVERS.toTypedArray()
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "${baseUrl}$zoom/$x/$y$mImageFilenameEnding"
        }
    }
}

/**
 * Round marker drawable for the embedded map. Colours come from the theme tokens (threat accent and
 * `mapMarkerOutline`), passed in as ARGB ints because osmdroid draws outside Compose.
 */
internal fun createDetailMapMarkerDrawable(fillArgb: Int, outlineArgb: Int): Drawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillArgb)
        setStroke(3, outlineArgb)
        setSize(32, 32)
    }
