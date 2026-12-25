package com.flockyou.service

import android.app.*
import android.bluetooth.*
import android.content.*
import android.os.*
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.service.ScanningService.Companion.DETECTOR_STALE_THRESHOLD_MS
import com.flockyou.service.ScanningService.Companion.HEALTH_CHECK_INTERVAL_MS
import com.flockyou.service.ScanningService.Companion.MAX_CONSECUTIVE_FAILURES
import com.flockyou.service.ScanningService.Companion.currentSettings
import com.flockyou.service.ScanningService.Companion.detectorHealth
import com.flockyou.service.ScanningService.Companion.errorLog
import com.flockyou.service.ScanningService.Companion.isScanning
import com.flockyou.service.ScanningService.Companion.scanStatus
import com.flockyou.service.ScanningService.Companion.wifiStatus
import com.google.android.gms.location.*
import java.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Detector health, watchdog and periodic-job helpers of [ScanningService], extracted for
 * file-size management: health-check / throttle-cleanup / IPC-refresh / correlation jobs,
 * stalled-detector and critical-job restarts, detector health bookkeeping, the cellular
 * enable/disable toggle and the error log.
 *
 * `attemptDetectorRestart` stays in the class: it is `@Synchronized` on the service instance.
 */

private const val TAG = "ScanningService"

internal fun ScanningService.startHealthCheckJob() {
    healthCheckJob?.cancel()
    healthCheckJob = serviceScope.launch {
        while (isActive && isScanning.value) {
            delay(HEALTH_CHECK_INTERVAL_MS)
            performHealthCheck()
        }
    }
    Log.d(TAG, "Health check job started")
}

internal fun ScanningService.stopHealthCheckJob() {
    healthCheckJob?.cancel()
    healthCheckJob = null
    Log.d(TAG, "Health check job stopped")
}

internal fun ScanningService.startThrottleCleanup() {
    throttleCleanupJob?.cancel()
    throttleCleanupJob = serviceScope.launch {
        while (isActive) {
            delay(30_000)
            deduplicator.cleanup()
        }
    }
    Log.d(TAG, "Throttle cleanup job started")
}

internal fun ScanningService.stopThrottleCleanup() {
    throttleCleanupJob?.cancel()
    throttleCleanupJob = null
    Log.d(TAG, "Throttle cleanup job stopped")
}

internal fun ScanningService.startIpcRefreshJob() {
    ipcRefreshJob?.cancel()
    ipcRefreshJob = serviceScope.launch {
        while (isActive) {
            delay(IPC_REFRESH_INTERVAL_MS)
            if (ipcClients.isNotEmpty()) {
                broadcastAllSubsystemData()
            }
        }
    }
    Log.d(TAG, "IPC refresh job started")
}

internal fun ScanningService.stopIpcRefreshJob() {
    ipcRefreshJob?.cancel()
    ipcRefreshJob = null
    Log.d(TAG, "IPC refresh job stopped")
}

internal fun ScanningService.startCorrelationAnalysisJob() {
    correlationAnalysisJob?.cancel()
    correlationAnalysisJob = serviceScope.launch {
        delay(CORRELATION_ANALYSIS_INTERVAL_MS)

        while (isActive && isScanning.value) {
            try {
                val sinceTimestamp = System.currentTimeMillis() - 10 * 60 * 1000L
                val recentDetections = if (useEphemeralStorage) {
                    ephemeralRepository.getRecentDetections(sinceTimestamp).first()
                } else {
                    repository.getRecentDetections(sinceTimestamp).first()
                }

                // Sighting history alone can show a device following the user
                if (recentDetections.size >= 2 || crossDomainAnalyzer.hasSightingHistory) {
                    Log.d(TAG, "Running cross-domain correlation analysis on ${recentDetections.size} detections")

                    val result = crossDomainAnalyzer.analyzeCorrelations(
                        recentDetections = recentDetections,
                        timeWindowMs = 10 * 60 * 1000L,
                        ownKeys = ownDeviceKeysOrEmpty()
                    )

                    if (result.correlatedThreats.isNotEmpty()) {
                        Log.i(TAG, "Correlation analysis found ${result.correlatedThreats.size} correlated threats")

                        // Every CRITICAL correlation is offered (strongest first), not only the
                        // top one: a standing cluster must not hide a new IMSI-catcher combination.
                        // The gate lets a persisting or churning pattern alert once, not every pass.
                        result.correlatedThreats
                            .filter { it.combinedThreatLevel == ThreatLevel.CRITICAL }
                            .sortedByDescending { it.correlationScore }
                            .forEach { critical ->
                                if (crossDomainAnalyzer.shouldAlertForCorrelation(critical)) {
                                    alertUserOfCorrelation(critical)
                                }
                            }

                        broadcastCorrelationResults(result)
                        // Quiet trackers: one that joined a correlation gets its held-back alert
                        alertQuietedTrackersInCorrelations(result.correlatedThreats)
                    } else {
                        Log.d(TAG, "No cross-domain correlations detected")
                        // Tell clients too, so previously shown correlations clear
                        broadcastCorrelatedThreats()
                    }
                }

                crossDomainAnalyzer.cleanup()

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error in correlation analysis: ${e.message}", e)
            }

            delay(CORRELATION_ANALYSIS_INTERVAL_MS)
        }
    }
    Log.d(TAG, "Correlation analysis job started (interval: ${CORRELATION_ANALYSIS_INTERVAL_MS}ms)")
}

/** Keys of the devices the user marked as theirs; empty when they cannot be read, so nothing is left out. */
private suspend fun ScanningService.ownDeviceKeysOrEmpty(): Set<String> {
    if (!ScanningServiceState.isDatabaseAvailable.value) return emptySet()
    return try {
        com.flockyou.data.repository.OwnDeviceMatcher.keySet(
            com.flockyou.data.repository.FlockYouDatabase.getDatabase(this).ownDeviceDao().getAll()
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Own-device lookup failed, correlating without it: ${e.message}")
        emptySet()
    }
}

internal fun ScanningService.stopCorrelationAnalysisJob() {
    correlationAnalysisJob?.cancel()
    correlationAnalysisJob = null
    Log.d(TAG, "Correlation analysis job stopped")
}

/**
 * Perform a health check on all detectors and attempt to restart any that are stalled.
 */
internal fun ScanningService.performHealthCheck() {
    val now = System.currentTimeMillis()
    // Read-only snapshot. Every write below goes through updateDetectorHealth() so that
    // concurrent success/error callbacks and the restartCount increment done by
    // attemptDetectorRestart() are not overwritten by a stale copy at the end.
    val currentHealth = detectorHealth.value

    for ((detectorName, status) in currentHealth) {
        if (!status.isRunning) continue
        // BLE "success" means an advertisement was received; a quiet area legitimately has
        // none for minutes. BLE is judged on its scan heartbeat below instead.
        if (detectorName == DetectorHealthStatus.DETECTOR_BLE) continue
        // Device idle: the system refuses WiFi scans, so no results is not a stall
        if (WifiIdleStallGuard.excusesStall(detectorName, now)) continue
        // WiFi switched off, or no location permission: no results either, and a restart
        // cannot help. The loop picks scanning up again by itself. A loop restarted a moment
        // ago gets time to deliver (Android allows 4 scans per 2 minutes).
        if (detectorName == DetectorHealthStatus.DETECTOR_WIFI &&
            (!WifiRestartPolicy.canHelp(wifiStatus.value, isDeviceIdle(), WifiMonitorGate.ownsRadio) ||
                WifiRestartPolicy.settling(status.lastRestartTime, now))
        ) continue

        val lastSuccess = status.lastSuccessfulScan
        if (lastSuccess != null && (now - lastSuccess) > DETECTOR_STALE_THRESHOLD_MS) {
            Log.w(TAG, "Detector $detectorName appears stalled (no scan in ${(now - lastSuccess) / 1000}s)")
            restartStalledDetector(detectorName)
        }
    }

    // BLE: stalled when the scan loop stops starting scans while BLE is enabled. Scan
    // failures are reported through onScanFailed -> handleDetectorError.
    val bleEnabled = isScanning.value && currentSettings.value.enableBle &&
        bluetoothAdapter?.isEnabled == true && hasBluetoothPermissions()
    if (bleEnabled && DetectorRestartPolicy.isBleHeartbeatStale(lastBleScanStartTime, now, maxBleCycleMs())) {
        Log.w(TAG, "BLE scan heartbeat missing for ${(now - lastBleScanStartTime) / 1000}s")
        restartStalledDetector(DetectorHealthStatus.DETECTOR_BLE)
    }

    broadcastDetectorHealth()

    // === CRITICAL JOB WATCHDOG ===
    checkAndRestartCriticalJobs()
}

/** Deep doze: the system refuses WiFi scans (see [WifiIdleScanPolicy]). */
internal fun ScanningService.isDeviceIdle(): Boolean = try {
    (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isDeviceIdleMode == true
} catch (e: Exception) {
    false
}

/** Longest expected BLE scan cycle (scan + cooldown) with the largest battery multipliers. */
internal fun ScanningService.maxBleCycleMs(): Long {
    val cfg = currentSettings.value
    val duration = maxOf(cfg.bleScanDuration, scannerModeHelper.getRecommendedBleScanDuration())
    return ((duration + cfg.bleCooldown) * 2.5).toLong()
}

internal fun ScanningService.restartStalledDetector(detectorName: String) {
    updateDetectorHealth(detectorName) {
        it.copy(isHealthy = false, consecutiveFailures = it.consecutiveFailures + 1)
    }
    val status = detectorHealth.value[detectorName] ?: return
    if (DetectorRestartPolicy.canRestart(status)) {
        attemptDetectorRestart(detectorName)
    } else {
        reportRestartBudgetExhaustedOnce(detectorName)
    }
}

/** Log (and add to the error log) that a detector is out of restarts - once per exhaustion. */
internal fun ScanningService.reportRestartBudgetExhaustedOnce(detectorName: String) {
    var report = false
    updateDetectorHealth(detectorName) { current ->
        report = DetectorRestartPolicy.shouldReportExhaustion(current)
        if (report) current.copy(restartBudgetExhaustedReported = true) else current
    }
    if (report) {
        logError(
            detectorName, -1,
            "Detector failed after ${DetectorRestartPolicy.MAX_RESTART_ATTEMPTS} restart attempts; " +
                "not restarting again until it recovers",
            recoverable = false
        )
    }
}

internal fun ScanningService.checkAndRestartCriticalJobs() {
    if (isScanning.value && (scanJob == null || scanJob?.isActive != true)) {
        Log.w(TAG, "WATCHDOG: Main scan job stopped unexpectedly, restarting...")
        restartScanningLoopIfNeeded()
    }

    // Only while scanning with cellular enabled - otherwise this resurrected cellular
    // monitoring that the user had switched off.
    if (cellularMonitor != null && isScanning.value && currentSettings.value.enableCellular) {
        if (cellularAnomalyJob == null || cellularAnomalyJob?.isActive != true) {
            Log.w(TAG, "WATCHDOG: Cellular anomaly job stopped, restarting...")
            restartCellularMonitoringJobs()
        }
    }

    if (broadcastSettingsJob == null || broadcastSettingsJob?.isActive != true) {
        Log.w(TAG, "WATCHDOG: Broadcast settings job stopped, restarting...")
        restartSettingsCollectionJobs()
    }

    if (ipcRefreshJob == null || ipcRefreshJob?.isActive != true) {
        Log.w(TAG, "WATCHDOG: IPC refresh job stopped, restarting...")
        startIpcRefreshJob()
    }

    if (throttleCleanupJob == null || throttleCleanupJob?.isActive != true) {
        Log.w(TAG, "WATCHDOG: Throttle cleanup job stopped, restarting...")
        startThrottleCleanup()
    }
}

internal fun ScanningService.restartCellularMonitoringJobs() {
    cellularAnomalyJob?.cancel()
    cellularStatusJob?.cancel()
    cellularHistoryJob?.cancel()
    cellularEventsJob?.cancel()

    try {
        startCellularMonitoring()
        Log.i(TAG, "Cellular monitoring jobs restarted")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to restart cellular monitoring jobs", e)
    }
}

internal fun ScanningService.restartSettingsCollectionJobs() {
    try {
        // Same collectors startScanning() installs. isRestart: the first emission is
        // diffed against what is already applied instead of re-running start-up effects.
        startSettingsCollectors(isRestart = isScanning.value)

        Log.i(TAG, "Settings collection jobs restarted")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to restart settings collection jobs", e)
    }
}

internal fun ScanningService.restartScanningLoopIfNeeded() {
    if (!isScanning.value) {
        Log.d(TAG, "Scanning is stopped, not restarting loop")
        return
    }

    Log.i(TAG, "Restarting scanning loop via full restart...")

    // Full stop first: startScanning() relaunches every subsystem collector, so anything
    // left running here would be duplicated (and its Job reference leaked).
    stopScanning()
    serviceScope.launch {
        delay(1000)
        // Honour a user stop that arrived during the delay: a user stop clears the
        // enabled flag, so only restart while the service is still meant to run.
        if (BootReceiver.isServiceEnabled(this@restartScanningLoopIfNeeded)) {
            startScanning()
        } else {
            Log.d(TAG, "Service disabled during loop restart delay - not restarting")
            scanStatus.value = ScanStatus.Idle
        }
    }
}

internal fun ScanningService.handleDetectorError(detectorName: String, error: String, recoverable: Boolean) {
    Log.e(TAG, "Detector error [$detectorName]: $error (recoverable=$recoverable)")

    updateDetectorHealth(detectorName) { current ->
        val newFailures = current.consecutiveFailures + 1
        current.copy(
            consecutiveFailures = newFailures,
            lastError = error,
            lastErrorTime = System.currentTimeMillis(),
            isHealthy = newFailures < MAX_CONSECUTIVE_FAILURES
        )
    }

    logError(detectorName, -1, error, recoverable)

    val currentStatus = detectorHealth.value[detectorName]
    if (recoverable && currentStatus != null &&
        currentStatus.consecutiveFailures < MAX_CONSECUTIVE_FAILURES) {
        if (DetectorRestartPolicy.canRestart(currentStatus)) {
            val delayMs = DetectorRestartPolicy.errorBackoffMs(currentStatus.consecutiveFailures)
            serviceScope.launch {
                delay(delayMs)
                // attemptDetectorRestart() re-checks scanning, the user's enable flags,
                // consent and build flags: they may have changed during the backoff.
                attemptDetectorRestart(detectorName)
            }
        } else {
            reportRestartBudgetExhaustedOnce(detectorName)
        }
    }

    broadcastDetectorHealth()
}

internal fun ScanningService.handleDetectorSuccess(detectorName: String) {
    val now = System.currentTimeMillis()
    updateDetectorHealth(detectorName) { current -> DetectorRestartPolicy.onSuccess(current, now) }
    broadcastDetectorHealth()
}

internal fun ScanningService.updateDetectorHealth(detectorName: String, transform: (DetectorHealthStatus) -> DetectorHealthStatus) {
    // Atomic read-modify-write (callbacks arrive from several detector threads)
    detectorHealth.update { current ->
        val existing = current[detectorName] ?: DetectorHealthStatus(name = detectorName)
        current + (detectorName to transform(existing))
    }
}

/**
 * Start a scanning session (or the service) with clean failure / restart bookkeeping.
 * Detectors that have already reported themselves running stay marked running (see
 * [DetectorHealthInit.reset]), so a late call cannot hide them from the watchdog.
 */
internal fun ScanningService.initializeDetectorHealth() {
    detectorHealth.update { current -> DetectorHealthInit.reset(current) }
    broadcastDetectorHealth()
}

/**
 * Whether [detectorName] is currently meant to run: scanning is on and the same user
 * settings, consent and build flags that gate its normal start (startScanning() and the
 * settings collectors) allow it.
 */
internal fun ScanningService.isDetectorEnabled(detectorName: String): Boolean {
    if (!isScanning.value) return false
    return when (detectorName) {
        DetectorHealthStatus.DETECTOR_ULTRASONIC ->
            com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED &&
                currentPrivacySettings.ultrasonicDetectionEnabled &&
                currentPrivacySettings.ultrasonicConsentAcknowledged
        DetectorHealthStatus.DETECTOR_RF_SIGNAL -> currentDetectionSettings.enableRfDetection
        DetectorHealthStatus.DETECTOR_GNSS -> currentDetectionSettings.enableGnssDetection
        DetectorHealthStatus.DETECTOR_CELLULAR -> currentSettings.value.enableCellular
        DetectorHealthStatus.DETECTOR_BLE -> currentSettings.value.enableBle
        DetectorHealthStatus.DETECTOR_WIFI -> currentSettings.value.enableWifi
        DetectorHealthStatus.DETECTOR_SATELLITE -> currentDetectionSettings.enableSatelliteDetection
        // Started unconditionally while scanning
        DetectorHealthStatus.DETECTOR_ROGUE_WIFI -> true
        else -> false
    }
}

internal fun ScanningService.logError(subsystem: String, code: Int, message: String, recoverable: Boolean = true) {
    val error = ScanError(
        subsystem = subsystem,
        code = code,
        message = message,
        recoverable = recoverable
    )
    Log.e(TAG, "[$subsystem] Error $code: $message")

    // Atomic: errors are logged concurrently from several scanner threads
    errorLog.update { current -> (listOf(error) + current).take(50) }
    broadcastErrorLog()
}

/**
 * The condition behind the [subsystem] errors with one of [codes] is over: take them out of
 * the error log (see [withoutResolved]). Other entries stay until the user clears them.
 */
internal fun ScanningService.resolveErrors(subsystem: String, codes: Set<Int>) {
    var changed = false
    errorLog.update { current ->
        val next = current.withoutResolved(subsystem, codes)
        changed = next.size != current.size
        if (changed) next else current
    }
    if (changed) broadcastErrorLog()
}

/**
 * Start or stop cellular monitoring when the enableCellular scan setting flips while scanning.
 */
internal fun ScanningService.applyCellularEnabledChange(wasEnabled: Boolean, isEnabled: Boolean) {
    if (wasEnabled == isEnabled || !isScanning.value) return
    if (isEnabled) {
        startCellularMonitoring()
        startShannonDiagMonitoring()
    } else {
        stopCellularMonitoring()
        stopShannonDiagMonitoring()
    }
}
