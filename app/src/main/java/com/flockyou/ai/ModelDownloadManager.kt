package com.flockyou.ai

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettingsRepository
import com.flockyou.data.ModelFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns model downloads for the whole application, so leaving the AI settings screen does
 * not cancel a download (it used to run in the ViewModel's scope). The screen observes
 * [isDownloading], [progress] and [error].
 *
 * Only one download runs at a time. [cancelAndJoin] waits for the cancelled download to
 * finish before it returns, and [isDownloading] stays true until then, so a new download
 * can never write the same ".tmp" file as one that is still unwinding.
 */
@Singleton
class ModelDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val detectionAnalyzer: DetectionAnalyzer,
    private val aiSettingsRepository: AiSettingsRepository
) {
    companion object {
        private const val TAG = "ModelDownloadManager"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var job: Job? = null

    @Volatile
    private var cancelRequested = false

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    private val _progress = MutableStateFlow(0)
    val progress: StateFlow<Int> = _progress.asStateFlow()

    private val _downloadingModelId = MutableStateFlow<String?>(null)
    val downloadingModelId: StateFlow<String?> = _downloadingModelId.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun clearError() {
        _error.value = null
    }

    /**
     * Start downloading [model]. Returns false (and starts nothing) if a download is
     * already running or still being cancelled.
     */
    fun start(model: AiModel): Boolean = synchronized(lock) {
        if (job?.isActive == true) return false
        cancelRequested = false
        _error.value = null
        _progress.value = 0
        _downloadingModelId.value = model.id
        _isDownloading.value = true
        job = scope.launch { runDownload(model) }
        true
    }

    /** Cancel the running download and wait until it has stopped writing. */
    suspend fun cancelAndJoin() {
        val running = synchronized(lock) { job }
        cancelRequested = true
        detectionAnalyzer.cancelDownload()
        running?.cancelAndJoin()
        _progress.value = 0
    }

    private suspend fun runDownload(model: AiModel) {
        var downloaded = false
        try {
            downloaded = detectionAnalyzer.downloadModel(model.id) { progress ->
                _progress.value = progress
            }
            if (downloaded) {
                Log.i(TAG, "Download succeeded for ${model.displayName}")
                // Engine preference follows the downloaded model
                val engineId = when (model.modelFormat) {
                    ModelFormat.TASK -> "mediapipe"
                    ModelFormat.MLKIT_GENAI, ModelFormat.AICORE -> "gemini-nano"
                    ModelFormat.NONE -> "rule-based"
                }
                aiSettingsRepository.setPreferredEngine(engineId)
                aiSettingsRepository.setEnabled(true)
            } else if (!cancelRequested) {
                // Show the real reason (gated model / bad token / Tor unavailable / HTTP error)
                val reason = (detectionAnalyzer.modelStatus.value as? AiModelStatus.Error)?.message
                _error.value = reason ?: "Failed to download ${model.displayName}"
                toast("Failed to download ${model.displayName}")
            }
        } finally {
            // Leave the "downloading" state before the model is loaded: loading is a
            // separate native step and must not keep the guard stuck if it stalls.
            synchronized(lock) {
                _isDownloading.value = false
                _downloadingModelId.value = null
            }
        }

        if (downloaded) {
            val initResult = detectionAnalyzer.initializeModel()
            Log.i(TAG, "initializeModel() after download returned: $initResult")
            val engine = detectionAnalyzer.activeEngineName.value
            val note = detectionAnalyzer.engineNote.value
            toast(if (note == null) "${model.displayName} ready ($engine)" else "${model.displayName} downloaded. $note")
        }
    }

    private suspend fun toast(message: String) {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
}
