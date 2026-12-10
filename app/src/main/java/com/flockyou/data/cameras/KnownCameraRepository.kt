package com.flockyou.data.cameras

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The imported "known camera" dataset (DeFlock, OpenStreetMap surveillance nodes).
 *
 * Privacy: this class has no network code and must never get any. The only way data enters
 * is a file the user picked with the system file picker; the app reads that one Uri and
 * keeps its own copy in app-private storage (`files/known_cameras/`, removed by the data
 * wipe along with everything else under `files/`).
 *
 * Used from both processes: the UI process imports and draws, the `:scanning` process queries
 * for proximity alerts and corroboration. The store notices a file replaced by the other
 * process, so queries need no IPC.
 */
@Singleton
class KnownCameraRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val store = KnownCameraFileStore(File(context.filesDir, DIRECTORY))

    private val _info = MutableStateFlow<KnownCameraDatasetInfo?>(null)

    /** Dataset metadata as last read by this process; call [refreshInfo] to re-read. */
    val info: StateFlow<KnownCameraDatasetInfo?> = _info.asStateFlow()

    suspend fun refreshInfo(): KnownCameraDatasetInfo? = withContext(Dispatchers.IO) {
        store.info().also { _info.value = it }
    }

    /**
     * Import the file behind [uri] (from the system file picker).
     *
     * @throws KnownCameraImportException with a message for the user
     */
    suspend fun importFromUri(uri: Uri, mode: KnownCameraFileStore.ImportMode): KnownCameraFileStore.ImportResult =
        withContext(Dispatchers.IO) {
            val name = displayName(uri)
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw KnownCameraImportException("The file could not be opened")
                val result = input.use { stream ->
                    store.importDataset(name, mode, System.currentTimeMillis()) { sink ->
                        KnownCameraParser.parse(stream, sink = sink)
                    }
                }
                _info.value = result.info
                result
            } catch (e: KnownCameraImportException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Camera dataset import failed: ${e.message}")
                throw KnownCameraImportException("Import failed: ${e.message ?: "I/O error"}", e)
            } catch (e: SecurityException) {
                throw KnownCameraImportException("No permission to read the selected file", e)
            }
        }

    suspend fun clear() = withContext(Dispatchers.IO) {
        store.clear()
        _info.value = null
    }

    /** Blocking file I/O: call off the main thread. */
    fun queryRadius(latitude: Double, longitude: Double, radiusMeters: Double): List<KnownCameraHit> =
        store.queryRadius(latitude, longitude, radiusMeters)

    /** Blocking file I/O: call off the main thread. */
    fun queryBounds(south: Double, west: Double, north: Double, east: Double, limit: Int) =
        store.queryBounds(south, west, north, east, limit)

    /** Blocking (index only): call off the main thread. */
    fun clusterCells(south: Double, west: Double, north: Double, east: Double, rows: Int, cols: Int) =
        store.clusterCells(south, west, north, east, rows, cols)

    /** Blocking: true when a dataset is stored. */
    fun hasData(): Boolean = store.info() != null

    private fun displayName(uri: Uri): String {
        val fromProvider = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
                }
        } catch (e: Exception) {
            null
        }
        return fromProvider ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Imported file"
    }

    companion object {
        private const val TAG = "KnownCameraRepository"
        const val DIRECTORY = "known_cameras"
    }
}
