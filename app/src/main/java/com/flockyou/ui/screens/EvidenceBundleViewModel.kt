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
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    /** The encrypted file picked for import, and its plaintext once opened. Wiped on close. */
    private var importContainer: ByteArray? = null
    private var openedZip: ByteArray? = null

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
            viewModelScope.launch { _messages.send("The passphrase was not kept. Enter it again.") }
            return
        }
        if (selected.isEmpty() || state.busy) {
            SecureMemory.clear(passphrase)
            return
        }
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val container = withContext(Dispatchers.Default) { buildContainer(selected, state, passphrase) }
                if (target != null) {
                    exportManager.writeTo(target, container)
                    _messages.send("Encrypted bundle saved (${selected.size} detections)")
                } else {
                    // The share copy is ciphertext; it is still wiped after a few minutes.
                    _shareIntents.send(exportManager.shareIntent(suggestedFileName(), "application/octet-stream", container))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Bundle creation failed", e)
                _messages.send("Could not create the bundle: ${e.message ?: "unknown error"}")
            } finally {
                SecureMemory.clear(passphrase)
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun buildContainer(selected: List<Detection>, state: EvidenceUiState, passphrase: CharArray): ByteArray {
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
        val html = SweepReportRenderer.toHtml(report, exportManager.appName, exportManager.appVersion)
        val selection = "${rows.size} of ${state.candidates.size} detections; ${state.range.label}; " +
            "minimum threat level ${state.minThreat.displayName}" +
            if (state.confirmedOnly) "; user-confirmed threats only" else ""
        val metadata = exportManager.evidenceMetadata(now, selection, redaction, state.ephemeralMode, pendingCaseNote)
        val members = EvidenceBundleContent.assemble(rows, html, metadata)
        val zip = EvidenceBundle.build(members, ExportEscaping.isoUtc(now))
        try {
            return EvidenceContainer.encrypt(zip, passphrase)
        } finally {
            SecureMemory.clear(zip)
            members.values.forEach { SecureMemory.clear(it) }
        }
    }

    // ------------------------------------------------------------------- import

    fun loadImport(uri: Uri) {
        closeImport()
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val bytes = exportManager.readFrom(uri)
                withContext(Dispatchers.Default) { EvidenceContainer.parseHeader(bytes) }
                importContainer = bytes
                val sha = withContext(Dispatchers.Default) { EvidenceBundle.sha256Hex(bytes) }
                _uiState.update { it.copy(importFileSha256 = sha, importFileSize = bytes.size.toLong()) }
            } catch (e: EvidenceContainerException) {
                _messages.send(e.message ?: "This file cannot be opened")
            } catch (e: Exception) {
                Log.e(TAG, "Could not read the picked file", e)
                _messages.send("Could not read the file: ${e.message ?: "unknown error"}")
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    /** Decrypt and verify the picked file. [passphrase] is wiped here. */
    fun openImport(passphrase: CharArray) {
        val container = importContainer
        if (container == null || _uiState.value.busy) {
            SecureMemory.clear(passphrase)
            return
        }
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val (zip, opened) = withContext(Dispatchers.Default) {
                    val plain = EvidenceContainer.decrypt(container, passphrase)
                    try {
                        plain to describe(EvidenceBundle.read(plain))
                    } catch (e: Exception) {
                        SecureMemory.clear(plain)
                        throw e
                    }
                }
                SecureMemory.clear(openedZip)
                openedZip = zip
                _uiState.update { it.copy(opened = opened) }
            } catch (e: EvidenceContainerException) {
                _messages.send(e.message ?: "The bundle could not be decrypted")
            } catch (e: EvidenceBundleException) {
                _messages.send("Decrypted, but the content is not a valid bundle: ${e.message}")
            } catch (e: Exception) {
                Log.e(TAG, "Bundle open failed", e)
                _messages.send("Could not open the bundle")
            } finally {
                SecureMemory.clear(passphrase)
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun describe(verified: EvidenceBundle.Verified): OpenedEvidence {
        val details = ArrayList<Pair<String, String>>()
        var count: Int? = null
        // The content was written by whoever made the bundle: read it defensively.
        try {
            verified.members[EvidenceBundleContent.DETECTIONS]?.let {
                count = JsonParser.parseString(String(it, Charsets.UTF_8)).asJsonArray.size()
            }
        } catch (e: Exception) {
            Log.w(TAG, "detections.json is not readable")
        }
        try {
            verified.members[EvidenceBundleContent.METADATA]?.let { bytes ->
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
            createdUtc = verified.manifest.createdUtc,
            intact = verified.intact,
            checks = verified.checks,
            detectionCount = count,
            details = details.map { (k, v) -> k to v.take(300) }
        )
    }

    fun suggestedZipName(): String = "flockyou-evidence-decrypted.zip"

    /** Save the decrypted ZIP where the user chose. This leaves the content unencrypted there. */
    fun saveDecryptedZip(uri: Uri) {
        // A private copy, so closing the import while the write runs cannot blank what is being written.
        val zip = openedZip?.copyOf() ?: return
        viewModelScope.launch {
            try {
                exportManager.writeTo(uri, zip)
                _messages.send("Decrypted archive saved")
            } catch (e: Exception) {
                Log.e(TAG, "Could not save the decrypted archive", e)
                _messages.send("Could not save: ${e.message ?: "unknown error"}")
            } finally {
                SecureMemory.clear(zip)
            }
        }
    }

    fun closeImport() {
        SecureMemory.clear(openedZip)
        openedZip = null
        importContainer = null
        _uiState.update { it.copy(importFileSha256 = null, importFileSize = 0, opened = null) }
    }

    override fun onCleared() {
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = null
        SecureMemory.clear(openedZip)
        openedZip = null
        importContainer = null
    }

    private companion object {
        const val TAG = "EvidenceBundleViewModel"
    }
}
