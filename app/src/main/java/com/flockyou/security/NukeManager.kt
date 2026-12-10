package com.flockyou.security

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.work.WorkManager
import com.flockyou.BuildConfig
import com.flockyou.data.NukeSettings
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.service.ScanningService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Trigger source for nuke operations - used for logging and analytics.
 */
enum class NukeTriggerSource {
    USB_CONNECTION,
    ADB_DETECTED,
    FAILED_AUTH,
    DEAD_MAN_SWITCH,
    NETWORK_ISOLATION,
    SIM_REMOVAL,
    RAPID_REBOOT,
    GEOFENCE,
    DURESS_PIN,
    MANUAL
}

/**
 * Result of a nuke operation.
 */
data class NukeResult(
    val success: Boolean,
    val databaseWiped: Boolean,
    val settingsWiped: Boolean,
    val cacheWiped: Boolean,
    val errorMessage: String? = null,
    val triggerSource: NukeTriggerSource
)

/**
 * Manages secure data destruction (nuke) operations.
 *
 * This class handles the complete secure wipe of app data including:
 * - Detection database (SQLCipher encrypted)
 * - App settings/preferences (DataStore)
 * - Cached files
 *
 * When secure wipe is enabled, data is overwritten multiple times before deletion.
 */
@Singleton
class NukeManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nukeSettingsRepository: NukeSettingsRepository
) {
    companion object {
        private const val TAG = "NukeManager"

        // Database file names
        private const val DATABASE_NAME = "flockyou_database_encrypted"
        private const val DATABASE_NAME_WAL = "flockyou_database_encrypted-wal"
        private const val DATABASE_NAME_SHM = "flockyou_database_encrypted-shm"
        private const val DATABASE_NAME_JOURNAL = "flockyou_database_encrypted-journal"

        // Delay to allow scanning service to gracefully shutdown before wiping
        // Increased from 500ms to 2000ms to ensure the scanning service (running in
        // a separate :scanning process) has time to receive the broadcast, close
        // its database connections, and terminate properly.
        private const val NUKE_BROADCAST_DELAY_MS = 2000L

        // Additional delay after database close to ensure file handles are released
        private const val FILE_HANDLE_RELEASE_DELAY_MS = 200L

        // A second request arriving this soon after a successful wipe (duplicate trigger,
        // in-process attempt plus persisted worker) is answered with the first result.
        private const val DUPLICATE_NUKE_WINDOW_MS = 30_000L

        // Grace period before the process is terminated so callers can observe the result
        private const val PROCESS_KILL_DELAY_MS = 500L

        // Database key material (see DatabaseKeyManager in data/repository/Database.kt)
        private const val DB_KEY_PREFS_NAME = "flockyou_secure_prefs"
        private val DB_KEYSTORE_ALIASES = listOf("flockyou_db_key_v2", "flockyou_db_key")

        /** Marks a quarantined database copy (DatabaseKeyMigration.preserveUnreadableDatabase). */
        private const val UNREADABLE_DB_MARKER = ".unreadable-"

        /** Files in no_backup/ that describe the database key (DatabaseKeyMigration, Database). */
        private val DB_KEY_STATE_FILES = listOf("db_key_verified", "db_rekey_failed", "db_key.lock")

        // Keys protecting the encrypted settings files
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"
        private const val BIOMETRIC_KEY_ALIAS = "flockyou_biometric_key"
    }

    private val secureRandom = SecureRandom()

    // Only one wipe at a time per process
    private val nukeMutex = Mutex()

    @Volatile
    private var lastSuccessfulNuke: NukeResult? = null

    @Volatile
    private var lastSuccessfulNukeElapsed: Long = 0L

    /**
     * Execute a nuke operation with the current settings.
     *
     * @param triggerSource The source that triggered the nuke
     * @param settings Optional settings override (uses current settings if null)
     * @return NukeResult with details of what was wiped
     */
    suspend fun executeNuke(
        triggerSource: NukeTriggerSource,
        settings: NukeSettings? = null
    ): NukeResult = withContext(Dispatchers.IO + NonCancellable) {
        // NonCancellable: an emergency wipe must run to completion. In particular it must
        // survive the cancellation of the WorkManager job it may be running in.
        nukeMutex.withLock {
            lastSuccessfulNuke?.let { previous ->
                if (SystemClock.elapsedRealtime() - lastSuccessfulNukeElapsed < DUPLICATE_NUKE_WINDOW_MS) {
                    return@withContext previous.copy(triggerSource = triggerSource)
                }
            }

            if (BuildConfig.DEBUG) Log.w(TAG, "NUKE INITIATED - Trigger: $triggerSource")

            val nukeSettings = settings ?: nukeSettingsRepository.settings.first()

            var databaseWiped = false
            var settingsWiped = false
            var cacheWiped = false
            var errorMessage: String? = null

            try {
                // CRITICAL: Signal scanning service to shutdown BEFORE wiping
                // This prevents the scanning service (in :scanning process) from crashing
                // when it tries to access the database after we delete it
                broadcastNukeInitiated()

                // Give the scanning service time to gracefully shutdown
                delay(NUKE_BROADCAST_DELAY_MS)

                // Wipe database
                if (nukeSettings.wipeDatabase) {
                    databaseWiped = wipeDatabase(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                    wipeDatabaseKeyMaterial()
                }

                // Wipe settings before the (potentially large and slow) caches: they hold
                // the PIN hashes and trigger configuration.
                if (nukeSettings.wipeSettings) {
                    settingsWiped = wipeSettings(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                }

                // Wipe cache
                if (nukeSettings.wipeCache) {
                    cacheWiped = wipeCache(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                }

                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "NUKE COMPLETE - DB:$databaseWiped, Settings:$settingsWiped, Cache:$cacheWiped")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Wipe error", e)
                errorMessage = e.message
            }

            val result = NukeResult(
                success = databaseWiped || settingsWiped || cacheWiped,
                databaseWiped = databaseWiped,
                settingsWiped = settingsWiped,
                cacheWiped = cacheWiped,
                errorMessage = errorMessage,
                triggerSource = triggerSource
            )

            if (result.success) {
                lastSuccessfulNuke = result
                lastSuccessfulNukeElapsed = SystemClock.elapsedRealtime()

                // Cancel pending work only AFTER the wipe. Doing it first cancelled the very
                // worker the wipe was running in (dead man's switch, failed auth, delayed
                // triggers), so nothing was deleted. On failure the work is left alone so
                // that WorkManager can retry the wipe.
                cancelAllPendingWork()

                if (nukeSettings.wipeSettings) {
                    wipeSettingsKeyMaterial()
                    // WorkManager's own database lives here; wipe it after the cancellation above
                    try {
                        deleteDirectory(context.noBackupFilesDir, nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to wipe no-backup files", e)
                    }
                }

                terminateProcessesAfterWipe(
                    relaunch = triggerSource == NukeTriggerSource.DURESS_PIN && nukeSettings.duressPinShowFakeApp
                )
            }

            result
        }
    }

    /**
     * True when running under an instrumentation test, where killing the process would
     * take the test runner down with it.
     */
    private fun isRunningInstrumentationTest(): Boolean {
        return try {
            Class.forName("androidx.test.platform.app.InstrumentationRegistry")
            true
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * Terminate every process of the app after a wipe.
     *
     * Deleting the files is not enough while the processes live on: DataStore,
     * SharedPreferences and Room keep the old contents cached in memory and the next
     * write would put the "wiped" data back on disk.
     *
     * @param relaunch start a fresh instance of the app first (duress PIN "fake empty app")
     */
    private fun terminateProcessesAfterWipe(relaunch: Boolean) {
        if (isRunningInstrumentationTest()) {
            Log.d(TAG, "Instrumentation detected - not terminating processes after wipe")
            return
        }

        val myPid = Process.myPid()

        // Other processes of this app (e.g. :scanning) can go immediately
        try {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            activityManager?.runningAppProcesses
                ?.filter { it.uid == Process.myUid() && it.pid != myPid }
                ?.forEach { Process.killProcess(it.pid) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to terminate secondary processes", e)
        }

        Thread {
            try {
                Thread.sleep(PROCESS_KILL_DELAY_MS)
                if (relaunch) {
                    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        context.startActivity(intent)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to relaunch after wipe", e)
            } finally {
                Process.killProcess(myPid)
            }
        }.apply { name = "post-wipe-exit" }.start()
    }

    /**
     * Remove the key material protecting the database so that the (deleted) database
     * file is unrecoverable even if deletion was incomplete. The wrapped passphrase is
     * cleared through the SharedPreferences API so the in-memory copy goes as well.
     */
    private fun wipeDatabaseKeyMaterial() {
        try {
            context.getSharedPreferences(DB_KEY_PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear database key prefs", e)
        }
        deleteKeystoreAliases(DB_KEYSTORE_ALIASES)
    }

    /**
     * Remove the keys protecting the encrypted settings files (PIN hash, failed-auth
     * state, dead man's switch state). Only called when settings are wiped and the
     * process is about to be terminated.
     */
    private fun wipeSettingsKeyMaterial() {
        deleteKeystoreAliases(listOf(MASTER_KEY_ALIAS, BIOMETRIC_KEY_ALIAS))
    }

    private fun deleteKeystoreAliases(aliases: List<String>) {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            for (alias in aliases) {
                try {
                    if (keyStore.containsAlias(alias)) {
                        keyStore.deleteEntry(alias)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to delete a keystore entry", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open keystore", e)
        }
    }

    /**
     * Broadcast nuke initiated signal to all processes.
     * This allows the scanning service (in :scanning process) to gracefully shutdown
     * and close its database connections before we wipe the database files.
     */
    private fun broadcastNukeInitiated() {
        try {
            val intent = Intent(ScanningService.ACTION_NUKE_INITIATED).apply {
                setPackage(context.packageName)
            }
            context.sendBroadcast(intent)
            Log.d(TAG, "Broadcast nuke initiated signal sent")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to broadcast nuke signal", e)
        }
    }

    /**
     * Cancel all pending WorkManager jobs.
     */
    private fun cancelAllPendingWork() {
        try {
            // Wait for the cancellation to be recorded so a process kill right afterwards
            // cannot leave wipe work behind that would run again on the next start
            WorkManager.getInstance(context).cancelAllWork().result.get(5, TimeUnit.SECONDS)
            Log.d(TAG, "Cancelled all pending work")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel pending work", e)
        }
    }

    /**
     * Wipe the SQLCipher encrypted database.
     * Includes verification that database is properly closed before deletion.
     * Thread-safe with proper singleton instance clearing to prevent stale references.
     */
    private suspend fun wipeDatabase(secureWipe: Boolean, passes: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            // First, try to close the database properly with verification
            var closedSuccessfully = false
            val maxRetries = 5
            val retryDelayMs = 200L

            for (attempt in 1..maxRetries) {
                try {
                    FlockYouDatabase.getDatabase(context).close()
                    closedSuccessfully = true
                    Log.d(TAG, "Database closed successfully on attempt $attempt")
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "Database close attempt $attempt failed: ${e.message}")
                    if (attempt < maxRetries) {
                        kotlinx.coroutines.delay(retryDelayMs)
                    }
                }
            }

            if (!closedSuccessfully) {
                Log.w(TAG, "Could not verify database closure after $maxRetries attempts - proceeding with wipe anyway")
            }

            // Clear the singleton instance so it can be recreated if app continues running
            FlockYouDatabase.clearInstance()

            // Give the system time to release file handles
            kotlinx.coroutines.delay(FILE_HANDLE_RELEASE_DELAY_MS)

            // List of all database-related files
            val databaseFiles = listOf(
                context.getDatabasePath(DATABASE_NAME),
                context.getDatabasePath(DATABASE_NAME_WAL),
                context.getDatabasePath(DATABASE_NAME_SHM),
                context.getDatabasePath(DATABASE_NAME_JOURNAL)
            )

            var success = true
            var filesDeleted = 0
            var filesFailed = 0

            for (file in databaseFiles) {
                if (file.exists()) {
                    val fileDeleted = if (secureWipe) {
                        secureDeleteFile(file, passes)
                    } else {
                        file.delete()
                    }

                    if (fileDeleted) {
                        filesDeleted++
                    } else {
                        filesFailed++
                        success = false
                        Log.e(TAG, "Failed to delete database file: ${file.name}")
                    }
                }
            }

            // Quarantined copies of a database that could not be opened
            // ("<name>[-wal|-shm|-journal].unreadable-<timestamp>", see DatabaseKeyMigration)
            // still hold every detection recorded before the key problem: wipe them too.
            val quarantined = context.getDatabasePath(DATABASE_NAME).parentFile
                ?.listFiles { file -> file.isFile && file.name.contains(UNREADABLE_DB_MARKER) }
                ?.toList()
                ?: emptyList()
            for (file in quarantined) {
                val fileDeleted = if (secureWipe) secureDeleteFile(file, passes) else file.delete()
                if (fileDeleted) {
                    filesDeleted++
                } else {
                    filesFailed++
                    success = false
                    Log.e(TAG, "Failed to delete quarantined database file")
                }
            }

            // Key bookkeeping for the database that no longer exists. Left behind, a stale
            // "verified" marker would vouch for a key that has just been destroyed.
            for (name in DB_KEY_STATE_FILES) {
                val file = File(context.noBackupFilesDir, name)
                if (file.exists() && !file.delete()) {
                    Log.w(TAG, "Failed to delete database key state file")
                }
            }

            // Verify files are actually deleted
            val remainingFiles = (databaseFiles + quarantined).filter { it.exists() }
            if (remainingFiles.isNotEmpty()) {
                Log.e(TAG, "Database files still exist after wipe: ${remainingFiles.map { it.name }}")
                success = false
            }

            Log.i(TAG, "Database wipe complete (secure=$secureWipe, passes=$passes): " +
                    "deleted=$filesDeleted, failed=$filesFailed, verified=${remainingFiles.isEmpty()}")
            success
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wipe database", e)
            false
        }
    }

    /**
     * Wipe all app settings/preferences.
     */
    private suspend fun wipeSettings(secureWipe: Boolean, passes: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            val dataDir = context.filesDir.parentFile ?: return@withContext false
            val sharedPrefsDir = File(dataDir, "shared_prefs")
            val datastoreDir = File(context.filesDir, "datastore")

            var success = true

            // Wipe SharedPreferences
            if (sharedPrefsDir.exists() && sharedPrefsDir.isDirectory) {
                sharedPrefsDir.listFiles()?.forEach { file ->
                    if (secureWipe) {
                        success = secureDeleteFile(file, passes) && success
                    } else {
                        success = file.delete() && success
                    }
                }
            }

            // Wipe DataStore
            if (datastoreDir.exists() && datastoreDir.isDirectory) {
                success = deleteDirectory(datastoreDir, secureWipe, passes) && success
            }

            // Wipe user-defined detection patterns
            val patternsDir = File(context.filesDir, "patterns")
            if (patternsDir.exists() && patternsDir.isDirectory) {
                success = deleteDirectory(patternsDir, secureWipe, passes) && success
            }

            Log.i(TAG, "Settings wipe complete (secure=$secureWipe): $success")
            success
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wipe settings", e)
            false
        }
    }

    /**
     * Wipe cache directories.
     */
    private suspend fun wipeCache(secureWipe: Boolean, passes: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            var success = true

            // Internal cache
            context.cacheDir?.let { cacheDir ->
                if (cacheDir.exists()) {
                    success = deleteDirectory(cacheDir, secureWipe, passes) && success
                }
            }

            // External cache (if available)
            context.externalCacheDir?.let { externalCacheDir ->
                if (externalCacheDir.exists()) {
                    success = deleteDirectory(externalCacheDir, secureWipe, passes) && success
                }
            }

            // External files: holds the map tile cache, which reveals the areas viewed
            context.getExternalFilesDir(null)?.let { externalFilesDir ->
                if (externalFilesDir.exists()) {
                    success = deleteDirectory(externalFilesDir, secureWipe, passes) && success
                }
            }

            Log.i(TAG, "Cache wipe complete (secure=$secureWipe): $success")
            success
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wipe cache", e)
            false
        }
    }

    /**
     * Recursively delete a directory and its contents.
     */
    private fun deleteDirectory(directory: File, secureWipe: Boolean, passes: Int): Boolean {
        if (!directory.exists()) return true

        var success = true
        directory.listFiles()?.forEach { file ->
            if (file.isDirectory) {
                success = deleteDirectory(file, secureWipe, passes) && success
            } else {
                if (secureWipe) {
                    success = secureDeleteFile(file, passes) && success
                } else {
                    success = file.delete() && success
                }
            }
        }

        // Delete the directory itself
        return directory.delete() && success
    }

    /**
     * Securely delete a file by overwriting with random data multiple times.
     *
     * This provides defense against data recovery from storage media.
     * Uses multiple passes with random data and zeros.
     */
    private fun secureDeleteFile(file: File, passes: Int): Boolean {
        if (!file.exists()) return true
        if (!file.isFile) return false

        try {
            val fileLength = file.length()
            if (fileLength == 0L) {
                return file.delete()
            }

            RandomAccessFile(file, "rws").use { raf ->
                val buffer = ByteArray(4096)

                for (pass in 0 until passes) {
                    raf.seek(0)
                    var remaining = fileLength

                    while (remaining > 0) {
                        val toWrite = minOf(buffer.size.toLong(), remaining).toInt()

                        // Alternate between random data and zeros
                        if (pass % 2 == 0) {
                            secureRandom.nextBytes(buffer)
                        } else {
                            buffer.fill(0)
                        }

                        raf.write(buffer, 0, toWrite)
                        remaining -= toWrite
                    }

                    // Sync to disk
                    raf.fd.sync()
                }

                // Final pass with zeros
                raf.seek(0)
                buffer.fill(0)
                var remaining = fileLength
                while (remaining > 0) {
                    val toWrite = minOf(buffer.size.toLong(), remaining).toInt()
                    raf.write(buffer, 0, toWrite)
                    remaining -= toWrite
                }
                raf.fd.sync()
            }

            // Clear the buffer from memory
            return file.delete()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to securely delete file: ${file.name}", e)
            // Fall back to simple delete
            return file.delete()
        }
    }

    /**
     * Check if nuke is enabled and should be armed.
     */
    suspend fun isNukeArmed(): Boolean {
        val settings = nukeSettingsRepository.settings.first()
        return settings.nukeEnabled && settings.hasAnyTriggerEnabled()
    }

    /**
     * Quick check to see if nuke system is enabled.
     */
    suspend fun isNukeEnabled(): Boolean {
        return nukeSettingsRepository.settings.first().nukeEnabled
    }
}
