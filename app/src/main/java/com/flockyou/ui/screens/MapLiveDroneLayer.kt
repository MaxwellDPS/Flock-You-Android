package com.flockyou.ui.screens

import com.flockyou.ui.components.fitBoxSafely
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import com.flockyou.detection.remoteid.LiveDrone
import com.flockyou.detection.remoteid.LiveDrones
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.ui.components.DroneMapLayer
import com.flockyou.ui.components.liveDroneMapPoints
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import javax.inject.Inject

/**
 * Live drone mode of the map screen: every drone being received over Remote ID with its
 * position, flight track, operator position and what it is doing relative to the phone.
 *
 * Lives in its own file and view model, like the known-camera layer, so MapScreen.kt carries
 * only the lines that hook it in (marked "drone-map wiring"). The drawing itself is the
 * state-only [DroneMapLayer] (ui/components/RemoteIdLiveMapLayer.kt).
 *
 * How the data gets here: the scanning service (another process) rewrites each drone's
 * detection row with the latest snapshot every few seconds; this view model reads the recent
 * Remote ID rows when the service reports new data and at least every [RELOAD_INTERVAL_MS],
 * and re-derives ages and the stale state every second. In ephemeral mode the rows come from
 * the service's memory over the existing IPC instead. Nothing is fetched from anywhere else.
 */

private const val TICK_MS = 1_000L
private const val RELOAD_INTERVAL_MS = 5_000L
private const val FOCUS_ZOOM = 16.5

@HiltViewModel
class LiveDroneMapViewModel @Inject constructor(
    private val repository: DetectionRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val serviceConnection: ScanningServiceConnection
) : ViewModel() {

    /** Bumped when the scanning service reports that it stored something. */
    private val refreshCount = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            serviceConnection.detectionRefreshEvent.collect { refreshCount.update { it + 1 } }
        }
    }

    /** Drones heard in the last few minutes; empty when none. Runs only while the map shows it. */
    val drones: StateFlow<List<LiveDrone>> = flow {
        var rows = emptyList<Detection>()
        var loadedAt = 0L
        var loadedRefresh = -1
        while (true) {
            val now = System.currentTimeMillis()
            val refresh = refreshCount.value
            if (refresh != loadedRefresh || now - loadedAt >= RELOAD_INTERVAL_MS) {
                rows = load(now)
                loadedAt = now
                loadedRefresh = refresh
            }
            emit(LiveDrones.from(rows, now))
            delay(TICK_MS)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), emptyList())

    private suspend fun load(now: Long): List<Detection> = try {
        if (privacySettingsRepository.settings.first().ephemeralModeEnabled) {
            serviceConnection.ephemeralDetections.value
        } else {
            repository.getRemoteIdDetectionsSince(now - RemoteIdFlight.MAP_REMOVE_AFTER_MS)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        // Database locked / wiped: show nothing rather than stale drones
        android.util.Log.w("LiveDroneMap", "Could not load live drones: ${e.message}")
        emptyList()
    }
}

/** What the map screen needs to know about the live drone mode. */
@Stable
class LiveDroneMapState internal constructor(
    val drones: List<LiveDrone>,
    private val shown: Boolean,
    private val onShownChange: (Boolean) -> Unit,
    val selectedId: String?,
    /** Changes on every pick, so picking the same drone twice centres it twice. */
    internal val selectCount: Int,
    internal val onSelect: (String) -> Unit
) {
    /** Drones are being received: the control is offered. */
    val available: Boolean get() = drones.isNotEmpty()

    /** The layer is drawn (drones are being received and the user has not switched it off). */
    val layerVisible: Boolean get() = available && shown

    fun toggle() = onShownChange(!shown)
}

@Composable
fun rememberLiveDroneMapState(viewModel: LiveDroneMapViewModel = hiltViewModel()): LiveDroneMapState {
    val drones by viewModel.drones.collectAsStateWithLifecycle()
    // On by default: the mode appears by itself when a drone is heard
    var shown by rememberSaveable { mutableStateOf(true) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectCount by remember { mutableStateOf(0) }
    return LiveDroneMapState(drones, shown, { shown = it }, selectedId, selectCount) {
        selectedId = it
        selectCount++
    }
}

/**
 * "Live drones" pill of the floating map bar (Map.dc.html): shown only while drones are being received. Pressed
 * (tertiary container) while the layer is drawn; the number is how many drones are heard, with a warning glyph
 * when one flies a pattern near you.
 */
@Composable
fun LiveDronePill(state: LiveDroneMapState, modifier: Modifier = Modifier) {
    if (!state.available) return
    val count = state.drones.size
    val alerting = state.drones.any { it.flightPattern != null }
    val on = state.layerVisible
    Surface(
        checked = on,
        onCheckedChange = { state.toggle() },
        modifier = modifier
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics {
                contentDescription = "Live drones, $count being received" +
                    if (alerting) ", flight pattern alert" else ""
                stateDescription = if (on) "Shown" else "Hidden"
            },
        shape = FlockTheme.shapes.full,
        color = if (on) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (on) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
        shadowElevation = FlockTheme.elevation.level2
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .padding(horizontal = FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (alerting) Icons.Default.Warning else Icons.Default.Flight,
                contentDescription = null,
                tint = if (alerting) FlockTheme.colors.threat(ThreatLevel.HIGH).accent else LocalContentColor.current,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
            Text(text = "Live drones · $count", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * Draws the live layer on [mapView] and moves the map: once to take in all drones when the
 * mode comes on, and to a drone when it is picked in [LiveDronePanel] or tapped.
 */
@Composable
fun LiveDroneMapSection(mapView: MapView?, state: LiveDroneMapState) {
    DroneMapLayer(
        mapView = mapView,
        drones = state.drones,
        onDroneClick = { state.onSelect(it.detectionId) },
        visible = state.layerVisible
    )

    // Bring everything into view when the mode comes on (not on every position update)
    LaunchedEffect(mapView, state.layerVisible) {
        val map = mapView ?: return@LaunchedEffect
        if (!state.layerVisible) return@LaunchedEffect
        val points = liveDroneMapPoints(state.drones)
        if (points.isNotEmpty()) map.post { fitTo(map, points) }
    }

    // A picked drone is centred once per pick
    LaunchedEffect(mapView, state.selectedId, state.selectCount) {
        val map = mapView ?: return@LaunchedEffect
        if (state.selectCount == 0) return@LaunchedEffect
        val drone = state.drones.firstOrNull { it.detectionId == state.selectedId } ?: return@LaunchedEffect
        if (drone.hasPosition) {
            map.controller.animateTo(
                GeoPoint(drone.latitude!!, drone.longitude!!),
                maxOf(map.zoomLevelDouble, FOCUS_ZOOM),
                400L
            )
        }
    }
}

private fun fitTo(map: MapView, points: List<GeoPoint>) {
    if (map.width <= 0 || map.height <= 0) return
    if (points.size == 1) {
        map.controller.animateTo(points.first(), FOCUS_ZOOM, 400L)
        return
    }
    val box = BoundingBox.fromGeoPoints(points)
    if (box.latitudeSpan < 1e-5 && box.longitudeSpanWithDateLine < 1e-5) {
        map.controller.animateTo(points.first(), FOCUS_ZOOM, 400L)
    } else {
        // Room around the edge for the labels
        map.fitBoxSafely(box.increaseByScale(1.6f), animated = true)
    }
}

/**
 * List of the drones on the live layer, readable without touching the map (and by screen
 * readers, which cannot see the map canvas). Tapping a row centres the map on that drone.
 * Renders nothing while the layer is off.
 */
@Composable
fun LiveDronePanel(state: LiveDroneMapState, modifier: Modifier = Modifier) {
    if (!state.layerVisible) return
    var expanded by rememberSaveable { mutableStateOf(true) }
    val alerting = state.drones.count { it.flightPattern != null }
    Card(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse" else "Expand") { expanded = !expanded }
                    .expandableSemantics(expanded)
                    .padding(horizontal = FlockTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Flight,
                    contentDescription = null,
                    tint = FlockTheme.colors.mapRemoteIdDrone,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Text(
                    text = "Live drones (${state.drones.size})" +
                        if (alerting > 0) " · $alerting flying a pattern near you" else "",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    state.drones.forEach { drone ->
                        LiveDroneRow(
                            drone = drone,
                            selected = drone.detectionId == state.selectedId,
                            onClick = { state.onSelect(drone.detectionId) }
                        )
                    }
                    Text(
                        text = "Positions are what each drone broadcasts about itself: not authenticated, " +
                            "and a drone without Remote ID is not shown.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm)
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveDroneRow(drone: LiveDrone, selected: Boolean, onClick: () -> Unit) {
    val dimmed = if (drone.stale) FlockTheme.opacity.disabled else 1f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(role = Role.Button, onClickLabel = "Centre map on this drone", onClick = onClick)
            .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.xs)
            .semantics(mergeDescendants = true) { contentDescription = drone.accessibilityText },
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = drone.title + if (drone.stale) " (stale)" else "",
            style = FlockTheme.typography.dataMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = dimmed)
        )
        if (drone.statusLine.isNotEmpty()) {
            Text(
                text = drone.statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = dimmed)
            )
        }
        drone.flightSummary?.let { summary ->
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (drone.flightPattern != null) FontWeight.SemiBold else FontWeight.Normal,
                color = if (drone.flightPattern != null) FlockTheme.colors.threat(ThreatLevel.HIGH).text
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
