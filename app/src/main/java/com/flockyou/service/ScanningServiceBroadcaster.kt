package com.flockyou.service

import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * IPC broadcast methods for ScanningService, extracted for file-size management.
 *
 * All functions here are extension functions on [ScanningService] so they have access
 * to the service's internal fields (ipcClients, serviceScope, threadingMonitor, etc.).
 *
 * Related files:
 * - ScanningService.kt: Service lifecycle, core scan loop
 * - ScanningServiceIpc.kt: IPC constants and client-side connection
 * - ScanningServiceState.kt: Shared state flows
 * - ScanningServiceModels.kt: Data classes
 */

private const val TAG = "ScanningService"

// ==================== Core IPC Helpers ====================

/**
 * Helper to broadcast a message to all IPC clients.
 * CopyOnWriteArrayList allows safe iteration while removing dead clients.
 */
internal inline fun ScanningService.broadcastToClients(createMessage: () -> Message) {
    val clients = pushClients()
    if (clients.isEmpty()) return
    val msg = createMessage()
    for (client in clients) {
        try {
            // Create a copy of the message for each client
            val clientMsg = Message.obtain(msg)
            client.send(clientMsg)
        } catch (e: RemoteException) {
            handleClientSendFailure(client, e, msg.what)
        }
    }
    msg.recycle()
}

/**
 * A send to an IPC client failed. The client is dropped only when its process is really gone.
 *
 * A DeadObjectException alone does not say that: the platform also raises it for a small
 * transaction that found no room in the receiver's Binder buffer ("remote process probably
 * died, but this could also be caused by running out of binder buffer space"), which is what a
 * frozen background UI process looks like. Evicting on that silenced a live UI until it
 * registered again, and clients only register when they connect or ask for the state. Other
 * RemoteExceptions - notably TransactionTooLargeException from one oversized payload - say
 * nothing about the client's health either.
 */
internal fun ScanningService.handleClientSendFailure(client: Messenger, e: RemoteException, what: Int? = null) {
    val binderAlive = try {
        client.binder.isBinderAlive
    } catch (ignored: Exception) {
        false
    }
    if (IpcClientEviction.shouldEvict(e is android.os.DeadObjectException, binderAlive)) {
        ipcClients.remove(client)
        markIpcClientVisible(client)
        dropAndroidAutoClient(client)
        threadingMonitor.updateIpcClientCount(ipcClients.size)
        Log.d(TAG, "Removed dead IPC client (remaining: ${ipcClients.size})")
    } else if (IpcPayloadLimits.firstSendFailure(what ?: -1)) {
        Log.w(TAG, "IPC send failed (message ${what ?: "?"}), keeping client registered: ${e.javaClass.simpleName} (logged once per message type)")
    }
}

/** When a failed send means the client is gone. Pure. */
internal object IpcClientEviction {
    fun shouldEvict(deadObjectException: Boolean, binderAlive: Boolean): Boolean = deadObjectException && !binderAlive
}

private enum class SendResult { OK, TOO_LARGE, DEAD }

private fun ScanningService.trySend(client: Messenger, what: Int, bundle: Bundle): SendResult {
    val msg = Message.obtain(null, what)
    msg.data = bundle
    return try {
        client.send(msg)
        SendResult.OK
    } catch (e: android.os.TransactionTooLargeException) {
        if (IpcPayloadLimits.firstTooLarge(what)) {
            Log.w(TAG, "IPC payload for message $what too large; sending a truncated one (logged once)")
        }
        SendResult.TOO_LARGE
    } catch (e: RemoteException) {
        handleClientSendFailure(client, e, what)
        if (e is android.os.DeadObjectException) SendResult.DEAD else SendResult.OK
    }
}

/**
 * Send one list-carrying message to [client]. [build] makes the payload with normal caps
 * (`truncated = false`) or with minimal caps after the normal one was rejected as too large,
 * so an oversized payload degrades to a short list instead of silently stopping updates.
 *
 * @return false if the client is gone (stop sending to it)
 */
internal fun ScanningService.sendBounded(client: Messenger, what: Int, build: (truncated: Boolean) -> Bundle): Boolean =
    when (trySend(client, what, build(false))) {
        SendResult.OK -> true
        SendResult.DEAD -> false
        SendResult.TOO_LARGE -> trySend(client, what, build(true)) != SendResult.DEAD
    }

/**
 * [broadcastBounded] by the rule of the sensor's coalescer ([SensorIpcPushes]): at once, then
 * once more at the end of the window for everything asked for inside it.
 */
internal fun ScanningService.broadcastCoalesced(what: Int, build: (truncated: Boolean) -> Bundle) {
    coalesced(sensorIpcPushes.of(what), force = false) { broadcastBounded(what, build) }
}

/** [sendBounded] to every registered client; the payload is built once per variant. */
internal fun ScanningService.broadcastBounded(what: Int, build: (truncated: Boolean) -> Bundle) {
    val clients = pushClients()
    if (clients.isEmpty()) return
    val full = build(false)
    var truncated: Bundle? = null
    for (client in clients) {
        if (trySend(client, what, full) == SendResult.TOO_LARGE) {
            val small = truncated ?: build(true).also { truncated = it }
            trySend(client, what, small)
        }
    }
}

// ==================== Bounded Payload Builders ====================

private fun toJson(value: Any?): String = ScanningServiceIpc.gson.toJson(value)

private fun cap(truncated: Boolean, normal: Int = IpcPayloadLimits.MAX_LIST_ITEMS): Int =
    if (truncated) IpcPayloadLimits.TRUNCATED_LIST_ITEMS else normal

private fun <T> boundedListJson(
    list: List<T>, truncated: Boolean, selector: IpcPayloadLimits.Selector<T>,
    normal: Int = IpcPayloadLimits.MAX_LIST_ITEMS, maxChars: Int = IpcPayloadLimits.MAX_JSON_CHARS
): String = IpcPayloadLimits.boundedJson(list, cap(truncated, normal), selector, maxChars) { toJson(it) }

/** Character budget of one list in a message that carries three (IpcPayloadLimits.perList). */
private val THIRD = IpcPayloadLimits.perList(3)

/**
 * Pure (no Android types) encoders for the sensor streams added for the sensor pages, so the
 * exact payloads can be unit tested (SensorIpcPayloadTest). Same Gson instance and the same
 * IpcPayloadLimits caps as every other list payload.
 */
internal object SensorIpcPayloads {
    /** Bounded JSON of a list ordered newest first; truncation keeps the newest items. */
    fun <T> newestFirstListJson(list: List<T>, truncated: Boolean, maxChars: Int = IpcPayloadLimits.MAX_JSON_CHARS): String =
        boundedListJson(list, truncated, IpcPayloadLimits.head(), maxChars = maxChars)

    /** JSON of a snapshot object; "null" for none, so the client clears its copy. */
    fun snapshotJson(value: Any?): String = toJson(value)

    fun cellInfoReportJson(report: com.flockyou.service.cellinfo.CellInfoReport?): String = snapshotJson(report)

    fun shannonStatisticsJson(stats: com.flockyou.shannon.ShannonDiagStatistics?): String = snapshotJson(stats)
}

// Orders: monitor anomaly lists are appended (oldest first) except GNSS and satellite
// (newest first); every event list and the error log are newest first.

private fun seenBleDevicesBundle(truncated: Boolean) = Bundle().apply {
    putString(ScanningServiceIpc.KEY_JSON_DATA,
        boundedListJson(ScanningServiceState.seenBleDevices.value, truncated, IpcPayloadLimits.newestBy { it.lastSeen }))
}

private fun seenWifiNetworksBundle(truncated: Boolean) = Bundle().apply {
    putString(ScanningServiceIpc.KEY_JSON_DATA,
        boundedListJson(ScanningServiceState.seenWifiNetworks.value, truncated, IpcPayloadLimits.newestBy { it.lastSeen }))
}

private fun cellularBundle(truncated: Boolean) = Bundle().apply {
    ScanningServiceState.cellStatus.value?.let { putString(ScanningServiceIpc.KEY_CELL_STATUS_JSON, toJson(it)) }
    putString(ScanningServiceIpc.KEY_SEEN_TOWERS_JSON,
        boundedListJson(ScanningServiceState.seenCellTowers.value, truncated, IpcPayloadLimits.newestBy { it.lastSeen }, maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_CELLULAR_ANOMALIES_JSON,
        boundedListJson(ScanningServiceState.cellularAnomalies.value, truncated, IpcPayloadLimits.tail(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_CELLULAR_EVENTS_JSON,
        boundedListJson(ScanningServiceState.cellularEvents.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    // Snapshot object, always sent (JSON "null" clears the client's copy after a purge)
    putString(ScanningServiceIpc.KEY_CELL_INFO_REPORT_JSON,
        SensorIpcPayloads.cellInfoReportJson(ScanningServiceState.cellInfoReport.value))
}

private fun satelliteBundle(truncated: Boolean) = Bundle().apply {
    ScanningServiceState.satelliteState.value?.let { putString(ScanningServiceIpc.KEY_SATELLITE_STATE_JSON, toJson(it)) }
    putString(ScanningServiceIpc.KEY_SATELLITE_ANOMALIES_JSON,
        boundedListJson(ScanningServiceState.satelliteAnomalies.value, truncated, IpcPayloadLimits.head()))
    putString(ScanningServiceIpc.KEY_SATELLITE_HISTORY_JSON,
        boundedListJson(ScanningServiceState.satelliteHistory.value, truncated, IpcPayloadLimits.tail()))
}

private fun rogueWifiBundle(truncated: Boolean) = Bundle().apply {
    ScanningServiceState.rogueWifiStatus.value?.let { putString(ScanningServiceIpc.KEY_ROGUE_WIFI_STATUS_JSON, toJson(it)) }
    putString(ScanningServiceIpc.KEY_ROGUE_WIFI_ANOMALIES_JSON,
        boundedListJson(ScanningServiceState.rogueWifiAnomalies.value, truncated, IpcPayloadLimits.tail(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_SUSPICIOUS_NETWORKS_JSON,
        boundedListJson(ScanningServiceState.suspiciousNetworks.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_ROGUE_WIFI_EVENTS_JSON,
        SensorIpcPayloads.newestFirstListJson(ScanningServiceState.rogueWifiEvents.value, truncated, THIRD))
}

private fun rfBundle(truncated: Boolean) = Bundle().apply {
    ScanningServiceState.rfStatus.value?.let { putString(ScanningServiceIpc.KEY_RF_STATUS_JSON, toJson(it)) }
    putString(ScanningServiceIpc.KEY_RF_ANOMALIES_JSON,
        boundedListJson(ScanningServiceState.rfAnomalies.value, truncated, IpcPayloadLimits.tail(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_DETECTED_DRONES_JSON,
        boundedListJson(ScanningServiceState.detectedDrones.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_RF_EVENTS_JSON,
        SensorIpcPayloads.newestFirstListJson(ScanningServiceState.rfEvents.value, truncated, THIRD))
}

private fun ultrasonicBundle(truncated: Boolean) = Bundle().apply {
    ScanningServiceState.ultrasonicStatus.value?.let { putString(ScanningServiceIpc.KEY_ULTRASONIC_STATUS_JSON, toJson(it)) }
    putString(ScanningServiceIpc.KEY_ULTRASONIC_ANOMALIES_JSON,
        boundedListJson(ScanningServiceState.ultrasonicAnomalies.value, truncated, IpcPayloadLimits.tail(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_ULTRASONIC_BEACONS_JSON,
        boundedListJson(ScanningServiceState.ultrasonicBeacons.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_ULTRASONIC_EVENTS_JSON,
        SensorIpcPayloads.newestFirstListJson(ScanningServiceState.ultrasonicEvents.value, truncated, THIRD))
}

private fun gnssBundle(truncated: Boolean) = Bundle().apply {
    ScanningServiceState.gnssStatus.value?.let { putString(ScanningServiceIpc.KEY_GNSS_STATUS_JSON, toJson(it)) }
    putString(ScanningServiceIpc.KEY_GNSS_SATELLITES_JSON,
        boundedListJson(ScanningServiceState.gnssSatellites.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_GNSS_ANOMALIES_JSON,
        boundedListJson(ScanningServiceState.gnssAnomalies.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    putString(ScanningServiceIpc.KEY_GNSS_EVENTS_JSON,
        boundedListJson(ScanningServiceState.gnssEvents.value, truncated, IpcPayloadLimits.head(), maxChars = THIRD))
    // Raw measurements are a snapshot object, not a growing list; dropped when truncating
    if (!truncated) {
        ScanningServiceState.gnssMeasurements.value?.let { putString(ScanningServiceIpc.KEY_GNSS_MEASUREMENTS_JSON, toJson(it)) }
    }
}

private fun shannonBundle(truncated: Boolean) = Bundle().apply {
    // ShannonDiagMonitor prepends anomalies: newest first
    putString(ScanningServiceIpc.KEY_SHANNON_ANOMALIES_JSON,
        SensorIpcPayloads.newestFirstListJson(ScanningServiceState.shannonAnomalies.value, truncated))
    putString(ScanningServiceIpc.KEY_SHANNON_STATISTICS_JSON,
        SensorIpcPayloads.shannonStatisticsJson(ScanningServiceState.shannonStatistics.value))
}

private fun adsbBundle(truncated: Boolean) = Bundle().apply {
    putString(ScanningServiceIpc.KEY_ADSB_SNAPSHOT_JSON,
        com.flockyou.adsb.live.AdsbIpc.json(ScanningServiceState.adsbLive.value, truncated) { toJson(it) })
}

/** Send the aircraft receiver snapshot to all registered IPC clients (at most once a second, by the caller). */
internal fun ScanningService.broadcastAdsbData() {
    broadcastBounded(ScanningServiceIpc.MSG_ADSB_DATA, ::adsbBundle)
}

private fun errorLogBundle(truncated: Boolean) = Bundle().apply {
    putString(ScanningServiceIpc.KEY_ERROR_LOG_JSON,
        boundedListJson(ScanningServiceState.errorLog.value, truncated, IpcPayloadLimits.head()))
}

private fun detectionsJson(detections: List<com.flockyou.data.model.Detection>, truncated: Boolean): String =
    boundedListJson(detections, truncated, IpcPayloadLimits.newestBy { it.lastSeenTimestamp }, IpcPayloadLimits.MAX_DETECTIONS)

// ==================== State & Lifecycle Broadcasts ====================

/**
 * Broadcast the basic state (scanning flag, counts, subsystem statuses) to all IPC clients.
 *
 * Only the basic state: this runs on every detection and every refresh, and used to resend
 * every list (and the all-client broadcasts inside sendAllDataToClient) once per client.
 * The lists are kept current by their own broadcasts and the periodic refreshes.
 */
internal fun ScanningService.broadcastStateToClients() {
    for (client in pushClients()) {
        try {
            sendBasicStateToClient(client)
        } catch (e: RemoteException) {
            handleClientSendFailure(client, e)
        }
    }
}

/** MSG_STATE_UPDATE only. */
private fun sendBasicStateToClient(client: Messenger) {
    val msg = Message.obtain(null, ScanningServiceIpc.MSG_STATE_UPDATE)
    msg.data = Bundle().apply {
        putBoolean(ScanningServiceIpc.KEY_IS_SCANNING, ScanningServiceState.isScanning.value)
        putInt(ScanningServiceIpc.KEY_DETECTION_COUNT, ScanningServiceState.detectionCount.value)
        putString(ScanningServiceIpc.KEY_SCAN_STATUS, ScanningServiceState.scanStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_BLE_STATUS, ScanningServiceState.bleStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_WIFI_STATUS, ScanningServiceState.wifiStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_LOCATION_STATUS, ScanningServiceState.locationStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_CELLULAR_STATUS, ScanningServiceState.cellularStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_SATELLITE_STATUS, ScanningServiceState.satelliteStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_GNSS_MONITOR_STATUS, ScanningServiceState.gnssMonitorStatus.value.toIpcString())
        putString(ScanningServiceIpc.KEY_SHANNON_STATUS, ScanningServiceState.shannonStatusReport.value.toIpcString())
    }
    client.send(msg)
}

/**
 * Full sync for one client (MSG_REQUEST_STATE): basic state plus every data set.
 *
 * @param request the data of the client's request; it may name the in-memory detection list
 *   the client holds (EphemeralSyncWire), which is then not sent again
 */
internal fun ScanningService.sendStateToClient(client: Messenger, request: Bundle? = null) {
    try {
        sendBasicStateToClient(client)
        sendAllDataToClient(client, request)
    } catch (e: RemoteException) {
        Log.e(TAG, "Failed to send state to client", e)
        handleClientSendFailure(client, e)
    }
}

/**
 * Send all complex data to a specific client.
 */
internal fun ScanningService.sendAllDataToClient(client: Messenger, request: Bundle? = null) {
    Log.d(TAG, "sendAllDataToClient() starting")
    try {
        // List payloads are capped (IpcPayloadLimits) and each kind is sent on its own, so
        // one oversized payload no longer aborts the rest of the initial sync.
        val bounded = listOf<Pair<Int, (Boolean) -> Bundle>>(
            ScanningServiceIpc.MSG_SEEN_BLE_DEVICES to ::seenBleDevicesBundle,
            ScanningServiceIpc.MSG_SEEN_WIFI_NETWORKS to ::seenWifiNetworksBundle,
            ScanningServiceIpc.MSG_CELLULAR_DATA to ::cellularBundle,
            ScanningServiceIpc.MSG_SATELLITE_DATA to ::satelliteBundle,
            ScanningServiceIpc.MSG_ROGUE_WIFI_DATA to ::rogueWifiBundle,
            ScanningServiceIpc.MSG_RF_DATA to ::rfBundle,
            ScanningServiceIpc.MSG_ULTRASONIC_DATA to ::ultrasonicBundle,
            ScanningServiceIpc.MSG_GNSS_DATA to ::gnssBundle,
            ScanningServiceIpc.MSG_SHANNON_DATA to ::shannonBundle,
            ScanningServiceIpc.MSG_ADSB_DATA to ::adsbBundle,
            ScanningServiceIpc.MSG_ERROR_LOG to ::errorLogBundle
        )
        for ((what, build) in bounded) {
            if (!sendBounded(client, what, build)) return // client is gone
        }

        // Send last detection
        val detectionMsg = Message.obtain(null, ScanningServiceIpc.MSG_LAST_DETECTION)
        detectionMsg.data = Bundle().apply {
            putString(ScanningServiceIpc.KEY_LAST_DETECTION_JSON, ScanningServiceState.lastDetection.value?.let { toJson(it) })
        }
        client.send(detectionMsg)

        // Send detector health
        val healthMsg = Message.obtain(null, ScanningServiceIpc.MSG_DETECTOR_HEALTH)
        healthMsg.data = Bundle().apply {
            putString(ScanningServiceIpc.KEY_DETECTOR_HEALTH_JSON, toJson(ScanningServiceState.detectorHealth.value))
        }
        client.send(healthMsg)

        // Send scan statistics (includes the WiFi throttle fields)
        val statsMsg = Message.obtain(null, ScanningServiceIpc.MSG_SCAN_STATS)
        statsMsg.data = Bundle().apply {
            putString(ScanningServiceIpc.KEY_SCAN_STATS_JSON, toJson(ScanningServiceState.scanStats.value))
            putString(ScanningServiceIpc.KEY_SCAN_CONFIG_JSON, toJson(ScanningServiceState.currentSettings.value))
            putBoolean(ScanningServiceIpc.KEY_LEARNING_MODE_ENABLED, ScanningServiceState.learningModeEnabled.value)
        }
        client.send(statsMsg)

        // Send threading data
        sendThreadingDataToClient(client)

        // Data that otherwise only arrives on change: battery mode, correlated threats and
        // the in-memory detection list (these go to every client; cheap and idempotent)
        broadcastBatteryState()
        broadcastServiceFlags()
        broadcastCorrelatedThreats()
        // The whole in-memory list, unless the client says it already holds the current one
        syncEphemeralDetectionsFor(request)
        // Android Auto reads only this list; without it a new client waited a full scan cycle
        broadcastActiveDetections()
    } catch (e: RemoteException) {
        Log.e(TAG, "Failed to send all data to client", e)
        handleClientSendFailure(client, e)
    }
}

/**
 * Send threading monitor data to a specific client.
 */
internal fun ScanningService.sendThreadingDataToClient(client: Messenger) {
    try {
        val systemState = threadingMonitor.systemState.value
        val scannerStates = threadingMonitor.scannerStates.value
        val alerts = threadingMonitor.threadingAlerts.value

        val msg = Message.obtain(null, ScanningServiceIpc.MSG_THREADING_DATA)
        msg.data = Bundle().apply {
            putString(ScanningServiceIpc.KEY_THREADING_SYSTEM_STATE_JSON, ScanningServiceIpc.gson.toJson(systemState))
            putString(ScanningServiceIpc.KEY_THREADING_SCANNER_STATES_JSON, ScanningServiceIpc.gson.toJson(scannerStates))
            putString(ScanningServiceIpc.KEY_THREADING_ALERTS_JSON, ScanningServiceIpc.gson.toJson(alerts))
        }
        client.send(msg)
    } catch (e: RemoteException) {
        Log.e(TAG, "Failed to send threading data to client", e)
    }
}

// ==================== Data Broadcasts ====================

/**
 * Broadcast scanning started to all registered IPC clients.
 */
internal fun ScanningService.broadcastScanningStarted() {
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_SCANNING_STARTED)
    }
}

/**
 * Broadcast scanning stopped to all registered IPC clients.
 */
internal fun ScanningService.broadcastScanningStopped() {
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_SCANNING_STOPPED)
    }
}

/**
 * Broadcast seen BLE devices to all registered IPC clients.
 */
internal fun ScanningService.broadcastSeenBleDevices() {
    broadcastBounded(ScanningServiceIpc.MSG_SEEN_BLE_DEVICES, ::seenBleDevicesBundle)
}

/**
 * Broadcast seen WiFi networks to all registered IPC clients.
 */
internal fun ScanningService.broadcastSeenWifiNetworks() {
    broadcastBounded(ScanningServiceIpc.MSG_SEEN_WIFI_NETWORKS, ::seenWifiNetworksBundle)
}

/**
 * Broadcast cellular monitoring data to all registered IPC clients.
 */
internal fun ScanningService.broadcastCellularData() {
    broadcastCoalesced(ScanningServiceIpc.MSG_CELLULAR_DATA, ::cellularBundle)
}

/**
 * Broadcast satellite monitoring data to all registered IPC clients.
 */
internal fun ScanningService.broadcastSatelliteData() {
    broadcastCoalesced(ScanningServiceIpc.MSG_SATELLITE_DATA, ::satelliteBundle)
}

/**
 * Broadcast rogue WiFi monitoring data to all registered IPC clients.
 */
internal fun ScanningService.broadcastRogueWifiData() {
    broadcastCoalesced(ScanningServiceIpc.MSG_ROGUE_WIFI_DATA, ::rogueWifiBundle)
}

/**
 * Broadcast RF signal analysis data to all registered IPC clients.
 */
internal fun ScanningService.broadcastRfData() {
    broadcastCoalesced(ScanningServiceIpc.MSG_RF_DATA, ::rfBundle)
}

/**
 * Broadcast ultrasonic detection data to all registered IPC clients.
 */
internal fun ScanningService.broadcastUltrasonicData() {
    broadcastCoalesced(ScanningServiceIpc.MSG_ULTRASONIC_DATA, ::ultrasonicBundle)
}

/**
 * Broadcast GNSS satellite monitoring data to all registered IPC clients.
 */
internal fun ScanningService.broadcastGnssData() {
    broadcastCoalesced(ScanningServiceIpc.MSG_GNSS_DATA, ::gnssBundle)
}

/**
 * Broadcast Shannon SDM anomalies and decoder statistics to all registered IPC clients.
 */
internal fun ScanningService.broadcastShannonData() {
    broadcastBounded(ScanningServiceIpc.MSG_SHANNON_DATA, ::shannonBundle)
}

/** Minimum spacing between pushes driven by Shannon statistics (they change on every read). */
private const val SHANNON_STATS_BROADCAST_MIN_INTERVAL_MS = 1000L

@Volatile
private var lastShannonStatsBroadcastMs = 0L

/**
 * [broadcastShannonData] for a statistics change, at most once per second. The counters move
 * on every chunk read from the diag node; the periodic refresh sends the latest value.
 */
internal fun ScanningService.broadcastShannonStatisticsThrottled() {
    if (pushClients().isEmpty()) return
    val now = android.os.SystemClock.elapsedRealtime()
    if (now - lastShannonStatsBroadcastMs < SHANNON_STATS_BROADCAST_MIN_INTERVAL_MS) return
    lastShannonStatsBroadcastMs = now
    broadcastShannonData()
}

/**
 * Run [send] by the rule of [coalescer] ([IpcPushCoalescer]): now, once at the end of the
 * window, or not at all when a scheduled send already covers the request.
 */
internal fun ScanningService.coalesced(coalescer: IpcPushCoalescer, force: Boolean, send: () -> Unit) {
    when (val action = coalescer.request(force)) {
        IpcPushCoalescer.Action.SendNow -> send()
        is IpcPushCoalescer.Action.SendLater -> serviceScope.launch {
            delay(action.delayMs)
            if (coalescer.trailingDue(action.token)) send()
        }
        IpcPushCoalescer.Action.Covered -> Unit
    }
}

/**
 * Broadcast last detection to all registered IPC clients.
 *
 * @param force false for a re-sighting of a known device: those arrive several times a second
 *   in a crowd and are coalesced (the newest one is sent at the end of the window). A new or
 *   escalated detection keeps the default and is sent at once.
 */
internal fun ScanningService.broadcastLastDetection(force: Boolean = true) {
    if (pushClients().isEmpty()) return
    coalesced(ipcPushes.lastDetection, force) {
        val json = ScanningServiceState.lastDetection.value?.let { ScanningServiceIpc.gson.toJson(it) }
        broadcastToClients {
            Message.obtain(null, ScanningServiceIpc.MSG_LAST_DETECTION).apply {
                data = Bundle().apply {
                    putString(ScanningServiceIpc.KEY_LAST_DETECTION_JSON, json)
                }
            }
        }
    }
}

/**
 * Broadcast detection refresh event to all IPC clients.
 * Notifies UI to reload detections from database.
 * Also broadcasts active detections list for cross-process clients like Android Auto.
 *
 * @param force false on the per-sighting paths (every handled detection and re-sighting):
 *   the event and the list are then coalesced instead of sent once per sighting. User
 *   actions, purges and new subsystem detections keep the default and are sent at once.
 */
internal fun ScanningService.broadcastDetectionRefresh(force: Boolean = true) {
    if (pushClients().isEmpty()) return
    coalesced(ipcPushes.refresh, force) {
        broadcastToClients {
            Message.obtain(null, ScanningServiceIpc.MSG_DETECTION_REFRESH)
        }
    }
    // Also broadcast active detections for cross-process clients (e.g., Android Auto)
    // that cannot access the database directly
    broadcastActiveDetections(force)
}

/**
 * Broadcast boost mode status to all IPC clients.
 * Used by Android Auto to know when boost mode is active.
 */
internal fun ScanningService.broadcastBoostStatus() {
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_BOOST_STATUS).apply {
            data = Bundle().apply {
                putBoolean(ScanningServiceIpc.KEY_BOOST_MODE_ACTIVE, isBoostModeActive)
            }
        }
    }
}

/**
 * Broadcast active detections list to all IPC clients.
 * Used by cross-process clients like Android Auto that cannot access the database directly.
 */
/**
 * @param force send now and whether or not the list changed (full sync, a client's request,
 *   user actions). Unforced pushes are coalesced and skipped when the list is unchanged
 *   ([IpcPushCoalescer], [DetectionListFingerprint]).
 */
internal fun ScanningService.broadcastActiveDetections(force: Boolean = true) {
    if (pushClients().isEmpty()) return
    coalesced(ipcPushes.activeList, force) {
        serviceScope.launch {
            try {
                // Snapshot and send under one lock: a later send never carries an older list
                ipcPushes.activeSendLock.withLock {
                    // In ephemeral mode (or with the database unavailable) detections only exist in RAM
                    val activeDetections = if (useEphemeralStorage) {
                        ephemeralRepository.activeDetections.first()
                    } else {
                        repository.activeDetections.first()
                    }
                    val fingerprint = DetectionListFingerprint.of(activeDetections)
                    if (!ipcPushes.activeDelivered.shouldDeliver(fingerprint, force)) return@withLock
                    broadcastBounded(ScanningServiceIpc.MSG_ACTIVE_DETECTIONS) { truncated ->
                        Bundle().apply {
                            putString(ScanningServiceIpc.KEY_ACTIVE_DETECTIONS_JSON, detectionsJson(activeDetections, truncated))
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error broadcasting active detections", e)
            }
        }
    }
}

/**
 * Reply to MSG_REQUEST_ENRICHED_DATA. EnrichedDataCache is per-process, so the UI process
 * asks the service for the entry. Always replies (no payload when missing/expired).
 */
internal fun ScanningService.sendEnrichedDataToClient(client: Messenger, detectionId: String?) {
    if (detectionId == null) return
    val msg = Message.obtain(null, ScanningServiceIpc.MSG_ENRICHED_DATA)
    val bundle = Bundle().apply { putString(ScanningServiceIpc.KEY_DETECTION_ID, detectionId) }
    try {
        enrichedDataCache.get(detectionId)?.let { data ->
            val json = ScanningServiceIpc.gson.toJson(data)
            bundle.putString(ScanningServiceIpc.KEY_ENRICHED_DATA_JSON, json)
            bundle.putString(ScanningServiceIpc.KEY_ENRICHED_DATA_CLASS, data.javaClass.name)
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to serialize enriched data for $detectionId", e)
    }
    msg.data = bundle
    try {
        client.send(msg)
    } catch (e: RemoteException) {
        handleClientSendFailure(client, e)
    }
}

/**
 * Broadcast error log to all registered IPC clients.
 */
internal fun ScanningService.broadcastErrorLog() {
    broadcastBounded(ScanningServiceIpc.MSG_ERROR_LOG, ::errorLogBundle)
}

/**
 * Broadcast scan statistics to all registered IPC clients.
 */
internal fun ScanningService.broadcastScanStats() {
    if (pushClients().isEmpty()) return
    val json = ScanningServiceIpc.gson.toJson(ScanningServiceState.scanStats.value)
    val configJson = ScanningServiceIpc.gson.toJson(ScanningServiceState.currentSettings.value)
    val learningMode = ScanningServiceState.learningModeEnabled.value
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_SCAN_STATS).apply {
            data = Bundle().apply {
                putString(ScanningServiceIpc.KEY_SCAN_STATS_JSON, json)
                putString(ScanningServiceIpc.KEY_SCAN_CONFIG_JSON, configJson)
                putBoolean(ScanningServiceIpc.KEY_LEARNING_MODE_ENABLED, learningMode)
            }
        }
    }
}

/**
 * Broadcast subsystem status updates to all registered IPC clients.
 * This should be called whenever any subsystem status changes.
 */
internal fun ScanningService.broadcastSubsystemStatus() {
    if (pushClients().isEmpty()) return
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_SUBSYSTEM_STATUS).apply {
            data = Bundle().apply {
                putString(ScanningServiceIpc.KEY_BLE_STATUS, ScanningServiceState.bleStatus.value.toIpcString())
                putString(ScanningServiceIpc.KEY_WIFI_STATUS, ScanningServiceState.wifiStatus.value.toIpcString())
                putString(ScanningServiceIpc.KEY_LOCATION_STATUS, ScanningServiceState.locationStatus.value.toIpcString())
                putString(ScanningServiceIpc.KEY_CELLULAR_STATUS, ScanningServiceState.cellularStatus.value.toIpcString())
                putString(ScanningServiceIpc.KEY_SATELLITE_STATUS, ScanningServiceState.satelliteStatus.value.toIpcString())
                putString(ScanningServiceIpc.KEY_GNSS_MONITOR_STATUS, ScanningServiceState.gnssMonitorStatus.value.toIpcString())
                putString(ScanningServiceIpc.KEY_SHANNON_STATUS, ScanningServiceState.shannonStatusReport.value.toIpcString())
            }
        }
    }
}

/**
 * Broadcast battery state to IPC clients.
 */
internal fun ScanningService.broadcastBatteryState() {
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_BATTERY_STATE).apply {
            data = Bundle().apply {
                putString(ScanningServiceIpc.KEY_BATTERY_MODE, ScanningServiceState.currentBatteryMode.value.id)
                putString(ScanningServiceIpc.KEY_BATTERY_MODE_NAME, ScanningServiceState.currentBatteryMode.value.displayName)
                putInt(ScanningServiceIpc.KEY_BATTERY_PERCENT, currentBatteryPercent)
                putBoolean(ScanningServiceIpc.KEY_BATTERY_CHARGING, isCharging)
            }
        }
    }
}

/**
 * Broadcast the Home flags (mic FGS refused, database available, high-activity devices,
 * Shannon diag status, WiFi monitor status, USB sniffer status) to IPC clients. Encoding
 * lives in [ServiceFlagsCodec].
 */
internal fun ScanningService.broadcastServiceFlags() {
    if (pushClients().isEmpty()) return
    val flags = ServiceFlags(
        microphoneForegroundRefused = ScanningServiceState.microphoneForegroundRefused.value,
        databaseAvailable = ScanningServiceState.isDatabaseAvailable.value,
        highActivityDevices = ScanningServiceState.highActivityDevices.value,
        shannonDiagStatus = ScanningServiceState.shannonDiagStatus.value,
        wifiMonitorStatus = ScanningServiceState.wifiMonitorStatus.value,
        espSnifferStatus = ScanningServiceState.espSnifferStatus.value
    )
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_SERVICE_FLAGS).apply {
            data = ServiceFlagsCodec.toBundle(flags)
        }
    }
}

/** Throttle state of [broadcastServiceFlagsThrottled]; one service per process. */
private object ServiceFlagsThrottle {
    const val MIN_INTERVAL_MS = 1_000L
    var lastSentMs = 0L
    var trailingJob: kotlinx.coroutines.Job? = null
}

/**
 * [broadcastServiceFlags] at most once per second, for state that can change in bursts
 * (sniffer board status, WiFi monitor status). A call inside the interval schedules one
 * trailing send at the end of it; that send reads the state then, so the last update is
 * never dropped and a change is delivered within a second.
 */
internal fun ScanningService.broadcastServiceFlagsThrottled() {
    val sendNow = synchronized(ServiceFlagsThrottle) {
        val now = android.os.SystemClock.elapsedRealtime()
        val wait = ServiceFlagsThrottle.lastSentMs + ServiceFlagsThrottle.MIN_INTERVAL_MS - now
        when {
            wait <= 0 && ServiceFlagsThrottle.trailingJob?.isActive != true -> {
                ServiceFlagsThrottle.lastSentMs = now
                true
            }
            ServiceFlagsThrottle.trailingJob?.isActive == true -> false
            else -> {
                ServiceFlagsThrottle.trailingJob = serviceScope.launch {
                    kotlinx.coroutines.delay(wait.coerceAtLeast(0L))
                    synchronized(ServiceFlagsThrottle) {
                        ServiceFlagsThrottle.lastSentMs = android.os.SystemClock.elapsedRealtime()
                    }
                    try {
                        broadcastServiceFlags()
                    } catch (e: Exception) {
                        Log.w(TAG, "Throttled service flags broadcast failed", e)
                    }
                }
                false
            }
        }
    }
    if (sendNow) {
        try {
            broadcastServiceFlags()
        } catch (e: Exception) {
            Log.w(TAG, "Service flags broadcast failed", e)
        }
    }
}

/**
 * Broadcast detector health status to all IPC clients.
 */
internal fun ScanningService.broadcastDetectorHealth() {
    if (pushClients().isEmpty()) return
    val healthJson = ScanningServiceIpc.gson.toJson(ScanningServiceState.detectorHealth.value)
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_DETECTOR_HEALTH).apply {
            data = Bundle().apply {
                putString(ScanningServiceIpc.KEY_DETECTOR_HEALTH_JSON, healthJson)
            }
        }
    }
}

/**
 * Broadcast threading monitor data to all registered IPC clients.
 */
internal fun ScanningService.broadcastThreadingData() {
    if (pushClients().isEmpty()) return
    val systemStateJson = ScanningServiceIpc.gson.toJson(threadingMonitor.systemState.value)
    val scannerStatesJson = ScanningServiceIpc.gson.toJson(threadingMonitor.scannerStates.value)
    val alertsJson = ScanningServiceIpc.gson.toJson(threadingMonitor.threadingAlerts.value)
    broadcastToClients {
        Message.obtain(null, ScanningServiceIpc.MSG_THREADING_DATA).apply {
            data = Bundle().apply {
                putString(ScanningServiceIpc.KEY_THREADING_SYSTEM_STATE_JSON, systemStateJson)
                putString(ScanningServiceIpc.KEY_THREADING_SCANNER_STATES_JSON, scannerStatesJson)
                putString(ScanningServiceIpc.KEY_THREADING_ALERTS_JSON, alertsJson)
            }
        }
    }
}

// ==================== Aggregate Broadcasts ====================

/**
 * Broadcast all data to IPC clients. Called periodically to keep clients in sync.
 */
internal fun ScanningService.broadcastAllDataToClients() {
    if (pushClients().isEmpty()) return
    broadcastStateToClients()
    broadcastSeenBleDevices()
    broadcastSeenWifiNetworks()
    broadcastCellularData()
    broadcastSatelliteData()
    broadcastRogueWifiData()
    broadcastRfData()
    broadcastUltrasonicData()
    broadcastGnssData()
    broadcastShannonData()
    broadcastLastDetection()
    broadcastActiveDetections()
    broadcastEphemeralDetections(force = true)
    broadcastCorrelatedThreats()
    broadcastBatteryState()
    broadcastServiceFlags()
    broadcastDetectorHealth()
}

/**
 * Broadcast all subsystem data to connected IPC clients.
 * Called periodically to ensure UI stays up-to-date.
 */
internal fun ScanningService.broadcastAllSubsystemData() {
    broadcastStateToClients()
    broadcastDetectorHealth()
    broadcastScanStats()
    broadcastSubsystemStatus()
    broadcastServiceFlags()
    broadcastSeenBleDevices()
    broadcastSeenWifiNetworks()
    broadcastCellularData()
    broadcastSatelliteData()
    broadcastRogueWifiData()
    broadcastRfData()
    broadcastUltrasonicData()
    broadcastGnssData()
    broadcastShannonData()
    broadcastThreadingData()
}

/**
 * Broadcast correlation analysis results to connected IPC clients.
 */
internal fun ScanningService.broadcastCorrelationResults(result: com.flockyou.ai.correlation.CorrelationAnalysisResult) {
    if (pushClients().isEmpty()) return

    try {
        broadcastBounded(ScanningServiceIpc.MSG_CORRELATION_RESULTS) { truncated ->
            android.os.Bundle().apply {
                putInt("correlation_count", result.correlatedThreats.size)
                putString("summary", result.summary)
                putBoolean("has_critical", result.hasCriticalCorrelations)
                putString("highest_threat", result.highestThreatLevel?.displayName)
                putLong("timestamp", result.analysisTimestamp)
                // Serialize correlation types found
                val types = result.correlationsByType.entries.map { "${it.key.name}:${it.value}" }
                putStringArrayList("correlation_types", ArrayList(types))
                // The threats themselves - the UI process cannot see this process's
                // CrossDomainAnalyzer, so a bare count was all it ever received.
                putString(
                    ScanningServiceIpc.KEY_CORRELATED_THREATS_JSON,
                    correlatedThreatsJson(result.correlatedThreats, truncated)
                )
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to broadcast correlation results: ${e.message}", e)
    }
}

private fun correlatedThreatsJson(
    threats: List<com.flockyou.ai.correlation.CorrelatedThreat>,
    truncated: Boolean
): String = CorrelatedThreatPayload.json(threats, truncated) { ScanningServiceIpc.gson.toJson(it) }

/**
 * Send the analyzer's current correlated-threat list (possibly empty) to all IPC clients.
 * Used for initial sync and to clear stale threats on the client once they age out.
 */
internal fun ScanningService.broadcastCorrelatedThreats() {
    if (pushClients().isEmpty()) return
    try {
        val threats = crossDomainAnalyzer.correlatedThreats.value
        broadcastBounded(ScanningServiceIpc.MSG_CORRELATION_RESULTS) { truncated ->
            Bundle().apply {
                putString(ScanningServiceIpc.KEY_CORRELATED_THREATS_JSON, correlatedThreatsJson(threats, truncated))
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to broadcast correlated threats: ${e.message}", e)
    }
}
