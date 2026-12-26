package com.flockyou.data

import android.content.Context
import android.util.Log
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.data.repository.ProbeRunRepository
import com.flockyou.detection.handler.LearnedSignatureStore
import com.flockyou.detection.tpms.TpmsStateStore
import com.flockyou.export.ExportShareFiles
import com.flockyou.integrity.IntegritySettingsRepository
import com.flockyou.service.JoinedNetworkStore
import com.flockyou.ui.screens.ActiveProbesCoordinator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Deletes everything observed that is stored on disk when ephemeral mode is switched on: what
 * the confirmation dialog promises (detections, recorded drone flights, cell tower history,
 * remembered Wi-Fi network fingerprints, tyre sensor history, active-probe runs and observations,
 * device integrity events, learned devices) plus the
 * plaintext export copies in the cache.
 *
 * One function for both sides: the settings screen calls it when it writes the setting (so the
 * data goes whether or not scanning is running; the cell history tables and the joined-network
 * file used to be deleted only by the scanning service, at its next start), and the scanning
 * service calls it again when it sees the switch (a write that was already running lands after
 * the first delete). Every step is attempted even if an earlier one fails. Nothing here is
 * recreated in the mode: every writer of these stores checks the flag.
 *
 * Not deleted, by design or pending a decision (see the Privacy screen's note): settings, saved
 * places and their learned baselines, recorded scan captures, own-device marks, manual tyre
 * sensor marks, cached map tiles.
 */
object EphemeralStoredDataPurge {
    private const val TAG = "EphemeralPurge"

    /** Directory of the TPMS state file, as in `TpmsMonitor`. */
    internal const val TPMS_DIR = "tpms"
    internal const val PROBE_WIPE_TIMEOUT_MS = 5_000L

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface ProbeRunsEntryPoint {
        fun activeProbesCoordinator(): ActiveProbesCoordinator
    }

    /**
     * Fence session callbacks before removing durable rows. The timeout keeps an unresponsive
     * executor from holding up an emergency/privacy wipe; repository fencing makes later events
     * no-ops rather than inserts. A timeout is a reported failure, not a silent success.
     */
    suspend fun wipeProbeRuns(context: Context) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            ProbeRunsEntryPoint::class.java
        )
        val completed = withTimeoutOrNull(PROBE_WIPE_TIMEOUT_MS) {
            // Cooperative cancel retains the writer's FIFO order; the subsequent store wipe
            // fences terminals/observations and never waits indefinitely for physical hardware.
            entryPoint.activeProbesCoordinator().coordinator.wipe()
        }
        if (completed == null) throw IllegalStateException("probe run cleanup timed out")
    }

    internal suspend fun wipeProbeRuns(repository: ProbeRunRepository) {
        val completed = withTimeoutOrNull(PROBE_WIPE_TIMEOUT_MS) {
            repository.wipeSessionAndDurable()
        }
        if (completed == null) throw IllegalStateException("probe run cleanup timed out")
    }

    /**
     * @return the names of the steps that failed (empty when everything was deleted)
     */
    suspend fun purge(context: Context, detectionRepository: DetectionRepository): List<String> {
        val app = context.applicationContext
        return purge(
            steps(
                detectionRepository = detectionRepository,
                cellularDao = { FlockYouDatabase.getDatabase(app).cellularDao() },
                filesDir = app.filesDir,
                cacheDir = app.cacheDir,
                clearIntegrityEvents = { IntegritySettingsRepository(app).clearEvents() },
                clearLearnedDevices = { LearnedSignatureStore(app).save(emptyList()) },
                wipeProbeRuns = { wipeProbeRuns(app) },
                // Tracker sightings held in memory, in this and the other process (the Flipper
                // link's in the main process, the BLE ledger in :scanning)
                wipeTrackerMemory = { com.flockyou.detection.framework.TrackerHistoryWipeSignal.announce(app) },
                // Tyre sensors held by TpmsMonitor in the UI process: it would save them again
                wipeTyreSensorMemory = { com.flockyou.detection.tpms.TpmsHistoryWipeSignal.announce(app) }
            )
        )
    }

    /** The purge steps, in order. Split from [purge] so they can be tested without Android. */
    internal fun steps(
        detectionRepository: DetectionRepository,
        cellularDao: () -> CellularDao,
        filesDir: File,
        cacheDir: File,
        clearIntegrityEvents: suspend () -> Unit,
        clearLearnedDevices: suspend () -> Unit,
        wipeProbeRuns: suspend () -> Unit = {},
        wipeTrackerMemory: suspend () -> Unit = {},
        wipeTyreSensorMemory: suspend () -> Unit = {}
    ): List<Pair<String, suspend () -> Unit>> = listOf(
        // Fence the session first; a late executor event must not recreate a deleted run.
        "probe runs" to wipeProbeRuns,
        // Detections, recorded drone flights, cell sightings
        "detections" to { detectionRepository.deleteAllDetections() },
        "cell history" to {
            val dao = cellularDao()
            dao.deleteAllSeenCellTowers()
            dao.deleteAllTrustedCells()
            dao.deleteAllCellularEvents()
        },
        "joined networks" to { withContext(Dispatchers.IO) { deleteJoinedNetworkFile(filesDir) } },
        "tyre sensors" to { withContext(Dispatchers.IO) { TpmsStateStore(File(filesDir, TPMS_DIR)).delete() } },
        "integrity events" to clearIntegrityEvents,
        "learned devices" to clearLearnedDevices,
        "export copies" to { withContext(Dispatchers.IO) { ExportShareFiles.wipe(cacheDir); Unit } },
        "tracker memory" to wipeTrackerMemory,
        "tyre sensor memory" to wipeTyreSensorMemory
    )

    internal suspend fun purge(steps: List<Pair<String, suspend () -> Unit>>): List<String> {
        val failed = mutableListOf<String>()
        for ((name, step) in steps) {
            try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += name
                Log.w(TAG, "Could not delete stored $name for ephemeral mode: ${e.message}")
            }
        }
        return failed
    }

    /** The joined-network fingerprint file, its temporary copy and its key file. */
    fun deleteJoinedNetworkFile(filesDir: File) {
        val file = File(filesDir, JoinedNetworkStore.FILE_NAME)
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
        File(file.parentFile, file.name + JoinedNetworkStore.KEY_FILE_SUFFIX).delete()
    }
}
