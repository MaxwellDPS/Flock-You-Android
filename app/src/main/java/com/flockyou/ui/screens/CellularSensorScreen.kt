package com.flockyou.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.sensor.SensorAlertBanner
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.SensorExplainerCard
import com.flockyou.ui.components.sensor.SensorHeaderStatus
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.SensorHourBucket
import com.flockyou.ui.components.sensor.SensorLinkRow
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.navigation.Route

// The Cellular sensor screen (Phase 3), per Sensor.dc.html, on the shared SensorScreen scaffold. Cards live in
// CellularSensorSections.kt; the advanced Technical details in CellularSensorTechnical.kt.

/** Anomalies shown in simple mode before "Show all". Advanced mode shows every anomaly. */
private const val SIMPLE_ANOMALY_ROWS = 10

/** Newest towers listed on the screen in simple mode; advanced mode lists every seen tower. */
private const val RECENT_TOWER_ROWS = 5

/**
 * Cellular monitoring, opened from the Home Cellular tile. Collects the cellular slice and the sensor switches only
 * (the 1 Hz health slice is collected inside the advanced Technical details).
 *
 * @param onNavigate opens Cell info, the tower timeline, a tower, a detection or the Satellite screen.
 */
@Composable
fun CellularSensorScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit = {}
) {
    val cellular by viewModel.cellularState.collectAsStateWithLifecycle()
    val enabledMap by viewModel.sensorEnabledState.collectAsStateWithLifecycle()
    val enabled = enabledMap[DetectionProtocol.CELLULAR] ?: true
    val advanced = LocalAdvancedMode.current

    val presentation = remember(cellular.cellularStatus) { cellular.cellularStatus.presentation() }
    val headerStatus = remember(presentation) { SensorHeaderStatus(presentation.label, presentation.tone, detail = presentation.detail) }
    val onEnabledChange = remember<(Boolean) -> Unit>(viewModel) {
        { on -> viewModel.setSensorEnabled(DetectionProtocol.CELLULAR, on) }
    }
    val onStartScanning = remember<() -> Unit>(viewModel) { { viewModel.toggleScanning() } }
    val onOpenCellInfo = remember<() -> Unit>(onNavigate) { { onNavigate(Route.CellInfo) } }
    val onOpenTimeline = remember<() -> Unit>(onNavigate) { { onNavigate(Route.CellTimeline) } }
    val onOpenSatellite = remember<() -> Unit>(onNavigate) { { onNavigate(Route.SatelliteDetection) } }

    var showAllAnomalies by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    // Derived lists: recomputed only when their input changes, never per recomposition. Duplicate ids get a #n key
    // suffix instead of being dropped.
    val anomalies = cellular.anomalies
    val sortedAnomalies = remember(anomalies) {
        withUniqueKeys(anomalies.sortedByDescending { it.timestamp }) { "cell-anomaly-${it.id}" }
    }
    val showEveryAnomaly = advanced || showAllAnomalies
    val visibleAnomalies = remember(sortedAnomalies, showEveryAnomaly) {
        if (showEveryAnomaly) sortedAnomalies else sortedAnomalies.take(SIMPLE_ANOMALY_ROWS)
    }
    val towers = cellular.seenCellTowers
    // Advanced mode lists every SeenCellTower (the timeline only names towers that have events); simple mode the newest.
    val recentTowers = remember(towers, advanced) {
        withUniqueKeys(if (advanced) towers else towers.take(RECENT_TOWER_ROWS)) { "tower-${cellTowerRowKey(it)}" }
    }
    val towerCounts = remember(towers) { towers24hCounts(towers, System.currentTimeMillis()) }
    val generation = cellular.cellStatus?.networkGeneration
    val previousGeneration = remember(cellular.cellularEvents, generation) {
        previousGenerationNote(cellular.cellularEvents, generation, System.currentTimeMillis())
    }
    val newestAnomaly = sortedAnomalies.firstOrNull()?.item

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear cell history?") },
            text = { Text("Removes the seen towers, cellular events and anomalies kept on this device.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clearCellularHistory()
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }

    SensorScreen(
        title = "Cellular",
        onNavigateBack = onNavigateBack,
        status = headerStatus,
        enabled = enabled,
        onEnabledChange = onEnabledChange,
        hue = DetectionProtocol.CELLULAR.toColor()
    ) {
        if (cellular.detectionsOpenCount > 0) {
            sensorSection(key = "alert", contentType = "alert") {
                val level = cellularBannerLevel(newestAnomaly)
                val openId = cellular.latestOpenDetectionId
                SensorAlertBanner(
                    level = level,
                    title = "${level.name} · ${cellular.detectionsOpenCount} open",
                    body = cellularBannerBody(newestAnomaly, generation),
                    actionLabel = if (openId != null) "Open detection" else null,
                    onAction = openId?.let { id -> { onNavigate(Route.DetectionDetail(id)) } }
                )
            }
        }

        if (cellularStatusNeedsCard(cellular.cellularStatus, cellular.isScanning)) {
            sensorSection(key = "status", contentType = "status") {
                CellularSensorStatusCard(
                    status = cellular.cellularStatus,
                    isScanning = cellular.isScanning,
                    onStartScanning = onStartScanning
                )
            }
        }

        sensorSection(key = "hero", contentType = "hero") {
            CellularHeroCard(
                cellStatus = cellular.cellStatus,
                previousGenerationNote = previousGeneration,
                onClick = onOpenCellInfo
            )
        }
        sensorSection(key = "cell-info-link", contentType = "link") {
            SensorLinkRow(
                icon = Icons.Default.CellTower,
                title = "Cell info",
                subtitle = "Serving and neighbour cells, radio details",
                onClick = onOpenCellInfo,
                modifier = Modifier.clickActionLabel(label = "Open cell info", onClick = onOpenCellInfo)
            )
        }

        if (cellular.history24h.isNotEmpty()) {
            sensorSection(key = "history", contentType = "history") {
                CellularHistoryStrip(
                    buckets = cellular.history24h,
                    towersSeen = towerCounts.first,
                    towersNew = towerCounts.second,
                    onSeeAll = onOpenTimeline
                )
            }
        }
        sensorSection(key = "timeline-link", contentType = "link") {
            SensorLinkRow(
                icon = Icons.Default.Timeline,
                title = "Tower timeline and map",
                subtitle = "${cellular.cellularEvents.size} events",
                trailing = "${towers.size}",
                onClick = onOpenTimeline,
                modifier = Modifier.clickActionLabel(label = "Open tower timeline", onClick = onOpenTimeline)
            )
        }

        sensorSectionHeader(key = "anomalies-header", title = "Anomalies (${anomalies.size})")
        if (anomalies.isEmpty()) {
            sensorSection(key = "anomalies-empty", contentType = "empty") {
                SensorEmptyState(
                    icon = Icons.Default.CheckCircle,
                    title = "No anomalies",
                    body = "Nothing unusual about the cells your phone has used."
                )
            }
        } else {
            items(items = visibleAnomalies, key = { it.key }, contentType = { "cell-anomaly" }) { row ->
                CellularAnomalyRow(row.item)
            }
            if (!advanced && sortedAnomalies.size > SIMPLE_ANOMALY_ROWS) {
                sensorSection(key = "anomalies-toggle", contentType = "show-all") {
                    TextButton(onClick = { showAllAnomalies = !showAllAnomalies }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (showAllAnomalies) "Show newest $SIMPLE_ANOMALY_ROWS" else "Show all ${sortedAnomalies.size}")
                    }
                }
            }
        }

        if (towers.isNotEmpty()) {
            sensorSectionHeader(
                key = "towers-header",
                title = if (advanced) "Seen towers (${towers.size})" else "Recent towers (${towers.size})",
                action = "See all" to onOpenTimeline
            )
            items(items = recentTowers, key = { it.key }, contentType = { "cell-tower" }) { row ->
                val tower = row.item
                val cellId = tower.cellId
                val onOpenTower = remember(cellId, onNavigate) {
                    { if (Route.isValidCellId(cellId)) onNavigate(Route.CellTower(cellId)) }
                }
                CellTowerRow(tower = tower, onClick = onOpenTower)
            }
            sensorSection(key = "towers-clear", contentType = "action") {
                TextButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear cell history")
                }
            }
        }

        sensorSection(key = "satellite-link", contentType = "link") {
            SensorLinkRow(
                icon = Icons.Default.SatelliteAlt,
                title = "Satellite",
                subtitle = if (cellular.satelliteConnected) "Connected to a satellite (NTN) network now" else "Not on a satellite link",
                trailing = if (cellular.satelliteConnected) "Connected" else null,
                onClick = onOpenSatellite,
                modifier = Modifier.clickActionLabel(label = "Open satellite screen", onClick = onOpenSatellite)
            )
        }

        sensorSection(key = "explainer", contentType = "explainer") {
            SensorExplainerCard(
                title = "About IMSI catcher detection",
                body = "Fake cell towers (cell-site simulators such as StingRay or Hailstorm) often push phones down " +
                    "to 2G, where calls and texts are easier to intercept. Flock You flags:",
                bullets = listOf(
                    Icons.Default.LockOpen to "Encryption downgrades (4G/5G to 2G)",
                    Icons.Default.Warning to "Suspicious network identifiers",
                    Icons.Default.CellTower to "Unexpected cell tower changes, also while you are not moving",
                    Icons.Default.SignalCellularAlt to "Signal anomalies"
                )
            )
        }

        if (advanced) {
            sensorSection(key = "technical", contentType = "technical") {
                CellularTechnicalDetails(cellular = cellular, viewModel = viewModel)
            }
        }
    }
}

/** "Last 24 hours" strip coloured by the lowest generation of each hour. */
@Composable
private fun CellularHistoryStrip(
    buckets: List<SensorHourBucket>,
    towersSeen: Int,
    towersNew: Int,
    onSeeAll: () -> Unit
) {
    val legend: List<Pair<String, Color>> = listOf(
        "5G" to cellGenerationColor("5G"),
        "4G" to cellGenerationColor("4G"),
        "3G" to cellGenerationColor("3G"),
        "2G" to cellGenerationColor("2G")
    )
    SensorHistoryStrip(
        buckets = buckets,
        legend = legend,
        summary = "$towersSeen ${if (towersSeen == 1) "tower" else "towers"} · $towersNew new",
        colorFor = { bucket -> cellGenerationColor(bucket.label) },
        onSeeAll = onSeeAll,
        seeAllLabel = "See all towers"
    )
}

/** Banner text: the newest anomaly and when, and the generation the phone is on now. Pure. */
internal fun cellularBannerBody(newest: CellularMonitor.CellularAnomaly?, generation: String?): String {
    val what = newest?.let {
        "${it.type.displayName} ${sensorRelativeTime(it.timestamp, System.currentTimeMillis()).let { t -> if (t == "Just now") "just now" else t }}."
    } ?: "A cellular detection needs your attention."
    val now = if (generation.isNullOrBlank()) "" else " Your phone is on $generation now."
    return what + now
}

/** Stable identity of a tower row: does not change when its signal or counters update. */
private fun cellTowerRowKey(tower: CellularMonitor.SeenCellTower): String =
    "${tower.mcc}-${tower.mnc}-${tower.lac}-${tower.tac}-${tower.cellId}-${tower.networkType}"
