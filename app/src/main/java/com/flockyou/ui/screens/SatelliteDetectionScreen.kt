package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.minTouchTarget
import com.flockyou.ui.components.onOffStateDescription
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.SensorHeaderStatus
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.sensor.SensorTab
import com.flockyou.ui.components.toColor
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlin.math.roundToLong

/**
 * Tab ids of the Satellite + GNSS sensor screen (also accepted as `initialTab`). [SATELLITE_TAB_CONNECTION] keeps
 * its id (routes pass it) and is the Overview tab drawn from docs/ui-rework/designs/Satellite.dc.html.
 */
internal const val SATELLITE_TAB_CONNECTION = "connection"
internal const val SATELLITE_TAB_LINK = "link"
internal const val SATELLITE_TAB_GNSS = "gnss"
internal const val SATELLITE_TAB_ANOMALIES = "anomalies"
internal const val SATELLITE_TAB_COVERAGE = "coverage"

private val SATELLITE_TAB_IDS = setOf(
    SATELLITE_TAB_CONNECTION, SATELLITE_TAB_LINK, SATELLITE_TAB_GNSS, SATELLITE_TAB_ANOMALIES, SATELLITE_TAB_COVERAGE
)

/**
 * Satellite + GNSS sensor screen, on the shared [SensorScreen] scaffold.
 *
 * Tabs: Overview (the design: satellite link card, GNSS fix with per-constellation C/N0 bars, what the sensor
 * watches, Technical details), Satellite link (capabilities, provider, 24 h history, every raw API field), GNSS
 * (from [gnssSensorItems]), Anomalies (every satellite anomaly) and Coverage & rules.
 *
 * Only the slices the selected tab shows are collected: both [MainViewModel.satelliteState] and
 * [MainViewModel.gnssState] on Overview, only the GNSS slice on the GNSS tab, only the satellite slice on the
 * others. [MainViewModel.sensorHealthState] is collected only inside the advanced-mode diagnostics. Derived
 * rows (anomaly rows and category counts, connection history rows, the overview model) are built on
 * Dispatchers.Default and only for the tab that shows them.
 *
 * The header switch follows the selected tab: [DetectionProtocol.GNSS] on the GNSS tab, otherwise
 * [DetectionProtocol.SATELLITE]; its label names that protocol.
 */
@Composable
fun SatelliteDetectionScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    initialTab: String = SATELLITE_TAB_CONNECTION,
    @Suppress("UNUSED_PARAMETER") onNavigate: (Route) -> Unit = {}
) {
    var selectedTab by rememberSaveable {
        mutableStateOf(if (initialTab in SATELLITE_TAB_IDS) initialTab else SATELLITE_TAB_CONNECTION)
    }
    val advanced = LocalAdvancedMode.current
    val enabledMap by viewModel.sensorEnabledState.collectAsStateWithLifecycle()

    val isGnssTab = selectedTab == SATELLITE_TAB_GNSS
    val isOverview = selectedTab == SATELLITE_TAB_CONNECTION
    val gnssUi: GnssUiState? =
        if (isGnssTab || isOverview) viewModel.gnssState.collectAsStateWithLifecycle().value else null
    val satUi: SatelliteUiState? = if (!isGnssTab) viewModel.satelliteState.collectAsStateWithLifecycle().value else null

    // The anomaly badge keeps its last known count while the GNSS tab (which does not collect the
    // satellite slice) is selected.
    var lastAnomalyCount by rememberSaveable { mutableIntStateOf(0) }
    if (satUi != null) {
        val count = satUi.anomalies.size
        SideEffect { if (lastAnomalyCount != count) lastAnomalyCount = count }
    }
    val anomalyBadge = satUi?.anomalies?.size ?: lastAnomalyCount

    // Derived lists: sorting, grouping, filtering and time formatting run on Dispatchers.Default, never in
    // composition. Each tab collects only the derivation it shows; the initial value is computed once per entry.
    val anomalyLists: SatelliteAnomalyLists? = if (selectedTab == SATELLITE_TAB_ANOMALIES) {
        val flow = remember(viewModel) {
            viewModel.satelliteState
                .map { it.anomalies }
                .distinctUntilChanged()
                .map { satelliteAnomalyLists(it) }
                .flowOn(Dispatchers.Default)
        }
        val initial = remember(viewModel) { satelliteAnomalyLists(viewModel.satelliteState.value.anomalies) }
        flow.collectAsStateWithLifecycle(initialValue = initial).value
    } else {
        null
    }

    // Advanced mode keeps every history event; simple mode the last 24 hours.
    val historyRows: List<SatelliteHistoryRow> = if (selectedTab == SATELLITE_TAB_LINK) {
        val flow = remember(viewModel, advanced) {
            viewModel.satelliteState
                .map { it.history }
                .distinctUntilChanged()
                .map { satelliteHistoryRows(it, advanced, System.currentTimeMillis()) }
                .flowOn(Dispatchers.Default)
        }
        val initial = remember(viewModel, advanced) {
            satelliteHistoryRows(viewModel.satelliteState.value.history, advanced, System.currentTimeMillis())
        }
        flow.collectAsStateWithLifecycle(initialValue = initial).value
    } else {
        emptyList()
    }

    // The overview model combines both slices; GNSS updates (~1 Hz) rebuild it off the main thread and only a
    // changed model reaches composition.
    val overviewModel: SatelliteOverviewModel? = if (isOverview) {
        val flow = remember(viewModel, advanced) {
            combine(viewModel.satelliteState, viewModel.gnssState) { sat, gnss ->
                satelliteOverviewModel(sat, gnss, advanced, System.currentTimeMillis())
            }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
        }
        val initial = remember(viewModel, advanced) {
            satelliteOverviewModel(
                viewModel.satelliteState.value,
                viewModel.gnssState.value,
                advanced,
                System.currentTimeMillis()
            )
        }
        flow.collectAsStateWithLifecycle(initialValue = initial).value
    } else {
        null
    }

    val headerStatus = when {
        isGnssTab && gnssUi != null -> sensorHeaderStatusOf(gnssUi.isScanning, gnssUi.monitorStatus)
        satUi != null -> sensorHeaderStatusOf(satUi.isScanning, satUi.satelliteStatus)
        else -> null
    }

    val tabs = remember(anomalyBadge) {
        listOf(
            SensorTab(SATELLITE_TAB_CONNECTION, "Overview", Icons.Filled.Dashboard),
            SensorTab(SATELLITE_TAB_LINK, "Satellite link", Icons.Filled.SatelliteAlt),
            SensorTab(SATELLITE_TAB_GNSS, "GNSS", Icons.Filled.GpsFixed),
            SensorTab(SATELLITE_TAB_ANOMALIES, "Anomalies", Icons.Filled.Warning, badge = anomalyBadge),
            SensorTab(SATELLITE_TAB_COVERAGE, "Coverage & rules", Icons.Filled.Map)
        )
    }

    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val hue = DetectionProtocol.SATELLITE.toColor()
    // The header switch controls the protocol of the selected tab: GNSS spoofing/jamming detection on the GNSS
    // tab (whose status pill follows the GNSS monitor), satellite/NTN detection on every other tab.
    val switchProtocol = if (isGnssTab) DetectionProtocol.GNSS else DetectionProtocol.SATELLITE
    val switchLabel = if (isGnssTab) "GNSS" else "Satellite"
    val switchEnabled = enabledMap[switchProtocol]
    val healthFlow = viewModel.sensorHealthState

    SensorScreen(
        title = "Satellite and GNSS",
        onNavigateBack = onNavigateBack,
        status = headerStatus,
        // The scaffold's own switch is labelled from the title ("Satellite and GNSS"); this screen draws its own
        // so the label names the one protocol it actually controls.
        enabled = null,
        onEnabledChange = null,
        actions = {
            if (switchEnabled != null) {
                ProtocolEnabledSwitch(
                    label = switchLabel,
                    enabled = switchEnabled,
                    onEnabledChange = { viewModel.setSensorEnabled(switchProtocol, it) }
                )
            }
        },
        hue = hue,
        tabs = tabs,
        selectedTabId = selectedTab,
        onTabSelected = { selectedTab = it }
    ) {
        when (selectedTab) {
            SATELLITE_TAB_GNSS -> if (gnssUi != null) gnssSensorItems(gnssUi, advanced)
            SATELLITE_TAB_ANOMALIES -> satelliteAnomalyItems(
                rows = anomalyLists?.rows.orEmpty(),
                summary = anomalyLists?.summary.orEmpty(),
                onClearAll = { confirmClear = true }
            )
            SATELLITE_TAB_COVERAGE -> satelliteCoverageRulesItems(advanced)
            SATELLITE_TAB_LINK -> if (satUi != null) {
                satelliteConnectionItems(
                    ui = satUi,
                    historyRows = historyRows,
                    advanced = advanced,
                    healthFlow = healthFlow
                )
            }
            else -> if (satUi != null && gnssUi != null && overviewModel != null) {
                satelliteOverviewItems(
                    sat = satUi,
                    gnss = gnssUi,
                    model = overviewModel,
                    onOpenTab = { selectedTab = it }
                )
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Clear satellite anomalies?",
            message = "This clears the satellite anomaly list and the satellite connection history. " +
                "Detections already saved are kept.",
            confirmLabel = "Clear",
            onConfirm = {
                viewModel.clearSatelliteHistory()
                confirmClear = false
            },
            onDismiss = { confirmClear = false },
            destructive = true,
            icon = Icons.Filled.DeleteSweep
        )
    }
}

/** Anomaly rows and per-category counts, derived together off the main thread. */
@Immutable
private data class SatelliteAnomalyLists(
    val rows: List<SatelliteAnomalyRow>,
    val summary: List<SatelliteCategoryCount>
)

private fun satelliteAnomalyLists(anomalies: List<SatelliteMonitor.SatelliteAnomaly>): SatelliteAnomalyLists =
    SatelliteAnomalyLists(satelliteAnomalyRows(anomalies), satelliteCategorySummary(anomalies))

/**
 * Header on/off switch naming the protocol it controls: the visible label ("Satellite" / "GNSS") and the
 * accessibility label ("Satellite detection" / "GNSS detection") both follow [label].
 */
@Composable
private fun ProtocolEnabledSwitch(label: String, enabled: Boolean, onEnabledChange: (Boolean) -> Unit) {
    val stateText = onOffStateDescription(enabled)
    // One toggleable node: TalkBack reads "Satellite detection, On, Switch" and toggles on double-tap.
    Row(
        modifier = Modifier
            .padding(start = FlockTheme.spacing.xs, end = FlockTheme.spacing.sm)
            .minTouchTarget()
            .accessibleToggleable(checked = enabled, onCheckedChange = onEnabledChange)
            .semantics { contentDescription = "$label detection" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Text(
            text = "$label $stateText",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clearAndSetSemantics { }
        )
        Switch(checked = enabled, onCheckedChange = null)
    }
}

/** Header pill: "Not scanning" while the scan is stopped, otherwise the subsystem status (incl. Paused). */
internal fun sensorHeaderStatusOf(isScanning: Boolean, status: SubsystemStatus): SensorHeaderStatus {
    if (!isScanning) return SensorHeaderStatus("Not scanning", StatusTone.INACTIVE)
    val p = status.presentation()
    return SensorHeaderStatus(p.label, p.tone, detail = p.detail)
}

/**
 * GNSS row key: constellation + svid + carrier band. One svid can be reported on L1 and L5,
 * so the carrier frequency (rounded to 1 kHz) is part of the key.
 */
internal fun gnssSatelliteKey(satellite: SatelliteInfo): String {
    val band = satellite.carrierFrequencyHz?.let { (it / 1000f).toDouble().roundToLong() } ?: 0L
    return "${satellite.constellation.name}-${satellite.svid}-$band"
}

/**
 * Pairs each item with a LazyColumn key that is unique within the list. Items whose base key
 * collides keep every occurrence (nothing is dropped): repeats get an occurrence suffix that
 * depends on the base key only, not on the list position.
 */
internal fun <T> uniqueSatelliteScreenKeys(items: List<T>, baseKey: (T) -> String): List<Pair<String, T>> {
    val seen = HashMap<String, Int>(items.size)
    return items.map { item ->
        val base = baseKey(item)
        val n = seen.getOrElse(base) { 0 } + 1
        seen[base] = n
        (if (n == 1) base else "$base#$n") to item
    }
}
