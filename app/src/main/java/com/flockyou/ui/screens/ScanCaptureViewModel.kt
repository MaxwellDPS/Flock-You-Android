package com.flockyou.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.capture.CaptureControlRepository
import com.flockyou.capture.CaptureFormat
import com.flockyou.capture.CaptureFormatException
import com.flockyou.capture.CaptureLocationMode
import com.flockyou.capture.CaptureRequest
import com.flockyou.capture.CaptureStatus
import com.flockyou.capture.CaptureStore
import com.flockyou.testmode.TestModeOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * State and actions of the "Scan capture & replay" section of the test-mode screen.
 *
 * Recording and replay run in the `:scanning` process; this view model only writes requests
 * to [CaptureControlRepository] and shows the status the service reports back. Export
 * (share sheet, save-to) and import happen here, in the UI process, on explicit user action.
 */
@HiltViewModel
class ScanCaptureViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val controlRepository: CaptureControlRepository,
    private val testModeOrchestrator: TestModeOrchestrator
) : ViewModel() {

    val request: StateFlow<CaptureRequest> = controlRepository.request
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CaptureRequest())

    val status: StateFlow<CaptureStatus> = controlRepository.status
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CaptureStatus())

    private val _captures = MutableStateFlow<List<CaptureStore.CaptureFile>>(emptyList())
    val captures: StateFlow<List<CaptureStore.CaptureFile>> = _captures.asStateFlow()

    /** One-line result of the last import / export / purge, shown under the list. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    init {
        refreshCaptures()
        // The list changes when a recording starts or ends in the other process
        viewModelScope.launch {
            controlRepository.status.map { it.recording to it.recordingFile }
                .distinctUntilChanged()
                .collect { refreshCaptures() }
        }
    }

    fun refreshCaptures() {
        viewModelScope.launch {
            _captures.value = withContext(Dispatchers.IO) { CaptureStore.list(context) }
        }
    }

    // ==================== Recording ====================

    fun setOptions(
        redact: Boolean = request.value.redact,
        locationMode: CaptureLocationMode = request.value.locationMode,
        maxMinutes: Int = request.value.maxMinutes,
        maxMegabytes: Int = request.value.maxMegabytes
    ) {
        viewModelScope.launch {
            controlRepository.setRecordingOptions(redact, locationMode, maxMinutes, maxMegabytes)
        }
    }

    fun startRecording() {
        viewModelScope.launch { controlRepository.setRecordRequested(true) }
    }

    fun stopRecording() {
        viewModelScope.launch { controlRepository.setRecordRequested(false) }
    }

    // ==================== Replay ====================

    fun replay(name: String, speed: Float) {
        viewModelScope.launch { controlRepository.requestReplay(name, speed) }
    }

    fun stopReplay() {
        viewModelScope.launch { controlRepository.requestReplayStop() }
    }

    /** Remove every test-mode / replay detection from history. */
    fun purgeReplayDetections() {
        viewModelScope.launch {
            val removed = testModeOrchestrator.purgeTestDetections()
            _notice.value = "Removed $removed test / replay detections"
        }
    }

    // ==================== Files ====================

    fun delete(name: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { CaptureStore.delete(context, name) }
            refreshCaptures()
        }
    }

    /**
     * Copy the capture to the shared cache directory and build the share-sheet intent.
     * @param onReady receives the chooser intent on the main thread
     */
    fun share(name: String, onReady: (Intent) -> Unit) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { CaptureStore.prepareExport(context, name) }
            if (file == null) {
                _notice.value = "Could not prepare the capture for sharing"
                return@launch
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = CaptureFormat.MIME_TYPE
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            onReady(Intent.createChooser(send, "Share scan capture"))
        }
    }

    /** Save a capture to a document the user picked with the system file picker. */
    fun saveTo(name: String, destination: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { CaptureStore.copyTo(context, name, destination) }
            _notice.value = if (ok) "Capture saved" else "Could not save the capture"
        }
    }

    /** Import a capture from a document the user picked with the system file picker. */
    fun importFrom(source: Uri) {
        viewModelScope.launch {
            _notice.value = try {
                val name = withContext(Dispatchers.IO) { CaptureStore.importFrom(context, source) }
                "Imported $name"
            } catch (e: CaptureFormatException) {
                e.message ?: "Not a readable capture"
            }
            refreshCaptures()
        }
    }

    fun clearNotice() {
        _notice.value = null
    }
}
