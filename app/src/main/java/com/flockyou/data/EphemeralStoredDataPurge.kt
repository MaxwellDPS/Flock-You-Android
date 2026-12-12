package com.flockyou.data

import android.content.Context
import android.util.Log
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.detection.tpms.TpmsStateStore
import com.flockyou.export.ExportShareFiles
import com.flockyou.integrity.IntegritySettingsRepository
import com.flockyou.service.JoinedNetworkStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Deletes everything observed that is stored on disk when ephemeral mode is switched on: what
 * the confirmation dialog promises (detections, recorded drone flights, cell tower history,
 * remembered Wi-Fi network fingerprints, tyre sensor history, device integrity events) plus the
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
                clearIntegrityEvents = { IntegritySettingsRepository(app).clearEvents() }
            )
        )
    }

    /** The purge steps, in order. Split from [purge] so they can be tested without Android. */
    internal fun steps(
        detectionRepository: DetectionRepository,
        cellularDao: () -> CellularDao,
        filesDir: File,
        cacheDir: File,
        clearIntegrityEvents: suspend () -> Unit
    ): List<Pair<String, suspend () -> Unit>> = listOf(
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
        "export copies" to { withContext(Dispatchers.IO) { ExportShareFiles.wipe(cacheDir); Unit } }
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

    /** The joined-network fingerprint file and its temporary copy. */
    fun deleteJoinedNetworkFile(filesDir: File) {
        val file = File(filesDir, JoinedNetworkStore.FILE_NAME)
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }
}
