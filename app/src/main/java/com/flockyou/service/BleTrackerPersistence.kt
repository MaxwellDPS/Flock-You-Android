package com.flockyou.service

import android.util.Log
import com.flockyou.capture.CaptureTaps
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.data.repository.TrackerSightingRepository
import com.flockyou.data.repository.TrackerSightingWriter
import com.flockyou.detection.framework.TrackerFollowingLedger
import kotlinx.coroutines.launch

/**
 * Keeps the BLE handler's tracker following history (TrackerFollowingLedger) across restarts of
 * the `:scanning` process: every sighting the handler records is also written to the
 * `tracker_sightings` table, and the rows of the last 24 hours are replayed into the ledger
 * when scanning starts. What is stored, and when it is deleted, is described on
 * [com.flockyou.data.repository.TrackerSightingEntity].
 */

private const val TAG = "BleTrackerPersistence"

/** One writer per process, so a queued write and "delete everything" are serialised. */
internal object BleTrackerSightingStore {
    @Volatile
    private var writer: TrackerSightingWriter? = null

    fun writer(context: android.content.Context): TrackerSightingWriter =
        writer ?: synchronized(this) {
            writer ?: TrackerSightingWriter(
                // Looked up per call: the database instance is replaced after a nuke
                TrackerSightingRepository { FlockYouDatabase.getDatabase(context.applicationContext).trackerSightingDao() }
            ).also { writer = it }
        }
}

/**
 * May a tracker sighting be written to the database right now? Pure, for tests.
 *
 * @param storageSettingKnown false while the privacy settings could not be read at start
 *   (the service then writes nothing to disk, see loadStoragePrivacyBeforeScanning)
 */
internal fun mayStoreTrackerSighting(
    ephemeral: Boolean,
    storageSettingKnown: Boolean,
    databaseAvailable: Boolean,
    replayActive: Boolean
): Boolean = !ephemeral && storageSettingKnown && databaseAvailable && !replayActive

private fun ScanningService.mayStoreTrackerSightingNow(): Boolean = mayStoreTrackerSighting(
    ephemeral = currentPrivacySettings.ephemeralModeEnabled,
    storageSettingKnown = !storagePrivacyAssumed,
    databaseAvailable = ScanningServiceState.isDatabaseAvailable.value,
    replayActive = CaptureTaps.replayActive
)

/**
 * Connect the handler's ledger to the store and load the stored history. Called every time
 * scanning starts (after the storage privacy settings were read); loading again merges with
 * what the ledger already holds, so a Stop/Start does no harm.
 */
internal fun ScanningService.startTrackerSightingPersistence() {
    val writer = BleTrackerSightingStore.writer(this)
    bleDetectionHandler.onTrackerSightingRecorded = { record: TrackerFollowingLedger.SightingRecord ->
        // Cheap pre-check on the scan thread; the writer checks again at write time
        if (mayStoreTrackerSightingNow()) {
            val ticket = writer.ticket()
            serviceScope.launch {
                try {
                    writer.write(
                        record = record,
                        ticket = ticket,
                        mayStore = { mayStoreTrackerSightingNow() },
                        storeLocation = { currentPrivacySettings.storeLocationWithDetections }
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not store a tracker sighting: ${e.message}")
                }
            }
        }
    }
    restoreTrackerSightings()
}

/** Replay the stored sightings of the last 24 hours into the handler's ledger. */
internal fun ScanningService.restoreTrackerSightings() {
    if (!mayStoreTrackerSightingNow() || !bleDetectionHandler.trackerHistoryEnabled) return
    val writer = BleTrackerSightingStore.writer(this)
    serviceScope.launch {
        try {
            val now = System.currentTimeMillis()
            val stored = writer.load(now)
            // The mode may have been switched or a replay started while the rows were read,
            // or the trackers toggle turned out to be off (its history is being deleted)
            if (stored.isEmpty() || !mayStoreTrackerSightingNow() || !bleDetectionHandler.trackerHistoryEnabled) return@launch
            val replayed = bleDetectionHandler.trackerLedger.restore(stored, now)
            // The toggle went off between the check above and the replay: keep nothing
            if (!bleDetectionHandler.trackerHistoryEnabled) {
                bleDetectionHandler.trackerLedger.clear()
                return@launch
            }
            Log.i(TAG, "Tracker following history restored: $replayed sightings")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not restore the tracker following history: ${e.message}")
        }
    }
}

/**
 * What a change of the trackers toggle (BlePattern.CONSUMER_TRACKERS) means for the tracker
 * following history. Pure, for tests.
 *
 * The toggle used to stop only the detection: sightings of every tracker (address, time,
 * signal, position) were still written to the ledger and the database. Storage follows the
 * toggle now: off means nothing is recorded and what was recorded is deleted; on again means
 * the history starts empty (deleted rows are gone) and, at the start of scanning, that the
 * rows of the last 24 hours are loaded as before.
 */
internal object TrackerHistoryToggle {
    enum class Action { NONE, CLEAR, RESTORE }

    /**
     * @param wasEnabled the handler's flag before this settings emission (true at process start)
     * @param enabled the toggle now
     */
    fun onToggle(wasEnabled: Boolean, enabled: Boolean): Action = when {
        wasEnabled && !enabled -> Action.CLEAR
        !wasEnabled && enabled -> Action.RESTORE
        else -> Action.NONE
    }
}

/** Apply the trackers toggle to the handler's sighting history; see [TrackerHistoryToggle]. */
internal fun ScanningService.applyTrackerHistoryToggle(enabled: Boolean) {
    val action = TrackerHistoryToggle.onToggle(bleDetectionHandler.trackerHistoryEnabled, enabled)
    bleDetectionHandler.trackerHistoryEnabled = enabled
    when (action) {
        TrackerHistoryToggle.Action.CLEAR -> {
            Log.i(TAG, "Trackers toggle off: tracker sighting history dropped")
            clearTrackerSightingHistory()
        }
        // Nothing is stored while the toggle is off, so this finds rows only when the delete
        // above has not run yet; then the load waits for it (one writer, serialised)
        TrackerHistoryToggle.Action.RESTORE -> restoreTrackerSightings()
        TrackerHistoryToggle.Action.NONE -> Unit
    }
}

/**
 * Drop the tracker following history, in memory and stored. Part of every purge path (quick
 * wipe, screen-lock purge, nuke; see ServiceDataPurge.kt). The stored rows are not touched once
 * the database is being shut down for the nuke, which wipes the whole file.
 */
internal fun ScanningService.clearTrackerSightingHistory() {
    bleDetectionHandler.trackerLedger.clear()
    val writer = BleTrackerSightingStore.writer(this)
    if (!ScanningServiceState.isDatabaseAvailable.value) {
        writer.invalidatePending()
        return
    }
    serviceScope.launch {
        try {
            writer.deleteAll()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete stored tracker sightings", e)
        }
    }
}
