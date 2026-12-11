package com.flockyou.ui.screens.drones

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.detection.remoteid.LiveDrone
import com.flockyou.detection.remoteid.LiveDroneBanners
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.DroneMapLayer
import com.flockyou.ui.components.DroneReplayMapLayer
import com.flockyou.ui.components.PrivateMapGate
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UserPositionMapLayer
import com.flockyou.ui.components.createPrivateMapView
import com.flockyou.ui.components.droneReplayMapPoints
import com.flockyou.ui.components.liveDroneMapPoints
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.screens.HTTPS_MAPNIK
import com.flockyou.ui.screens.LiveDroneMapViewModel
import com.flockyou.ui.screens.MapControlsColumn
import com.flockyou.ui.screens.MapRoundButton
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.launch
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.TileSystem
import org.osmdroid.views.MapView

/**
 * Drones map: the drones being received over Remote ID now, the flights recorded while drones
 * were in range (each can be replayed on the map), and where the phone is.
 *
 * Layout (the Map design, `docs/ui-rework/designs/Map.dc.html`): the map fills the screen;
 * floating on it are a back button with a title pill, the map controls (zoom, show everything,
 * go to my location) and a bottom sheet ([DronesSheet]) that holds the drone cards and the
 * recorded flights or, while a flight is open, the replay ([DroneReplayPanel]). The map shows
 * the live layer ([DroneMapLayer]) or the replay layer ([DroneReplayMapLayer]), never both, and
 * the phone's position ([UserPositionMapLayer]) in both.
 *
 * The replay position is not read here: the map layer and the transport collect it themselves,
 * so a playing replay does not recompose the screen.
 *
 * Everything shown comes from this device's own reception; nothing is looked up.
 */
@Composable
fun DronesScreen(
    onNavigateBack: () -> Unit,
    onOpenDetection: (String) -> Unit,
    viewModel: DronesViewModel = hiltViewModel(),
    liveViewModel: LiveDroneMapViewModel = hiltViewModel()
) {
    val liveDrones by liveViewModel.drones.collectAsStateWithLifecycle()
    val flights by viewModel.summaries.collectAsStateWithLifecycle()
    val replay by viewModel.replay.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val userPosition by viewModel.userPosition.collectAsStateWithLifecycle()
    val snackbarHostState = rememberAppSnackbarHostState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var mapView by remember { mutableStateOf<MapView?>(null) }
    var selectedLiveId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectCount by remember { mutableStateOf(0) }
    var deleteFlightId by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetExpanded by rememberSaveable { mutableStateOf(true) }
    // What the floating chrome covers of the full-bleed map: the camera keeps its targets out from under it
    var headerHeightPx by remember { mutableStateOf(0) }
    var sheetHeightPx by remember { mutableStateOf(0) }
    var bottomChromeHeightPx by remember { mutableStateOf(0) }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(text)
        viewModel.messageShown()
    }

    val current = replay
    // System back closes an open replay first, like the back button
    BackHandler(enabled = current != null) { viewModel.close() }
    // A replay does not keep playing while the screen is not shown
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) viewModel.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.pause()
        }
    }

    val receiving = remember(liveDrones) { receivingCount(liveDrones) }
    val liveLabel = liveCountLabel(receiving, liveDrones.size)
    val selectLive: (LiveDrone) -> Unit = { drone ->
        selectedLiveId = if (selectedLiveId == drone.detectionId && sheetExpanded) null else drone.detectionId
        sheetExpanded = true
        selectCount++
    }
    // Everything worth having in view, above the sheet
    val fitAll: () -> Unit = {
        mapView?.let { map ->
            val points = if (current != null) droneReplayMapPoints(current.replay, current.operator)
            else liveDroneMapPoints(liveDrones)
            val user = userPosition?.let { GeoPoint(it.latitude, it.longitude) }
            fitTo(map, points + listOfNotNull(user), headerHeightPx, sheetHeightPx)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val sheetContentMax = maxHeight * SHEET_CONTENT_FRACTION
        val density = LocalDensity.current

        // The description sits on a Box of its own: PrivateMapGate drops its modifier once the
        // map is shown, which would take the description with it
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = when {
                        current != null -> "Map of the recorded flight. The replay controls below describe the position."
                        liveDrones.isEmpty() -> "Map. No drone is being received."
                        else -> "Map of ${liveDrones.size} drones being received. The list below describes them."
                    }
                }
        ) {
            // The modifier only applies to the notice / Tor placeholder shown instead of the map: keep
            // it between the header and the sheet, where its text and "Load map" button can be seen
            PrivateMapGate(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        top = with(density) { headerHeightPx.toDp() },
                        bottom = with(density) { bottomChromeHeightPx.toDp() }
                    )
            ) { client ->
                // A new tile client (Tor setting changed) needs a new MapView
                key(client) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            createPrivateMapView(ctx, client, HTTPS_MAPNIK).apply {
                                setMultiTouchControls(true)
                                controller.setZoom(INITIAL_ZOOM)
                                zoomController.setVisibility(
                                    org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER
                                )
                                mapView = this
                            }
                        },
                        onRelease = { map ->
                            if (mapView === map) mapView = null
                            map.onDetach()
                        }
                    )
                }
            }
        }

        // Floating header: back, and what the map is showing
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(FlockTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MapRoundButton(
                icon = if (current != null) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                description = if (current != null) "Close the replay" else "Back",
                onClick = { if (current != null) viewModel.close() else onNavigateBack() }
            )
            Surface(
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget),
                shape = FlockTheme.shapes.full,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = FlockTheme.elevation.level2
            ) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = FlockTheme.spacing.lg)
                        .semantics(mergeDescendants = true) { heading() },
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (current != null) "Flight replay" else "Drones",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (current == null) {
                        StatusChip(
                            label = liveLabel,
                            tone = if (receiving > 0) StatusTone.ACTIVE else StatusTone.INACTIVE
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { bottomChromeHeightPx = it.height }
        ) {
            // Only with a map to control: over the notice placeholder they would cover its text
            if (mapView != null) MapControlsColumn(
                onZoomIn = { mapView?.controller?.zoomIn() },
                onZoomOut = { mapView?.controller?.zoomOut() },
                onFitAll = fitAll,
                onMyLocation = {
                    val at = userPosition
                    val map = mapView
                    if (at == null) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                "Your position is not known. It needs the location permission and a recent fix."
                            )
                        }
                    } else if (map != null) {
                        focusOn(
                            map,
                            GeoPoint(at.latitude, at.longitude),
                            maxOf(map.zoomLevelDouble, FOCUS_ZOOM),
                            headerHeightPx,
                            sheetHeightPx
                        )
                    }
                },
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(FlockTheme.spacing.md)
            )
            DronesSheet(
                expanded = sheetExpanded,
                onExpandedChange = { sheetExpanded = it },
                maxContentHeight = sheetContentMax,
                modifier = Modifier.onSizeChanged { sheetHeightPx = it.height },
                header = {
                    if (current != null) {
                        SheetHeader(
                            title = droneTitle(current.uasId),
                            subtitle = formatFlightStart(context, current.replay.startMs) + " · " + flightFacts(
                                current.replay.durationMs, current.pathLengthM, current.maxHeightM, current.verticalIsAltitude
                            ),
                            titleIsData = true
                        )
                    } else {
                        SheetHeader(
                            title = liveLabel,
                            subtitle = when (flights.size) {
                                0 -> "No recorded flights"
                                1 -> "1 recorded flight"
                                else -> "${flights.size} recorded flights"
                            }
                        )
                    }
                }
            ) {
                if (current != null) {
                    DroneReplayPanel(
                        replay = current,
                        positionMs = viewModel.replayPositionMs,
                        userPosition = userPosition,
                        startedAtText = formatFlightStart(context, current.replay.startMs),
                        endedAtText = formatFlightStart(context, current.replay.endMs),
                        onTogglePlay = viewModel::togglePlay,
                        onSeek = viewModel::seek,
                        onSkip = viewModel::skip,
                        onSpeed = viewModel::setSpeed,
                        onDelete = { deleteFlightId = current.flightId }
                    )
                } else {
                    DronesList(
                        liveDrones = liveDrones,
                        selectedLiveId = selectedLiveId,
                        flights = flights,
                        userPosition = userPosition,
                        onSelectLive = selectLive,
                        onOpenDetection = onOpenDetection,
                        onOpenFlight = viewModel::open,
                        onDeleteFlight = { deleteFlightId = it }
                    )
                }
            }
        }
    }

    // --- Map layers and camera ---

    MapLifecycle(mapView)

    DroneMapLayer(
        mapView = mapView,
        drones = liveDrones,
        onDroneClick = selectLive,
        visible = current == null,
        // The current position is drawn by UserPositionMapLayer; the stored one only without it
        showPhone = userPosition == null
    )
    DroneReplayMapLayer(
        mapView = mapView,
        replay = current?.replay,
        positionMs = viewModel.replayPositionMs,
        operator = current?.operator,
        verticalIsAltitude = current?.verticalIsAltitude == true
    )
    UserPositionMapLayer(mapView = mapView, position = userPosition)

    // A flight that is opened is brought into view whole, once
    LaunchedEffect(mapView, current?.flightId) {
        val map = mapView ?: return@LaunchedEffect
        val open = current ?: return@LaunchedEffect
        sheetExpanded = true
        // After the next layout: the sheet has just been expanded and swapped to the replay
        map.post { fitTo(map, droneReplayMapPoints(open.replay, open.operator), headerHeightPx, sheetHeightPx) }
    }

    // The live drones are brought into view when the first one appears (not on every update);
    // with none, the map starts at the phone's position
    val anyLive = liveDrones.isNotEmpty()
    val userKnown = userPosition != null
    LaunchedEffect(mapView, anyLive, current == null, userKnown) {
        val map = mapView ?: return@LaunchedEffect
        if (current != null) return@LaunchedEffect
        val user = userPosition?.let { GeoPoint(it.latitude, it.longitude) }
        if (anyLive) {
            map.post { fitTo(map, liveDroneMapPoints(liveDrones) + listOfNotNull(user), headerHeightPx, sheetHeightPx) }
        } else if (user != null) {
            map.post { focusOn(map, user, maxOf(map.zoomLevelDouble, AREA_ZOOM), headerHeightPx, sheetHeightPx) }
        }
    }

    // A drone picked in the list or on the map is centred once per pick
    LaunchedEffect(mapView, selectCount) {
        val map = mapView ?: return@LaunchedEffect
        if (selectCount == 0) return@LaunchedEffect
        val drone = liveDrones.firstOrNull { it.detectionId == selectedLiveId } ?: return@LaunchedEffect
        if (drone.hasPosition) {
            val at = GeoPoint(drone.latitude!!, drone.longitude!!)
            // After the next layout: picking a drone also expands the sheet
            map.post { focusOn(map, at, maxOf(map.zoomLevelDouble, FOCUS_ZOOM), headerHeightPx, sheetHeightPx) }
        }
    }

    deleteFlightId?.let { id ->
        ConfirmDialog(
            title = "Delete this flight?",
            message = "The recorded path of this flight is deleted from this device. " +
                "The drone's detection stays in the list. It cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                viewModel.delete(id)
                deleteFlightId = null
            },
            onDismiss = { deleteFlightId = null }
        )
    }
}

/** The MapView needs the host lifecycle's resume / pause (tile threads). */
@Composable
private fun MapLifecycle(mapView: MapView?) {
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, mapView) {
        val map = mapView ?: return@DisposableEffect onDispose { }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> map.onResume()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/**
 * Bring [points] into view in the part of the map that can be seen: the top [coveredTopPx] lie
 * under the floating header and the bottom [coveredBottomPx] under the sheet.
 */
private fun fitTo(map: MapView, points: List<GeoPoint>, coveredTopPx: Int, coveredBottomPx: Int) {
    if (map.width <= 0 || map.height <= 0 || points.isEmpty()) return
    val box = BoundingBox.fromGeoPoints(points)
    if (points.size == 1 || (box.latitudeSpan < 1e-5 && box.longitudeSpanWithDateLine < 1e-5)) {
        focusOn(map, points.first(), FOCUS_ZOOM, coveredTopPx, coveredBottomPx)
        return
    }
    // Room around the edge for the markers and labels
    val padded = box.increaseByScale(1.5f)
    val visibleHeight = DronesMapCamera.visibleHeightPx(map.height, coveredTopPx, coveredBottomPx)
    val fitZoom = MapView.getTileSystem().getBoundingBoxZoom(padded, map.width, visibleHeight)
    // osmdroid answers Double.MIN_VALUE when the box gives no zoom: keep the current one then
    val zoom = if (fitZoom > 0.0) fitZoom.coerceAtMost(map.maxZoomLevel) else map.zoomLevelDouble
    val centre = GeoPoint(
        DronesMapCamera.mercatorMidLatitude(padded.latNorth, padded.latSouth),
        box.centerWithDateLine.longitude
    )
    focusOn(map, centre, zoom, coveredTopPx, coveredBottomPx)
}

/**
 * Move the camera to [zoom] with [point] in the middle of the visible part of the map (between
 * [coveredTopPx] and [coveredBottomPx]), not the middle of the whole MapView.
 */
private fun focusOn(map: MapView, point: GeoPoint, zoom: Double, coveredTopPx: Int, coveredBottomPx: Int) {
    val target = zoom.coerceIn(map.minZoomLevel, map.maxZoomLevel)
    val shift = DronesMapCamera.visibleCentreShiftPx(map.height, coveredTopPx, coveredBottomPx)
    val latitude = DronesMapCamera.centreLatitude(point.latitude, shift, TileSystem.MapSize(target))
    map.controller.animateTo(GeoPoint(latitude, point.longitude), target, CAMERA_MS)
}

/** "12 Dec, 14:05" in the user's locale. */
internal fun formatFlightStart(context: android.content.Context, timeMs: Long): String = DateUtils.formatDateTime(
    context,
    timeMs,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
)

/** Drones being received now, for the section title ("2 in the air now"). */
internal fun receivingCount(drones: List<LiveDrone>): Int = LiveDroneBanners.receiving(drones).size

private const val INITIAL_ZOOM = 4.0
/** Zoom for "around here" when there is nothing else to show. */
private const val AREA_ZOOM = 14.0
/** The sheet's content takes at most this part of the screen height; the map keeps the rest. */
private const val SHEET_CONTENT_FRACTION = 0.42f
private const val FOCUS_ZOOM = 16.5
private const val CAMERA_MS = 400L
