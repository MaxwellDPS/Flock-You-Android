package com.flockyou.service

import android.util.Log
import com.flockyou.data.PrivacySettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The storage part of the privacy settings (ephemeral mode, positions with detections) must
 * be known to the `:scanning` process before it stores its first detection, at every start
 * of scanning.
 *
 * [ScanningService.currentPrivacySettings] starts as the defaults (ephemeral mode off) and
 * used to be replaced only by the settings collector's first emission, which arrives some
 * time after scanning has started. A detection handled in that window was written to the
 * database although the user had chosen memory-only operation (and with its position
 * although positions were switched off), and nothing removed it afterwards.
 */

private const val TAG = "ScanningService"

/** How long the start of scanning waits for the stored privacy settings. */
private const val LOAD_TIMEOUT_MS = 2_000L

/** A write that was already running when ephemeral mode was switched on has landed by then. */
private const val LATE_WRITE_GRACE_MS = 5_000L

/**
 * The ephemeral flag this process last worked with. The in-memory list belongs to the process
 * (a singleton), while [ScanningService.currentPrivacySettings] starts again at the defaults
 * with every service instance: after a Stop that destroyed the service, a new instance in the
 * same process would not know that the list in memory is from an ephemeral session, and would
 * neither drop it when the mode has been switched off nor keep it out of the database.
 */
@Volatile
internal var processLastEphemeral: Boolean = false

/**
 * Read the stored privacy settings before any subsystem starts. Only the storage fields are
 * taken over; everything else is applied by the settings collector as before (its first
 * emission starts the sensors that depend on consent).
 *
 * If the settings cannot be read in time, nothing is written to disk until the collector
 * delivers them ([ScanningService.storagePrivacyAssumed]): detections go to memory, the
 * cellular and joined-network stores hold their writes, places learn nothing. Nothing is
 * deleted in that state, because the user may well not be in ephemeral mode. Detections held
 * back that way are stored afterwards if the setting allows it ([storeHeldBackDetections]).
 */
internal fun ScanningService.loadStoragePrivacyBeforeScanning() {
    val stored: PrivacySettings? = try {
        runBlocking { withTimeoutOrNull(LOAD_TIMEOUT_MS) { privacySettingsRepository.settings.first() } }
    } catch (e: Exception) {
        Log.w(TAG, "Privacy settings unreadable at start: ${e.message}")
        null
    }
    val wasEphemeral = currentPrivacySettings.ephemeralModeEnabled || processLastEphemeral
    currentPrivacySettings = storagePrivacyAtStart(currentPrivacySettings, stored)
    storagePrivacyAssumed = stored == null
    cellularMonitor?.persistenceHeld = stored == null
    joinedNetworkMonitor?.setWritesHeld(stored == null)
    if (stored == null) {
        Log.w(TAG, "Privacy settings not available at start - nothing is written to disk until they are")
        return
    }
    processLastEphemeral = stored.ephemeralModeEnabled
    // The detectors created in onCreate() took the default
    cellularMonitor?.setEphemeralMode(stored.ephemeralModeEnabled)
    // Stored cell sightings, towers and timeline events keep the user's position only when
    // positions may be stored
    cellularMonitor?.storeLocation = stored.storeLocationWithDetections
    joinedNetworkMonitor?.setEphemeralMode(stored.ephemeralModeEnabled)
    learnedSignatureHandler.setEphemeralMode(stored.ephemeralModeEnabled)
    if (stored.ephemeralModeEnabled) {
        if (joinedNetworkMonitor == null) deleteJoinedNetworkFile()
    }
    if (dropsMemoryAtStart(wasEphemeral, stored)) {
        // Ephemeral mode was switched off while scanning was stopped: the list in memory is
        // from that mode and would otherwise stay, neither shown nor stored. This is the only
        // clear at a start of scanning; a plain Stop/Start keeps the list.
        dropEphemeralSessionMemory(leavingEphemeral = true)
    }
}

/**
 * Whether a start of scanning drops the list in memory: only when the process last ran in
 * ephemeral mode and the stored setting now says it is off. Not on a plain Stop/Start, a tile
 * or widget start or the watchdog's loop recovery (the mode is unchanged), and not while the
 * settings are unreadable (nothing is deleted on a guess).
 */
internal fun dropsMemoryAtStart(wasEphemeral: Boolean, stored: PrivacySettings?): Boolean =
    stored != null && wasEphemeral && !stored.ephemeralModeEnabled

/**
 * What one emission of the privacy settings means for storage. Pure.
 *
 * - [dropMemory]: the mode was switched, so what is in memory belongs to the other mode and is
 *   dropped. Not when the service only held its writes because the settings were unreadable at
 *   start and the mode turns out to be on: those rows are this session's and stay in memory.
 *   Never because scanning started or the collectors were re-installed (there is no
 *   "first emission" input on purpose).
 * - [storeHeldBack]: rows held in memory during an unreadable start may go to the database.
 *   Only when the mode was off before as well; otherwise the memory list also holds rows of an
 *   ephemeral session, which are dropped ([dropMemory]) and never written.
 * - [purgeStored]: the mode was switched on, stored history is deleted again from the service.
 */
internal data class PrivacyEmissionPlan(
    val dropMemory: Boolean,
    val storeHeldBack: Boolean,
    val purgeStored: Boolean
)

internal fun planPrivacyEmission(previousEphemeral: Boolean, ephemeral: Boolean, heldBack: Boolean): PrivacyEmissionPlan {
    val switched = previousEphemeral != ephemeral
    return PrivacyEmissionPlan(
        dropMemory = switched && !(heldBack && ephemeral),
        storeHeldBack = heldBack && !ephemeral && !previousEphemeral,
        purgeStored = switched && ephemeral
    )
}

/**
 * The mode was switched: drop what this process holds in memory from the mode that ended.
 *
 * @param leavingEphemeral the mode was switched off. The detectors' own history (tracker
 *   sighting ledger, rogue-WiFi / RF history, per-device sighting history of the correlation)
 *   is then dropped as well: a row stored after the switch would otherwise carry aggregates
 *   ("seen at N places", first seen) gathered while nothing was to be kept. Switching the mode
 *   on keeps that history, it only lives in memory and following detection depends on it.
 */
internal fun ScanningService.dropEphemeralSessionMemory(leavingEphemeral: Boolean) {
    ephemeralRepository.clearAll()
    enrichedDataCache.clear() // Also clear enriched data for privacy
    sightingLog.clear() // Sightings of the rows that just went away
    clearCellularSnapshots() // Cell info report, Shannon anomalies / statistics
    if (leavingEphemeral) {
        try {
            bleDetectionHandler.clearHistory()
            wifiDetectionHandler.clearHistory()
            ultrasonicDetector?.clearHistory()
            crossDomainAnalyzer.clear()
            ScanningService.clearSeenDevices()
            // Rogue-WiFi / RF anomalies and history, live drones; pushes the emptied lists
            clearWifiRfAnomalies()
            broadcastSeenBleDevices()
            broadcastSeenWifiNetworks()
        } catch (e: Exception) {
            Log.w(TAG, "Could not drop detector history after ephemeral mode: ${e.message}")
        }
    }
}

/**
 * The settings the service works with until the collector's first emission: the [stored]
 * storage fields on top of [current]. Without stored settings the ephemeral flag is left as
 * it is (the service holds all writes instead, see [loadStoragePrivacyBeforeScanning]) and
 * positions are not attached.
 */
internal fun storagePrivacyAtStart(current: PrivacySettings, stored: PrivacySettings?): PrivacySettings =
    current.copy(
        ephemeralModeEnabled = stored?.ephemeralModeEnabled ?: current.ephemeralModeEnabled,
        storeLocationWithDetections = stored?.storeLocationWithDetections ?: false
    )

/** The joined-network fingerprint file, for when its monitor does not exist to delete it. */
internal fun ScanningService.deleteJoinedNetworkFile() {
    try {
        com.flockyou.data.EphemeralStoredDataPurge.deleteJoinedNetworkFile(applicationContext.filesDir)
    } catch (e: Exception) {
        Log.w(TAG, "Could not delete the joined-network file: ${e.message}")
    }
}

/**
 * Detections kept in memory only because the settings were not readable at start, and the
 * user's setting turns out to allow storing: write them to the database and drop the copies.
 * Inserted as they are (they were de-duplicated and throttled when they entered the memory
 * list; the upsert would refuse them as repeats of themselves). Only what was written is
 * removed from memory.
 */
internal suspend fun ScanningService.storeHeldBackDetections() {
    if (!ScanningServiceState.isDatabaseAvailable.value) return
    val held = ephemeralRepository.getAllDetectionsSnapshot()
    if (held.isEmpty()) return
    var stored = 0
    for (detection in held) {
        try {
            repository.insertDetection(detection)
            ephemeralRepository.deleteDetection(detection)
            stored++
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not store a detection held in memory during start: ${e.message}")
        }
    }
    broadcastEphemeralDetections(force = true)
    broadcastDetectionRefresh()
    Log.i(TAG, "Stored $stored of ${held.size} detections held in memory during start")
}

/**
 * Ephemeral mode was switched on while this process was storing to the database: delete what
 * is stored, now and once more after writes that were already running have landed. The same
 * purge the settings screen runs when it writes the setting ([EphemeralStoredDataPurge]), so
 * both sides delete the same set whichever of them is alive.
 */
internal fun ScanningService.purgeStoredDetectionsForEphemeral() {
    serviceScope.launch {
        repeat(2) { pass ->
            if (pass > 0) delay(LATE_WRITE_GRACE_MS)
            if (!currentPrivacySettings.ephemeralModeEnabled) return@launch
            val failed = com.flockyou.data.EphemeralStoredDataPurge.purge(applicationContext, repository)
            if (failed.isNotEmpty()) {
                Log.w(TAG, "Ephemeral stored-data purge incomplete: $failed")
            }
        }
    }
}
