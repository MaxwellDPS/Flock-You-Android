package com.flockyou.service

/**
 * Service-side helpers for wiping in-memory data held by the `:scanning` process and
 * pushing the emptied state to IPC clients (UI process, Android Auto). Used by the
 * screen-lock auto-purge, quick wipe (via IPC), the full nuke and retention enforcement.
 */

import kotlinx.coroutines.launch

/**
 * Clear the WiFi and RF anomaly / event lists. They carry SSIDs, BSSIDs and locations
 * and are not stored in the database, so deleting detections does not remove them.
 */
internal fun ScanningService.clearWifiRfAnomalies() {
    rogueWifiMonitor?.let { monitor ->
        monitor.clearAnomalies()
        monitor.clearHistory()
    }
    // Remembered gateway/DNS fingerprints of joined networks (hashed network key, local addresses)
    joinedNetworkMonitor?.clearHistory()
    rfSignalAnalyzer?.let { analyzer ->
        analyzer.clearAnomalies()
        analyzer.clearHistory()
    }
    // clearHistory() also dropped each monitor's location: hand the current one back
    locationFanout.replay(LocationFanout.KEY_ROGUE_WIFI)
    locationFanout.replay(LocationFanout.KEY_RF)
    // The mirrored state is only refreshed by collectors while the subsystems run
    ScanningServiceState.rogueWifiAnomalies.value = emptyList()
    ScanningServiceState.rogueWifiEvents.value = emptyList()
    ScanningServiceState.suspiciousNetworks.value = emptyList()
    ScanningServiceState.rfAnomalies.value = emptyList()
    ScanningServiceState.rfEvents.value = emptyList()
    ScanningServiceState.detectedDrones.value = emptyList()
    // Flights being recorded: their rows go with the detections, the memory copy goes here
    clearDroneFlightRecorder()
    aircraftSightingRecorder.clear(System.currentTimeMillis())
    // Surveillance-aircraft rule state (aircraft tracks next to phone fixes); the watch lists
    // are configuration, like custom rules, and stay (the nuke wipes them with filesDir)
    AircraftDetectionState.clear()
    broadcastRogueWifiData()
    broadcastRfData()
    // Every purge path (quick wipe, screen-lock purge, nuke) comes through here; the nuke
    // path does not clear the cellular history first, so drop the live cellular snapshots too.
    clearCellularSnapshots()
    clearStoredCellSightings()
    // The monitor's in-memory place records, timing advance readings (exact positions), cell
    // evidence and snapshot history; the nuke path does not stop the monitor before this
    cellularMonitor?.forgetLocationTraces()
    // BLE tracker following history, in memory and stored (BleTrackerPersistence.kt)
    clearTrackerSightingHistory()
    // Where WiFi networks were heard (following detection): memory and stored rows
    clearWifiPlaceSightings()
    // Where fleet-router BSSIDs were heard (memory only, WifiDetectionHandler)
    wifiDetectionHandler.clearHistory()
    // Ultrasonic carriers, the places a signal fingerprint was heard at, the reported
    // anomalies (with coordinates) and the timeline (memory only); then the mirrored copy,
    // which the collectors do not refresh while ultrasonic detection is stopped
    ultrasonicDetector?.clearHistory()
    locationFanout.replay(LocationFanout.KEY_ULTRASONIC)
    syncUltrasonicMirror()
    // Where decoded sub-GHz transmitters were heard (memory only, SubGhzIdentityRecurrence.kt)
    SubGhzIdentityMemory.ledger.clear()
    // GNSS anomalies / events (with positions) and the GNSS fix buffers (SubsystemManager.kt)
    clearGnssMemory()
}

/**
 * Copy the ultrasonic detector's lists (empty without a detector) into the mirrored
 * cross-process state and push them to clients. The collectors in SubsystemManager.kt do
 * this only while ultrasonic detection runs; after a purge or a retention prune it must
 * happen in any case.
 */
internal fun ScanningService.syncUltrasonicMirror() {
    val detector = ultrasonicDetector
    ScanningServiceState.ultrasonicAnomalies.value = detector?.anomalies?.value ?: emptyList()
    ScanningServiceState.ultrasonicEvents.value = detector?.events?.value ?: emptyList()
    ScanningServiceState.ultrasonicBeacons.value = detector?.beaconsDetected?.value ?: emptyList()
    broadcastUltrasonicData()
}

/**
 * Delete the stored cell sighting history (`cell_sightings`: cell ids with the user's position
 * and time). Part of the cellular history clear and of every purge path. Goes through the
 * running monitor when there is one, so a write it has queued cannot land after the delete;
 * without a monitor (cellular monitoring off) the rows are deleted directly. Skipped once the
 * database is being shut down for the nuke, which wipes the whole file.
 */
internal fun ScanningService.clearStoredCellSightings() {
    if (!ScanningServiceState.isDatabaseAvailable.value) return
    val monitor = cellularMonitor
    serviceScope.launch {
        try {
            if (monitor != null) monitor.sightingWriter.deleteAll() else cellSightingRepository.deleteAll()
        } catch (e: Exception) {
            android.util.Log.e("ServiceDataPurge", "Failed to delete stored cell sightings", e)
        }
    }
}

/**
 * Clear the per-SIM cell info report and the Shannon SDM anomalies / statistics (cell ids,
 * PLMNs, NAS details) and push the emptied state to IPC clients. Not stored in the database.
 * Also wanted when ephemeral mode is toggled (ServiceSettingsCollectors).
 */
internal fun ScanningService.clearCellularSnapshots() {
    // The monitor first: its lists refill the mirrored state within a second
    shannonDiagMonitor?.clearHistory()
    ScanningServiceState.clearCellularSnapshots()
    broadcastCellularData()
    broadcastShannonData()
}

/**
 * Push every refresh a client needs after the service-side data has been purged (the
 * same set the individual MSG_CLEAR_* handlers send), so the UI and Android Auto stop
 * showing purged detections.
 */
internal fun ScanningService.notifyClientsAfterPurge() {
    enrichedDataCache.clear()
    sightingLog.clear()
    broadcastEphemeralDetections(force = true)
    broadcastDetectionRefresh()
    broadcastSeenBleDevices()
    broadcastSeenWifiNetworks()
    broadcastCellularData()
    broadcastShannonData()
    broadcastSatelliteData()
    broadcastErrorLog()
    broadcastLastDetection()
    broadcastStateToClients()
}

/**
 * Apply the user's retention period to the in-memory (ephemeral) detections. They live
 * only in this process, so the WorkManager retention job in the UI process cannot reach
 * them, and an always-on service would otherwise keep them for as long as it runs.
 */
internal suspend fun ScanningService.enforceEphemeralRetention(now: Long = System.currentTimeMillis()) {
    // Runs every scan cycle, just before the notification text is built: in memory-only
    // storage "Detections: N" is the size of the list, so it follows clears, deletes, retention
    // and the size cap (also while no client is connected to push the list to)
    if (useEphemeralStorage) ScanningServiceState.detectionCount.value = ephemeralRepository.getTotalDetectionCount()
    val cutoff = now - currentPrivacySettings.retentionPeriod.hours * 3_600_000L
    // The sighting series of a row does not outlive the retention period either (both modes)
    sightingLog.pruneOlderThan(cutoff)
    // Nor does the place history of sub-GHz transmitters (memory only, both modes)
    SubGhzIdentityMemory.ledger.pruneOlderThan(cutoff)
    // Nor do ultrasonic anomalies, events and carrier / fingerprint places (memory only, both modes)
    if (ultrasonicDetector?.pruneOlderThan(cutoff) == true) syncUltrasonicMirror()
    // Nor the BLE tracker following ledger (positions and times of tracker sightings). Its own
    // window is 24 hours; a shorter retention period (4 hours) applies to it as to the rest
    bleDetectionHandler.trackerLedger.pruneOlderThan(cutoff)
    // Nor do the cellular monitor's place records and timing advance readings (memory only)
    cellularMonitor?.pruneLocationTraces(currentPrivacySettings.retentionPeriod.hours * 3_600_000L)
    // By last seen, the rule deleteOldDetections applies: a device still being seen is kept
    val expired = ephemeralRepository.getAllDetectionsSnapshot().filter {
        com.flockyou.data.repository.DetectionUpsertPolicy.lastSeenAt(it) < cutoff
    }
    if (expired.isEmpty()) return
    ephemeralRepository.deleteOldDetections(cutoff)
    expired.forEach {
        enrichedDataCache.remove(it.id)
        sightingLog.forget(it.id)
    }
    broadcastEphemeralDetections(force = true)
    broadcastDetectionRefresh()
}
