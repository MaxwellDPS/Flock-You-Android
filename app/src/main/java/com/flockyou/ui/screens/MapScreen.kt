@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
    val gpsStatus by viewModel.gpsStatus.collectAsStateWithLifecycle()
    val remoteIdDetections by viewModel.remoteIdDetections.collectAsStateWithLifecycle()
    val activeFilterCount by viewModel.activeFilterCount.collectAsStateWithLifecycle()
    val timeRange by viewModel.timeRange.collectAsStateWithLifecycle()
    // Quiet trackers (QuietTrackerPolicy): hidden markers and the "Show" row of the overlay
    val quietState by viewModel.quietState.collectAsStateWithLifecycle()
    val emptyKind by viewModel.emptyKind.collectAsStateWithLifecycle()
    // Spoken map summary (marker / group counts), built off the main thread in the view model
    val mapDescription by viewModel.mapContentDescription.collectAsStateWithLifecycle()
    var mapView by remember { mutableStateOf<MapView?>(null) }
    // The one bottom sheet: opening a content replaces the current one (never stacked)
    var sheet by remember { mutableStateOf<MapSheetContent?>(null) }

    // Imported camera dataset layer (MapKnownCameraLayer.kt)
    val knownCameraLayer: KnownCameraMapViewModel = hiltViewModel()
    val knownCamerasVisible by knownCameraLayer.layerVisible.collectAsStateWithLifecycle()
    val liveDrones = rememberLiveDroneMapState() // drone-map wiring (MapLiveDroneLayer.kt)
    val aircraft = rememberAdsbMapState() // aircraft-map wiring (MapAdsbLayer.kt)
    val openAircraft: (com.flockyou.adsb.live.LiveAircraft) -> Unit = {
        aircraft.select(it.icaoHex)
        sheet = MapSheetContent.Aircraft(it.icaoHex)
    }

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
                    // The group sheet lists its detections; its "Zoom in" splits the markers (old tap behaviour)
                    val members = viewModel.findDetections(cluster.members.map { it.id })
                    if (members.isEmpty()) {
                        zoomToCluster(map, cluster.members)
                    } else {
                        sheet = MapSheetContent.Cluster(
                            clusterId = cluster.id,
                            latitude = cluster.latitude,
                            longitude = cluster.longitude,
                            detections = members,
                            timeSpan = mapTimeSpanLabel(
                                members.minOf { it.timestamp },
                                members.maxOf { it.lastSeenTimestamp }
                            )
                        )
                    }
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

    // map-accuracy fix: the "GPS accuracy" circle is no longer drawn (its radius was invented from RSSI)

    KnownCameraMapLayer(
        mapView = mapView,
        viewModel = knownCameraLayer,
        onCameraClick = { camera -> sheet = MapSheetContent.Camera(camera) }
    )
    LiveDroneMapSection(mapView = mapView, state = liveDrones) // drone-map wiring
    AdsbMapSection(mapView = mapView, state = aircraft, onAircraftClick = openAircraft) // aircraft-map wiring

    // Fit everything: detections with a position and, while shown, the live drones
    val fitAll: () -> Unit = {
        mapView?.let { map ->
            val points = viewModel.detectionsWithLocation.value
                .filter { it.latitude != null && it.longitude != null }
                .map { GeoPoint(it.latitude!!, it.longitude!!) } +
                // drone-map wiring: drones in the air are part of "everything"
                (if (liveDrones.layerVisible) liveDroneMapPoints(liveDrones.drones) else emptyList()) +
                // aircraft-map wiring: so are the aircraft being received
                (if (aircraft.layerVisible) com.flockyou.ui.components.adsbMapPoints(aircraft.ui.onMap) else emptyList())
            if (points.isNotEmpty()) {
                zoomToFitPoints(map, points)
            } else {
                // Reset to default view of USA
                map.controller.animateTo(GeoPoint(39.8283, -98.5795), MAP_INITIAL_ZOOM, 500L)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val filteredEmpty = summary.filteredCount == 0
        // Detections exist but the active filters match none of them. Keep the map on
        // screen and say why it is empty.
        val filtersHideEverything = filteredEmpty && summary.unfilteredCount > 0

        // Nothing can be placed on the map (every detection on it has a position, so an empty
        // filtered list without hiding filters means none has one). The known-camera, drone and
        // aircraft layers need the map even then. Which empty state: [MapViewModel.emptyKind].
        val showEmptyState = filteredEmpty && !filtersHideEverything && !knownCamerasVisible &&
            !liveDrones.layerVisible && !aircraft.layerVisible // drone-map and aircraft-map wiring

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
                        description = mapDescription,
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
                        // Only quieted trackers left: say so instead of blaming the filters
                        val onlyQuieted = activeFilterCount == 0 && quietState.hiddenCount > 0
                        Text(
                            text = if (onlyQuieted) {
                                "Only quieted trackers are here"
                            } else {
                                "No detections match the current filters"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            // Spoken when the map turns empty (filters changed, trackers quieted)
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        QuietTrackersHiddenRow(
                            count = quietState.hiddenCount,
                            showing = quietState.showing,
                            onToggle = viewModel::toggleShowQuietedTrackers
                        )
                        if (activeFilterCount > 0 || !onlyQuieted) {
                            TextButton(onClick = { viewModel.clearFilters() }) {
                                Text("Clear filters")
                            }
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
                    kind = emptyKind,
                    onAction = when (emptyKind) {
                        MapEmptyKind.LOCATION_NOT_SAVED -> viewModel::enableStoreLocation
                        MapEmptyKind.NO_POSITIONS -> requestLocationPermissions
                        MapEmptyKind.SCANNING, MapEmptyKind.NOT_SCANNING -> startScanning
                    }
                )
            }
        }

        // Floating chrome (Map.dc.html): pill bar, then legend chip + GPS status, then the live drone list
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            MapFloatingTopBar(
                timeRange = timeRange,
                filterCount = activeFilterCount,
                liveDrones = liveDrones, // drone-map wiring
                aircraft = aircraft, // aircraft-map wiring
                onAircraft = { sheet = MapSheetContent.AircraftList },
                knownCameraLayer = knownCameraLayer,
                onBack = onNavigateBack,
                onSelectTimeRange = viewModel::setTimeRange,
                onCustomRange = { sheet = MapSheetContent.Filters },
                onRouteSweep = onNavigateToRouteSweep,
                onFilters = { sheet = MapSheetContent.Filters }
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalAlignment = Alignment.Top
            ) {
                MapLegend(showKnownCameras = knownCamerasVisible)
                GpsStatusIndicator(
                    status = gpsStatus,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                )
            }
            // Quieted trackers hidden from the map: count and "Show" (draws nothing when none)
            if (mapLatch.activated && !showEmptyState && !filtersHideEverything) {
                QuietTrackersHiddenRow(
                    count = quietState.hiddenCount,
                    showing = quietState.showing,
                    onToggle = viewModel::toggleShowQuietedTrackers
                )
            }
            // Live drone list under the bar (drone-map wiring)
            LiveDronePanel(liveDrones)
        }

        if (mapLatch.activated && !showEmptyState) {
            MapControlsColumn(
                onZoomIn = { mapView?.controller?.zoomIn() },
                onZoomOut = { mapView?.controller?.zoomOut() },
                onFitAll = fitAll,
                onMyLocation = {
                    mapView?.let { map ->
                        val lat = summary.latestLatitude
                        val lon = summary.latestLongitude
                        if (lat != null && lon != null) {
                            map.controller.animateTo(GeoPoint(lat, lon), 16.0, 500L)
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = FlockTheme.spacing.md)
            )

            // The design's bottom sheet in its peek state; a tap on a marker or a row opens the full sheet
            MapSummarySheet(
                summary = summary,
                timeRange = timeRange,
                filterCount = activeFilterCount,
                onOpenDetectionSheet = { sheet = MapSheetContent.Detection(it) },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    MapSheetHost(
        content = sheet,
        viewModel = viewModel,
        onDismiss = {
            if (sheet is MapSheetContent.Aircraft) aircraft.select(null) // aircraft-map wiring
            sheet = null
        },
        aircraft = aircraft, // aircraft-map wiring
        onOpenAircraft = openAircraft,
        onOpenDetection = onOpenDetection,
        onOpenDetectionSheet = { sheet = MapSheetContent.Detection(it) },
        onZoomToCluster = { cluster ->
            mapView?.let { map ->
                zoomToFitPoints(map, cluster.detections.mapNotNull { d ->
                    val lat = d.latitude
                    val lon = d.longitude
                    if (lat != null && lon != null) GeoPoint(lat, lon) else null
                }.ifEmpty { listOf(GeoPoint(cluster.latitude, cluster.longitude)) }, minZoom = 16.0)
            }
        }
    )
}
/** Zoom in on a group's markers until they split (the group-tap behaviour before the group sheet). */
private fun zoomToCluster(map: MapView, members: List<MapPoint>) {
    zoomToFitPoints(map, members.map { GeoPoint(it.latitude, it.longitude) }, minZoom = 16.0)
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
    description: String,
    onZoomChanged: (Double) -> Unit,
    onMapView: (MapView?) -> Unit
) {
    val context = LocalContext.current
    val map = remember(client) {
        createPrivateMapView(context, client, HTTPS_MAPNIK).apply {
            setMultiTouchControls(true)
            controller.setZoom(MAP_INITIAL_ZOOM)
            controller.setCenter(GeoPoint(39.8283, -98.5795))
            // Zoom buttons are the floating map controls (the built-in ones sat under the summary sheet)
            zoomController.setVisibility(
                org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER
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
        modifier = Modifier
            .fillMaxSize()
            .testTag(UiTestTags.MAP_VIEW)
            .semantics { contentDescription = description },
        factory = { map }
    )
}
