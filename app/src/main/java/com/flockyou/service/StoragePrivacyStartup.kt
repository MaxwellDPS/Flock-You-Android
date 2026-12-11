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
    val wasEphemeral = currentPrivacySettings.ephemeralModeEnabled
    currentPrivacySettings = storagePrivacyAtStart(currentPrivacySettings, stored)
    storagePrivacyAssumed = stored == null
    cellularMonitor?.persistenceHeld = stored == null
    joinedNetworkMonitor?.setWritesHeld(stored == null)
    if (stored == null) {
        Log.w(TAG, "Privacy settings not available at start - nothing is written to disk until they are")
        return
    }
    // The detectors created in onCreate() took the default
    cellularMonitor?.setEphemeralMode(stored.ephemeralModeEnabled)
    // Stored cell sightings, towers and timeline events keep the user's position only when
    // positions may be stored
    cellularMonitor?.storeLocation = stored.storeLocationWithDetections
    joinedNetworkMonitor?.setEphemeralMode(stored.ephemeralModeEnabled)
    if (stored.ephemeralModeEnabled) {
        if (joinedNetworkMonitor == null) deleteJoinedNetworkFile()
    } else if (wasEphemeral) {
        // Ephemeral mode was switched off while scanning was stopped: the list in memory is
        // from that mode and would otherwise stay, neither shown nor stored
        ephemeralRepository.clearAll()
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
        val file = java.io.File(applicationContext.filesDir, JoinedNetworkStore.FILE_NAME)
        file.delete()
        java.io.File(file.parentFile, file.name + ".tmp").delete()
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
 * is stored, now and once more after writes that were already running have landed.
 */
internal fun ScanningService.purgeStoredDetectionsForEphemeral() {
    serviceScope.launch {
        repeat(2) { pass ->
            if (pass > 0) delay(LATE_WRITE_GRACE_MS)
            if (!currentPrivacySettings.ephemeralModeEnabled) return@launch
            try {
                repository.deleteAllDetections()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not delete stored detections for ephemeral mode: ${e.message}")
            }
        }
    }
}
