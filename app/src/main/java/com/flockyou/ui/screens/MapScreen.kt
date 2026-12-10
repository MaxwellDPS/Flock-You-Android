package com.flockyou.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.*
import com.flockyou.service.ScanningService
import com.flockyou.ui.components.*
import com.flockyou.ui.theme.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MapScreen(
    viewModel: MapViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToDetectionDetail: ((String) -> Unit)? = null,
    onNavigateToRouteSweep: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val clusters by viewModel.clusters.collectAsStateWithLifecycle()
    val summary by viewModel.locationSummary.collectAsStateWithLifecycle()
    val remoteIdDetections by viewModel.remoteIdDetections.collectAsStateWithLifecycle()
    val activeFilterCount by viewModel.activeFilterCount.collectAsStateWithLifecycle()
    var selectedDetection by remember { mutableStateOf<Detection?>(null) }
    var mapView by remember { mutableStateOf<MapView?>(null) }
    var showFilterSheet by remember { mutableStateOf(false) }

    // Imported camera dataset layer (MapKnownCameraLayer.kt)
    val knownCameraLayer: KnownCameraMapViewModel = hiltViewModel()
    val knownCamerasVisible by knownCameraLayer.layerVisible.collectAsStateWithLifecycle()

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
                onPointClick = { point -> selectedDetection = viewModel.findDetection(point.id) },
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
        map.invalidate()
    }

    // Diff the clustered markers onto the map (clustering already ran off the main thread)
    LaunchedEffect(markerLayer, clusters) {
        val layer = markerLayer ?: return@LaunchedEffect
        val map = currentMap ?: return@LaunchedEffect
        layer.submit(clusters)
        // Auto-zoom to fit all markers on first load (the map still has its initial zoom)
        if (clusters.isNotEmpty() && map.zoomLevelDouble == MAP_INITIAL_ZOOM) {
            val points = ArrayList<GeoPoint>(clusters.size + remoteIdPoints.size)
            points.addAll(remoteIdPoints)
            clusters.forEach { points.add(GeoPoint(it.latitude, it.longitude)) }
            zoomToFitPoints(map, points)
        }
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

    KnownCameraMapLayer(mapView = mapView, viewModel = knownCameraLayer)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Detection Map") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // Filter button
                    FilterButton(
                        filterCount = activeFilterCount,
                        onClick = { showFilterSheet = true }
                    )

                    // Known cameras layer on/off (only once a dataset is imported)
                    KnownCameraLayerToggle(knownCameraLayer)
                    // Route sweep report and exports for a trip / time window
                    if (onNavigateToRouteSweep != null) {
                        IconButton(onClick = onNavigateToRouteSweep) {
                            Icon(Icons.Default.Route, contentDescription = "Route sweep report")
                        }
                    }

                    // Reset View / Zoom to fit all markers - always works
                    IconButton(onClick = {
                        mapView?.let { map ->
                            val points = viewModel.detectionsWithLocation.value
                                .filter { it.latitude != null && it.longitude != null }
                                .map { GeoPoint(it.latitude!!, it.longitude!!) }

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
            val noLocationState = !hasLocationData && !filteredEmpty && !knownCamerasVisible
            val noDetectionsState = filteredEmpty && !filtersHideEverything && !knownCamerasVisible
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
                            .padding(32.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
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
                    .padding(16.dp)
            )

            // Detection count (top-end corner)
            Card(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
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

            // Legend (bottom-start corner)
            if (hasLocationData || knownCamerasVisible) {
                Card(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Threat Levels",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LegendItem("Critical", ThreatLevel.CRITICAL.toColor())
                        LegendItem("High", ThreatLevel.HIGH.toColor())
                        LegendItem("Medium", ThreatLevel.MEDIUM.toColor())
                        LegendItem("Low", ThreatLevel.LOW.toColor())
                        LegendItem("Info", ThreatLevel.INFO.toColor())
                        if (knownCamerasVisible) KnownCameraLegend()
                    }
                }
            }

            // Attribution (bottom-end corner)
            Card(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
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

    // Detection detail sheet
    selectedDetection?.let { detection ->
        MapDetectionSheet(
            detection = detection,
            onDismiss = { selectedDetection = null },
            onCopyCoordinates = { lat, lon ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("coordinates", "$lat, $lon")
                clipboard.setPrimaryClip(clip)
            },
            onViewFullDetails = onNavigateToDetectionDetail?.let { { id -> it(id) } }
        )
    }

    // Filter bottom sheet (the only place that needs the full filter state)
    if (showFilterSheet) {
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        MapFilterBottomSheet(
            uiState = uiState,
            viewModel = viewModel,
            onDismiss = { showFilterSheet = false }
        )
    }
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

@Composable
private fun LegendItem(
    label: String,
    color: androidx.compose.ui.graphics.Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 2.dp)
    ) {
        Box(modifier = Modifier.size(12.dp).padding(2.dp)) {
            androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(color = color)
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = label, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * Filter bottom sheet for the map screen
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MapFilterBottomSheet(
    uiState: MapUiState,
    viewModel: MapViewModel,
    onDismiss: () -> Unit
) {
    // Section expansion states
    var timeRangeExpanded by remember { mutableStateOf(uiState.filterTimeRange != TimeRange.ALL_TIME) }
    var protocolExpanded by remember { mutableStateOf(uiState.filterProtocols.isNotEmpty()) }
    var threatExpanded by remember { mutableStateOf(uiState.filterThreatLevel != null) }
    var signalExpanded by remember { mutableStateOf(uiState.filterSignalStrength.isNotEmpty()) }
    var deviceTypeExpanded by remember { mutableStateOf(uiState.filterDeviceTypes.isNotEmpty()) }

    // M3 1.3 pads sheet content with safeDrawing bottom (nav bar + IME): no manual inset here.
    ModalBottomSheet(
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Map Filters",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = { viewModel.clearFilters() }) {
                    Text("Clear")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Quick Filters Row
            Text(
                text = "Quick Filters",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            QuickFiltersRow(
                activeOnly = uiState.filterActiveOnly,
                timeRange = uiState.filterTimeRange,
                onActiveOnlyChange = { viewModel.setActiveOnly(it) },
                onTimeRangeChange = { viewModel.setTimeRange(it) }
            )

            Spacer(modifier = Modifier.height(16.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            // Time Range Section
            CollapsibleFilterSection(
                title = "Time Range",
                selectedCount = if (uiState.filterTimeRange != TimeRange.ALL_TIME) 1 else 0,
                expanded = timeRangeExpanded,
                onExpandedChange = { timeRangeExpanded = it }
            ) {
                TimeRangeFilterSection(
                    selected = uiState.filterTimeRange,
                    customStart = uiState.filterCustomStartTime,
                    customEnd = uiState.filterCustomEndTime,
                    onSelectPreset = { viewModel.setTimeRange(it) },
                    onSelectCustom = { start, end -> viewModel.setCustomTimeRange(start, end) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            // Protocol Section
            CollapsibleFilterSection(
                title = "Protocol",
                selectedCount = uiState.filterProtocols.size,
                expanded = protocolExpanded,
                onExpandedChange = { protocolExpanded = it }
            ) {
                ProtocolFilterSection(
                    selected = uiState.filterProtocols,
                    onToggle = { viewModel.toggleProtocolFilter(it) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            // Threat Level Section
            CollapsibleFilterSection(
                title = "Threat Level",
                selectedCount = if (uiState.filterThreatLevel != null) 1 else 0,
                expanded = threatExpanded,
                onExpandedChange = { threatExpanded = it }
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThreatLevel.entries.forEach { level ->
                        FilterChip(
                            selected = uiState.filterThreatLevel == level,
                            onClick = {
                                viewModel.setThreatFilter(
                                    if (uiState.filterThreatLevel == level) null else level
                                )
                            },
                            label = { Text(level.name) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = level.toColor().copy(alpha = 0.2f),
                                selectedLabelColor = level.toColor()
                            )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            // Signal Strength Section
            CollapsibleFilterSection(
                title = "Signal Strength",
                selectedCount = uiState.filterSignalStrength.size,
                expanded = signalExpanded,
                onExpandedChange = { signalExpanded = it }
            ) {
                SignalStrengthFilterSection(
                    selected = uiState.filterSignalStrength,
                    onToggle = { viewModel.toggleSignalStrengthFilter(it) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            // Device Type Section
            CollapsibleFilterSection(
                title = "Device Type",
                selectedCount = uiState.filterDeviceTypes.size,
                expanded = deviceTypeExpanded,
                onExpandedChange = { deviceTypeExpanded = it }
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DeviceType.entries.forEach { type ->
                        FilterChip(
                            selected = type in uiState.filterDeviceTypes,
                            onClick = { viewModel.toggleDeviceTypeFilter(type) },
                            label = { Text(type.name.replace("_", " ")) },
                            leadingIcon = {
                                Icon(
                                    imageVector = type.toIcon(),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Apply Button
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Apply Filters")
            }

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}
