package com.flockyou.ui.screens.drones

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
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
import com.flockyou.ui.components.createPrivateMapView
import com.flockyou.ui.components.droneReplayMapPoints
import com.flockyou.ui.components.liveDroneMapPoints
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.screens.HTTPS_MAPNIK
import com.flockyou.ui.screens.LiveDroneMapViewModel
import com.flockyou.ui.theme.FlockTheme
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

/**
 * Drones map: the drones being received over Remote ID now, and the flights recorded while
 * drones were in range, each of which can be replayed on the map.
 *
 * Layout: the map on top, below it either the list (drones in the air, recorded flights) or,
 * while a flight is open, the replay controls ([DroneReplayPanel]). The map shows the live
 * layer ([DroneMapLayer]) or the replay layer ([DroneReplayMapLayer]), never both.
 *
 * Everything shown comes from this device's own reception; nothing is looked up.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    val snackbarHostState = rememberAppSnackbarHostState()
    val context = LocalContext.current

    var mapView by remember { mutableStateOf<MapView?>(null) }
    var selectedLiveId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectCount by remember { mutableStateOf(0) }
    var deleteFlightId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(text)
        viewModel.messageShown()
    }

    val current = replay
    // System back closes an open replay first, like the toolbar arrow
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
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (current != null) "Flight replay" else "Drones") },
                navigationIcon = {
                    IconButton(onClick = { if (current != null) viewModel.close() else onNavigateBack() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (current != null) "Close the replay" else "Back"
                        )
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
                    .fillMaxWidth()
                    .weight(1f)
                    .semantics {
                        contentDescription = when {
                            current != null -> "Map of the recorded flight. The replay controls below describe the position."
                            liveDrones.isEmpty() -> "Map. No drone is being received."
                            else -> "Map of ${liveDrones.size} drones being received. The list below describes them."
                        }
                    }
            ) {
                PrivateMapGate(modifier = Modifier.fillMaxSize()) { client ->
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
                if (current == null && liveDrones.isEmpty()) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(FlockTheme.spacing.sm),
                        shape = FlockTheme.shapes.sm,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = FlockTheme.elevation.level2
                    ) {
                        Text(
                            text = "No drone is being received",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(
                                horizontal = FlockTheme.spacing.md,
                                vertical = FlockTheme.spacing.xs
                            )
                        )
                    }
                }
            }

            if (current != null) {
                DroneReplayPanel(
                    replay = current,
                    startedAtText = formatFlightStart(context, current.replay.startMs),
                    onTogglePlay = viewModel::togglePlay,
                    onSeek = viewModel::seek,
                    onSpeed = viewModel::setSpeed,
                    onDelete = { deleteFlightId = current.flightId }
                )
            } else {
                DronesList(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    liveDrones = liveDrones,
                    selectedLiveId = selectedLiveId,
                    flights = flights,
                    onSelectLive = { drone ->
                        selectedLiveId = drone.detectionId
                        selectCount++
                    },
                    onOpenDetection = onOpenDetection,
                    onOpenFlight = viewModel::open,
                    onDeleteFlight = { deleteFlightId = it }
                )
            }
        }
    }

    // --- Map layers and camera ---

    MapLifecycle(mapView)

    DroneMapLayer(
        mapView = mapView,
        drones = liveDrones,
        onDroneClick = { drone ->
            selectedLiveId = drone.detectionId
            selectCount++
        },
        visible = current == null
    )
    DroneReplayMapLayer(
        mapView = mapView,
        replay = current?.replay,
        state = current?.state,
        operator = current?.operator
    )

    // A flight that is opened is brought into view whole, once
    LaunchedEffect(mapView, current?.flightId) {
        val map = mapView ?: return@LaunchedEffect
        val open = current ?: return@LaunchedEffect
        map.post { fitTo(map, droneReplayMapPoints(open.replay, open.operator)) }
    }

    // The live drones are brought into view when the first one appears (not on every update)
    val anyLive = liveDrones.isNotEmpty()
    LaunchedEffect(mapView, anyLive, current == null) {
        val map = mapView ?: return@LaunchedEffect
        if (current != null || !anyLive) return@LaunchedEffect
        map.post { fitTo(map, liveDroneMapPoints(liveDrones)) }
    }

    // A drone picked in the list or on the map is centred once per pick
    LaunchedEffect(mapView, selectCount) {
        val map = mapView ?: return@LaunchedEffect
        if (selectCount == 0) return@LaunchedEffect
        val drone = liveDrones.firstOrNull { it.detectionId == selectedLiveId } ?: return@LaunchedEffect
        if (drone.hasPosition) {
            map.controller.animateTo(
                GeoPoint(drone.latitude!!, drone.longitude!!),
                maxOf(map.zoomLevelDouble, FOCUS_ZOOM),
                CAMERA_MS
            )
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

private fun fitTo(map: MapView, points: List<GeoPoint>) {
    if (map.width <= 0 || map.height <= 0 || points.isEmpty()) return
    val box = BoundingBox.fromGeoPoints(points)
    if (points.size == 1 || (box.latitudeSpan < 1e-5 && box.longitudeSpanWithDateLine < 1e-5)) {
        map.controller.animateTo(points.first(), FOCUS_ZOOM, CAMERA_MS)
    } else {
        // Room around the edge for the markers and labels
        map.zoomToBoundingBox(box.increaseByScale(1.5f), true)
    }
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
private const val FOCUS_ZOOM = 16.5
private const val CAMERA_MS = 400L
