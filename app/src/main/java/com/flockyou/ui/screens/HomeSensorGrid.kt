package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.ScanStatus
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SensorTile
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.toColor
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import androidx.compose.material3.MaterialTheme

/** Which theme colour a Home sensor tile uses; resolved to a FlockTheme token in composition. */
enum class HomeTileHue { CELLULAR, BLUETOOTH_LE, WIFI, SATELLITE, GNSS, AUDIO, RF, SERVICE }

/**
 * One tile of the Home "Sensors" grid, fully derived from [HomeUiState] by [homeSensorTiles].
 *
 * The state line colour comes from [threatLevel] when set, otherwise from [tone].
 * [advancedDetail] is drawn only in advanced mode (SensorTile reads LocalAdvancedMode).
 */
@Immutable
data class HomeTileSpec(
    val key: String,
    val name: String,
    val hueToken: HomeTileHue,
    val stateText: String,
    val tone: StatusTone? = null,
    val threatLevel: ThreatLevel? = null,
    val advancedDetail: String? = null,
    val route: Route
)

/**
 * The Home sensor tiles in design order (Cellular, Bluetooth LE, Wi-Fi, Satellite, GNSS,
 * Ultrasonic, RF, Service health). Tiles of features this build compiles out are left out
 * entirely, as are tiles whose destination is not registered ([routeEnabled] false).
 *
 * State text rules for the SubsystemStatus-driven tiles: the worst needs-attention level wins
 * ("1 HIGH"), then the anomaly count, then the subsystem status presentation (so "Paused ·
 * device idle" is never dropped), then the clear text. When a threat or anomaly is shown and
 * the subsystem is not running normally, the status is appended ("1 HIGH · Paused · ...").
 */
internal fun homeSensorTiles(
    state: HomeUiState,
    advanced: Boolean,
    features: HomeSensorFeatures = HomeSensorFeatures.fromBuild(),
    routeEnabled: (Route) -> Boolean = { it.isEnabled() }
): List<HomeTileSpec> {
    val tiles = ArrayList<HomeTileSpec>(8)
    val shannon = state.shannonDiagStatus.presentation().oneLine()

    // Cellular
    run {
        val s = resolveTileState(
            worst = state.worstByProtocol[DetectionProtocol.CELLULAR],
            status = state.cellularStatus,
            anomalyCount = state.cellularAnomalyCount,
            anomalySingular = "anomaly",
            anomalyPlural = "anomalies",
            clearText = "Clear"
        )
        tiles += HomeTileSpec(
            key = "cellular",
            name = "Cellular",
            hueToken = HomeTileHue.CELLULAR,
            stateText = s.text,
            tone = s.tone,
            threatLevel = s.level,
            advancedDetail = "status ${state.cellularStatus.presentation().oneLine()} · " +
                "anomalies ${state.cellularAnomalyCount} · Shannon diag $shannon",
            route = Route.Cellular
        )
    }

    // Bluetooth LE
    run {
        val s = resolveTileState(
            worst = state.worstByProtocol[DetectionProtocol.BLUETOOTH_LE],
            status = state.bleStatus,
            anomalyCount = 0,
            anomalySingular = "anomaly",
            anomalyPlural = "anomalies",
            clearText = "Clear · ${homePlural(state.bleDeviceCount, "device", "devices")}"
        )
        tiles += HomeTileSpec(
            key = "ble",
            name = "Bluetooth LE",
            hueToken = HomeTileHue.BLUETOOTH_LE,
            stateText = s.text,
            tone = s.tone,
            threatLevel = s.level,
            advancedDetail = "status ${state.bleStatus.presentation().oneLine()} · " +
                "devices ${state.bleDeviceCount}",
            route = Route.Bluetooth
        )
    }

    // Wi-Fi
    run {
        val s = resolveTileState(
            worst = state.worstByProtocol[DetectionProtocol.WIFI],
            status = state.wifiStatus,
            anomalyCount = state.rogueWifiAnomalyCount,
            anomalySingular = "anomaly",
            anomalyPlural = "anomalies",
            clearText = "Clear · ${homePlural(state.wifiNetworkCount, "network", "networks")}"
        )
        tiles += HomeTileSpec(
            key = "wifi",
            name = "Wi-Fi",
            hueToken = HomeTileHue.WIFI,
            stateText = s.text,
            tone = s.tone,
            threatLevel = s.level,
            advancedDetail = "status ${state.wifiStatus.presentation().oneLine()} · " +
                "networks ${state.wifiNetworkCount} · anomalies ${state.rogueWifiAnomalyCount}",
            route = Route.WifiSecurity
        )
    }

    // Satellite
    run {
        val clear = if (state.satelliteConnected) {
            "Connected" + (state.satelliteProvider?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        } else {
            "Clear"
        }
        val s = resolveTileState(
            worst = state.worstByProtocol[DetectionProtocol.SATELLITE],
            status = state.satelliteStatus,
            anomalyCount = state.satelliteAnomalyCount,
            anomalySingular = "anomaly",
            anomalyPlural = "anomalies",
            clearText = clear
        )
        tiles += HomeTileSpec(
            key = "satellite",
            name = "Satellite",
            hueToken = HomeTileHue.SATELLITE,
            stateText = s.text,
            tone = s.tone,
            threatLevel = s.level,
            advancedDetail = "status ${state.satelliteStatus.presentation().oneLine()} · " +
                "anomalies ${state.satelliteAnomalyCount} · connected ${state.satelliteConnected} · " +
                "provider ${state.satelliteProvider ?: "-"}",
            route = Route.SatelliteDetection
        )
    }

    // GNSS (location status)
    run {
        val s = resolveTileState(
            worst = state.worstByProtocol[DetectionProtocol.GNSS],
            status = state.locationStatus,
            anomalyCount = state.gnssAnomalyCount,
            anomalySingular = "anomaly",
            anomalyPlural = "anomalies",
            clearText = "Clear"
        )
        tiles += HomeTileSpec(
            key = "gnss",
            name = "GNSS",
            hueToken = HomeTileHue.GNSS,
            stateText = s.text,
            tone = s.tone,
            threatLevel = s.level,
            advancedDetail = "location ${state.locationStatus.presentation().oneLine()} · " +
                "anomalies ${state.gnssAnomalyCount}",
            route = Route.Gnss
        )
    }

    // Ultrasonic (OEM flag)
    if (features.ultrasonicEnabled) {
        val worst = state.worstByProtocol[DetectionProtocol.AUDIO]
        val beacons = state.ultrasonicBeaconCount
        val (text, tone, level) = when {
            worst != null -> Triple(attentionText(worst), null, worst.level)
            beacons > 0 -> Triple(homePlural(beacons, "beacon", "beacons"), StatusTone.WARNING, null)
            state.isScanning -> Triple("Clear", StatusTone.ACTIVE, null)
            else -> Triple("Idle", StatusTone.INACTIVE, null)
        }
        tiles += HomeTileSpec(
            key = "ultrasonic",
            name = "Ultrasonic",
            hueToken = HomeTileHue.AUDIO,
            stateText = text,
            tone = tone,
            threatLevel = level,
            advancedDetail = "beacons $beacons" +
                (if (state.serviceFlags.microphoneForegroundRefused) " · microphone foreground refused" else ""),
            route = Route.UltrasonicDetection
        )
    }

    // RF (Flipper)
    run {
        val worst = state.worstByProtocol[DetectionProtocol.RF]
        val count = state.rfAnomalyCount
        val flipper = state.flipperConnectionState
        val (text, tone, level) = when {
            worst != null -> Triple(attentionText(worst), null, worst.level)
            count > 0 -> Triple(homePlural(count, "anomaly", "anomalies"), StatusTone.WARNING, null)
            features.flipperEnabled -> flipperTileState(flipper)
            else -> Triple("Clear", StatusTone.ACTIVE, null)
        }
        tiles += HomeTileSpec(
            key = "rf",
            // Without a connected Flipper the RF findings come from the phone's own WiFi scans
            // (RfSignalAnalyzer), so the tile does not name the Flipper then
            name = if (features.flipperEnabled && flipper.isLinked()) "RF (Flipper)" else "RF",
            hueToken = HomeTileHue.RF,
            stateText = text,
            tone = tone,
            threatLevel = level,
            advancedDetail = buildString {
                if (features.flipperEnabled) append("Flipper ").append(flipper.name).append(" · ")
                append("anomalies ").append(count)
                if (advanced) append(" (incl. low-confidence)")
            },
            route = Route.RfDetection
        )
    }

    // Service health
    run {
        val flags = state.serviceFlags
        val issues = serviceIssueCount(state)
        val scanError = state.scanStatus as? ScanStatus.Error
        val (text, tone) = when {
            scanError != null -> "Error · ${scanError.message}" to StatusTone.ERROR
            issues == 0 -> "All running" to StatusTone.ACTIVE
            !flags.databaseAvailable -> homePlural(issues, "issue", "issues") to StatusTone.ERROR
            else -> homePlural(issues, "issue", "issues") to StatusTone.WARNING
        }
        tiles += HomeTileSpec(
            key = "service",
            name = "Service health",
            hueToken = HomeTileHue.SERVICE,
            stateText = text,
            tone = tone,
            advancedDetail = "detector issues ${state.detectorIssueCount} · errors ${state.recentErrors.size} · " +
                "database ${if (flags.databaseAvailable) "ok" else "unavailable"} · " +
                "scan ${scanStatusWord(state.scanStatus)}",
            route = Route.ServiceHealth
        )
    }

    return tiles.filter { routeEnabled(it.route) }
}

/** Problems the Service health tile counts: unhealthy detectors, recent errors, mic refused, no database. */
internal fun serviceIssueCount(state: HomeUiState): Int =
    state.detectorIssueCount +
        state.recentErrors.size +
        (if (state.serviceFlags.microphoneForegroundRefused) 1 else 0) +
        (if (!state.serviceFlags.databaseAvailable) 1 else 0)

/** Scan status as a word: Idle / Starting / Scanning / Stopping / Error. */
internal fun scanStatusWord(status: ScanStatus): String = when (status) {
    is ScanStatus.Idle -> "Idle"
    is ScanStatus.Starting -> "Starting"
    is ScanStatus.Active -> "Scanning"
    is ScanStatus.Stopping -> "Stopping"
    is ScanStatus.Error -> "Error"
}

/** Flipper connection state as words for the RF tile and the "More" row. */
internal fun flipperStateWords(state: FlipperConnectionState): String = when (state) {
    FlipperConnectionState.DISCONNECTED -> "Not connected"
    FlipperConnectionState.CONNECTING -> "Connecting"
    FlipperConnectionState.CONNECTED -> "Connected"
    FlipperConnectionState.DISCOVERING_SERVICES -> "Connecting · discovering services"
    FlipperConnectionState.LAUNCHING_FAP -> "Connecting · starting the app"
    FlipperConnectionState.READY -> "Ready"
    FlipperConnectionState.ERROR -> "Connection error"
}

internal fun homePlural(count: Int, singular: String, pluralWord: String): String =
    "$count ${if (count == 1) singular else pluralWord}"

private data class TileState(val text: String, val tone: StatusTone?, val level: ThreatLevel?)

private fun attentionText(worst: ProtocolAttention): String = "${worst.count} ${worst.level.name}"

private fun flipperTileState(state: FlipperConnectionState): Triple<String, StatusTone?, ThreatLevel?> =
    when (state) {
        FlipperConnectionState.READY -> Triple("Clear", StatusTone.ACTIVE, null)
        FlipperConnectionState.ERROR -> Triple(flipperStateWords(state), StatusTone.ERROR, null)
        FlipperConnectionState.DISCONNECTED -> Triple(flipperStateWords(state), StatusTone.INACTIVE, null)
        else -> Triple(flipperStateWords(state), StatusTone.INFO, null)
    }

/** A Flipper is attached (connecting through ready), so RF findings may come from it. */
private fun FlipperConnectionState.isLinked(): Boolean =
    this != FlipperConnectionState.DISCONNECTED && this != FlipperConnectionState.ERROR

/** Statuses worth appending to a threat / anomaly line: the subsystem is not running normally. */
private fun SubsystemStatus.isNotable(): Boolean =
    this is SubsystemStatus.Error || this is SubsystemStatus.PermissionDenied ||
        this is SubsystemStatus.Paused || this is SubsystemStatus.Disabled

private fun resolveTileState(
    worst: ProtocolAttention?,
    status: SubsystemStatus,
    anomalyCount: Int,
    anomalySingular: String,
    anomalyPlural: String,
    clearText: String
): TileState {
    val presentation = status.presentation()
    val suffix = if (status.isNotable()) " · ${presentation.oneLine()}" else ""
    return when {
        worst != null -> TileState(attentionText(worst) + suffix, null, worst.level)
        anomalyCount > 0 -> TileState(
            homePlural(anomalyCount, anomalySingular, anomalyPlural) + suffix,
            if (status is SubsystemStatus.Error) StatusTone.ERROR else StatusTone.WARNING,
            null
        )
        status !is SubsystemStatus.Active -> TileState(presentation.oneLine(), presentation.tone, null)
        else -> TileState(clearText, StatusTone.ACTIVE, null)
    }
}

@Composable
@ReadOnlyComposable
private fun HomeTileHue.color(): Color = when (this) {
    HomeTileHue.CELLULAR -> DetectionProtocol.CELLULAR.toColor()
    HomeTileHue.BLUETOOTH_LE -> DetectionProtocol.BLUETOOTH_LE.toColor()
    HomeTileHue.WIFI -> DetectionProtocol.WIFI.toColor()
    HomeTileHue.SATELLITE -> DetectionProtocol.SATELLITE.toColor()
    HomeTileHue.GNSS -> DetectionProtocol.GNSS.toColor()
    HomeTileHue.AUDIO -> DetectionProtocol.AUDIO.toColor()
    HomeTileHue.RF -> DetectionProtocol.RF.toColor()
    HomeTileHue.SERVICE -> FlockTheme.colors.statusActive
}

/**
 * "Sensors" header and a 2-column grid of [SensorTile]s. Non-lazy (it sits inside the Home
 * LazyColumn). Tiles come from [homeSensorTiles]; a tile tap calls [onNavigate] with its route.
 */
@Composable
fun HomeSensorGrid(
    state: HomeUiState,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    val tiles = remember(state, advanced) { homeSensorTiles(state, advanced) }
    HomeSensorGridContent(tiles = tiles, onNavigate = onNavigate, modifier = modifier)
}

@Composable
private fun HomeSensorGridContent(
    tiles: List<HomeTileSpec>,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier
) {
    val rows = remember(tiles) { tiles.chunked(2) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        SectionHeader(title = "Sensors")
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                row.forEach { spec ->
                    SensorTile(
                        name = spec.name,
                        hue = spec.hueToken.color(),
                        stateText = spec.stateText,
                        onClick = { onNavigate(spec.route) },
                        modifier = Modifier.weight(1f),
                        stateTone = spec.tone,
                        threatLevel = spec.threatLevel,
                        advancedDetail = spec.advancedDetail
                    )
                }
                if (row.size == 1) Box(modifier = Modifier.weight(1f))
            }
        }
    }
}

// ==================== PREVIEWS ====================

internal val previewAlertHomeState = HomeUiState(
    isScanning = true,
    scanStatus = ScanStatus.Active,
    bleStatus = SubsystemStatus.Active,
    wifiStatus = SubsystemStatus.Paused("device idle"),
    locationStatus = SubsystemStatus.Disabled,
    cellularStatus = SubsystemStatus.Active,
    satelliteStatus = SubsystemStatus.Active,
    shannonDiagStatus = SubsystemStatus.Error(3, "diag port busy"),
    sensorsOn = 6,
    sensorsTotal = 7,
    needsAttentionTotal = 2,
    countsToday = SeverityCounts(high = 1, medium = 1, low = 14),
    worstByProtocol = mapOf(
        DetectionProtocol.CELLULAR to ProtocolAttention(ThreatLevel.HIGH, 1),
        DetectionProtocol.BLUETOOTH_LE to ProtocolAttention(ThreatLevel.MEDIUM, 1)
    ),
    totalCount = 16,
    highThreatCount = 1,
    cellularAnomalyCount = 1,
    bleDeviceCount = 23,
    wifiNetworkCount = 41,
    serviceFlags = ServiceFlags(microphoneForegroundRefused = true)
)

internal val previewCalmHomeState = HomeUiState(
    isScanning = true,
    scanStatus = ScanStatus.Active,
    bleStatus = SubsystemStatus.Active,
    wifiStatus = SubsystemStatus.Active,
    locationStatus = SubsystemStatus.Disabled,
    cellularStatus = SubsystemStatus.Active,
    satelliteStatus = SubsystemStatus.Active,
    sensorsOn = 6,
    sensorsTotal = 7,
    countsToday = SeverityCounts(low = 14),
    totalCount = 14,
    bleDeviceCount = 23,
    wifiNetworkCount = 41
)

private val previewFeatures = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true)

@Composable
private fun SensorGridPreview(state: HomeUiState, advanced: Boolean = false) {
    ProvideAdvancedMode(advancedMode = advanced) {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(FlockTheme.spacing.lg)
        ) {
            HomeSensorGridContent(
                tiles = homeSensorTiles(state, advanced, previewFeatures) { true },
                onNavigate = {}
            )
        }
    }
}

@Preview(name = "Home sensors - alert, dark", widthDp = 390)
@Composable
private fun HomeSensorsAlertDarkPreview() {
    FlockYouTheme { SensorGridPreview(previewAlertHomeState) }
}

@Preview(name = "Home sensors - alert, light", widthDp = 390)
@Composable
private fun HomeSensorsAlertLightPreview() {
    FlockYouTheme(darkTheme = false) { SensorGridPreview(previewAlertHomeState) }
}

@Preview(name = "Home sensors - calm, dark", widthDp = 390)
@Composable
private fun HomeSensorsCalmDarkPreview() {
    FlockYouTheme { SensorGridPreview(previewCalmHomeState) }
}

@Preview(name = "Home sensors - calm, light", widthDp = 390)
@Composable
private fun HomeSensorsCalmLightPreview() {
    FlockYouTheme(darkTheme = false) { SensorGridPreview(previewCalmHomeState) }
}

@Preview(name = "Home sensors - alert, advanced", widthDp = 390)
@Composable
private fun HomeSensorsAdvancedPreview() {
    FlockYouTheme { SensorGridPreview(previewAlertHomeState, advanced = true) }
}
