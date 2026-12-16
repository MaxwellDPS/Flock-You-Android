package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/*
 * Technical details and BLE sensor diagnostics of the Bluetooth LE sensor screen (Bluetooth.dc.html, "advanced"
 * tweak). One "Technical details" section: collapsed in simple mode ("Advanced mode shows all"), expanded with the
 * ADVANCED badge in advanced mode. It starts with the radio rows of the design (scan mode, adverts / s, address
 * rotation, strongest device, manufacturer IDs, spam window), then the scan details (manifest "TD" rows). Advanced
 * mode shows those values and every counter as visual groups (bleTechnicalGroups), then every scan statistics /
 * scan settings field and the 24 h buckets as folded raw fields.
 */

/** BLE-relevant scan statistics, as labelled raw fields. */
internal fun bleScanStatFields(stats: ScanStatistics): Map<String, Any?> = linkedMapOf(
    "totalBleScans" to stats.totalBleScans,
    "bleDevicesSeen" to stats.bleDevicesSeen,
    "lastBleSuccessTime" to stats.lastBleSuccessTime,
    "lastBleSuccessTime (local)" to stats.lastBleSuccessTime?.let { UiTimeFormat.format(it, BLE_DATE_TIME_PATTERN) },
    "detectionsCreated (all sensors)" to stats.detectionsCreated
)

/** Scan mode line of the radio rows, e.g. "Duty-cycled · 25 s on / 5 s off" or "Continuous · 60 s / 1 s gap". */
internal fun bleScanModeLine(settings: BleScanSettingsUi): String =
    if (settings.continuousScan) {
        "Continuous · ${settings.baseWindowSeconds} s / ${settings.baseGapSeconds} s gap"
    } else {
        "Duty-cycled · ${settings.baseWindowSeconds} s on / ${settings.baseGapSeconds} s off"
    }

/** The BLE spam detector's window and thresholds (DetectionConstants), e.g. "20 s · Apple 30 · Fast Pair 25". */
internal fun bleSpamWindowLine(): String =
    "${DetectionConstants.Ble.BLE_SPAM_DETECTION_WINDOW_MS / 1000} s · Apple ${DetectionConstants.Ble.APPLE_SPAM_THRESHOLD}" +
        " · Fast Pair ${DetectionConstants.Ble.FAST_PAIR_SPAM_THRESHOLD}"

/**
 * The single "Technical details" section of the Bluetooth screen. Collapsed by default in both modes. Simple
 * mode: the radio and scan rows behind it. Advanced mode: those values and every counter as [bleTechnicalGroups],
 * then every raw field, folded.
 */
@Composable
internal fun BleTechnicalDetailsSection(model: BluetoothScreenModel, settings: BleScanSettingsUi) {
    val advancedMode = LocalAdvancedMode.current
    val state = model.state
    val radio = model.radio
    val stats = state.scanStats
    val bleStats = remember(stats) { bleScanStatFields(stats) }
    TechnicalDetailsSection(
        title = "Technical details",
        subtitle = if (advancedMode) null else "Advanced mode shows all",
        badge = if (advancedMode) "ADVANCED" else null
    ) { advanced ->
        if (advanced) {
            val groups = remember(model, settings) { bleTechnicalGroups(model, settings) }
            TechGroups(groups)
            RawFieldsSection(map = bleStats, title = "BLE scan statistics", initiallyExpanded = false)
            RawFieldsSection(obj = stats, title = "Scan statistics · all fields", initiallyExpanded = false)
            RawFieldsSection(obj = settings.scanSettings, title = "Scan settings · all fields", initiallyExpanded = false)
            RawFieldsSection(obj = state.history24h, title = "Last 24 hours · buckets", initiallyExpanded = false)
            return@TechnicalDetailsSection
        }
        // Radio rows of the design.
        KeyValueRow(label = "Scan mode", value = bleScanModeLine(settings))
        KeyValueRow(label = "Adverts / s", value = radio.advertsPerSecondLabel)
        KeyValueRow(
            label = "Address rotation",
            value = "${radio.randomAddressCount} random of ${model.nearbyTotal} devices"
        )
        KeyValueRow(
            label = "Strongest",
            value = radio.strongest?.let { s ->
                "${s.idLine} ${s.device.rssi} dBm"
            }
        )
        KeyValueRow(label = "Mfr IDs", value = radio.manufacturerIdSummary.ifBlank { null })
        KeyValueRow(label = "Spam window", value = bleSpamWindowLine())
        KeyValueRow(label = "Your devices", value = model.ownNearby.toString())

        // Scan details (manifest "TD" rows).
        KeyValueRow(label = "Total BLE scans", value = stats.totalBleScans.toString())
        KeyValueRow(
            label = "Last BLE success",
            value = stats.lastBleSuccessTime?.let { UiTimeFormat.format(it, BLE_DATE_TIME_PATTERN) } ?: "Never"
        )
        KeyValueRow(label = "BLE devices seen", value = stats.bleDevicesSeen.toString())
        KeyValueRow(label = "BLE scan duration setting", value = "${settings.bleScanDurationSeconds} s")
        KeyValueRow(
            label = "Scan type",
            value = if (settings.continuousScan) "Continuous (privileged)" else "Duty-cycled (sideload)",
            mono = false
        )
    }
}

/** " · "-separated summary ("004C ×9 · 0075 ×3") as chips; [entryText] keeps the summary text. */
private fun bleSummaryChips(label: String, summary: String): TechBlock.Chips {
    val parts = summary.split(" · ").filter { it.isNotBlank() }
    return TechBlock.Chips(label, parts.map { TechChip(it) }, mono = true, entryText = radioTechValue(summary.ifBlank { null }))
}

/**
 * Advanced Technical details of the Bluetooth screen as groups: the radio (scan mode, advert rate, address
 * rotation, strongest device on the RSSI bands, company IDs), how it is scanning, and what it has seen. Every row
 * the former key/value list showed is in here (BluetoothTechGroupsTest).
 */
internal fun bleTechnicalGroups(model: BluetoothScreenModel, settings: BleScanSettingsUi): List<TechGroup> {
    val state = model.state
    val radio = model.radio
    val stats = state.scanStats
    val strongest = radio.strongest
    val others = (model.nearbyTotal - radio.randomAddressCount).coerceAtLeast(0)
    return listOf(
        TechGroup(
            "What the radio hears",
            buildList {
                if (strongest != null) {
                    add(
                        TechBlock.Gauge(
                            "Strongest",
                            strongest.device.rssi.toFloat(),
                            TechBands.rssi.first().from,
                            TechBands.rssi.last().to,
                            "${strongest.idLineFull} ${strongest.device.rssi} dBm",
                            TechBands.rssi
                        )
                    )
                }
                add(
                    TechBlock.Stats(
                        buildList {
                            if (strongest == null) add(TechStat("Strongest", radioTechValue(null)))
                            add(TechStat("Adverts / s", radio.advertsPerSecondLabel))
                            add(TechStat("Your devices", model.ownNearby.toString()))
                            add(TechStat("Connectable devices", radio.connectableCount.toString()))
                        }
                    )
                )
                add(
                    TechBlock.Distribution(
                        "Address rotation",
                        listOf(
                            TechBar("Random", radio.randomAddressCount.toFloat(), radio.randomAddressCount.toString()),
                            TechBar("Other", others.toFloat(), others.toString())
                        ),
                        "${radio.randomAddressCount} random of ${model.nearbyTotal} devices"
                    )
                )
                add(bleSummaryChips("Mfr IDs", radio.manufacturerIdSummary))
                if (radio.manufacturerIdAll.isNotBlank() && radio.manufacturerIdAll != radio.manufacturerIdSummary) {
                    add(bleSummaryChips("Mfr IDs (all)", radio.manufacturerIdAll))
                }
                add(bleSummaryChips("Address types", radio.addressTypeSummary))
            }
        ),
        TechGroup(
            "How is it scanning?",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Scan mode", bleScanModeLine(settings)),
                        TechStat("Scan type", if (settings.continuousScan) "Continuous (privileged)" else "Duty-cycled (sideload)"),
                        TechStat("Base scan window", "${settings.baseWindowSeconds} s"),
                        TechStat("Base gap between scans", "${settings.baseGapSeconds} s"),
                        TechStat("BLE scan duration setting", "${settings.bleScanDurationSeconds} s"),
                        TechStat("Battery mode", radioTechValue(settings.batteryModeName)),
                        TechStat("Privilege mode", settings.privilegeModeName),
                        TechStat("Subsystem status", state.bleStatus.toIpcString())
                    )
                ),
                TechBlock.Flags(
                    listOf(
                        radioTechGood("BLE scanning enabled", settings.enableBleScanning),
                        radioTechInfo("Auto battery mode", settings.autoBatteryAdaptive),
                        radioTechGood("Scanning", state.isScanning)
                    )
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Total BLE scans", stats.totalBleScans.toString()),
                        TechStat(
                            "Last BLE success",
                            stats.lastBleSuccessTime?.let { UiTimeFormat.format(it, BLE_DATE_TIME_PATTERN) } ?: "Never"
                        ),
                        TechStat("Spam window", bleSpamWindowLine())
                    )
                )
            )
        ),
        TechGroup(
            "What it has seen",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("BLE devices seen", stats.bleDevicesSeen.toString()),
                        TechStat("Seen BLE devices (list)", state.seenBleDevices.size.toString()),
                        TechStat("Seen BLE devices (unique keys)", model.nearbyTotal.toString()),
                        TechStat("Detections, 24 h (shown, cap $BLE_DETECTIONS_24H_CAP)", state.bleDetections24h.size.toString()),
                        TechStat("Detections, 24 h (unique ids)", model.detections.size.toString()),
                        radioTechCount("Tracker detections, 24 h", state.trackerCount24h, TechTone.HIGH),
                        radioTechCount("Trackers among seen devices", model.trackersNearby, TechTone.HIGH),
                        TechStat("History buckets", state.history24h.size.toString())
                    )
                )
            )
        )
    )
}

/** The BLE slice of the sensor health state, derived off the main thread. */
@Immutable
private data class BleHealthSlice(
    val detector: DetectorHealthStatus?,
    val scanner: ScannerThreadingMonitor.ScannerThreadState?,
    val errors: List<ScanError>,
    val alerts: List<ScannerThreadingMonitor.ThreadingAlert>
)

private fun isBleSubsystem(name: String): Boolean =
    name.equals(DetectorHealthStatus.DETECTOR_BLE, ignoreCase = true) || name.contains("bluetooth", ignoreCase = true)

/**
 * Advanced-only BLE sensor diagnostics: subsystem status (incl. any Paused reason), the BLE detector health, the BLE
 * scanner thread, recent BLE errors and BLE threading alerts. Collects [MainViewModel.sensorHealthState] only in
 * advanced mode.
 */
@Composable
internal fun BleDiagnosticsSection(viewModel: MainViewModel, bleStatus: SubsystemStatus) {
    if (!LocalAdvancedMode.current) return
    val sliceFlow = remember(viewModel) {
        viewModel.sensorHealthState
            .map { h ->
                BleHealthSlice(
                    detector = h.detectorHealth[DetectorHealthStatus.DETECTOR_BLE],
                    scanner = h.threadingScannerStates[ScannerThreadingMonitor.SCANNER_BLE],
                    errors = h.recentErrors.filter { isBleSubsystem(it.subsystem) },
                    alerts = h.threadingAlerts.filter {
                        it.scannerId == ScannerThreadingMonitor.SCANNER_BLE || isBleSubsystem(it.scannerId)
                    }
                )
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }
    val slice by sliceFlow.collectAsStateWithLifecycle(initialValue = null)
    val current = slice
    val extra = remember(current) {
        current?.errors.orEmpty().mapIndexed { i, e ->
            RawField(
                "Error ${i + 1}",
                "${UiTimeFormat.format(e.timestamp, BLE_TIME_PATTERN)} ${e.subsystem} (code ${e.code}" +
                    "${if (e.recoverable) ", recoverable" else ""}): ${e.message}"
            )
        } + current?.alerts.orEmpty().mapIndexed { i, a ->
            RawField(
                "Threading alert ${i + 1}",
                "${a.severity} · ${a.title}: ${a.message} (${UiTimeFormat.format(a.timestamp, BLE_TIME_PATTERN)})"
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
        SensorDiagnosticsSection(
            subsystemStatus = bleStatus,
            detectorHealth = current?.detector,
            scannerState = current?.scanner,
            extra = extra
        )
    }
}
