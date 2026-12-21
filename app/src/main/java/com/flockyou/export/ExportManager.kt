package com.flockyou.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.flockyou.BuildConfig
import com.flockyou.R
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.data.repository.OwnDeviceRepository
import com.flockyou.export.evidence.EvidenceMetadata
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.security.SecureFileWiper
import com.flockyou.service.ScanningServiceConnection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android side of the report/export features: where the detections come from, and how bytes
 * leave the app. The writers themselves are pure Kotlin in this package.
 *
 * Output goes only where the user sends it: a document they create with the system file picker
 * (written straight to that stream, no temporary copy), or the share sheet. Nothing here opens a
 * network connection.
 *
 * An export that grows with the detection history is handed over as a function that writes to
 * a stream ([writeTo], [shareIntent]), not as a byte array: the array of a long history does
 * not fit in the app's heap next to the list it was made from.
 */
@Singleton
class ExportManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DetectionRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val serviceConnection: ScanningServiceConnection,
    private val ownDeviceRepository: OwnDeviceRepository,
    private val database: FlockYouDatabase,
    private val privilegeMode: PrivilegeMode
) {
    companion object {
        private const val TAG = "ExportManager"

        /** A shared file is kept just long enough for the receiving app to read it. */
        const val SHARE_FILE_LIFETIME_MS = 10 * 60_000L

        /** Upper bound for a bundle picked for import, so a wrong file cannot fill the cache. */
        const val MAX_IMPORT_BYTES = 160L * 1024 * 1024

        private const val STREAM_BUFFER = 64 * 1024

        /** How much of a picked file is read before [copyForImport] asks whether to go on. */
        private const val IMPORT_START_BYTES = 64
    }

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class Snapshot(
        val detections: List<Detection>,
        val ephemeralMode: Boolean,
        val storeLocation: Boolean
    )

    val appName: String get() = context.getString(R.string.app_name)
    val appVersion: String get() = BuildConfig.VERSION_NAME

    /**
     * All detections, from wherever they currently live. In ephemeral mode Room is empty by
     * design and the list is held in the scanning service's memory, mirrored over IPC.
     */
    suspend fun loadDetections(): Snapshot = withContext(Dispatchers.IO) {
        val privacy = privacySettingsRepository.settings.first()
        val detections = if (privacy.ephemeralModeEnabled) {
            serviceConnection.ephemeralDetections.value
        } else {
            // Plus what the service holds in memory although the mode is off (database unavailable)
            com.flockyou.ui.screens.mergeDetectionStores(
                repository.getAllDetectionsSnapshot(),
                serviceConnection.ephemeralDetections.value
            )
        }
        Snapshot(detections, privacy.ephemeralModeEnabled, privacy.storeLocationWithDetections)
    }

    /** Matches devices the user registered as their own (they travel with the user by design). */
    suspend fun ownDeviceMatcher(): (Detection) -> Boolean = withContext(Dispatchers.IO) {
        val keys = try {
            ownDeviceRepository.ownKeys()
        } catch (e: Exception) {
            Log.w(TAG, "Own-device list unavailable", e)
            emptySet()
        }
        if (keys.isEmpty()) ({ false }) else ({ d: Detection -> OwnDeviceMatcher.matchesDevice(d, keys) })
    }

    /**
     * Cell towers last seen inside [startMs]..[endMs], for the WiGLE export. In ephemeral mode
     * nothing is to be taken from disk, so no cell rows are produced.
     */
    suspend fun cellObservations(
        startMs: Long,
        endMs: Long,
        redaction: ExportRedaction,
        ephemeralMode: Boolean
    ): List<WigleCsvWriter.CellObservation> = withContext(Dispatchers.IO) {
        if (ephemeralMode || redaction.location == LocationPrecision.REMOVED) return@withContext emptyList()
        try {
            database.cellularDao().getAllSeenCellTowersSnapshot()
                .filter { it.lastSeen in startMs..endMs }
                .map { tower ->
                    val approximate = redaction.location == LocationPrecision.APPROXIMATE
                    WigleCsvWriter.CellObservation(
                        mcc = tower.mcc,
                        mnc = tower.mnc,
                        areaCode = tower.tac ?: tower.lac,
                        cellId = tower.cellId,
                        networkType = tower.networkType,
                        operatorName = tower.operator,
                        timeMs = tower.lastSeen,
                        signalDbm = tower.lastSignal,
                        latitude = tower.latitude?.let { if (approximate) ExportRedaction.roundCoordinate(it) else it },
                        longitude = tower.longitude?.let { if (approximate) ExportRedaction.roundCoordinate(it) else it }
                    )
                }
        } catch (e: Exception) {
            Log.w(TAG, "Seen cell towers unavailable", e)
            emptyList()
        }
    }

    fun wigleDeviceInfo(): WigleCsvWriter.DeviceInfo = WigleCsvWriter.DeviceInfo(
        appRelease = "$appName ${BuildConfig.VERSION_NAME}",
        model = Build.MODEL.orEmpty(),
        release = Build.VERSION.RELEASE.orEmpty(),
        device = Build.DEVICE.orEmpty(),
        display = Build.DISPLAY.orEmpty(),
        board = Build.BOARD.orEmpty(),
        brand = Build.BRAND.orEmpty()
    )

    fun evidenceMetadata(
        nowMs: Long,
        selectionDescription: String,
        redaction: ExportRedaction,
        ephemeralMode: Boolean,
        caseNote: String?
    ): EvidenceMetadata = EvidenceMetadata(
        appName = appName,
        appVersion = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE,
        buildMode = BuildConfig.BUILD_MODE,
        privilegeMode = when (privilegeMode) {
            is PrivilegeMode.Sideload -> "Sideload"
            is PrivilegeMode.System -> "System"
            is PrivilegeMode.OEM -> "OEM"
        },
        capabilities = linkedMapOf(
            "privileged" to privilegeMode.isPrivileged,
            "realMacAddresses" to privilegeMode.hasRealMacAccess,
            "wifiScanThrottlingDisabled" to privilegeMode.canDisableWifiThrottling,
            "continuousBleScan" to privilegeMode.hasContinuousBleScan,
            "privilegedPhoneState" to privilegeMode.hasPrivilegedPhoneAccess
        ),
        enabledFeatures = OemFeatureFlags.getEnabledFeatures(),
        deviceManufacturer = Build.MANUFACTURER.orEmpty(),
        deviceModel = Build.MODEL.orEmpty(),
        androidRelease = Build.VERSION.RELEASE.orEmpty(),
        androidSdk = Build.VERSION.SDK_INT,
        createdAtMs = nowMs,
        selectionDescription = selectionDescription,
        locationPrecision = redaction.location,
        userNotesIncluded = redaction.includeUserNotes,
        ephemeralMode = ephemeralMode,
        caseNote = caseNote?.takeIf { it.isNotBlank() }
    )

    /** Write to a document the user created with ACTION_CREATE_DOCUMENT. */
    suspend fun writeTo(uri: Uri, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Could not open the chosen file for writing")
        stream.use { it.write(bytes) }
    }

    /**
     * Remove a document the user created with ACTION_CREATE_DOCUMENT when there turned out to
     * be nothing to write, so no empty file is left behind. Best effort: a provider that
     * cannot delete leaves the empty file.
     */
    suspend fun discard(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Write to a document the user created with ACTION_CREATE_DOCUMENT as a stream. [write]
     * runs on the IO dispatcher and gets a buffered stream that is flushed and closed here.
     * When it throws, the document is left with whatever was written: the caller decides
     * whether to [discard] it.
     */
    suspend fun writeTo(uri: Uri, write: (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Could not open the chosen file for writing")
        BufferedOutputStream(stream, STREAM_BUFFER).use { write(it) }
    }

    /** A picked file copied into the private work directory ([ExportShareFiles.workDirectory]). */
    class ImportedFile(val file: File, val size: Long, val sha256: String)

    /**
     * Copy a document the user picked with ACTION_OPEN_DOCUMENT into the app's private work
     * directory, up to [MAX_IMPORT_BYTES], hashing it on the way, so that it can be read more
     * than once without being held in memory. [acceptStart] sees the first bytes before the
     * rest is copied and throws to refuse the file. The caller removes the copy with
     * [discardWorkFile]; one left behind by a process that died is wiped at app start.
     */
    suspend fun copyForImport(uri: Uri, acceptStart: (ByteArray) -> Unit = {}): ImportedFile = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Could not open the chosen file")
        stream.use { input ->
            val start = ByteArray(IMPORT_START_BYTES)
            var startLength = 0
            while (startLength < start.size) {
                val n = input.read(start, startLength, start.size - startLength)
                if (n < 0) break
                startLength += n
            }
            acceptStart(start.copyOf(startLength))

            val dir = ExportShareFiles.workDirectory(context.cacheDir).apply { mkdirs() }
            val file = File.createTempFile("import-", ".fyeb", dir)
            var complete = false
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var total = startLength.toLong()
                file.outputStream().use { out ->
                    out.write(start, 0, startLength)
                    digest.update(start, 0, startLength)
                    val chunk = ByteArray(STREAM_BUFFER)
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) throw IOException("The file is too large to be an evidence bundle")
                        out.write(chunk, 0, n)
                        digest.update(chunk, 0, n)
                    }
                }
                complete = true
                ImportedFile(file, total, digest.digest().joinToString("") { "%02x".format(it) })
            } finally {
                if (!complete) file.delete()
            }
        }
    }

    /**
     * Remove a copy made by [copyForImport]. Not a suspend function, so that a view model can
     * call it while it is being cleared. A plain delete: the copy is ciphertext, and a stream
     * that still has it open keeps reading the real bytes.
     */
    fun discardWorkFile(file: File) {
        cleanupScope.launch {
            if (!file.delete() && file.exists()) Log.w(TAG, "Could not remove an import copy")
        }
    }

    /**
     * Put [bytes] in the app's private cache and return a share intent for it. The copy is
     * overwritten and deleted (secure wipe) once it is [SHARE_FILE_LIFETIME_MS] old:
     * a wipe is scheduled here, and stale copies are also wiped on every export and when an
     * export screen opens. Every copy is wiped at app start, when ephemeral mode is switched on
     * and by every data wipe ([ExportShareFiles]); the cache directory is part of what the nuke
     * wipes.
     */
    suspend fun shareIntent(fileName: String, mimeType: String, bytes: ByteArray): Intent =
        shareIntent(fileName, mimeType) { it.write(bytes) }

    /**
     * [shareIntent] for content that is written as a stream. [write] runs on the IO dispatcher;
     * when it throws, the unfinished copy is wiped before the exception is passed on.
     */
    suspend fun shareIntent(fileName: String, mimeType: String, write: (OutputStream) -> Unit): Intent = withContext(Dispatchers.IO) {
        wipeStaleShareFiles()
        val dir = ExportShareFiles.directory(context.cacheDir).apply { mkdirs() }
        val file = File(dir, fileName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        var complete = false
        try {
            BufferedOutputStream(file.outputStream(), STREAM_BUFFER).use { write(it) }
            complete = true
        } finally {
            if (!complete) SecureFileWiper.secureDeleteFile(file, passes = 1)
        }
        scheduleShareFileWipe()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Securely delete share copies older than [olderThanMs]. */
    suspend fun wipeStaleShareFiles(olderThanMs: Long = SHARE_FILE_LIFETIME_MS) = withContext(Dispatchers.IO) {
        ExportShareFiles.wipe(context.cacheDir, olderThanMs)
        Unit
    }

    /**
     * Wipe the copy just written once its lifetime is over, without waiting for the next
     * export. If the process ends first, the wipe at app start removes it.
     */
    private fun scheduleShareFileWipe() {
        cleanupScope.launch {
            delay(SHARE_FILE_LIFETIME_MS + 1_000L)
            try {
                ExportShareFiles.wipe(context.cacheDir, SHARE_FILE_LIFETIME_MS)
            } catch (e: Exception) {
                Log.w(TAG, "Could not wipe stale export copies: ${e.message}")
            }
        }
    }
}
