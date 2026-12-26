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
import com.flockyou.data.SensitiveFieldCipher
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.monitoring.DirectBootObservationBuffer
import com.flockyou.service.telephony.TwoGLockout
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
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
    val triggerSource: NukeTriggerSource,
    /** Requested steps that did not complete ([NukeOutcome] step names); empty on success. */
    val failedSteps: List<String> = emptyList()
)

/**
 * Decides whether a wipe counts as done. A wipe is successful only when every step the
 * settings asked for succeeded; one successful step used to be enough, which reported a
 * partial wipe as complete and cancelled the retries while requested data was still there.
 */
internal object NukeOutcome {
    const val STEP_DATABASE = "database"
    const val STEP_SETTINGS = "settings"
    const val STEP_CACHE = "cache"

    /** The requested steps that did not succeed, in wipe order. */
    fun failedSteps(
        settings: NukeSettings,
        databaseWiped: Boolean,
        settingsWiped: Boolean,
        cacheWiped: Boolean
    ): List<String> = buildList {
        if (settings.wipeDatabase && !databaseWiped) add(STEP_DATABASE)
        if (settings.wipeSettings && !settingsWiped) add(STEP_SETTINGS)
        if (settings.wipeCache && !cacheWiped) add(STEP_CACHE)
    }

    /** True when something was requested and all of it was wiped. */
    fun isSuccess(
        settings: NukeSettings,
        databaseWiped: Boolean,
        settingsWiped: Boolean,
        cacheWiped: Boolean
    ): Boolean {
        val requestedAny = settings.wipeDatabase || settings.wipeSettings || settings.wipeCache
        return requestedAny && failedSteps(settings, databaseWiped, settingsWiped, cacheWiped).isEmpty()
    }

    /** Message for a failed wipe: names the steps that are left, keeps the exception text. */
    fun errorMessage(settings: NukeSettings, failedSteps: List<String>, exceptionMessage: String?): String? {
        val requestedAny = settings.wipeDatabase || settings.wipeSettings || settings.wipeCache
        val summary = when {
            !requestedAny -> "Nothing is selected to wipe"
            failedSteps.isNotEmpty() -> "Wipe incomplete: ${failedSteps.joinToString(", ")} not wiped"
            else -> null
        }
        return listOfNotNull(summary, exceptionMessage).joinToString(" - ").ifEmpty { null }
    }
}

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

        // Database file name (only used to locate the databases directory)
        private const val DATABASE_NAME = SecureFileWiper.ENCRYPTED_DB_NAME

        // DataStore file of PlaceBaselineRepository ("place_baseline")
        private const val PLACE_PROFILE_STORE_FILE = "place_baseline.preferences_pb"

        // Delay to allow scanning service to gracefully shutdown before wiping
        // Increased from 500ms to 2000ms to ensure the scanning service (running in
        // a separate :scanning process) has time to receive the broadcast, close
        // its database connections, and terminate properly.
        private const val NUKE_BROADCAST_DELAY_MS = 2000L

        // Pause before the second attempt at steps that failed
        private const val FAILED_STEP_RETRY_DELAY_MS = 500L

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

        // Cross-process wipe lock. Lives in code_cache, which the wipe never deletes, so a
        // second process (e.g. :scanning geofence wipe vs. the persisted worker in the main
        // process) waits for the first instead of wiping concurrently.
        private const val NUKE_LOCK_FILE = "nuke.lock"

        // Upper bound for reverting an active 2G lockout before its record is wiped
        private const val TWO_G_REVERT_TIMEOUT_MS = 5_000L

        /** Files in no_backup/ that describe the database key (DatabaseKeyMigration, Database). */
        private val DB_KEY_STATE_FILES = listOf("db_key_verified", "db_rekey_failed", "db_key.lock")

        // Keys protecting the encrypted settings files
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"
        private const val BIOMETRIC_KEY_ALIAS = "flockyou_biometric_key"
    }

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
        nukeMutex.withLock { withCrossProcessLock {
            lastSuccessfulNuke?.let { previous ->
                if (SystemClock.elapsedRealtime() - lastSuccessfulNukeElapsed < DUPLICATE_NUKE_WINDOW_MS) {
                    return@withContext previous.copy(triggerSource = triggerSource)
                }
            }

            if (BuildConfig.DEBUG) Log.d(TAG, "NUKE INITIATED - Trigger: $triggerSource")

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

                // Widget, tiles and alert notifications are visible without opening the
                // app: blank them now, before the processes are killed
                com.flockyou.surface.SurfaceSignals.wipe(context)

                // Undo an active 2G lockout first: its record lives in a datastore the
                // settings wipe deletes, which would leave 2G disabled with nothing to restore it
                revertTwoGLockout()

                // Give the scanning service time to gracefully shutdown
                delay(NUKE_BROADCAST_DELAY_MS)

                // Wipe database
                if (nukeSettings.wipeDatabase) {
                    databaseWiped = wipeDatabase(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                    wipeDatabaseKeyMaterial()
                    // Saved places and what was learned there are detection data, not
                    // settings: they go with the database even when settings are kept
                    wipePlaceProfiles(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                }

                // Device-protected storage (direct-boot observation buffer and anything else
                // kept there) is readable without the user's credential: always clear it
                // when detection data or settings are wiped
                if (nukeSettings.wipeDatabase || nukeSettings.wipeSettings) {
                    wipeDeviceProtectedStorage(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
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

                // One more attempt at whatever is left (a file handle that had not been
                // released yet, a file created while the wipe ran) before reporting failure
                val firstPassFailures = NukeOutcome.failedSteps(nukeSettings, databaseWiped, settingsWiped, cacheWiped)
                if (firstPassFailures.isNotEmpty()) {
                    Log.e(TAG, "Wipe incomplete after first pass, retrying: $firstPassFailures")
                    delay(FAILED_STEP_RETRY_DELAY_MS)
                    if (NukeOutcome.STEP_DATABASE in firstPassFailures) {
                        databaseWiped = wipeDatabase(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                    }
                    if (NukeOutcome.STEP_SETTINGS in firstPassFailures) {
                        settingsWiped = wipeSettings(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                    }
                    if (NukeOutcome.STEP_CACHE in firstPassFailures) {
                        cacheWiped = wipeCache(nukeSettings.secureWipe, nukeSettings.secureWipePasses)
                    }
                }

                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "NUKE COMPLETE - DB:$databaseWiped, Settings:$settingsWiped, Cache:$cacheWiped")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Wipe error", e)
                errorMessage = e.message
            }

            // Success means every requested step succeeded. A partial wipe is a failure: it
            // is reported with the steps that are left, nothing below runs (pending work is
            // not cancelled, the processes stay up) and the caller's retry path wipes again.
            val failedSteps = NukeOutcome.failedSteps(nukeSettings, databaseWiped, settingsWiped, cacheWiped)
            val result = NukeResult(
                success = NukeOutcome.isSuccess(nukeSettings, databaseWiped, settingsWiped, cacheWiped),
                databaseWiped = databaseWiped,
                settingsWiped = settingsWiped,
                cacheWiped = cacheWiped,
                errorMessage = NukeOutcome.errorMessage(nukeSettings, failedSteps, errorMessage),
                triggerSource = triggerSource,
                failedSteps = failedSteps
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
        } }
    }

    /**
     * Hold an exclusive lock shared by all processes of the app for the duration of [block].
     * If the lock cannot be taken the wipe runs anyway: it must never be blocked.
     */
    private inline fun <T> withCrossProcessLock(block: () -> T): T {
        var channel: java.nio.channels.FileChannel? = null
        var lock: java.nio.channels.FileLock? = null
        try {
            channel = RandomAccessFile(File(context.codeCacheDir, NUKE_LOCK_FILE), "rw").channel
            lock = channel.lock()
        } catch (e: Exception) {
            Log.e(TAG, "Wipe lock unavailable - continuing without it", e)
        }
        try {
            return block()
        } finally {
            try { lock?.release() } catch (e: Exception) { /* process is ending */ }
            try { channel?.close() } catch (e: Exception) { /* process is ending */ }
        }
    }

    /** Revert an active OEM 2G lockout; bounded so it cannot hold up the wipe. */
    private suspend fun revertTwoGLockout() {
        try {
            withTimeoutOrNull(TWO_G_REVERT_TIMEOUT_MS) {
                // revertNow also clears the lockout notification and its WorkManager backstop
                TwoGLockout.revertNow(context)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not revert 2G lockout before wipe", e)
        }
    }

    /**
     * Wipe the app's device-protected storage area (direct-boot observation buffer etc.).
     */
    private fun wipeDeviceProtectedStorage(secureWipe: Boolean, passes: Int) {
        try {
            DirectBootObservationBuffer.clear(context)
            val deContext = context.createDeviceProtectedStorageContext()
            val deDataDir = deContext.filesDir.parentFile ?: return
            for (name in listOf("files", "shared_prefs", "databases", "no_backup", "cache")) {
                if (!SecureFileWiper.deleteDirectory(File(deDataDir, name), secureWipe, passes, keepDirectory = true)) {
                    Log.e(TAG, "Failed to fully wipe device-protected storage")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wipe device-protected storage", e)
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
    /**
     * Delete the place-profile store (place coordinates, learned device identities, dwell
     * record). Its values are encrypted with the settings Keystore key, which survives when
     * settings are not wiped, so the file itself has to go. The processes are terminated
     * after the wipe, so the in-memory copy cannot be written back.
     */
    private fun wipePlaceProfiles(secureWipe: Boolean, passes: Int) {
        try {
            val file = File(File(context.filesDir, "datastore"), PLACE_PROFILE_STORE_FILE)
            if (!file.exists()) return
            val deleted = if (secureWipe) secureDeleteFile(file, passes) else file.delete()
            if (!deleted) Log.e(TAG, "Failed to delete the place profile store")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wipe place profiles", e)
        }
    }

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
        deleteKeystoreAliases(listOf(MASTER_KEY_ALIAS, BIOMETRIC_KEY_ALIAS, SensitiveFieldCipher.KEY_ALIAS))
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

    /** Observed data kept in files outside the database. @return true if none of it is left */
    internal fun wipeObservationFiles(filesDir: File, secureWipe: Boolean, passes: Int): Boolean {
        val joined = File(filesDir, com.flockyou.service.JoinedNetworkStore.FILE_NAME)
        val files = listOf(
            joined,
            File(joined.path + ".tmp"),
            File(joined.path + com.flockyou.service.JoinedNetworkStore.KEY_FILE_SUFFIX)
        )
        var ok = SecureFileWiper.deleteDirectory(
            File(filesDir, com.flockyou.data.EphemeralStoredDataPurge.TPMS_DIR), secureWipe, passes
        )
        for (file in files) ok = SecureFileWiper.deleteFile(file, secureWipe, passes) && ok
        if (!ok) Log.e(TAG, "Failed to delete an observation file")
        return ok
    }

    /**
     * Wipe the SQLCipher encrypted database.
     * Includes verification that database is properly closed before deletion.
     * Thread-safe with proper singleton instance clearing to prevent stale references.
     */
    private suspend fun wipeDatabase(secureWipe: Boolean, passes: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            // Room-file deletion alone does not clear live session mirrors. Fence executors
            // first so a late event cannot recreate a probe row after the files are removed.
            val probeRunsFenced = try {
                com.flockyou.data.EphemeralStoredDataPurge.wipeProbeRuns(context)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear active-probe runs before database wipe", e)
                false
            }

            // Scan captures are recorded scan data: they go with the detections
            com.flockyou.capture.CaptureStore.wipeAll(context)
            // So are the tyre sensors heard and the fingerprints of joined networks, which are
            // files of their own: the settings wipe covers them only when it is switched on
            val observationFilesDeleted = wipeObservationFiles(context.filesDir, secureWipe, passes)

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

            // Everything in the databases directory: the encrypted database and its side
            // files, quarantined unreadable copies (DatabaseKeyMigration), the unencrypted
            // database of builds before encryption, and any other database the app created.
            val databasesDir = context.getDatabasePath(DATABASE_NAME).parentFile
            val databaseFiles = databasesDir?.walkTopDown()?.filter { it.isFile }?.toList() ?: emptyList()

            var success = probeRunsFenced && observationFilesDeleted
            var filesDeleted = 0
            var filesFailed = 0

            for (file in databaseFiles) {
                if (SecureFileWiper.deleteFile(file, secureWipe, passes)) {
                    filesDeleted++
                } else {
                    filesFailed++
                    success = false
                    Log.e(TAG, "Failed to delete a database file")
                }
            }
            databasesDir?.listFiles()?.filter { it.isDirectory }?.forEach {
                SecureFileWiper.deleteDirectory(it, secureWipe, passes)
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
            val remainingFiles = databaseFiles.filter { it.exists() }
            if (remainingFiles.isNotEmpty()) {
                Log.e(TAG, "Database files still exist after wipe: ${remainingFiles.size}")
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

            // Wipe DataStore first (PIN hashes, trigger configuration), then everything
            // else the app keeps under files/ (user-defined patterns, library state)
            if (datastoreDir.exists() && datastoreDir.isDirectory) {
                success = deleteDirectory(datastoreDir, secureWipe, passes) && success
            }
            success = SecureFileWiper.deleteDirectory(context.filesDir, secureWipe, passes, keepDirectory = true) && success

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

    private fun deleteDirectory(directory: File, secureWipe: Boolean, passes: Int): Boolean =
        SecureFileWiper.deleteDirectory(directory, secureWipe, passes)

    private fun secureDeleteFile(file: File, passes: Int): Boolean =
        SecureFileWiper.secureDeleteFile(file, passes)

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
