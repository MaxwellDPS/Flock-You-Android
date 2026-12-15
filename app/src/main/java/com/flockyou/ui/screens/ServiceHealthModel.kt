package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.ScanError
import com.flockyou.service.SubsystemStatus
import com.flockyou.shannon.ShannonStatusReport
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.presentation

/**
 * Pure model of the Service health screen (Health.dc.html): one [HealthSensorRow] per sensor, the summary line and
 * the error list. Built off the composition (in `remember` keyed on the 1 Hz health slice) and unit-testable.
 */

/** Detectors that are running but reporting unhealthy. */
internal fun unhealthyRunningCount(detectorHealth: Map<String, DetectorHealthStatus>): Int =
    detectorHealth.values.count { !it.isHealthy && it.isRunning }

/**
 * One row of the "Sensors" card.
 *
 * @param statusWord the trailing status word ("Running", "Paused", "Off", "Error", "Needs attention", ...).
 * @param detail the line under the name: the subsystem detail (error message and code, missing permission, pause
 *   reason), the detector's last error, or the restart-budget notice. Never dropped.
 * @param running counted as running in the summary ("6 of 7 sensors running"); a paused sensor counts as running.
 * @param needsAttention running but unhealthy, in error, missing a permission, or out of restarts.
 * @param hasError the detector has a last error (for the "Errors" filter).
 */
@Immutable
internal data class HealthSensorRow(
    val key: String,
    val name: String,
    val statusWord: String,
    val detail: String?,
    val tone: StatusTone,
    val running: Boolean,
    val needsAttention: Boolean,
    val hasError: Boolean,
    val detectorId: String?,
    val health: DetectorHealthStatus?,
    val subsystemStatus: SubsystemStatus?,
    /** False for a row that only says the sensor is not part of this build; left out of "N of M running". */
    val countsInSummary: Boolean = true
)

/** Which sensors this build has; features compiled out are left out of the list. */
internal data class HealthSensorFeatures(
    val ultrasonic: Boolean,
    val rf: Boolean,
    val shannon: Boolean,
    val oemBuild: Boolean,
    /** OemFeatureFlags.WIFI_MONITOR_ENABLED: adds the "Raw Wi-Fi capture (monitor mode)" row. */
    val wifiMonitor: Boolean = false,
    /** OemFeatureFlags.ESP32_SNIFFER_ENABLED: adds the "USB sniffer boards" row. */
    val espSniffer: Boolean = false
) {
    companion object {
        fun fromBuild(): HealthSensorFeatures = try {
            HealthSensorFeatures(
                ultrasonic = com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED,
                rf = com.flockyou.config.OemFeatureFlags.FLIPPER_ZERO_ENABLED,
                shannon = com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED,
                oemBuild = com.flockyou.BuildConfig.IS_OEM_BUILD,
                wifiMonitor = com.flockyou.config.OemFeatureFlags.WIFI_MONITOR_ENABLED,
                espSniffer = com.flockyou.config.OemFeatureFlags.ESP32_SNIFFER_ENABLED
            )
        } catch (e: Throwable) {
            // BuildConfig missing (plain JVM tests): every optional sensor is part of the build.
            HealthSensorFeatures(
                ultrasonic = true, rf = true, shannon = true, oemBuild = true, wifiMonitor = true, espSniffer = true
            )
        }
    }
}

/** Inputs of [healthSensorRows]; everything comes from the service-health and sensor-health slices. */
internal data class HealthSensorInputs(
    val detectorHealth: Map<String, DetectorHealthStatus>,
    val bleStatus: SubsystemStatus,
    val wifiStatus: SubsystemStatus,
    val locationStatus: SubsystemStatus,
    val cellularStatus: SubsystemStatus,
    val satelliteStatus: SubsystemStatus,
    val gnssMonitorStatus: SubsystemStatus,
    val shannonDiagStatus: SubsystemStatus,
    /** ESP32 sniffer and Wi-Fi monitor status (MainViewModel.hardwareState). */
    val hardware: HardwareState = HardwareState(),
    /**
     * Shannon modem diagnostics as the service reports it (ScanningServiceConnection.shannonStatus). When given,
     * the modem row is always shown with the report's own label ("No data from modem", "Access denied",
     * "Not available on this build", ...); when null the row falls back to [shannonDiagStatus].
     */
    val shannonReport: ShannonStatusReport? = null
)

/**
 * Sensor rows in the order of the design: Cellular, Bluetooth LE, Wi-Fi, Satellite, GNSS, Ultrasonic, RF, then the
 * hardware rows (raw Wi-Fi capture, USB sniffer boards; only when their feature flag is on) and the modem.
 */
internal fun healthSensorRows(
    inputs: HealthSensorInputs,
    features: HealthSensorFeatures = HealthSensorFeatures.fromBuild()
): List<HealthSensorRow> {
    val h = inputs.detectorHealth
    val rows = ArrayList<HealthSensorRow>(10)
    rows += resolveSensorRow("cellular", "Cellular", inputs.cellularStatus, DetectorHealthStatus.DETECTOR_CELLULAR, h)
    rows += resolveSensorRow("ble", "Bluetooth LE", inputs.bleStatus, DetectorHealthStatus.DETECTOR_BLE, h)
    rows += resolveSensorRow("wifi", "Wi-Fi", inputs.wifiStatus, DetectorHealthStatus.DETECTOR_WIFI, h)
    rows += resolveSensorRow("rogue_wifi", "Wi-Fi security", null, DetectorHealthStatus.DETECTOR_ROGUE_WIFI, h)
    rows += resolveSensorRow("satellite", "Satellite", inputs.satelliteStatus, DetectorHealthStatus.DETECTOR_SATELLITE, h)
    rows += resolveSensorRow("gnss", "GNSS", inputs.gnssMonitorStatus, DetectorHealthStatus.DETECTOR_GNSS, h)
    rows += resolveSensorRow("location", "Location", inputs.locationStatus, null, h)
    if (features.ultrasonic) {
        rows += resolveSensorRow("ultrasonic", "Ultrasonic", null, DetectorHealthStatus.DETECTOR_ULTRASONIC, h)
    }
    if (features.rf) {
        rows += resolveSensorRow("rf", "RF (Flipper)", null, DetectorHealthStatus.DETECTOR_RF_SIGNAL, h)
    }
    rows += hardwareHealthRows(
        state = inputs.hardware,
        wifiMonitorEnabled = features.wifiMonitor,
        espSnifferEnabled = features.espSniffer
    )
    val report = inputs.shannonReport
    if (report != null) {
        rows += shannonReportRow(report, inputs.shannonDiagStatus)
    } else if (features.shannon && (features.oemBuild || inputs.shannonDiagStatus !is SubsystemStatus.Idle)) {
        // Modem diagnostics: OEM builds, or whenever the session reports something other than Idle.
        rows += resolveSensorRow("shannon", "Modem diagnostics", inputs.shannonDiagStatus, null, h)
    }
    // Detectors the service reports that have no row above (new ids) still get one.
    val known = KNOWN_DETECTOR_IDS
    h.keys.filter { it !in known }.sorted().forEach { id ->
        rows += resolveSensorRow("detector:$id", id, null, id, h)
    }
    return rows
}

private val KNOWN_DETECTOR_IDS = setOf(
    DetectorHealthStatus.DETECTOR_CELLULAR,
    DetectorHealthStatus.DETECTOR_BLE,
    DetectorHealthStatus.DETECTOR_WIFI,
    DetectorHealthStatus.DETECTOR_ROGUE_WIFI,
    DetectorHealthStatus.DETECTOR_SATELLITE,
    DetectorHealthStatus.DETECTOR_GNSS,
    DetectorHealthStatus.DETECTOR_ULTRASONIC,
    DetectorHealthStatus.DETECTOR_RF_SIGNAL
)

/**
 * Status word, detail and tone of one sensor. Precedence: subsystem error / missing permission, then detector out
 * of restarts or unhealthy, then paused, then running / idle / off.
 */
internal fun resolveSensorRow(
    key: String,
    name: String,
    status: SubsystemStatus?,
    detectorId: String?,
    detectorHealth: Map<String, DetectorHealthStatus>
): HealthSensorRow {
    val health = detectorId?.let { detectorHealth[it] }
    val p = status?.presentation()
    // A last error the detector has since recovered from is history, not an error
    val hasError = health?.hasStandingError == true

    fun row(word: String, detail: String?, tone: StatusTone, running: Boolean, attention: Boolean) = HealthSensorRow(
        key = key, name = name, statusWord = word, detail = detail?.takeIf { it.isNotBlank() }, tone = tone,
        running = running, needsAttention = attention, hasError = hasError,
        detectorId = detectorId, health = health, subsystemStatus = status
    )

    val healthRunning = health?.isRunning == true
    return when {
        status is SubsystemStatus.Error ->
            row("Error", p?.detail, StatusTone.ERROR, running = healthRunning, attention = true)
        status is SubsystemStatus.PermissionDenied ->
            row("Permission needed", p?.detail, StatusTone.WARNING, running = false, attention = true)
        health != null && health.restartBudgetExhaustedReported && !health.isHealthy ->
            row(
                "Stopped",
                listOfNotNull("Stopped restarting after repeated failures", health.lastError).joinToString(" · "),
                StatusTone.ERROR, running = healthRunning, attention = true
            )
        health != null && health.isRunning && !health.isHealthy ->
            row(
                "Needs attention",
                health.lastError ?: "${health.consecutiveFailures} failed scans in a row",
                StatusTone.WARNING, running = true, attention = true
            )
        status is SubsystemStatus.Paused ->
            row("Paused", p?.detail, StatusTone.PAUSED, running = true, attention = false)
        healthRunning || status is SubsystemStatus.Active ->
            row("Running", null, StatusTone.ACTIVE, running = true, attention = false)
        status is SubsystemStatus.Idle ->
            row("Idle", null, StatusTone.INACTIVE, running = false, attention = false)
        else ->
            row("Off", null, StatusTone.DISABLED, running = false, attention = false)
    }
}

/** Filter of the Sensors card (ported from the old Detectors tab chips). */
internal enum class HealthSensorFilter(val label: String) {
    ALL("All"), RUNNING("Running"), ATTENTION("Needs attention"), ERRORS("Errors")
}

internal fun List<HealthSensorRow>.filteredBy(filter: HealthSensorFilter): List<HealthSensorRow> = when (filter) {
    HealthSensorFilter.ALL -> this
    HealthSensorFilter.RUNNING -> filter { it.running }
    HealthSensorFilter.ATTENTION -> filter { it.needsAttention }
    HealthSensorFilter.ERRORS -> filter { it.hasError || it.tone == StatusTone.ERROR }
}

/** "6 of 7 sensors running". Rows that only say "not available on this build" are not counted. */
internal fun healthSummaryTitle(rows: List<HealthSensorRow>): String {
    val counted = rows.filter { it.countsInSummary }
    val running = counted.count { it.running }
    return "$running of ${counted.size} sensor${if (counted.size == 1) "" else "s"} running"
}

/**
 * The "Modem diagnostics" row from the service's [ShannonStatusReport]. The status word is the report's label
 * (Active / Starting / No data from modem / Access denied / Reconnecting / Modem diagnostic node missing /
 * No Shannon modem / Off (cellular monitoring disabled) / Off (turned off in settings) / Not available on this
 * build); problems are errors,
 * neutral states (including "Not available on this build") use the neutral inactive tone.
 */
internal fun shannonReportRow(report: ShannonStatusReport, status: SubsystemStatus): HealthSensorRow {
    val tone = when (report.state.tone) {
        ShannonStatusReport.Tone.ACTIVE -> StatusTone.ACTIVE
        ShannonStatusReport.Tone.PROBLEM -> StatusTone.ERROR
        ShannonStatusReport.Tone.NEUTRAL -> StatusTone.INACTIVE
    }
    val problem = report.state.tone == ShannonStatusReport.Tone.PROBLEM
    return HealthSensorRow(
        key = "shannon",
        name = "Modem diagnostics (Shannon)",
        statusWord = report.state.label,
        detail = report.detail?.takeIf { it.isNotBlank() },
        tone = tone,
        running = report.state.tone == ShannonStatusReport.Tone.ACTIVE,
        needsAttention = problem,
        hasError = problem,
        detectorId = null,
        health = null,
        subsystemStatus = status,
        countsInSummary = report.state != ShannonStatusReport.State.FEATURE_DISABLED
    )
}

/** Health phrase from the detectors that are running (detectors switched off are not unhealthy). */
internal fun healthPhrase(detectorHealth: Map<String, DetectorHealthStatus>, isScanning: Boolean): String {
    val running = detectorHealth.values.count { it.isRunning }
    val healthy = detectorHealth.values.count { it.isRunning && it.isHealthy }
    val ratio = if (running > 0) healthy.toFloat() / running else 0f
    return when {
        !isScanning -> "Service idle, start a scan to monitor"
        detectorHealth.isEmpty() -> "Checking detectors"
        running == 0 -> "No detectors running"
        ratio >= 1f -> "All $running detectors healthy"
        ratio >= 0.8f -> "Mostly healthy ($healthy of $running)"
        ratio >= 0.5f -> "Some issues ($healthy of $running healthy)"
        else -> "Needs attention ($healthy of $running healthy)"
    }
}

/** One error of the "Recent errors" list: detector errors first (newest first), then service errors. */
@Immutable
internal data class HealthErrorItem(
    val key: String,
    val source: String,
    val message: String,
    val timestamp: Long?,
    val recoverable: Boolean,
    val code: Int?,
    val detectorId: String?
)

/** Detectors with five or more consecutive failures are not expected to recover on their own. */
private const val UNRECOVERABLE_FAILURES = 5

internal fun healthErrorItems(
    detectorHealth: Map<String, DetectorHealthStatus>,
    recentErrors: List<ScanError>
): List<HealthErrorItem> {
    val out = ArrayList<HealthErrorItem>()
    detectorHealth.entries
        .filter { it.value.hasStandingError }
        .sortedByDescending { it.value.lastErrorTime ?: 0L }
        .forEach { (id, health) ->
            out += HealthErrorItem(
                key = "detector_error:$id",
                source = health.name,
                message = health.lastError.orEmpty(),
                timestamp = health.lastErrorTime,
                recoverable = health.consecutiveFailures < UNRECOVERABLE_FAILURES,
                code = null,
                detectorId = id
            )
        }
    // Stable, unique keys for service errors (identical entries get an occurrence suffix).
    val seen = HashMap<String, Int>()
    recentErrors.forEach { error ->
        val base = "service_error:${error.timestamp}:${error.subsystem}:${error.code}:${error.message.hashCode()}"
        val n = seen.getOrDefault(base, 0)
        seen[base] = n + 1
        out += HealthErrorItem(
            key = if (n == 0) base else "$base#$n",
            source = error.subsystem,
            message = error.message,
            timestamp = error.timestamp,
            recoverable = error.recoverable,
            code = error.code,
            detectorId = null
        )
    }
    return out
}

/** Count of errors in the last 24 h (detector last errors and service errors). */
internal fun errorsLast24h(items: List<HealthErrorItem>, now: Long): Int =
    items.count { (it.timestamp ?: 0L) >= now - DAY_MS }

private const val DAY_MS = 24L * 60 * 60 * 1000

/** "3 h 12 min", "4 min", "12 s". */
internal fun healthDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min"
        else -> "${s / 3600} h ${(s % 3600) / 60} min"
    }
}
