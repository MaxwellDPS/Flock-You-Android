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
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/*
 * Technical details and BLE sensor diagnostics of the Bluetooth LE sensor screen (Bluetooth.dc.html, "advanced"
 * tweak). One "Technical details" section: collapsed in simple mode ("Advanced mode shows all"), expanded with the
 * ADVANCED badge in advanced mode. It starts with the radio rows of the design (scan mode, adverts / s, address
 * rotation, strongest device, manufacturer IDs, spam window), then the scan details (manifest "TD" rows), and in
 * advanced mode every counter, every scan statistics / scan settings field and the 24 h buckets as raw fields.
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
 * mode: the radio and scan rows behind it. Advanced mode: plus every counter and raw field.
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
                "${if (advanced) s.idLineFull else s.idLine} ${s.device.rssi} dBm"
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
        if (advanced) {
            KeyValueRow(label = "Base scan window", value = "${settings.baseWindowSeconds} s")
            KeyValueRow(label = "Base gap between scans", value = "${settings.baseGapSeconds} s")
            KeyValueRow(label = "BLE scanning enabled", value = if (settings.enableBleScanning) "Yes" else "No")
            KeyValueRow(label = "Battery mode", value = settings.batteryModeName, mono = false)
            KeyValueRow(label = "Auto battery mode", value = if (settings.autoBatteryAdaptive) "Yes" else "No")
            KeyValueRow(label = "Privilege mode", value = settings.privilegeModeName)
            KeyValueRow(label = "Connectable devices", value = radio.connectableCount.toString())
            KeyValueRow(label = "Address types", value = radio.addressTypeSummary.ifBlank { null })
            KeyValueRow(label = "Scanning", value = if (state.isScanning) "Yes" else "No")
            KeyValueRow(label = "Subsystem status", value = state.bleStatus.toIpcString())
            KeyValueRow(label = "Seen BLE devices (list)", value = state.seenBleDevices.size.toString())
            KeyValueRow(label = "Seen BLE devices (unique keys)", value = model.nearbyTotal.toString())
            KeyValueRow(
                label = "Detections, 24 h (shown, cap $BLE_DETECTIONS_24H_CAP)",
                value = state.bleDetections24h.size.toString()
            )
            KeyValueRow(label = "Detections, 24 h (unique ids)", value = model.detections.size.toString())
            KeyValueRow(label = "Tracker detections, 24 h", value = state.trackerCount24h.toString())
            KeyValueRow(label = "Trackers among seen devices", value = model.trackersNearby.toString())
            KeyValueRow(label = "History buckets", value = state.history24h.size.toString())
            RawFieldsSection(map = bleStats, title = "BLE scan statistics")
            RawFieldsSection(obj = stats, title = "Scan statistics · all fields")
            RawFieldsSection(obj = settings.scanSettings, title = "Scan settings · all fields")
            RawFieldsSection(obj = state.history24h, title = "Last 24 hours · buckets")
        }
    }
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
