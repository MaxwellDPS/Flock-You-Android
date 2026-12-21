package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.ExportEscaping
import com.flockyou.export.ExportManager
import com.flockyou.export.ExportRedaction
import com.flockyou.export.LocationPrecision
import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceBundleContent
import com.flockyou.export.evidence.EvidenceBundleException
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.evidence.EvidenceContainerException
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.SweepReportRenderer
import com.flockyou.export.sweep.SweepWindow
import com.flockyou.security.SecureMemory
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import javax.inject.Inject

enum class EvidenceRange(val label: String, val durationMs: Long?) {
    LAST_24H("Last 24 hours", 86_400_000L),
    LAST_7D("Last 7 days", 604_800_000L),
    LAST_30D("Last 30 days", 2_592_000_000L),
    ALL("All time", null)
}

/** What the import screen shows after a bundle was decrypted and checked. */
data class OpenedEvidence(
    val createdUtc: String,
    val intact: Boolean,
    val checks: List<EvidenceBundle.MemberCheck>,
    val detectionCount: Int?,
    val details: List<Pair<String, String>>
)

data class EvidenceUiState(
    val loading: Boolean = true,
    val range: EvidenceRange = EvidenceRange.LAST_7D,
    val minThreat: ThreatLevel = ThreatLevel.INFO,
    val confirmedOnly: Boolean = false,
    val candidates: List<Detection> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val locationPrecision: LocationPrecision = LocationPrecision.EXACT,
    val includeNotes: Boolean = true,
    val storeLocation: Boolean = true,
    val ephemeralMode: Boolean = false,
    val busy: Boolean = false,
    // Import side
    val importFileSha256: String? = null,
    val importFileSize: Long = 0,
    val opened: OpenedEvidence? = null
) {
    val selectedCount: Int get() = candidates.count { it.id in selectedIds }
}

@HiltViewModel
class EvidenceBundleViewModel @Inject constructor(
    private val exportManager: ExportManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(EvidenceUiState())
    val uiState: StateFlow<EvidenceUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val _shareIntents = Channel<Intent>(Channel.BUFFERED)
    val shareIntents = _shareIntents.receiveAsFlow()

    private var allDetections: List<Detection> = emptyList()
    private var isOwnDevice: (Detection) -> Boolean = { false }

    /** Held only while the system file picker is open; wiped as soon as it is used or abandoned. */
    private var pendingPassphrase: CharArray? = null
    private var pendingCaseNote: String = ""

    /**
     * The encrypted file picked for import, copied into the app's private cache so that it is
     * read as a stream instead of being held in memory, and the same file once its passphrase
     * was accepted (holds the derived key, not the content). Removed and wiped on close.
     */
    private var importFile: File? = null
    private var openedContainer: EvidenceContainer.OpenedContainer? = null

    init {
        viewModelScope.launch {
            exportManager.wipeStaleShareFiles()
            try {
                val snapshot = exportManager.loadDetections()
                allDetections = snapshot.detections
                isOwnDevice = exportManager.ownDeviceMatcher()
                _uiState.update {
                    it.copy(
                        storeLocation = snapshot.storeLocation,
                        ephemeralMode = snapshot.ephemeralMode,
                        locationPrecision = ExportRedaction.allowedLocation(it.locationPrecision, snapshot.storeLocation)
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not load detections", e)
                _messages.send("Could not load detections")
            }
            applyFilter(selectAll = true)
        }
    }

    // ---------------------------------------------------------------- selection

    fun setRange(range: EvidenceRange) {
        _uiState.update { it.copy(range = range) }
        applyFilter(selectAll = true)
    }

    fun setMinThreat(level: ThreatLevel) {
        _uiState.update { it.copy(minThreat = level) }
        applyFilter(selectAll = true)
    }

    fun setConfirmedOnly(enabled: Boolean) {
        _uiState.update { it.copy(confirmedOnly = enabled) }
        applyFilter(selectAll = true)
    }

    fun toggle(id: String) {
        _uiState.update { it.copy(selectedIds = if (id in it.selectedIds) it.selectedIds - id else it.selectedIds + id) }
    }

    fun selectAll(selected: Boolean) {
        _uiState.update { state ->
            state.copy(selectedIds = if (selected) state.candidates.map { it.id }.toSet() else emptySet())
        }
    }

    fun setLocationPrecision(precision: LocationPrecision) {
        _uiState.update { it.copy(locationPrecision = ExportRedaction.allowedLocation(precision, it.storeLocation)) }
    }

    fun setIncludeNotes(include: Boolean) {
        _uiState.update { it.copy(includeNotes = include) }
    }

    private fun applyFilter(selectAll: Boolean) {
        val state = _uiState.value
        val since = state.range.durationMs?.let { System.currentTimeMillis() - it } ?: Long.MIN_VALUE
        val candidates = allDetections
            .filter { it.lastSeenTimestamp >= since }
            .filter { it.threatLevel.severity >= state.minThreat.severity }
            .filter { !state.confirmedOnly || it.confirmedThreat }
            .sortedWith(compareByDescending<Detection> { it.threatLevel.severity }.thenByDescending { it.lastSeenTimestamp })
        _uiState.update {
            it.copy(
                loading = false,
                candidates = candidates,
                selectedIds = if (selectAll) candidates.map { d -> d.id }.toSet() else it.selectedIds
            )
        }
    }

    // ------------------------------------------------------------------- create

    fun suggestedFileName(): String {
        val stamp = ExportEscaping.isoUtc(System.currentTimeMillis()).replace(":", "").replace("-", "")
        return "flockyou-evidence-$stamp.fyeb"
    }

    /**
     * Take ownership of the passphrase before the file picker opens. [passphrase] is wiped by
     * this view model; the caller must not keep another copy.
     */
    fun beginCreate(passphrase: CharArray, caseNote: String) {
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = passphrase
        pendingCaseNote = caseNote
    }

    fun cancelCreate() {
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = null
    }

    /** [target] is the document the user created, or null to use the share sheet. */
    fun finishCreate(target: Uri?) {
        val passphrase = pendingPassphrase
        pendingPassphrase = null
        val state = _uiState.value
        val selected = state.candidates.filter { it.id in state.selectedIds }
        if (passphrase == null) {
            viewModelScope.launch {
                // The picker has already created the document: without this an empty file stays
                target?.let { exportManager.discard(it) }
                _messages.send("The passphrase was not kept. Enter it again.")
            }
            return
        }
        if (selected.isEmpty() || state.busy) {
            SecureMemory.clear(passphrase)
            viewModelScope.launch { target?.let { exportManager.discard(it) } }
            return
        }
        val caseNote = pendingCaseNote
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                // The bundle is produced while it is written: nothing of it is held as a whole
                val write: (OutputStream) -> Unit = { out -> writeBundle(out, selected, state, passphrase, caseNote) }
                if (target != null) {
                    exportManager.writeTo(target, write)
                    _messages.send("Encrypted bundle saved (${selected.size} detections)")
                } else {
                    // The share copy is ciphertext; it is still wiped after a few minutes.
                    _shareIntents.send(exportManager.shareIntent(suggestedFileName(), "application/octet-stream", write))
                }
            } catch (e: Throwable) {
                // Throwable, not Exception: running out of memory has to end as a message, not
                // as a dead app. What reached the document has no authentication tag and can
                // never be opened, so it is removed (the share copy is wiped by ExportManager).
                val removed = target == null || withContext(NonCancellable) { exportManager.discard(target) }
                if (e is CancellationException) throw e
                Log.e(TAG, "Bundle creation failed", e)
                _messages.send(creationFailure(e, removed))
            } finally {
                SecureMemory.clear(passphrase)
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun creationFailure(e: Throwable, partialFileRemoved: Boolean): String {
        val reason = when (e) {
            is OutOfMemoryError -> "not enough memory for this many detections. Select fewer and try again."
            else -> e.message ?: "unknown error"
        }
        return "Could not create the bundle: $reason" +
            if (partialFileRemoved) "" else " An incomplete file was left where you saved it; it cannot be opened and can be deleted."
    }

    /**
     * Produce the bundle straight into [out]: every member is written into the ZIP as it is
     * generated, and the ZIP is encrypted as it is written. Blocking; runs on the IO dispatcher.
     */
    private fun writeBundle(
        out: OutputStream,
        selected: List<Detection>,
        state: EvidenceUiState,
        passphrase: CharArray,
        caseNote: String
    ) {
        val now = System.currentTimeMillis()
        val redaction = ExportRedaction(
            location = ExportRedaction.allowedLocation(state.locationPrecision, state.storeLocation),
            includeUserNotes = state.includeNotes
        )
        val rows = redaction.apply(selected)
        val window = SweepWindow(rows.minOf { it.timestamp }, rows.maxOf { it.lastSeenTimestamp }, "Evidence selection")
        // Only the selected rows feed the report, so nothing about unselected detections
        // (including where the user was) can end up in the bundle.
        val report = RouteSweepGenerator.generate(rows, window, now, isOwnDevice = isOwnDevice)
        val selection = "${rows.size} of ${state.candidates.size} detections; ${state.range.label}; " +
            "minimum threat level ${state.minThreat.displayName}" +
            if (state.confirmedOnly) "; user-confirmed threats only" else ""
        val metadata = exportManager.evidenceMetadata(now, selection, redaction, state.ephemeralMode, caseNote)
        val appName = exportManager.appName
        val appVersion = exportManager.appVersion
        EvidenceContainer.encryptTo(out, passphrase) { plain ->
            EvidenceBundle.write(plain, ExportEscaping.isoUtc(now)) { bundle ->
                EvidenceBundleContent.writeMembers(bundle, rows, metadata) { html ->
                    SweepReportRenderer.writeHtml(html, report, appName, appVersion)
                }
            }
        }
    }

    // ------------------------------------------------------------------- import

    fun loadImport(uri: Uri) {
        closeImport()
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            var copy: ExportManager.ImportedFile? = null
            try {
                // Refused on its first bytes, before a file that is not a bundle is copied
                val picked = exportManager.copyForImport(uri) { start ->
                    if (!EvidenceContainer.looksLikeContainer(start)) {
                        throw EvidenceContainerException(
                            EvidenceContainerException.Reason.NOT_A_BUNDLE, "This file is not a Flock-You evidence bundle"
                        )
                    }
                }
                copy = picked
                withContext(Dispatchers.IO) { EvidenceContainer.readHeader(picked.file) }
                importFile = picked.file
                copy = null
                _uiState.update { it.copy(importFileSha256 = picked.sha256, importFileSize = picked.size) }
            } catch (e: EvidenceContainerException) {
                _messages.send(e.message ?: "This file cannot be opened")
            } catch (e: Exception) {
                Log.e(TAG, "Could not read the picked file", e)
                _messages.send("Could not read the file: ${e.message ?: "unknown error"}")
            } finally {
                copy?.let { exportManager.discardWorkFile(it.file) }
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    /** Decrypt and verify the picked file. [passphrase] is wiped here. */
    fun openImport(passphrase: CharArray) {
        val file = importFile
        if (file == null || _uiState.value.busy) {
            SecureMemory.clear(passphrase)
            return
        }
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val (container, opened) = withContext(Dispatchers.IO) {
                    // The tag is checked over the whole file before anything is decrypted
                    val authentic = EvidenceContainer.open(file, passphrase)
                    try {
                        authentic to describe(authentic)
                    } catch (e: Throwable) {
                        authentic.close()
                        throw e
                    }
                }
                if (importFile !== file) {
                    // Closed, or another file picked, while this one was being checked
                    container.close()
                    return@launch
                }
                openedContainer?.close()
                openedContainer = container
                _uiState.update { it.copy(opened = opened) }
            } catch (e: EvidenceContainerException) {
                _messages.send(e.message ?: "The bundle could not be decrypted")
            } catch (e: EvidenceBundleException) {
                _messages.send("Decrypted, but the content is not a valid bundle: ${e.message}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable: content made to exhaust memory must not take the app down
                Log.e(TAG, "Bundle open failed", e)
                _messages.send("Could not open the bundle")
            } finally {
                SecureMemory.clear(passphrase)
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Check every member against the manifest and collect what the screen shows, reading the
     * decrypted archive as a stream: members are hashed as they pass, the records are counted
     * without being kept, and only the small metadata file is held.
     */
    private fun describe(container: EvidenceContainer.OpenedContainer): OpenedEvidence {
        var count: Int? = null
        var metadata: ByteArray? = null
        // The content was written by whoever made the bundle: read it defensively.
        val inspection = EvidenceBundle.inspect(container.plaintext()) { name, content ->
            when (name) {
                EvidenceBundleContent.DETECTIONS -> count = countRecords(content)
                EvidenceBundleContent.METADATA -> metadata = readAtMost(content, MAX_METADATA_BYTES)
            }
        }
        val details = ArrayList<Pair<String, String>>()
        try {
            metadata?.let { bytes ->
                val root = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
                fun text(vararg path: String): String? {
                    var node = root
                    for (i in 0 until path.size - 1) node = node.getAsJsonObject(path[i]) ?: return null
                    return node.get(path.last())?.takeIf { it.isJsonPrimitive }?.asString
                }
                text("selection")?.let { details += "Selection" to it }
                text("caseNote")?.let { details += "Note" to it }
                text("app", "version")?.let { details += "App version" to "$it (${text("app", "buildMode") ?: "?"})" }
                text("app", "privilegeMode")?.let { details += "Privilege mode" to it }
                text("device", "model")?.let {
                    details += "Device" to "${text("device", "manufacturer").orEmpty()} $it, Android ${text("device", "androidRelease") ?: "?"}"
                }
                text("privacy", "locationPrecision")?.let { details += "Location precision" to it }
            }
        } catch (e: Exception) {
            Log.w(TAG, "metadata.json is not readable")
        }
        return OpenedEvidence(
            createdUtc = inspection.manifest.createdUtc,
            intact = inspection.intact,
            checks = inspection.checks,
            detectionCount = count,
            details = details.map { (k, v) -> k to v.take(300) }
        )
    }

    /** How many records `detections.json` holds, or null when it is not a JSON array. */
    private fun countRecords(content: InputStream): Int? = try {
        val reader = JsonReader(InputStreamReader(content, Charsets.UTF_8))
        reader.isLenient = true
        var records = 0
        reader.beginArray()
        while (reader.hasNext()) {
            reader.skipValue()
            records++
        }
        reader.endArray()
        records
    } catch (e: EvidenceBundleException) {
        // The size limit of the archive, not a fault of this member
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "detections.json is not readable")
        null
    }

    /** The whole of [content] when it is at most [limit] bytes, otherwise null. */
    private fun readAtMost(content: InputStream, limit: Int): ByteArray? {
        val held = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val n = content.read(chunk)
            if (n < 0) return held.toByteArray()
            if (held.size() + n > limit) {
                Log.w(TAG, "metadata.json is not readable")
                return null
            }
            held.write(chunk, 0, n)
        }
    }

    fun suggestedZipName(): String = "flockyou-evidence-decrypted.zip"

    /** Save the decrypted ZIP where the user chose. This leaves the content unencrypted there. */
    fun saveDecryptedZip(uri: Uri) {
        val container = openedContainer ?: return
        viewModelScope.launch {
            try {
                // Decrypted as it is written. Once started, the stream has its own cipher and its
                // own handle on the file, so closing the import meanwhile does not cut it short.
                exportManager.writeTo(uri) { out -> container.plaintext().use { it.copyTo(out, COPY_BUFFER) } }
                _messages.send("Decrypted archive saved")
            } catch (e: Exception) {
                Log.e(TAG, "Could not save the decrypted archive", e)
                // An unfinished archive is not left behind in the clear
                withContext(NonCancellable) { exportManager.discard(uri) }
                _messages.send("Could not save: ${e.message ?: "unknown error"}")
            }
        }
    }

    fun closeImport() {
        releaseImport()
        _uiState.update { it.copy(importFileSha256 = null, importFileSize = 0, opened = null) }
    }

    private fun releaseImport() {
        openedContainer?.close()
        openedContainer = null
        importFile?.let(exportManager::discardWorkFile)
        importFile = null
    }

    override fun onCleared() {
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = null
        releaseImport()
    }

    private companion object {
        const val TAG = "EvidenceBundleViewModel"
        const val MAX_METADATA_BYTES = 1024 * 1024
        const val COPY_BUFFER = 64 * 1024
    }
}
