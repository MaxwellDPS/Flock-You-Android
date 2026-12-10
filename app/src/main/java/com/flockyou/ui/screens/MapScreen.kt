@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.*
import com.flockyou.service.ScanningService
import com.flockyou.ui.components.*
import com.flockyou.ui.theme.*
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

/**
 * Detection map. Jank rules (Phase 0):
 * - One MapView per tile client, created once and kept in composition; the empty states are
 *   drawn over it instead of replacing it.
 * - The zoom listener forwards to [MapViewModel.onZoomChanged]; no Compose state is written
 *   while panning or pinching, so this screen does not recompose during gestures.
 * - Clustering runs in the view model on Dispatchers.Default; [MapMarkerLayer] diffs the
 *   result against the existing markers.
 */
@Composable
fun MapScreen(
    viewModel: MapViewModel = hiltViewModel(),
    onNavigateBack: (() -> Unit)? = null,
    onNavigateToRouteSweep: () -> Unit = {},
    onOpenDetection: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val advancedMode = LocalAdvancedMode.current
    val clusters by viewModel.clusters.collectAsStateWithLifecycle()
    val summary by viewModel.locationSummary.collectAsStateWithLifecycle()
    val remoteIdDetections by viewModel.remoteIdDetections.collectAsStateWithLifecycle()
    val activeFilterCount by viewModel.activeFilterCount.collectAsStateWithLifecycle()
    var mapView by remember { mutableStateOf<MapView?>(null) }
    // The one bottom sheet: opening a content replaces the current one (never stacked)
    var sheet by remember { mutableStateOf<MapSheetContent?>(null) }

    // Imported camera dataset layer (MapKnownCameraLayer.kt)
    val knownCameraLayer: KnownCameraMapViewModel = hiltViewModel()
    val knownCamerasVisible by knownCameraLayer.layerVisible.collectAsStateWithLifecycle()
    val liveDrones = rememberLiveDroneMapState() // drone-map wiring (MapLiveDroneLayer.kt)

    // Location permission launcher for requesting location permissions
    // Background location must be requested on its own, after foreground location is granted:
    // on Android 11+ asking for both at once makes the system grant neither.
    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        android.widget.Toast.makeText(
            context,
            if (granted) "Background location allowed"
            else "Background location not allowed: locations are recorded only while the app is in use",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val foregroundGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (!foregroundGranted) {
            android.widget.Toast.makeText(
                context,
                "Location permission denied: new detections cannot be placed on the map",
                android.widget.Toast.LENGTH_LONG
            ).show()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            android.widget.Toast.makeText(
                context,
                "Location permission granted",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Function to request location permissions (foreground first; background follows)
    val requestLocationPermissions: () -> Unit = {
        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    // Function to start scanning service
    val startScanning: () -> Unit = {
        val intent = Intent(context, ScanningService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    // Marker layer of the current MapView (one per view; rebuilt only if the view is)
    val currentMap = mapView
    val markerLayer = remember(currentMap) {
        currentMap?.let { map ->
            MapMarkerLayer(
                map = map,
                onPointClick = { point ->
                    viewModel.findDetection(point.id)?.let { sheet = MapSheetContent.Detection(it) }
                },
                onClusterClick = { cluster ->
                    // Zoom in to show individual markers
                    zoomToFitPoints(
                        map,
                        cluster.members.map { GeoPoint(it.latitude, it.longitude) },
                        minZoom = 16.0
                    )
                }
            )
        }
    }

    // Drone and operator positions broadcast over Remote ID (RemoteIdMapOverlays); touched only
    // when the drone detections change. The positions are kept for the first fit-to-view.
    var remoteIdPoints by remember(currentMap) { mutableStateOf<List<GeoPoint>>(emptyList()) }
    LaunchedEffect(currentMap, remoteIdDetections) {
        val map = currentMap ?: return@LaunchedEffect
        remoteIdPoints = RemoteIdMapOverlays.update(map, remoteIdDetections)
        raiseLiveDroneLayer(map) // drone-map wiring: live drones stay above stored markers
        map.invalidate()
    }

    // Diff the clustered markers onto the map (clustering already ran off the main thread)
    LaunchedEffect(markerLayer, clusters) {
        val layer = markerLayer ?: return@LaunchedEffect
        val map = currentMap ?: return@LaunchedEffect
        layer.submit(clusters)
        raiseLiveDroneLayer(map) // drone-map wiring: new markers must not cover live drone labels
        // Auto-zoom to fit all markers on first load (the map still has its initial zoom)
        if (clusters.isNotEmpty() && map.zoomLevelDouble == MAP_INITIAL_ZOOM) {
            val points = ArrayList<GeoPoint>(clusters.size + remoteIdPoints.size)
            points.addAll(remoteIdPoints)
            clusters.forEach { points.add(GeoPoint(it.latitude, it.longitude)) }
            zoomToFitPoints(map, points)
        }
    }

    // Marker titles follow the advanced-mode switch
    LaunchedEffect(markerLayer, advancedMode) {
        markerLayer?.setAdvanced(advancedMode)
    }

    // GPS accuracy circle (only while there are detections with coordinates, as before)
    LaunchedEffect(markerLayer, summary) {
        val layer = markerLayer ?: return@LaunchedEffect
        if (summary.hasLocationData) {
            layer.setAccuracyCircle(summary.latestLatitude, summary.latestLongitude, summary.accuracyMeters)
        } else {
            layer.setAccuracyCircle(null, null, null)
        }
    }

    KnownCameraMapLayer(
        mapView = mapView,
        viewModel = knownCameraLayer,
        onCameraClick = { camera -> sheet = MapSheetContent.Camera(camera) }
    )
    LiveDroneMapSection(mapView = mapView, state = liveDrones) // drone-map wiring

    Scaffold(
        topBar = {
            FlockTopBar(
                title = "Map",
                onBack = onNavigateBack,
                actions = {
                    // Filter button
                    FilterButton(
                        filterCount = activeFilterCount,
                        onClick = { sheet = MapSheetContent.Filters }
                    )

                    // Known cameras layer on/off (only once a dataset is imported)
                    KnownCameraLayerToggle(knownCameraLayer)
                    LiveDroneMapToggle(liveDrones) // drone-map wiring
                    // Route sweep report and exports for a trip / time window
                    IconButton(onClick = onNavigateToRouteSweep) {
                        Icon(Icons.Default.Route, contentDescription = "Route sweep report")
                    }

                    // Reset View / Zoom to fit all markers - always works
                    IconButton(onClick = {
                        mapView?.let { map ->
                            val points = viewModel.detectionsWithLocation.value
                                .filter { it.latitude != null && it.longitude != null }
                                .map { GeoPoint(it.latitude!!, it.longitude!!) } +
                                // drone-map wiring: drones in the air are part of "everything"
                                (if (liveDrones.layerVisible) liveDroneMapPoints(liveDrones.drones) else emptyList())

                            if (points.isNotEmpty()) {
                                zoomToFitPoints(map, points)
                            } else {
                                // Reset to default view of USA
                                map.controller.animateTo(
                                    GeoPoint(39.8283, -98.5795),
                                    MAP_INITIAL_ZOOM,
                                    500L
                                )
                            }
                        }
                    }) {
                        Icon(Icons.Default.ZoomOutMap, contentDescription = "Reset View")
                    }

                    // Center on user location (if available from detections)
                    IconButton(onClick = {
                        mapView?.let { map ->
                            val lat = summary.latestLatitude
                            val lon = summary.latestLongitude
                            if (lat != null && lon != null) {
                                map.controller.animateTo(GeoPoint(lat, lon), 16.0, 500L)
                            }
                        }
                    }) {
                        Icon(Icons.Default.MyLocation, contentDescription = "My Location")
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            val hasLocationData = summary.hasLocationData
            val filteredEmpty = summary.filteredCount == 0
            // Detections exist but the active filters match none of them. Keep the map on
            // screen and say why it is empty.
            val filtersHideEverything = filteredEmpty && summary.unfilteredCount > 0

            // The known-camera layer needs the map even when there is no detection to show
            val noLocationState = !hasLocationData && !filteredEmpty && !knownCamerasVisible &&
                !liveDrones.layerVisible // drone-map wiring
            val noDetectionsState = filteredEmpty && !filtersHideEverything && !knownCamerasVisible &&
                !liveDrones.layerVisible // drone-map wiring
            val showEmptyState = noLocationState || noDetectionsState

            // The map is composed the first time there is something to show and then stays in
            // composition: an empty state is drawn over it instead of tearing it down.
            // A plain latch, not Compose state: it is read right below in the same pass.
            val mapLatch = remember { MapActivationLatch() }
            if (!showEmptyState) mapLatch.activated = true

            if (mapLatch.activated) {
                // OpenStreetMap View with HTTPS tile source. Tiles go through PrivateMapGate
                // (one-time notice, Tor setting honoured, nothing loaded if Tor is unavailable).
                PrivateMapGate(modifier = Modifier.fillMaxSize()) { client ->
                    // A new tile client (Tor setting changed) needs a new MapView
                    key(client) {
                        DetectionMapView(
                            client = client,
                            onZoomChanged = viewModel::onZoomChanged,
                            onMapView = { mapView = it }
                        )
                    }
                }

                if (filtersHideEverything) {
                    Card(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(FlockTheme.spacing.xxl)
                    ) {
                        Column(
                            modifier = Modifier.padding(FlockTheme.spacing.lg),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "No detections match the current filters",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            TextButton(onClick = { viewModel.clearFilters() }) {
                                Text("Clear filters")
                            }
                        }
                    }
                }
            }

            if (showEmptyState) {
                // Opaque cover (the map was not visible in these states before) that also
                // keeps touches from reaching the map underneath
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        }
                ) {
                    MapEmptyState(
                        hasDetections = noLocationState,
                        onRequestPermissions = if (noLocationState) requestLocationPermissions else startScanning
                    )
                }
            }

            // GPS Status Indicator (top-start corner)
            GpsStatusIndicator(
                status = summary.gpsStatus,
                accuracyMeters = summary.accuracyMeters,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(FlockTheme.spacing.lg)
            )

            // Detection count (top-end corner)
            Card(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(FlockTheme.spacing.lg)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${summary.locationCount} locations",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            // Live drone list under the corner cards (drone-map wiring)
            LiveDronePanel(liveDrones, Modifier.align(Alignment.TopCenter))

            // Legend chip (bottom-start corner); tapping it shows the legend card
            if (hasLocationData || knownCamerasVisible) {
                MapLegend(
                    showKnownCameras = knownCamerasVisible,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(FlockTheme.spacing.lg)
                )
            }

            // Attribution (bottom-end corner)
            Card(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(FlockTheme.spacing.lg),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)
                )
            ) {
                Text(
                    text = "(C) OpenStreetMap",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }

    MapSheetHost(
        content = sheet,
        viewModel = viewModel,
        onDismiss = { sheet = null },
        onOpenDetection = onOpenDetection
    )
}
/** Set once the map has been shown; it then stays composed under any empty state. */
private class MapActivationLatch {
    var activated: Boolean = false
}

/**
 * The one MapView for [client]: created once, kept for as long as this stays in composition,
 * resumed/paused with the host lifecycle and detached when it leaves. Zoom changes go to
 * [onZoomChanged] straight from the osmdroid listener (no Compose state on gesture frames).
 */
@Composable
private fun DetectionMapView(
    client: okhttp3.OkHttpClient,
    onZoomChanged: (Double) -> Unit,
    onMapView: (MapView?) -> Unit
) {
    val context = LocalContext.current
    val map = remember(client) {
        createPrivateMapView(context, client, HTTPS_MAPNIK).apply {
            setMultiTouchControls(true)
            controller.setZoom(MAP_INITIAL_ZOOM)
            controller.setCenter(GeoPoint(39.8283, -98.5795))
            zoomController.setVisibility(
                org.osmdroid.views.CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT
            )
        }
    }
    val currentOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val currentOnMapView by rememberUpdatedState(onMapView)

    // The MapView needs the host lifecycle's resume/pause (tile threads, sensors)
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, map) {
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

    DisposableEffect(map) {
        val listener = object : org.osmdroid.events.MapListener {
            override fun onScroll(event: org.osmdroid.events.ScrollEvent?): Boolean = false

            override fun onZoom(event: org.osmdroid.events.ZoomEvent?): Boolean {
                currentOnZoomChanged(map.zoomLevelDouble)
                return false
            }
        }
        map.addMapListener(listener)
        currentOnZoomChanged(map.zoomLevelDouble)
        currentOnMapView(map)
        onDispose {
            map.removeMapListener(listener)
            currentOnMapView(null)
            // Release tile providers/threads when the view leaves the composition
            map.onDetach()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { map }
    )
}

/**
 * One "Legend" chip; tapping it toggles a small card with the five threat levels (severity glyph + word + accent
 * colour, never colour alone), most severe first, and the known-camera categories when that layer is shown.
 */
@Composable
private fun MapLegend(showKnownCameras: Boolean, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val levels = remember { mapLegendLevels() }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        if (expanded) {
            Card {
                Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
                    Text(
                        text = "Threat levels",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.semantics { heading() }
                    )
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    levels.forEach { level ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = FlockTheme.spacing.xxs)
                        ) {
                            Icon(
                                imageVector = level.toIcon(),
                                contentDescription = null,
                                tint = level.toColor(),
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                            Text(text = level.displayName, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (showKnownCameras) KnownCameraLegend()
                }
            }
        }
        AssistChip(
            onClick = { expanded = !expanded },
            label = { Text("Legend") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Layers,
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                )
            },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
        )
    }
}
