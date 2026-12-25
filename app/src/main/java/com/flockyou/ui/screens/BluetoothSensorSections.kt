package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.buildDetectionRowModel
import com.flockyou.ui.components.color
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.SensorAlertBanner
import com.flockyou.ui.components.sensor.SensorExplainerCard
import com.flockyou.ui.components.sensor.SensorHeaderStatus
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/*
 * Building blocks of the Bluetooth LE sensor screen (BluetoothSensorScreen.kt, design Bluetooth.dc.html): the
 * off-main-thread screen model, header status, banners, the stats grid, the 24 h strip (advanced) and the explainer.
 * Technical details and diagnostics live in BluetoothSensorTechnical.kt. Data comes from
 * MainViewModel.bluetoothState (manifest section 8) and the scan settings from BluetoothSensorSettingsViewModel.
 */

internal const val BLE_TIME_PATTERN = "HH:mm:ss"
internal const val BLE_DATE_TIME_PATTERN = "MMM d, HH:mm:ss"

/** How many seen devices the advanced "Nearby devices" section lists before "See all in Nearby". */
internal const val BLE_NEARBY_PREVIEW = 10

/** How many seen tracker devices (with locate) "Trackers near you" lists. */
internal const val BLE_TRACKER_NEARBY_PREVIEW = 5

/** How many manufacturer IDs the simple-mode "Mfr IDs" row lists (advanced mode lists all of them). */
private const val BLE_MFR_ID_SUMMARY = 5

/** At or above this font scale the stats grid uses one column. */
private const val BLE_STATS_SINGLE_COLUMN_FONT_SCALE = 1.5f

/** One detection row with its source detection (advanced mode reads columns the row model does not carry). */
@Immutable
internal data class BleDetectionItem(val model: DetectionRowModel, val detection: Detection)

/**
 * Radio-level figures of the seen devices, for the Technical details rows of the design.
 *
 * @param advertsPerSecondLabel sum of the devices' advertising rates, one decimal
 * @param strongest the seen device with the strongest RSSI
 * @param manufacturerIdSummary "004C ×9 · 0075 ×3", the [BLE_MFR_ID_SUMMARY] most common company IDs first (simple mode)
 * @param manufacturerIdAll every company ID seen with its count, same order and format (advanced mode)
 * @param addressTypeSummary "random resolvable ×12 · public ×3"
 */
@Immutable
internal data class BleRadioSummary(
    val advertsPerSecondLabel: String = "0.0",
    val randomAddressCount: Int = 0,
    val connectableCount: Int = 0,
    val strongest: NearbyDeviceRowModel? = null,
    val manufacturerIdSummary: String = "",
    val manufacturerIdAll: String = "",
    val addressTypeSummary: String = ""
)

/**
 * Everything the Bluetooth screen draws, derived off the main thread once per [BluetoothSensorUiState] tick.
 *
 * @param detections the 24 h BLE detections in the slice's order (newest first), unique by id
 * @param trackerDetections the tracker detections of [detections] ("Trackers near you")
 * @param otherDetections every other detection of [detections] ("Bugs and tools": BLE spam, Flipper, body cameras...)
 * @param nearbyPreview the first [BLE_NEARBY_PREVIEW] seen devices in the Nearby screen's order
 * @param trackerNearby the first [BLE_TRACKER_NEARBY_PREVIEW] seen devices tagged "Tracker", with locate
 * @param nearbyTotal every seen BLE device
 * @param trackersNearby seen devices tagged "Tracker" (of all of them, not only the preview)
 * @param ownNearby seen devices tagged "Yours"
 * @param latestTrackerDetectionId newest tracker detection of the last 24 h, for the banner
 * @param bannerLevel worst level of the 24 h tracker detections, at least MEDIUM
 * @param bannerBody plain-language banner body naming the newest tracker
 */
@Immutable
internal data class BluetoothScreenModel(
    val state: BluetoothSensorUiState,
    val detections: List<BleDetectionItem>,
    val trackerDetections: List<BleDetectionItem>,
    val otherDetections: List<BleDetectionItem>,
    val nearbyPreview: List<NearbyDeviceRowModel>,
    val trackerNearby: List<NearbyDeviceRowModel>,
    val nearbyTotal: Int,
    val trackersNearby: Int,
    val ownNearby: Int,
    val latestTrackerDetectionId: String?,
    val bannerLevel: ThreatLevel,
    val bannerBody: String,
    val radio: BleRadioSummary
)

/** Pure: builds the screen model. Never filters a detection; duplicate ids keep their first occurrence only. */
internal fun prepareBluetoothScreenModel(
    state: BluetoothSensorUiState,
    ownKeys: Set<String>,
    now: Long,
    lookup: NearbyDeviceLookup = DefaultNearbyDeviceLookup
): BluetoothScreenModel {
    val unique = state.bleDetections24h.distinctBy { it.id }
    val rows = nearbyDeviceRows(state.seenBleDevices, isBle = true, ownKeys = ownKeys, lookup = lookup)
    val items = unique.map { BleDetectionItem(buildDetectionRowModel(it, now), it) }
    val (trackers, others) = items.partition { isTrackerDetection(it.detection) }
    val latestTracker = trackers.firstOrNull()?.detection
    val worstSeverity = trackers.maxOfOrNull { it.detection.threatLevel.severity } ?: ThreatLevel.MEDIUM.severity
    val bannerLevel = ThreatLevel.entries.first { it.severity == maxOf(worstSeverity, ThreatLevel.MEDIUM.severity) }
    val trackerRows = rows.filter { it.tag == NearbyTag.TRACKER }
    return BluetoothScreenModel(
        state = state,
        detections = items,
        trackerDetections = trackers,
        otherDetections = others,
        nearbyPreview = rows.take(BLE_NEARBY_PREVIEW),
        trackerNearby = trackerRows.take(BLE_TRACKER_NEARBY_PREVIEW),
        nearbyTotal = rows.size,
        trackersNearby = trackerRows.size,
        ownNearby = rows.count { it.tag == NearbyTag.OWN },
        latestTrackerDetectionId = latestTracker?.id,
        bannerLevel = bannerLevel,
        bannerBody = bleTrackerBannerBody(latestTracker),
        radio = bleRadioSummary(rows)
    )
}

/** Banner body naming the newest tracker, e.g. "AirTag has been seen 3 times. A tracker that keeps ...". */
private fun bleTrackerBannerBody(latest: Detection?): String {
    val tail = "A tracker that keeps showing up where you go may be following you."
    if (latest == null) return tail
    val name = latest.deviceName?.takeIf { it.isNotBlank() } ?: latest.deviceType.displayName
    val times = if (latest.seenCount == 1) "once" else "${latest.seenCount} times"
    return "$name has been seen near you $times. $tail"
}

/** Pure: radio figures of the seen devices. */
internal fun bleRadioSummary(rows: List<NearbyDeviceRowModel>): BleRadioSummary {
    if (rows.isEmpty()) return BleRadioSummary()
    val mfrLabels = rows.flatMap { it.device.manufacturerData.keys }
        .groupingBy { it }.eachCount()
        .entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
        .map { (id, n) -> String.format(Locale.ROOT, "%04X ×%d", id, n) }
    val mfr = mfrLabels.take(BLE_MFR_ID_SUMMARY).joinToString(" · ")
    val mfrAll = mfrLabels.joinToString(" · ")
    val addressTypes = rows.mapNotNull { it.device.addressType }
        .groupingBy { it }.eachCount()
        .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .joinToString(" · ") { (type, n) -> "$type ×$n" }
    return BleRadioSummary(
        advertsPerSecondLabel = String.format(Locale.ROOT, "%.1f", rows.sumOf { it.device.advertisingRate.toDouble() }),
        randomAddressCount = rows.count { it.isRandomAddress },
        connectableCount = rows.count { it.device.isConnectable == true },
        strongest = rows.maxByOrNull { it.device.rssi },
        manufacturerIdSummary = mfr,
        manufacturerIdAll = mfrAll,
        addressTypeSummary = addressTypes
    )
}

/** The status pill of the header: Paused, scanning, not scanning, or the subsystem's own label (errors...). */
internal fun bleHeaderStatus(status: SubsystemStatus, isScanning: Boolean): SensorHeaderStatus = when {
    status is SubsystemStatus.Paused -> SensorHeaderStatus("Paused", StatusTone.PAUSED, detail = status.reason)
    status is SubsystemStatus.Active -> SensorHeaderStatus("Scanning", StatusTone.ACTIVE)
    !isScanning && status is SubsystemStatus.Idle -> SensorHeaderStatus("Not scanning", StatusTone.INACTIVE)
    else -> status.presentation().let { SensorHeaderStatus(it.label, it.tone, detail = it.detail) }
}

/** Plain-language status line, with the Paused reason / error detail when there is one. */
internal fun bleStatusLine(status: SubsystemStatus, isScanning: Boolean): String = when {
    status is SubsystemStatus.Paused -> "Bluetooth paused · ${status.reason}"
    status is SubsystemStatus.Active -> "Scanning"
    !isScanning && status is SubsystemStatus.Idle -> "Not scanning"
    else -> status.presentation().let { p -> if (p.detail.isNullOrBlank()) p.label else "${p.label} · ${p.detail}" }
}

/** Threat level for a 24 h bucket severity, or null. */
private fun bleLevelForSeverity(severity: Int?): ThreatLevel? =
    severity?.let { s -> ThreatLevel.entries.firstOrNull { it.severity == s } }

/**
 * The rows of the 24 h list out of [newestFirst]: every tracker, and the newest [cap] of the others, in the same
 * order. Trackers are never cut: many passing devices must not push one out of "Trackers".
 */
internal fun capBleDetectionsKeepingTrackers(
    newestFirst: List<Detection>,
    cap: Int = BLE_DETECTIONS_24H_CAP
): List<Detection> {
    if (newestFirst.size <= cap) return newestFirst
    var others = 0
    return newestFirst.filter { isTrackerDetection(it) || others++ < cap }
}

/** Every BLE detection of the last 24 h, before the list cap (the history buckets count all of them). */
internal fun bleDetectionCount24h(state: BluetoothSensorUiState): Int = state.history24h.sumOf { it.count }

@Composable
internal fun BleNotScanningBanner() {
    SensorAlertBanner(
        level = ThreatLevel.INFO,
        title = "Not scanning",
        body = "Start scanning to watch for Bluetooth trackers and surveillance devices.",
        actionLabel = null,
        onAction = null
    )
}

/** "MEDIUM · TRACKER MOVING WITH YOU" banner of the design; the level is the worst tracker detection's. */
@Composable
internal fun BleTrackerBanner(trackerCount: Int, level: ThreatLevel, body: String, onOpen: (() -> Unit)?) {
    val what = if (trackerCount == 1) "1 TRACKER NEAR YOU" else "$trackerCount TRACKERS NEAR YOU"
    SensorAlertBanner(
        level = level,
        title = "${level.name} · $what",
        body = body,
        actionLabel = if (onOpen != null) "Open detection" else null,
        onAction = onOpen
    )
}

/** One label / value cell of [BleStatsCard]. */
@Immutable
internal data class BleStat(
    val label: String,
    val value: String,
    val tone: StatusTone? = null,
    /** What TalkBack says instead of "label: value" when the value is abbreviated ("25 s on · 5 s off"). */
    val spoken: String? = null
)

/** Spoken scan schedule for this privilege mode, e.g. "Scan, Sideload: 25 second bursts, 5 seconds off". Pure. */
internal fun bleScanSpoken(settings: BleScanSettingsUi): String = if (settings.continuousScan) {
    "Scan, ${settings.privilegeModeName}: continuous, ${settings.baseWindowSeconds} second windows"
} else {
    "Scan, ${settings.privilegeModeName}: ${settings.baseWindowSeconds} second bursts, ${settings.baseGapSeconds} seconds off"
}

/**
 * The stats grid of the design: Devices now, Your devices, Scan, Last pass. A status line follows when the sensor
 * is not plainly scanning (Paused reason, errors). Advanced mode adds the session and 24 h counters.
 */
@Composable
internal fun BleStatsCard(model: BluetoothScreenModel, settings: BleScanSettingsUi) {
    val advanced = LocalAdvancedMode.current
    val state = model.state
    val stats = state.scanStats
    val lastScan = stats.lastBleSuccessTime
    val cells = remember(model, settings, advanced) {
        buildList {
            add(BleStat("Devices now", model.nearbyTotal.toString()))
            add(BleStat("Your devices", model.ownNearby.toString()))
            add(
                BleStat(
                    "Scan",
                    if (settings.continuousScan) {
                        "Continuous · ${settings.baseWindowSeconds} s"
                    } else {
                        "${settings.baseWindowSeconds} s on · ${settings.baseGapSeconds} s off"
                    },
                    spoken = bleScanSpoken(settings)
                )
            )
            add(BleStat("Last pass", lastScan?.let { sensorRelativeTime(it, System.currentTimeMillis()) } ?: "Never"))
            if (advanced) {
                add(BleStat("Trackers, 24 h", state.trackerCount24h.toString()))
                add(BleStat("Detections, 24 h", bleDetectionCount24h(state).toString()))
                add(BleStat("Trackers nearby", model.trackersNearby.toString()))
                add(BleStat("Seen this session", stats.bleDevicesSeen.toString()))
                add(BleStat("Total BLE scans", stats.totalBleScans.toString()))
            }
        }
    }
    val showStatus = state.bleStatus !is SubsystemStatus.Active
    val statusTone = bleHeaderStatus(state.bleStatus, state.isScanning).tone
    val columns = if (LocalDensity.current.fontScale >= BLE_STATS_SINGLE_COLUMN_FONT_SCALE) 1 else 2
    val rows = remember(cells, columns) { cells.chunked(columns) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                    row.forEach { cell -> BleStatCell(cell, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Box(modifier = Modifier.weight(1f)) }
                }
            }
            if (showStatus) {
                // Status changes (Paused in device idle, errors) are announced politely.
                Text(
                    text = bleStatusLine(state.bleStatus, state.isScanning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = statusTone.color(),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
}

@Composable
private fun BleStatCell(stat: BleStat, modifier: Modifier) {
    val spoken = stat.spoken ?: "${stat.label}: ${stat.value}"
    Column(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Text(
            text = stat.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stat.value,
            style = MaterialTheme.typography.bodyLarge,
            color = stat.tone?.color() ?: MaterialTheme.colorScheme.onSurface
        )
    }
}

/** The 24 h strip (advanced): bars in the BLE hue, hours with a medium or worse detection in that level's colour. */
@Composable
internal fun BleHistoryCard(state: BluetoothSensorUiState) {
    val hue = DetectionProtocol.BLUETOOTH_LE.toColor()
    val legend = listOf(
        "Detections" to hue,
        "Medium" to ThreatLevel.MEDIUM.toColor(),
        "High" to ThreatLevel.HIGH.toColor(),
        "Critical" to ThreatLevel.CRITICAL.toColor()
    )
    SensorHistoryStrip(
        buckets = state.history24h,
        legend = legend,
        summary = "${bleDetectionCount24h(state)} detections · ${state.trackerCount24h} trackers",
        colorFor = { bucket ->
            val level = bleLevelForSeverity(bucket.severity)
            if (level == null || level.severity <= ThreatLevel.LOW.severity) hue else level.toColor()
        },
        onSeeAll = null
    )
}

/**
 * "What this sensor watches": the design's one paragraph. Advanced mode adds the bullets, including how this
 * install scans (duty-cycled on sideload, continuous on system / OEM).
 */
@Composable
internal fun BleExplainerCard(settings: BleScanSettingsUi) {
    val advanced = LocalAdvancedMode.current
    val body = "AirTags and other trackers that move with you, BLE spam attacks, body cameras, police radios, " +
        "covert bugs that advertise over Bluetooth, and hacking tools such as Flipper Zero, Proxmark and HackRF."
    if (!advanced) {
        SensorExplainerCard(body = body)
        return
    }
    val thisDevice = if (settings.continuousScan) {
        "This install is privileged (${settings.privilegeModeName}): it scans continuously, " +
            "${settings.baseWindowSeconds} s windows with a ${settings.baseGapSeconds} s gap."
    } else {
        "This install is sideloaded: it scans in ${settings.baseWindowSeconds} s bursts with a short cooldown."
    }
    SensorExplainerCard(
        body = "$body Flock You matches advertised names, service UUIDs and manufacturer IDs against known devices.",
        bullets = listOf(
            Icons.Filled.MyLocation to "Trackers: AirTag, Tile, SmartTag and others, and trackers that keep " +
                "showing up at the places you go",
            Icons.Filled.Videocam to "Body cameras and police equipment: Axon, Motorola and similar gear",
            Icons.Filled.Bolt to "Flipper Zero, hacking tools and BLE spam floods",
            Icons.Filled.Timer to "Sideloaded installs: Android duty-cycles background Bluetooth scans, so " +
                "scanning runs in bursts with a short cooldown between them. System and OEM installs scan " +
                "continuously (60 s windows, 1 s gap). $thisDevice"
        )
    )
}
