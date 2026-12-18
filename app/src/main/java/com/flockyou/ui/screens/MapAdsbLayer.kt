package com.flockyou.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.adsb.live.AdsbLiveList
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.adsb.source.AdsbSources
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.AdsbSettings
import com.flockyou.data.AdsbSettingsRepository
import com.flockyou.detection.remoteid.GroundPosition
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.ui.components.AdsbLiveMapLayer
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import javax.inject.Inject

/**
 * Live aircraft mode of the map screen (design-system card "aircraft on the map"): what the
 * aircraft receiver hears, drawn by [AdsbLiveMapLayer], with the title chip and the "Aircraft
 * heard" sheet. Lives in its own file and view model, like the live drone layer, so
 * MapScreen.kt carries only the lines that hook it in (marked "aircraft-map wiring").
 *
 * How the data gets here: the scanning service sends a snapshot once a second over the
 * existing IPC ([ScanningServiceConnection.adsbLive]). Aircraft are not detection rows and
 * nothing is read from the database. The phone's position is read here only to apply the
 * range limit and to say "14 km NE"; it is never sent anywhere or stored with an aircraft.
 */

private const val ADSB_TICK_MS = 1_000L
private const val ADSB_USER_POSITION_REFRESH_MS = 5_000L
private const val ADSB_USER_POSITION_MAX_AGE_MS = 5 * 60_000L
private const val ADSB_FOCUS_ZOOM = 11.0

/** Whether the aircraft pages exist at all in this build and configuration. */
internal fun adsbFeatureVisible(settings: AdsbSettings): Boolean =
    OemFeatureFlags.ADSB_ENABLED && (AdsbSources.USB_DRIVER_AVAILABLE || settings.demoTraffic)

/** Subtitle of the Settings hub row; null hides the row. Pure. */
internal fun adsbHubSummary(settings: AdsbSettings, live: AdsbLiveSnapshot): String? = when {
    !adsbFeatureVisible(settings) -> null
    !settings.enabled -> "Off"
    live.state == AdsbReceiverState.OFF -> "On · waiting for scanning"
    else -> live.summary()
}

/** Everything the aircraft screens show, re-derived every second so ages keep counting. */
data class AdsbUi(
    val settings: AdsbSettings = AdsbSettings(),
    /** The service's snapshot with every age moved on to now and expired aircraft removed. */
    val snapshot: AdsbLiveSnapshot = AdsbLiveSnapshot(),
    /** [snapshot]'s aircraft after the optional range limit, in list order. */
    val shown: List<LiveAircraft> = emptyList(),
    val user: GroundPosition? = null,
    val nowMs: Long = 0L,
) {
    val featureVisible: Boolean get() = adsbFeatureVisible(settings)
    /** The receiver is switched on (whatever its state). */
    val on: Boolean get() = featureVisible && settings.enabled
    val layerOn: Boolean get() = on && settings.showOnMap
    val onMap: List<LiveAircraft> get() = shown.filter { it.hasPosition }
    /** Aircraft the range limit hides. */
    val outOfRange: Int get() = snapshot.aircraft.size - shown.size

    companion object {
        /** Pure: moves the ages of [snapshot] on to [nowMs] and applies the range limit. */
        fun of(settings: AdsbSettings, snapshot: AdsbLiveSnapshot, user: GroundPosition?, nowMs: Long): AdsbUi {
            val extra = if (snapshot.atWallMs > 0) ((nowMs - snapshot.atWallMs) / 1000).coerceIn(0, 3600) else 0
            val aged = snapshot.aircraft.mapNotNull { a ->
                val heard = a.heardAgeS + extra
                if (heard >= LiveAircraft.EXPIRY_S) null
                else a.copy(heardAgeS = heard, positionAgeS = a.positionAgeS?.let { it + extra })
            }
            val current = snapshot.copy(
                aircraft = aged,
                lastMessageAgeS = snapshot.lastMessageAgeS?.let { it + extra },
            )
            val shown = AdsbLiveList.ordered(
                AdsbLiveList.withinRange(aged, settings.rangeKm, user?.latitude, user?.longitude)
            )
            return AdsbUi(settings, current, shown, user, nowMs)
        }
    }
}

@HiltViewModel
class AdsbViewModel @Inject constructor(
    private val serviceConnection: ScanningServiceConnection,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    private val repository = AdsbSettingsRepository(appContext)

    private val tick = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(ADSB_TICK_MS)
        }
    }

    /** The phone's last known fix; nothing is requested from the location hardware here. */
    private val user = flow {
        while (true) {
            emit(lastKnownPosition())
            delay(ADSB_USER_POSITION_REFRESH_MS)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    val ui: StateFlow<AdsbUi> = combine(repository.settings, serviceConnection.adsbLive, user, tick) { s, live, u, now ->
        AdsbUi.of(s, live, u, now)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), AdsbUi())

    fun setEnabled(enabled: Boolean) = edit { setEnabled(enabled) }
    fun setGainStep(step: Int) = edit { setGainStep(step) }
    fun setShowOnMap(show: Boolean) = edit { setShowOnMap(show) }
    fun setRangeLimitEnabled(enabled: Boolean) = edit { setRangeLimitEnabled(enabled) }
    fun setRangeLimitKm(km: Int) = edit { setRangeLimitKm(km) }
    fun setDemoTraffic(demo: Boolean) = edit { setDemoTraffic(demo) }
    /** "Try again" on the status card: the service starts the receiver afresh. */
    fun retry() = edit { requestRestart() }
    /** "Allow USB access": the scanning service, which opens the stick, asks Android for it. */
    fun allowUsb() = serviceConnection.requestAdsbUsbPermission()

    private fun edit(block: suspend AdsbSettingsRepository.() -> Unit) {
        viewModelScope.launch { repository.block() }
    }

    private fun lastKnownPosition(): GroundPosition? {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return null
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val now = System.currentTimeMillis()
        val providers = try { manager.getProviders(true) } catch (e: Exception) { emptyList<String>() }
        return providers.mapNotNull { provider ->
            try { manager.getLastKnownLocation(provider) } catch (e: Exception) { null }
        }
            .filter { now - it.time in 0..ADSB_USER_POSITION_MAX_AGE_MS }
            .maxByOrNull { it.time }
            ?.let { GroundPosition(it.latitude, it.longitude) }
    }
}

/** What the map screen needs to know about the aircraft layer. */
@Stable
class AdsbMapState internal constructor(
    val ui: AdsbUi,
    val selectedIcao: String?,
    internal val selectCount: Int,
    internal val onSelect: (String?) -> Unit,
) {
    val layerVisible: Boolean get() = ui.layerOn
    val selected: LiveAircraft? get() = ui.snapshot.aircraft.firstOrNull { it.icaoHex == selectedIcao }
    fun select(icaoHex: String?) = onSelect(icaoHex)
}

@Composable
fun rememberAdsbMapState(viewModel: AdsbViewModel = hiltViewModel()): AdsbMapState {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var selectCount by remember { mutableStateOf(0) }
    return AdsbMapState(ui, selected, selectCount) {
        selected = it
        if (it != null) selectCount++
    }
}

/** Tone and words of the receiver state, the same on the map chip, the hub row and the status card. */
internal fun adsbStateTone(state: AdsbReceiverState): StatusTone = when (state) {
    AdsbReceiverState.OFF -> StatusTone.INACTIVE
    AdsbReceiverState.NO_RECEIVER, AdsbReceiverState.PERMISSION_NEEDED -> StatusTone.WARNING
    AdsbReceiverState.RECEIVING -> StatusTone.ACTIVE
    AdsbReceiverState.ERROR -> StatusTone.ERROR
}

/** "5 aircraft" while receiving, otherwise the receiver state; "Demo" is said when it is demo traffic. */
internal fun adsbChipLabel(ui: AdsbUi): String = when {
    ui.snapshot.receiving -> (if (ui.snapshot.isDemo) "Demo · " else "") + AdsbText.count(ui.onMap.size, "aircraft")
    ui.snapshot.state == AdsbReceiverState.OFF -> "Starting"
    else -> ui.snapshot.state.label
}

/**
 * The aircraft chip of the floating map bar: the count on the map, or the receiver state when
 * it is on but not receiving. Opens the "Aircraft heard" sheet. Absent while the layer is off.
 */
@Composable
fun AdsbMapPill(state: AdsbMapState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (!state.layerVisible) return
    val label = adsbChipLabel(state.ui)
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics { contentDescription = "Aircraft receiver: $label. Open the list of aircraft heard." },
        shape = FlockTheme.shapes.full,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = FlockTheme.elevation.level2
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .padding(horizontal = FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusChip(label = label, tone = adsbStateTone(state.ui.snapshot.state), icon = Icons.Default.Flight)
        }
    }
}

/** Draws the aircraft layer on [mapView] and centres a picked aircraft once per pick. */
@Composable
fun AdsbMapSection(mapView: MapView?, state: AdsbMapState, onAircraftClick: (LiveAircraft) -> Unit) {
    AdsbLiveMapLayer(
        mapView = mapView,
        aircraft = state.ui.onMap,
        selectedIcao = state.selectedIcao,
        onAircraftClick = onAircraftClick,
        visible = state.layerVisible
    )
    LaunchedEffect(mapView, state.selectedIcao, state.selectCount) {
        val map = mapView ?: return@LaunchedEffect
        if (state.selectCount == 0) return@LaunchedEffect
        val aircraft = state.selected ?: return@LaunchedEffect
        if (aircraft.hasPosition) {
            map.controller.animateTo(
                GeoPoint(aircraft.latitude!!, aircraft.longitude!!), maxOf(map.zoomLevelDouble, ADSB_FOCUS_ZOOM), 400L
            )
        }
    }
}

/**
 * The "Aircraft heard" sheet: counts, the coverage note (always visible, not behind a tap),
 * the key, then every aircraft heard, readable without the map. A row opens the aircraft.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdsbListSheetContent(state: AdsbMapState, onOpen: (LiveAircraft) -> Unit) {
    val ui = state.ui
    val snapshot = ui.snapshot
    val spacing = FlockTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.lg)
            .padding(bottom = spacing.lg),
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        Column {
            Text(
                text = when {
                    !snapshot.receiving -> snapshot.state.label
                    snapshot.heard == 0 -> "No aircraft heard yet"
                    else -> "${AdsbText.count(ui.onMap.size, "aircraft")} on the map"
                },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = when {
                    !snapshot.receiving -> adsbStateHelp(snapshot.state)
                    snapshot.heard == 0 -> snapshot.receivingSinceWallMs?.let {
                        "Receiving for ${AdsbText.duration((ui.nowMs - it) / 1000)}"
                    } ?: "Receiving"
                    else -> "${snapshot.heard} heard · ${snapshot.noPosition} sent no position" +
                        if (ui.outOfRange > 0) " · ${ui.outOfRange} beyond your range limit" else ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (snapshot.isDemo) AdsbNote(AdsbText.DEMO_NOTE, emphasised = true)
        AdsbNote(AdsbText.COVERAGE, emphasised = snapshot.heard == 0)
        if (snapshot.receiving && snapshot.heard == 0) {
            Text(AdsbText.COVERAGE_MORE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (ui.shown.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
                verticalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                AdsbKeyEntry("In the air", FlockTheme.colors.mapAdsbAircraft, 1f)
                AdsbKeyEntry("On the ground", FlockTheme.colors.mapAdsbGround, 1f)
                AdsbKeyEntry("Position over 30 s old", FlockTheme.colors.mapAdsbAircraft, 0.5f)
            }
            // The symbol says what the aircraft says it is; the plain one when it sent no type
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
                verticalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                com.flockyou.adsb.live.AircraftShape.values().forEach { shape ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                        com.flockyou.ui.components.AircraftGlyph(shape, FlockTheme.colors.mapAdsbAircraft, Modifier.size(FlockTheme.sizes.iconSm))
                        Text(shape.label, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Text(
                text = "Aircraft heard (${ui.shown.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() }
            )
            Column {
                ui.shown.forEachIndexed { index, aircraft ->
                    if (index > 0) HorizontalDivider()
                    AdsbRow(aircraft, selected = aircraft.icaoHex == state.selectedIcao) { onOpen(aircraft) }
                }
            }
        }
        if (snapshot.heldBack > 0) {
            Text(
                text = "${snapshot.heldBack} more ${if (snapshot.heldBack == 1) "was" else "were"} heard only once or twice. " +
                    "They are not shown until heard again, because a single message can be a decoding error.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun adsbStateHelp(state: AdsbReceiverState): String = when (state) {
    AdsbReceiverState.OFF -> "The aircraft receiver is switched off. Nothing is read from USB."
    AdsbReceiverState.NO_RECEIVER -> "Plug an RTL-SDR stick into the USB-C port. Receiving starts by itself."
    AdsbReceiverState.PERMISSION_NEEDED ->
        "Android asks before an app may use a USB device. Flock You only reads from the stick."
    AdsbReceiverState.RECEIVING -> "Receiving"
    AdsbReceiverState.ERROR -> "The stick stopped answering. Unplug it, plug it in again, then try again."
}

@Composable
internal fun AdsbNote(text: String, emphasised: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = if (emphasised) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            color = if (emphasised) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AdsbKeyEntry(label: String, color: androidx.compose.ui.graphics.Color, alpha: Float) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
        Icon(
            imageVector = Icons.Default.Flight,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(FlockTheme.sizes.iconSm).alpha(alpha)
        )
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun AdsbRow(aircraft: LiveAircraft, selected: Boolean, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(role = Role.Button, onClickLabel = "Show this aircraft", onClick = onClick)
            .padding(vertical = FlockTheme.spacing.sm)
            .semantics(mergeDescendants = true) {
                contentDescription = AdsbText.spoken(aircraft) +
                    (aircraft.flaggedLevel?.let { ", detection, ${it.name.lowercase()}: ${aircraft.detectionHeadline ?: "flagged"}" } ?: "") +
                    ", last heard ${AdsbText.ago(aircraft.heardAgeS)}" +
                    if (selected) ", selected on the map" else ""
            },
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The same symbol as on the map: helicopter, small plane, airliner, or the plain one
        com.flockyou.ui.components.AircraftGlyph(
            shape = com.flockyou.adsb.live.AircraftShape.of(aircraft.category, aircraft.leAircraftType),
            color = when {
                !aircraft.hasPosition -> muted
                aircraft.onGround == true -> FlockTheme.colors.mapAdsbGround
                else -> FlockTheme.colors.mapAdsbAircraft
            },
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = aircraft.title,
                style = FlockTheme.typography.dataMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
            Text(AdsbText.rowDetail(aircraft), style = FlockTheme.typography.dataSmall, color = muted)
            aircraft.detectionHeadline?.takeIf { aircraft.flaggedLevel != null }?.let {
                Text(it, style = MaterialTheme.typography.labelSmall)
            }
            when {
                !aircraft.hasPosition ->
                    Text(AdsbText.NO_POSITION_ROW, style = MaterialTheme.typography.labelSmall, color = muted)
                aircraft.positionStale() -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.History, contentDescription = null, tint = FlockTheme.colors.statusWarning,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Text(
                        text = " " + AdsbText.positionAgeLine(aircraft.positionAgeS ?: 0),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                selected -> Text("Selected on the map", style = MaterialTheme.typography.labelSmall)
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            aircraft.flaggedLevel?.let { com.flockyou.ui.components.ThreatBadge(it, compact = true) }
            Text(AdsbText.ago(aircraft.heardAgeS), style = FlockTheme.typography.dataSmall, color = muted)
        }
    }
}
