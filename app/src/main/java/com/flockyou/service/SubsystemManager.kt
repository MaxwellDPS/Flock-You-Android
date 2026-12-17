package com.flockyou.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flockyou.BuildConfig
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.data.model.*
import com.flockyou.detection.handler.SatelliteDetectionContext
import com.flockyou.detection.handler.SatelliteDetectionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.*

/**
 * Subsystem start/stop logic for ScanningService, extracted for file-size management.
 *
 * Contains the start/stop methods for all 7 detection subsystems:
 * - Cellular monitoring
 * - Satellite monitoring
 * - Rogue WiFi monitoring
 * - RF signal analysis
 * - Ultrasonic detection
 * - GNSS satellite monitoring
 * - Satellite connection notifications
 *
 * All functions here are extension functions on [ScanningService].
 *
 * Related files:
 * - ScanningService.kt: Service lifecycle, core scan loop
 * - ScanningServiceBroadcaster.kt: IPC broadcast methods
 * - DetectionProcessor.kt: Detection result handling
 */

private const val TAG = "ScanningService"

/** A stored joined-network finding suppresses an equal one for the same network this long. */
private const val JOINED_NETWORK_REPEAT_MS = 60 * 60_000L

// ==================== Cellular Monitoring ====================

/** How long a rate-limited cellular anomaly waits before it is evaluated again. */
private const val CELLULAR_DEFERRED_RETRY_MS = 10_000L

/** Cellular status right after start: Paused when location services are off. */
internal fun cellularStatusForLocationState(locationServicesOn: Boolean): SubsystemStatus =
    if (locationServicesOn) SubsystemStatus.Active
    else SubsystemStatus.Paused("Location services are off: Android reports no cell information")

internal fun ScanningService.isLocationServiceOn(): Boolean {
    val manager = getSystemService(android.content.Context.LOCATION_SERVICE) as? android.location.LocationManager
        ?: return true
    return androidx.core.location.LocationManagerCompat.isLocationEnabled(manager)
}

internal fun ScanningService.startCellularMonitoring() {
    if (!hasTelephonyPermissions()) {
        ScanningServiceState.cellularStatus.value = SubsystemStatus.PermissionDenied("READ_PHONE_STATE")
        Log.w(TAG, "Missing telephony permissions for cellular monitoring")
        return
    }
    // Cell info also needs precise location: without it CellularMonitor.startMonitoring()
    // returns early, and the status used to say Active all the same.
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) !=
        PackageManager.PERMISSION_GRANTED) {
        ScanningServiceState.cellularStatus.value = SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION")
        broadcastSubsystemStatus()
        Log.w(TAG, "Missing precise location permission for cellular monitoring")
        return
    }

    cellularMonitor?.startMonitoring()
    // With location services switched off Android hands out no cell info at all: the monitor
    // is registered and resumes by itself, but it sees nothing until location is back on.
    ScanningServiceState.cellularStatus.value = cellularStatusForLocationState(isLocationServiceOn())
    broadcastSubsystemStatus()
    Log.d(TAG, "Cellular monitoring started")

    // Collect cellular status updates
    cellularStatusJob = serviceScope.launch {
        // Per-SIM cell info report for the Cell info page; a child of this job, so it is
        // cancelled with it in stopCellularMonitoring()
        launch {
            cellularMonitor?.cellInfoReport?.collect { report ->
                ScanningServiceState.cellInfoReport.value = report
                broadcastCellularData()
            }
        }
        cellularMonitor?.cellStatus?.collect { status ->
            ScanningServiceState.cellStatus.value = status
            // A serving cell arrived: cell info is flowing (again)
            if (status != null && ScanningServiceState.cellularStatus.value is SubsystemStatus.Paused) {
                ScanningServiceState.cellularStatus.value = SubsystemStatus.Active
                broadcastSubsystemStatus()
            }
            broadcastCellularData()
        }
    }

    // Collect seen cell tower history
    cellularHistoryJob = serviceScope.launch {
        cellularMonitor?.seenCellTowers?.collect { towers ->
            ScanningServiceState.seenCellTowers.value = towers
            broadcastCellularData()
        }
    }

    // Collect cellular timeline events
    cellularEventsJob = serviceScope.launch {
        cellularMonitor?.cellularEvents?.collect { events ->
            ScanningServiceState.cellularEvents.value = events
            broadcastCellularData()
        }
    }

    // Collect cellular anomalies and convert to detections
    // ==================== Handler-Based Cellular Detection ====================
    // Delegate anomaly-to-detection conversion to CellularDetectionHandler for:
    // - Settings-based filtering (enabled patterns, thresholds)
    // - IMSI catcher score calculation
    // - AI prompt generation for cellular anomalies
    // Note: processedCellularAnomalyIds is now a class-level property to persist across restarts

    cellularAnomalyJob = serviceScope.launch {
        // Ids whose automation broadcast has been sent, so a deferred anomaly that is
        // evaluated again on a later emission is broadcast only once.
        val broadcastIds = HashSet<String>()
        // A deferred (rate limited) anomaly used to wait for the next change of the anomaly
        // list, which on a quiet network may never come. The retry tick runs the same pass
        // again a little later; passes never overlap because they share this collector.
        val retryTick = kotlinx.coroutines.flow.MutableStateFlow(0)
        var retryJob: kotlinx.coroutines.Job? = null
        val monitorAnomalies = cellularMonitor?.anomalies ?: return@launch
        kotlinx.coroutines.flow.combine(monitorAnomalies, retryTick) { list, _ -> list }.collect { anomalies ->
            ScanningServiceState.cellularAnomalies.value = anomalies
            broadcastCellularData()

            var anyDeferred = false
            for (anomaly in anomalies) {
                // Skip if already evaluated for good in this session
                if (anomaly.id in processedCellularAnomalyIds) {
                    continue
                }
                // Rebuilt from a stored detection after a process restart: already stored,
                // broadcast and alerted by the process that detected it
                if (cellularMonitor?.isRestoredAnomaly(anomaly.id) == true) {
                    processedCellularAnomalyIds.add(anomaly.id)
                    continue
                }

                // Send broadcast for automation apps, once per anomaly
                if (anomalyAllowed(cellularDetectionHandler.mapAnomalyToPattern(anomaly.type)) && broadcastIds.add(anomaly.id)) {
                    sendCellularAnomalyBroadcast(anomaly)
                }

                // The handler applies settings-based filtering and rate limiting. A rejected
                // anomaly (pattern disabled, severity too low) is final and marked processed;
                // a deferred one (rate limited) is evaluated again on the next emission.
                val evaluation = cellularDetectionHandler.evaluateAnomaly(anomaly)
                if (evaluation is com.flockyou.detection.handler.CellularEvaluation.Deferred) anyDeferred = true
                if (evaluation is com.flockyou.detection.handler.CellularEvaluation.Rejected) {
                    processedCellularAnomalyIds.add(anomaly.id)
                    cellularMonitor?.markAnomalyHandled(anomaly.id)
                }
                evaluation.detectionOrNull?.let { det ->
                    // Check if we already have this detection (use anomaly ID)
                    val detWithId = det.copy(macAddress = anomaly.id)
                    val existing = findStoredDetection(anomaly.id, null)
                    if (existing == null) {
                        try {
                            // Store enriched heuristics data for LLM analysis
                            anomaly.analysis?.let { analysis ->
                                enrichedDataCache.putCellular(detWithId.id, analysis)
                                Log.d(TAG, "Stored cellular heuristics for detection ${detWithId.id} (IMSI score: ${analysis.imsiCatcherScore})")
                            }

                            insertDetectionWithAnalysis(detWithId)
                            processedCellularAnomalyIds.add(anomaly.id)
                            cellularMonitor?.markAnomalyHandled(anomaly.id)

                            // Alert and vibrate for high-severity anomalies
                            if (det.threatLevel == ThreatLevel.CRITICAL ||
                                det.threatLevel == ThreatLevel.HIGH) {
                                alertUser(det)
                            }

                            ScanningServiceState.lastDetection.value = det
                            ScanningServiceState.detectionCount.value = storedDetectionCount()
                            broadcastLastDetection()
                            broadcastStateToClients()
                            broadcastDetectionRefresh()

                            if (BuildConfig.DEBUG) {
                                Log.w(TAG, "CELLULAR ANOMALY: ${anomaly.type.displayName} - ${anomaly.description}")
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving cellular detection: ${e.message}", e)
                        }
                    } else {
                        // Already stored (e.g. before a service restart): record the
                        // re-sighting instead of dropping it, then mark as processed
                        recordSubsystemResighting(existing, detWithId)
                        processedCellularAnomalyIds.add(anomaly.id)
                        cellularMonitor?.markAnomalyHandled(anomaly.id)
                    }
                }
            }
            // Keep the id sets bounded to the anomalies still in the (capped) list
            val currentIds = anomalies.map { it.id }.toSet()
            processedCellularAnomalyIds.retainAll(currentIds)
            broadcastIds.retainAll(currentIds)

            if (anyDeferred && retryJob?.isActive != true) {
                retryJob = launch {
                    kotlinx.coroutines.delay(CELLULAR_DEFERRED_RETRY_MS)
                    retryTick.value = retryTick.value + 1
                }
            }
        }
    }

    // Every location fix the service receives, starting with the last known one
    // (LocationFanout.kt). The fix's own time is passed, so the replay of a cached fix does
    // not make it fresh. Registering again (watchdog restart) replaces the listener.
    registerLocationListener(LocationFanout.KEY_CELLULAR) { loc ->
        cellularMonitor?.updateLocation(loc.latitude, loc.longitude, loc.fixElapsedRealtimeMs())
    }
}

/**
 * When [this] fix was taken, on the elapsedRealtime clock. Falls back to converting the
 * wall-clock fix time for providers that leave elapsedRealtimeNanos unset.
 */
internal fun android.location.Location.fixElapsedRealtimeMs(): Long {
    val nanos = elapsedRealtimeNanos
    if (nanos > 0L) return nanos / 1_000_000L
    val ageMs = (System.currentTimeMillis() - time).coerceAtLeast(0L)
    return android.os.SystemClock.elapsedRealtime() - ageMs
}

internal fun ScanningService.stopCellularMonitoring() {
    locationFanout.unregister(LocationFanout.KEY_CELLULAR)
    cellularAnomalyJob?.cancel()
    cellularAnomalyJob = null
    cellularStatusJob?.cancel()
    cellularStatusJob = null
    cellularHistoryJob?.cancel()
    cellularHistoryJob = null
    cellularEventsJob?.cancel()
    cellularEventsJob = null
    cellularMonitor?.stopMonitoring()
    Log.d(TAG, "Cellular monitoring stopped")
}

// ==================== Satellite Monitoring ====================

@SuppressLint("MissingPermission")
internal fun ScanningService.startSatelliteMonitoring() {
    if (!hasTelephonyPermissions()) {
        ScanningServiceState.satelliteStatus.value = SubsystemStatus.PermissionDenied("READ_PHONE_STATE")
        Log.w(TAG, "Missing telephony permissions for satellite monitoring")
        return
    }

    Log.d(TAG, "Starting satellite monitoring")
    ScanningServiceState.satelliteStatus.value = SubsystemStatus.Active
    broadcastSubsystemStatus()

    // The monitor is started at the end of this function, after the collectors below are
    // subscribed: `anomalies` is a SharedFlow without replay, so anything emitted during
    // startMonitoring() before the collector subscribed was lost.

    // Collect satellite state updates
    satelliteStateJob = serviceScope.launch {
        var wasSatelliteConnected = false
        satelliteMonitor?.satelliteState?.collect { state ->
            ScanningServiceState.satelliteState.value = state
            broadcastSatelliteData()
            Log.d(TAG, "Satellite state updated: connected=${state.isConnected}, type=${state.connectionType}")

            // Send/cancel satellite connection notification on state transitions
            if (state.isConnected && !wasSatelliteConnected) {
                sendSatelliteConnectionNotification(state)
            } else if (!state.isConnected && wasSatelliteConnected) {
                cancelSatelliteConnectionNotification()
            }
            wasSatelliteConnected = state.isConnected
        }
    }

    // Collect satellite anomalies
    // ==================== Handler-Based Satellite Detection ====================
    // Delegate anomaly-to-detection conversion to SatelliteDetectionHandler for:
    // - Settings-based filtering (enabled patterns, thresholds)
    // - NTN parameter analysis and timing validation
    // - Device type classification (SATELLITE_NTN vs STINGRAY_IMSI)
    // - AI prompt generation for satellite anomalies
    // UNDISPATCHED: runs up to the collect() subscription before launch() returns
    satelliteAnomalyJob = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        satelliteMonitor?.anomalies?.collect { anomaly ->
            Log.d(TAG, "Satellite anomaly detected: ${anomaly.type} - ${anomaly.severity}")

            // Send broadcast for automation apps (not for a switched-off pattern / protocol)
            if (currentDetectionSettings.enableSatelliteDetection &&
                anomalyAllowed(satelliteDetectionHandler.mapAnomalyTypeToPattern(anomaly.type))) {
                sendSatelliteAnomalyBroadcast(anomaly)
            }

            // Add to anomaly list
            val currentAnomalies = ScanningServiceState.satelliteAnomalies.value.toMutableList()
            currentAnomalies.add(0, anomaly)
            if (currentAnomalies.size > 100) {
                currentAnomalies.removeAt(currentAnomalies.lastIndex)
            }
            ScanningServiceState.satelliteAnomalies.value = currentAnomalies
            broadcastSatelliteData()

            // Convert anomaly to detection using the handler
            // The handler implements settings-based filtering, NTN analysis,
            // and proper device type classification (SATELLITE_NTN vs STINGRAY_IMSI)
            val connectionState = satelliteMonitor?.satelliteState?.value
                ?: com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState()

            val detection = processSatelliteWithHandler(anomaly, connectionState)
            if (detection != null) {
                handleDetection(detection)
            }
        }
    }

    // Collectors are subscribed - now start the monitor
    satelliteMonitor?.startMonitoring()
}

internal fun ScanningService.stopSatelliteMonitoring() {
    satelliteStateJob?.cancel()
    satelliteStateJob = null
    satelliteAnomalyJob?.cancel()
    satelliteAnomalyJob = null
    satelliteMonitor?.stopMonitoring()
    Log.d(TAG, "Satellite monitoring stopped")
}

/**
 * Legacy method for converting satellite anomalies to detections.
 *
 * @deprecated Use [processSatelliteWithHandler] instead, which delegates to
 * [SatelliteDetectionHandler] for more comprehensive analysis including:
 * - Settings-based pattern filtering
 * - NTN parameter validation
 * - Proper device type classification (SATELLITE_NTN vs STINGRAY_IMSI)
 * - AI prompt generation
 *
 * TODO: Remove this method once all callers are migrated to the handler.
 */
@Deprecated(
    message = "Use processSatelliteWithHandler for handler-based detection",
    replaceWith = ReplaceWith("processSatelliteWithHandler(anomaly, connectionState)")
)
internal fun ScanningService.satelliteAnomalyToDetection(anomaly: com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly): Detection? {
    val threatLevel = when (anomaly.severity) {
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.HIGH -> ThreatLevel.HIGH
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.MEDIUM -> ThreatLevel.MEDIUM
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.LOW -> ThreatLevel.LOW
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.INFO -> ThreatLevel.LOW
    }

    val detectionMethod = when (anomaly.type) {
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF -> DetectionMethod.SAT_FORCED_HANDOFF
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> DetectionMethod.SAT_DOWNGRADE
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS,
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.NTN_BAND_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY,
        com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType.EPHEMERIS_MISMATCH -> DetectionMethod.SAT_TIMING_ANOMALY
        else -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
    }

    return Detection(
        id = UUID.randomUUID().toString(),
        timestamp = anomaly.timestamp,
        protocol = DetectionProtocol.CELLULAR,
        detectionMethod = detectionMethod,
        deviceType = DeviceType.STINGRAY_IMSI,
        deviceName = "\uD83D\uDEF0\uFE0F ${anomaly.type.name.replace("_", " ")}",
        rssi = -100, // Unknown for satellite
        signalStrength = SignalStrength.UNKNOWN,
        latitude = currentLocation?.latitude,
        longitude = currentLocation?.longitude,
        threatLevel = threatLevel,
        threatScore = when (anomaly.severity) {
            com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.CRITICAL -> 100
            com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.HIGH -> 80
            com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.MEDIUM -> 50
            com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.LOW -> 30
            com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.INFO -> 10
        },
        manufacturer = "Satellite Network",
        matchedPatterns = anomaly.description
    )
}

// ==================== Rogue WiFi Monitoring ====================

internal fun ScanningService.startRogueWifiMonitoring() {
    Log.d(TAG, "Starting rogue WiFi monitoring")

    rogueWifiMonitor?.startMonitoring()
    // Network-layer checks of the joined network; reports through rogueWifiMonitor's anomalies
    startJoinedNetworkMonitoring()

    // Collect status updates
    rogueWifiStatusJob = serviceScope.launch {
        rogueWifiMonitor?.wifiStatus?.collect { status ->
            ScanningServiceState.rogueWifiStatus.value = status
            broadcastRogueWifiData()
        }
    }

    // Collect suspicious networks
    suspiciousNetworksJob = serviceScope.launch {
        rogueWifiMonitor?.suspiciousNetworks?.collect { networks ->
            ScanningServiceState.suspiciousNetworks.value = networks
            broadcastRogueWifiData()
        }
    }

    // Collect events
    rogueWifiEventsJob = serviceScope.launch {
        rogueWifiMonitor?.wifiEvents?.collect { events ->
            ScanningServiceState.rogueWifiEvents.value = events
            broadcastRogueWifiData()
        }
    }

    // Collect anomalies and convert to detections
    rogueWifiAnomalyJob = serviceScope.launch {
        rogueWifiMonitor?.anomalies?.collect { anomalies ->
            ScanningServiceState.rogueWifiAnomalies.value = anomalies
            broadcastRogueWifiData()

            for (anomaly in anomalies) {
                // The StateFlow re-emits the whole list on every change: handle each anomaly
                // once, otherwise every emission re-sent the automation broadcast for all of
                // them and re-ran the storage lookup.
                if (!processedWifiAnomalyIds.add(anomaly.id)) continue
                rogueWifiMonitor?.markAnomalyHandled(anomaly.id)
                if (!anomalyAllowed(DetectionSettingsGate.wifiAnomalyPattern(anomaly.type.name))) continue

                // Send broadcast for automation apps
                sendWifiAnomalyBroadcast(anomaly)

                val detection = rogueWifiMonitor?.anomalyToDetection(anomaly)
                detection?.let { det ->
                    // Check if we already have this detection. A row that merely shares the
                    // SSID/BSSID but records a different anomaly kind, or a lower severity,
                    // must not swallow this one (e.g. an evil twin of a stored network).
                    val existing = findStoredDetection(det.macAddress, det.ssid)
                        ?.takeIf {
                            it.detectionMethod == det.detectionMethod &&
                                it.threatLevel.severity >= det.threatLevel.severity &&
                                // A joined-network finding is an event on a network the user
                                // keeps returning to (their own router): an old row for the
                                // same BSSID must not swallow a new incident
                                (anomaly.type !in JoinedNetworkReport.ANOMALY_TYPES ||
                                    det.timestamp - it.timestamp < JOINED_NETWORK_REPEAT_MS)
                        }

                    if (existing == null) {
                        try {
                            // Store enriched heuristics data for LLM analysis
                            anomaly.followingAnalysis?.let { analysis ->
                                enrichedDataCache.putWifiFollowing(det.id, analysis)
                                Log.d(TAG, "Stored WiFi following heuristics for detection ${det.id} (confidence: ${analysis.followingConfidence}%)")
                            }

                            insertDetectionWithAnalysis(det)

                            if (anomaly.severity == ThreatLevel.CRITICAL ||
                                anomaly.severity == ThreatLevel.HIGH) {
                                alertUser(det)
                            }

                            ScanningServiceState.lastDetection.value = det
                            ScanningServiceState.detectionCount.value = storedDetectionCount()
                            broadcastLastDetection()
                            broadcastStateToClients()
                            broadcastDetectionRefresh()

                            if (BuildConfig.DEBUG) {
                                Log.w(TAG, "WIFI ANOMALY: ${anomaly.type.displayName} - ${anomaly.description}")
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving WiFi detection: ${e.message}", e)
                        }
                    } else {
                        // A repeat report of a stored anomaly is a re-sighting: refresh last
                        // seen / seen count (RogueWifiResighting.kt) instead of dropping it
                        recordWifiAnomalyResighting(existing, det)
                    }
                }
            }
            // Keep the processed set bounded to the anomalies still in the list
            processedWifiAnomalyIds.retainAll(anomalies.map { it.id }.toSet())
        }
    }

    // Every location fix, starting with the last known one (LocationFanout.kt)
    registerLocationListener(LocationFanout.KEY_ROGUE_WIFI) { loc ->
        rogueWifiMonitor?.updateLocation(loc.latitude, loc.longitude, loc.fixElapsedRealtimeMs())
    }
}

internal fun ScanningService.stopRogueWifiMonitoring() {
    locationFanout.unregister(LocationFanout.KEY_ROGUE_WIFI)
    suspiciousNetworksJob?.cancel()
    suspiciousNetworksJob = null
    rogueWifiStatusJob?.cancel()
    rogueWifiStatusJob = null
    rogueWifiAnomalyJob?.cancel()
    rogueWifiAnomalyJob = null
    rogueWifiEventsJob?.cancel()
    rogueWifiEventsJob = null
    stopJoinedNetworkMonitoring()
    rogueWifiMonitor?.stopMonitoring()
    Log.d(TAG, "Rogue WiFi monitoring stopped")
}

// ==================== RF Signal Analysis ====================

internal fun ScanningService.startRfSignalAnalysis() {
    // Only start RF analysis if RF detection is enabled
    if (currentDetectionSettings?.enableRfDetection != true) {
        Log.d(TAG, "RF signal analysis disabled by settings, skipping")
        return
    }
    Log.d(TAG, "Starting RF signal analysis")

    rfSignalAnalyzer?.startMonitoring()

    // Collect status updates
    rfStatusJob = serviceScope.launch {
        rfSignalAnalyzer?.rfStatus?.collect { status ->
            ScanningServiceState.rfStatus.value = status
            broadcastRfData()
        }
    }

    // Collect events
    rfEventsJob = serviceScope.launch {
        rfSignalAnalyzer?.rfEvents?.collect { events ->
            ScanningServiceState.rfEvents.value = events
            broadcastRfData()
        }
    }

    // Collect detected drones
    rfDronesJob = serviceScope.launch {
        rfSignalAnalyzer?.dronesDetected?.collect { drones ->
            ScanningServiceState.detectedDrones.value = drones
            broadcastRfData()

            // Convert new drones to detections
            for (drone in drones) {
                val detection = rfSignalAnalyzer?.droneToDetection(drone)?.takeIf { patternAllows(it) }
                detection?.let { det ->
                    val existing = findStoredDetection(det.macAddress, null)
                    if (existing == null) {
                        try {
                            insertDetectionWithAnalysis(det)
                            alertUser(det)
                            ScanningServiceState.lastDetection.value = det
                            ScanningServiceState.detectionCount.value = storedDetectionCount()
                            broadcastLastDetection()
                            broadcastStateToClients()
                            broadcastDetectionRefresh()
                            Log.w(TAG, "DRONE DETECTED: ${drone.manufacturer} at ${drone.estimatedDistance}")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving drone detection: ${e.message}", e)
                        }
                    } else {
                        // Same drone still in range: advance last seen / seen count (DetectionProcessor.kt)
                        recordSubsystemResighting(existing, det)
                    }
                }
            }
        }
    }

    // Collect anomalies and convert to detections
    rfAnomalyJob = serviceScope.launch {
        rfSignalAnalyzer?.anomalies?.collect { anomalies ->
            ScanningServiceState.rfAnomalies.value = anomalies
            broadcastRfData()

            for (anomaly in anomalies) {
                // Handle each anomaly once (the StateFlow re-emits the whole list)
                if (!processedRfAnomalyIds.add(anomaly.id)) continue
                rfSignalAnalyzer?.markAnomalyHandled(anomaly.id)
                if (!anomalyAllowed(DetectionSettingsGate.rfAnomalyPattern(anomaly.type.name))) continue

                // Send broadcast for automation apps
                sendRfAnomalyBroadcast(anomaly)

                val detection = rfSignalAnalyzer?.anomalyToDetection(anomaly)?.let { raw ->
                    // RF detections carry no MAC/SSID, so the old lookup (SSID == device name)
                    // never matched and every emission inserted every anomaly again. Key the
                    // detection on the anomaly ID, like cellular and GNSS anomalies.
                    if (raw.macAddress == null) raw.copy(macAddress = anomaly.id) else raw
                }
                detection?.let { det ->
                    val existing = findStoredDetection(det.macAddress, null)
                    if (existing == null) {
                        try {
                            insertDetectionWithAnalysis(det)

                            if (anomaly.severity == ThreatLevel.CRITICAL ||
                                anomaly.severity == ThreatLevel.HIGH) {
                                alertUser(det)
                            }

                            ScanningServiceState.lastDetection.value = det
                            ScanningServiceState.detectionCount.value = storedDetectionCount()
                            broadcastLastDetection()
                            broadcastStateToClients()
                            broadcastDetectionRefresh()

                            if (BuildConfig.DEBUG) {
                                Log.w(TAG, "RF ANOMALY: ${anomaly.type.displayName} - ${anomaly.description}")
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving RF detection: ${e.message}", e)
                        }
                    } else {
                        recordSubsystemResighting(existing, det)
                    }
                }
            }
            processedRfAnomalyIds.retainAll(anomalies.map { it.id }.toSet())
        }
    }

    // Every location fix, starting with the last known one (LocationFanout.kt)
    registerLocationListener(LocationFanout.KEY_RF) { loc ->
        rfSignalAnalyzer?.updateLocation(loc.latitude, loc.longitude, loc.fixElapsedRealtimeMs())
    }
}

internal fun ScanningService.stopRfSignalAnalysis() {
    locationFanout.unregister(LocationFanout.KEY_RF)
    rfStatusJob?.cancel()
    rfStatusJob = null
    rfAnomalyJob?.cancel()
    rfAnomalyJob = null
    rfEventsJob?.cancel()
    rfEventsJob = null
    rfDronesJob?.cancel()
    rfDronesJob = null
    rfSignalAnalyzer?.stopMonitoring()
    Log.d(TAG, "RF signal analysis stopped")
}

// ==================== Ultrasonic Detection ====================

internal fun ScanningService.startUltrasonicDetection() {
    // Feature compiled out of this build (OEM_FEATURE_ULTRASONIC_ENABLED=false)
    if (!com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
        Log.d(TAG, "Ultrasonic detection disabled by build feature flag")
        return
    }

    // Double-check that user has opted in with consent
    if (!currentPrivacySettings.ultrasonicDetectionEnabled || !currentPrivacySettings.ultrasonicConsentAcknowledged) {
        Log.w(TAG, "Ultrasonic detection not enabled - user must opt-in via Privacy settings")
        return
    }

    if (!hasAudioPermissions()) {
        Log.w(TAG, "Missing audio permissions for ultrasonic detection")
        return
    }

    Log.d(TAG, "Starting ultrasonic beacon detection (user consented, audio encrypted in memory)")

    ultrasonicDetector?.startMonitoring()

    // Collect status updates
    ultrasonicStatusJob = serviceScope.launch {
        ultrasonicDetector?.status?.collect { status ->
            ScanningServiceState.ultrasonicStatus.value = status
            broadcastUltrasonicData()
        }
    }

    // Collect events
    ultrasonicEventsJob = serviceScope.launch {
        ultrasonicDetector?.events?.collect { events ->
            ScanningServiceState.ultrasonicEvents.value = events
            broadcastUltrasonicData()
        }
    }

    // Collect active beacons
    ultrasonicBeaconsJob = serviceScope.launch {
        ultrasonicDetector?.beaconsDetected?.collect { beacons ->
            ScanningServiceState.ultrasonicBeacons.value = beacons
            broadcastUltrasonicData()
        }
    }

    // Collect anomalies and convert to detections
    ultrasonicAnomalyJob = serviceScope.launch {
        ultrasonicDetector?.anomalies?.collect { anomalies ->
            ScanningServiceState.ultrasonicAnomalies.value = anomalies
            broadcastUltrasonicData()

            for (anomaly in anomalies) {
                // Handle each anomaly once (the StateFlow re-emits the whole list)
                if (!processedUltrasonicAnomalyIds.add(anomaly.id)) continue
                if (!anomalyAllowed(DetectionSettingsGate.ultrasonicAnomalyPattern(anomaly.type.name))) continue

                // Send broadcast for automation apps
                sendUltrasonicAnomalyBroadcast(anomaly)

                val detection = ultrasonicDetector?.anomalyToDetection(anomaly)?.let { raw ->
                    // Without a frequency there is no SSID key; fall back to the anomaly ID so
                    // the detection is stored once instead of on every emission.
                    if (raw.ssid == null && raw.macAddress == null) raw.copy(macAddress = anomaly.id) else raw
                }
                detection?.let { det ->
                    // Use frequency (or anomaly ID) as unique identifier
                    val existing = findStoredDetection(det.macAddress, det.ssid)
                    if (existing == null) {
                        try {
                            // Store enriched heuristics data for LLM analysis
                            anomaly.analysis?.let { analysis ->
                                enrichedDataCache.putUltrasonic(det.id, analysis)
                                Log.d(TAG, "Stored ultrasonic heuristics for detection ${det.id} (tracking likelihood: ${analysis.trackingLikelihood}%)")
                            }

                            insertDetectionWithAnalysis(det)

                            if (anomaly.severity == ThreatLevel.CRITICAL ||
                                anomaly.severity == ThreatLevel.HIGH) {
                                alertUser(det)
                            }

                            ScanningServiceState.lastDetection.value = det
                            ScanningServiceState.detectionCount.value = storedDetectionCount()
                            broadcastLastDetection()
                            broadcastStateToClients()
                            broadcastDetectionRefresh()

                            Log.w(TAG, "ULTRASONIC: ${anomaly.type.displayName} - ${anomaly.frequency}Hz")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving ultrasonic detection: ${e.message}", e)
                        }
                    } else {
                        // Same beacon frequency heard again: refresh last seen / count / analysis
                        recordSubsystemResighting(existing, det)
                    }
                }
                // Processed for good: the detector may now trim it from its bounded list
                ultrasonicDetector?.markAnomalyHandled(anomaly.id)
            }
            processedUltrasonicAnomalyIds.retainAll(anomalies.map { it.id }.toSet())
        }
    }

    // Every location fix, starting with the last known one (LocationFanout.kt)
    registerLocationListener(LocationFanout.KEY_ULTRASONIC) { loc ->
        ultrasonicDetector?.updateLocation(loc.latitude, loc.longitude, loc.fixElapsedRealtimeMs())
    }
}

internal fun ScanningService.stopUltrasonicDetection() {
    locationFanout.unregister(LocationFanout.KEY_ULTRASONIC)
    ultrasonicStatusJob?.cancel()
    ultrasonicStatusJob = null
    ultrasonicAnomalyJob?.cancel()
    ultrasonicAnomalyJob = null
    ultrasonicEventsJob?.cancel()
    ultrasonicEventsJob = null
    ultrasonicBeaconsJob?.cancel()
    ultrasonicBeaconsJob = null
    ultrasonicDetector?.stopMonitoring()
    Log.d(TAG, "Ultrasonic detection stopped")
}

// ==================== GNSS Satellite Monitoring ====================

@SuppressLint("MissingPermission")
internal fun ScanningService.startGnssMonitoring() {
    // Only start GNSS monitoring if enabled in settings
    if (currentDetectionSettings?.enableGnssDetection != true) {
        Log.d(TAG, "GNSS monitoring disabled by settings, skipping")
        ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.Disabled
        broadcastSubsystemStatus()
        return
    }

    if (!hasLocationPermissions()) {
        ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION")
        broadcastSubsystemStatus()
        Log.w(TAG, "Missing location permissions for GNSS monitoring")
        return
    }

    Log.d(TAG, "Starting GNSS satellite monitoring for spoofing/jamming detection")
    ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.Active
    broadcastSubsystemStatus()

    gnssSatelliteMonitor?.startMonitoring()

    // Collect status updates
    gnssStatusJob = serviceScope.launch {
        gnssSatelliteMonitor?.gnssStatus?.collect { status ->
            ScanningServiceState.gnssStatus.value = status
            broadcastGnssData()
        }
    }

    // Collect satellite info
    gnssSatellitesJob = serviceScope.launch {
        gnssSatelliteMonitor?.satellites?.collect { sats ->
            ScanningServiceState.gnssSatellites.value = sats
            broadcastGnssData()
        }
    }

    // Collect events
    gnssEventsJob = serviceScope.launch {
        gnssSatelliteMonitor?.events?.collect { events ->
            ScanningServiceState.gnssEvents.value = events
            broadcastGnssData()
        }
    }

    // Collect raw measurements
    gnssMeasurementsJob = serviceScope.launch {
        gnssSatelliteMonitor?.measurements?.collect { measurements ->
            ScanningServiceState.gnssMeasurements.value = measurements
            broadcastGnssData()
        }
    }

    // Collect anomalies and convert to detections
    // Note: processedGnssAnomalyIds is now a class-level property to persist across restarts

    gnssAnomalyJob = serviceScope.launch {
        gnssSatelliteMonitor?.anomalies?.collect { anomalies ->
            ScanningServiceState.gnssAnomalies.value = anomalies
            broadcastGnssData()

            for (anomaly in anomalies) {
                // Handle each anomaly once (the StateFlow re-emits the whole list); marking it
                // here also keeps a failed insert from re-sending the broadcast every emission
                if (!processedGnssAnomalyIds.add(anomaly.id)) continue
                if (!anomalyAllowed(DetectionSettingsGate.gnssAnomalyPattern(anomaly.type.name))) continue

                // Send broadcast for automation apps
                sendGnssAnomalyBroadcast(anomaly)

                val detection = gnssSatelliteMonitor?.anomalyToDetection(anomaly)
                detection?.let { det ->
                    // Use anomaly ID as unique identifier
                    val detWithId = det.copy(macAddress = anomaly.id)
                    val existing = findStoredDetection(anomaly.id, null)
                    if (existing == null) {
                        try {
                            // Store enriched heuristics data for LLM analysis
                            anomaly.analysis?.let { analysis ->
                                enrichedDataCache.putGnss(detWithId.id, analysis)
                                Log.d(TAG, "Stored GNSS heuristics for detection ${detWithId.id} (spoofing: ${analysis.spoofingLikelihood}%, jamming: ${analysis.jammingLikelihood}%)")
                            }

                            insertDetectionWithAnalysis(detWithId)

                            if (anomaly.severity == ThreatLevel.CRITICAL ||
                                anomaly.severity == ThreatLevel.HIGH) {
                                alertUser(det)
                            }

                            ScanningServiceState.lastDetection.value = det
                            ScanningServiceState.detectionCount.value = storedDetectionCount()
                            broadcastLastDetection()
                            broadcastStateToClients()
                            broadcastDetectionRefresh()

                            Log.w(TAG, "GNSS: ${anomaly.type.displayName} - ${anomaly.description}")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving GNSS detection: ${e.message}", e)
                        }
                    } else {
                        recordSubsystemResighting(existing, detWithId)
                    }
                }
            }
            // Keep the processed set bounded to the anomalies still in the list
            processedGnssAnomalyIds.retainAll(anomalies.map { it.id }.toSet())
        }
    }

    // Every location fix, starting with the last known one (LocationFanout.kt)
    registerLocationListener(LocationFanout.KEY_GNSS) { loc ->
        gnssSatelliteMonitor?.updateLocation(loc.latitude, loc.longitude)
    }
}

internal fun ScanningService.stopGnssMonitoring() {
    locationFanout.unregister(LocationFanout.KEY_GNSS)
    gnssStatusJob?.cancel()
    gnssStatusJob = null
    gnssAnomalyJob?.cancel()
    gnssAnomalyJob = null
    gnssEventsJob?.cancel()
    gnssEventsJob = null
    gnssSatellitesJob?.cancel()
    gnssSatellitesJob = null
    gnssMeasurementsJob?.cancel()
    gnssMeasurementsJob = null
    gnssSatelliteMonitor?.stopMonitoring()
    ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.Idle
    broadcastSubsystemStatus()
    Log.d(TAG, "GNSS monitoring stopped")
}

// ==================== Satellite Connection Notifications ====================

internal fun ScanningService.sendSatelliteConnectionNotification(state: com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState) {
    val providerName = when (state.provider) {
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.STARLINK -> "Starlink"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.SKYLO -> "Skylo"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.GLOBALSTAR -> "Globalstar"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.AST_SPACEMOBILE -> "AST SpaceMobile"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.LYNK -> "Lynk"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.IRIDIUM -> "Iridium"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.INMARSAT -> "Inmarsat"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.UNKNOWN -> state.networkName ?: "Unknown"
    }
    val connectionTypeName = when (state.connectionType) {
        com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType.T_MOBILE_STARLINK -> "T-Mobile Satellite"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType.SKYLO_NTN -> "Skylo NTN"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType.GENERIC_NTN -> "NTN"
        com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType.PROPRIETARY -> "Proprietary Satellite"
        else -> "Satellite"
    }

    val pendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )

    val notification = NotificationCompat.Builder(this, ScanningService.CHANNEL_ID)
        .setContentTitle("Satellite Connection Active")
        .setContentText("Connected to $providerName via $connectionTypeName")
        .setSmallIcon(R.drawable.ic_radar)
        .setContentIntent(pendingIntent)
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setOngoing(true)
        .build()

    val notificationManager = getSystemService(NotificationManager::class.java)
    notificationManager.notify(ScanningService.SATELLITE_CONNECTION_NOTIF_ID, notification)
}

internal fun ScanningService.cancelSatelliteConnectionNotification() {
    val notificationManager = getSystemService(NotificationManager::class.java)
    notificationManager.cancel(ScanningService.SATELLITE_CONNECTION_NOTIF_ID)
}

// ==================== Permission Checks ====================

internal fun ScanningService.hasTelephonyPermissions(): Boolean {
    return ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.READ_PHONE_STATE
    ) == PackageManager.PERMISSION_GRANTED
}

internal fun ScanningService.hasAudioPermissions(): Boolean {
    return ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED
}

// ==================== Shannon SDM Diagnostic Monitoring (OEM Only) ====================

internal fun ScanningService.startShannonDiagMonitoring() {
    // Guard: feature flag + runtime capability
    if (!com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED) {
        return
    }

    // Build flag, device, the user's modem diagnostics switch and the cellular master switch
    // (the diag node is part of cellular monitoring: it is not opened, and raises no STINGRAY
    // alerts, while cellular scanning is off). ShannonSwitchPolicy has the whole table.
    val capability = com.flockyou.shannon.ShannonCapabilityDetector.detect()
    val decision = com.flockyou.shannon.ShannonSwitchPolicy.decide(
        featureEnabled = true,
        cellularEnabled = ScanningServiceState.currentSettings.value.enableCellular,
        userEnabled = ScanningServiceState.shannonUserEnabled,
        capability = capability
    )
    if (decision != com.flockyou.shannon.ShannonSwitchPolicy.Decision.RUN) {
        Log.d(TAG, "Shannon diagnostics not started: $decision (${capability.displayName})")
        // Never leave a session running that this decision says must not run
        shannonStatusJob?.cancel()
        shannonStatusJob = null
        shannonAnomalyJob?.cancel()
        shannonAnomalyJob = null
        shannonSessionWanted = false
        shannonDiagMonitor?.stopMonitoring()
        ScanningServiceState.shannonDiagStatus.value = shannonSubsystemStatusFor(decision, capability)
        ScanningServiceState.shannonStatusReport.value =
            com.flockyou.shannon.ShannonSwitchPolicy.report(decision, capability)
        broadcastSubsystemStatus()
        return
    }

    // Called again when cellular or the switch is re-enabled; never run two sets of collectors
    shannonStatusJob?.cancel()
    shannonAnomalyJob?.cancel()

    shannonSessionWanted = true
    shannonDiagMonitor?.startMonitoring()
    ScanningServiceState.shannonDiagStatus.value = SubsystemStatus.Active
    ScanningServiceState.shannonStatusReport.value =
        com.flockyou.shannon.ShannonStatusReport(com.flockyou.shannon.ShannonStatusReport.State.STARTING)
    broadcastSubsystemStatus()
    Log.i(TAG, "Shannon SDM diagnostic monitoring started")

    // Collect Shannon status updates
    shannonStatusJob = serviceScope.launch {
        val monitor = shannonDiagMonitor ?: return@launch
        // Decoder counters; a child of this job, so it is cancelled with it on stop. They
        // change on every read, so the push to clients is throttled (periodic refresh catches up).
        launch {
            monitor.statistics.collect { stats ->
                ScanningServiceState.shannonStatistics.value = stats
                broadcastShannonStatisticsThrottled()
            }
        }
        monitor.status.combine(monitor.statusDetail) { status, detail -> status to detail }.collect { (status, detail) ->
            // A stop cancels this job, but an emission already in flight would overwrite the
            // "off" status the stop just published
            if (!shannonSessionWanted) return@collect
            ScanningServiceState.shannonStatusReport.value =
                com.flockyou.shannon.ShannonStatusReport.fromMonitor(status, detail)
            ScanningServiceState.shannonDiagStatus.value = when (status) {
                com.flockyou.shannon.ShannonDiagStatus.ACTIVE -> SubsystemStatus.Active
                com.flockyou.shannon.ShannonDiagStatus.READ_ONLY -> SubsystemStatus.Active
                com.flockyou.shannon.ShannonDiagStatus.STARTING -> SubsystemStatus.Active
                com.flockyou.shannon.ShannonDiagStatus.IDLE -> SubsystemStatus.Idle
                // The monitor keeps retrying in these states; the message says why it is not capturing
                com.flockyou.shannon.ShannonDiagStatus.RECONNECTING -> SubsystemStatus.Error(-4, detail ?: "Reconnecting")
                com.flockyou.shannon.ShannonDiagStatus.NO_WRITE_ACCESS -> SubsystemStatus.Error(-3, detail ?: "No write access")
                com.flockyou.shannon.ShannonDiagStatus.NO_DATA -> SubsystemStatus.Error(-5, detail ?: "No data from modem")
                com.flockyou.shannon.ShannonDiagStatus.UNAVAILABLE -> SubsystemStatus.Error(-1, detail ?: "Unavailable")
                com.flockyou.shannon.ShannonDiagStatus.ERROR -> SubsystemStatus.Error(-2, detail ?: "Error")
            }
            broadcastSubsystemStatus()
        }
    }

    // Collect Shannon anomalies and convert to detections
    shannonAnomalyJob = serviceScope.launch {
        shannonDiagMonitor?.anomalies?.collect { anomalies ->
            ScanningServiceState.shannonAnomalies.value = anomalies
            broadcastShannonData()

            for (anomaly in anomalies) {
                // Evaluate each anomaly once. The handler has no rate limit, so a null result
                // (cellular detection or the SDM pattern disabled) is final; marking it here
                // stops the broadcast from being re-sent on every emission.
                if (!processedShannonAnomalyIds.add(anomaly.id)) continue

                // Send broadcast for automation apps
                if (anomalyAllowed(DetectionSettingsGate.shannonAnomalyPattern(anomaly.type.name))) broadcastShannonAnomaly(anomaly)

                // Convert to detection via handler
                val detection = cellularDetectionHandler.convertShannonAnomalyToDetection(
                    anomaly = anomaly,
                    latitude = currentLocation?.latitude,
                    longitude = currentLocation?.longitude
                )
                detection?.let { det ->
                    try {
                        insertDetectionWithAnalysis(det)

                        // Alert for CRITICAL/HIGH severity
                        if (det.threatLevel == com.flockyou.data.model.ThreatLevel.CRITICAL ||
                            det.threatLevel == com.flockyou.data.model.ThreatLevel.HIGH) {
                            alertUser(det)
                        }

                        ScanningServiceState.lastDetection.value = det
                        ScanningServiceState.detectionCount.value = storedDetectionCount()
                        broadcastLastDetection()
                        broadcastStateToClients()
                        broadcastDetectionRefresh()

                        if (BuildConfig.DEBUG) {
                            Log.w(TAG, "SHANNON SDM ANOMALY: ${anomaly.type.displayName} - ${anomaly.description}")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error saving Shannon detection: ${e.message}", e)
                    }
                }
            }
            // The monitor caps its list; keep the processed set to what is still in it
            processedShannonAnomalyIds.retainAll(anomalies.map { it.id }.toSet())
        }
    }
}

internal fun ScanningService.stopShannonDiagMonitoring() {
    shannonStatusJob?.cancel()
    shannonStatusJob = null
    shannonAnomalyJob?.cancel()
    shannonAnomalyJob = null
    shannonSessionWanted = false
    shannonDiagMonitor?.stopMonitoring()
    val featureEnabled = com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED
    // null = settings not read yet: not "off"
    val userEnabled = ScanningServiceState.shannonUserEnabled != false
    // "Off" rather than "Idle" when the user's own switch is what keeps it stopped
    ScanningServiceState.shannonDiagStatus.value =
        if (featureEnabled && !userEnabled) SubsystemStatus.Disabled else SubsystemStatus.Idle
    ScanningServiceState.shannonStatistics.value = null
    ScanningServiceState.shannonStatusReport.value = com.flockyou.shannon.ShannonStatusReport.stopped(
        featureEnabled = featureEnabled,
        cellularEnabled = ScanningServiceState.currentSettings.value.enableCellular,
        userEnabled = userEnabled
    )
    broadcastSubsystemStatus()
    broadcastShannonData()
    Log.d(TAG, "Shannon SDM diagnostic monitoring stopped")
}

internal fun ScanningService.hasLocationPermissions(): Boolean {
    return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
}

internal fun ScanningService.hasBluetoothPermissions(): Boolean {
    return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
    }
}
