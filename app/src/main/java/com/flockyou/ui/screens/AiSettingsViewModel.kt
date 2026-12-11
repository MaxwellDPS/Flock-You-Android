package com.flockyou.ui.screens

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ai.ModelDownloadManager
import com.flockyou.ai.onAiDisabled
import com.flockyou.ai.deleteModel
import com.flockyou.ai.forceRetryGeminiNano
import com.flockyou.ai.getDownloadedModelIds
import com.flockyou.ai.getGeminiNanoDiagnostics
import com.flockyou.ai.getGeminiNanoStatusMessage
import com.flockyou.ai.getModelStorageInfo
import com.flockyou.ai.getModelsDirectory
import com.flockyou.ai.importModel
import com.flockyou.ai.isAiCoreAvailable
import com.flockyou.ai.isGeminiNanoSupported
import com.flockyou.ai.retryAiEngine
import com.flockyou.ai.aiBackendLabel
import com.flockyou.ai.geminiNanoUnavailableMessage
import com.flockyou.ai.isPlayServicesInstalled
import com.flockyou.data.LlmEnginePreference
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.ModelFormat
import com.flockyou.data.AiSettingsRepository
import com.flockyou.data.AnalysisFeedback
import com.flockyou.data.FeedbackType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.worker.BackgroundAnalysisWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    private val application: Application,
    private val aiSettingsRepository: AiSettingsRepository,
    private val detectionAnalyzer: DetectionAnalyzer,
    private val modelDownloadManager: ModelDownloadManager
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "AiSettingsViewModel"
    }

    val aiSettings: StateFlow<AiSettings> = aiSettingsRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AiSettings()
        )

    val modelStatus: StateFlow<AiModelStatus> = detectionAnalyzer.modelStatus

    val isAnalyzing: StateFlow<Boolean> = detectionAnalyzer.isAnalyzing

    // Import and Gemini Nano retry run here; model downloads run in the application-scoped
    // ModelDownloadManager so leaving this screen does not cancel them.
    private val _downloadProgress = MutableStateFlow(0)
    private val _isDownloading = MutableStateFlow(false)

    val downloadProgress: StateFlow<Int> = combine(
        _isDownloading, _downloadProgress, modelDownloadManager.progress
    ) { localBusy, localProgress, managerProgress ->
        if (localBusy) localProgress else managerProgress
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private val _testResult = MutableStateFlow<String?>(null)
    val testResult: StateFlow<String?> = _testResult.asStateFlow()

    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()

    private val _deviceCapabilities = MutableStateFlow<DetectionAnalyzer.DeviceCapabilities?>(null)
    val deviceCapabilities: StateFlow<DetectionAnalyzer.DeviceCapabilities?> = _deviceCapabilities.asStateFlow()

    private val _selectedModelForDownload = MutableStateFlow<AiModel?>(null)
    val selectedModelForDownload: StateFlow<AiModel?> = _selectedModelForDownload.asStateFlow()

    val isDownloading: StateFlow<Boolean> = combine(
        _isDownloading, modelDownloadManager.isDownloading
    ) { localBusy, managerBusy -> localBusy || managerBusy }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _downloadError = MutableStateFlow<String?>(null)
    val downloadError: StateFlow<String?> = combine(
        _downloadError, modelDownloadManager.error
    ) { local, manager -> local ?: manager }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // Track downloaded models
    private val _downloadedModels = MutableStateFlow<Set<String>>(emptySet())
    val downloadedModels: StateFlow<Set<String>> = _downloadedModels.asStateFlow()

    // Active engine info
    val activeEngine: StateFlow<String> = detectionAnalyzer.activeEngineName

    /** Why the active engine differs from the requested one / last LLM failure, or null. */
    val engineNote: StateFlow<String?> = detectionAnalyzer.engineNote

    /**
     * AICore present (Gemini Nano possible). False until capabilities load, so the screen never
     * offers Gemini Nano on a phone that does not have it.
     */
    val hasAiCore: StateFlow<Boolean> = _deviceCapabilities
        .map { it?.hasAiCore == true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _playServicesInstalled = MutableStateFlow(false)

    /** Google Play services installed. Only then may the UI suggest updating it. */
    val playServicesInstalled: StateFlow<Boolean> = _playServicesInstalled.asStateFlow()

    /** Honest label of the AI backend in use, e.g. "Automatic: Gemma (on-device, MediaPipe)". */
    val backendLabel: StateFlow<String> = combine(aiSettings, activeEngine, hasAiCore) { settings, engine, aiCore ->
        val preference = LlmEnginePreference.entries.find { it.id == settings.preferredEngine }
            ?: LlmEnginePreference.AUTO
        aiBackendLabel(preference, engine, aiCore)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        aiBackendLabel(LlmEnginePreference.AUTO, null, false)
    )

    private val _isRetryingEngine = MutableStateFlow(false)
    val isRetryingEngine: StateFlow<Boolean> = _isRetryingEngine.asStateFlow()

    init {
        loadDeviceCapabilities()
        loadDownloadedModels()
        // Refresh the "downloaded" markers whenever a download (started here or before
        // this screen was opened) finishes
        viewModelScope.launch {
            modelDownloadManager.isDownloading.collect { busy ->
                if (!busy) loadDownloadedModels()
            }
        }
    }

    private fun loadDownloadedModels() {
        viewModelScope.launch {
            _downloadedModels.value = detectionAnalyzer.getDownloadedModelIds()
        }
    }

    /** Re-read which models are on disk (e.g. when the model picker opens). */
    fun refreshDownloadedModels() = loadDownloadedModels()

    /**
     * "Retry AI engine": clear recorded engine failures (health, MediaPipe crash lockout,
     * GPU fallback, Gemini Nano's cached "unavailable") and run engine selection again.
     */
    fun retryAiEngine() {
        viewModelScope.launch {
            if (_isRetryingEngine.value) return@launch
            _isRetryingEngine.value = true
            try {
                detectionAnalyzer.retryAiEngine()
                loadDownloadedModels()
                val note = detectionAnalyzer.engineNote.value
                Toast.makeText(
                    application,
                    if (note == null) "Active engine: ${detectionAnalyzer.activeEngineName.value}" else note,
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                _isRetryingEngine.value = false
            }
        }
    }

    private fun loadDeviceCapabilities() {
        viewModelScope.launch {
            _playServicesInstalled.value = withContext(Dispatchers.IO) { isPlayServicesInstalled(application) }
            val capabilities = detectionAnalyzer.getDeviceCapabilities()
            _deviceCapabilities.value = capabilities
            _availableModels.value = capabilities.supportedModels
        }
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setEnabled(enabled)
            if (enabled) {
                detectionAnalyzer.initializeModel()
                // Schedule background analysis if FP filtering is also enabled
                if (aiSettings.value.enableFalsePositiveFiltering) {
                    BackgroundAnalysisWorker.schedule(application)
                    BackgroundAnalysisWorker.schedulePendingAnalysis(application)
                    Log.d(TAG, "Scheduled background analysis workers (AI enabled)")
                }
            } else {
                // Cancel background analysis when AI is disabled
                BackgroundAnalysisWorker.cancel(application)
                // ...and release any loaded LLM so nothing keeps using it
                detectionAnalyzer.onAiDisabled()
                Log.d(TAG, "Cancelled background analysis worker and released LLM engines (AI disabled)")
            }
        }
    }

    fun setAnalyzeDetections(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setAnalyzeDetections(enabled)
        }
    }

    fun setGenerateThreatAssessments(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setGenerateThreatAssessments(enabled)
        }
    }

    fun setIdentifyUnknownDevices(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setIdentifyUnknownDevices(enabled)
        }
    }

    fun setAutoAnalyzeNewDetections(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setAutoAnalyzeNewDetections(enabled)
        }
    }

    fun setUseGpuAcceleration(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setUseGpuAcceleration(enabled)
            // Reinitialize model to apply new acceleration settings
            if (aiSettings.value.enabled) {
                detectionAnalyzer.initializeModel()
            }
        }
    }

    fun setUseNpuAcceleration(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setUseNpuAcceleration(enabled)
            // Reinitialize model to apply new acceleration settings
            if (aiSettings.value.enabled) {
                detectionAnalyzer.initializeModel()
            }
        }
    }

    fun setHuggingFaceToken(token: String) {
        viewModelScope.launch {
            // Stored only encrypted; tell the user when that is not possible on this device
            if (!aiSettingsRepository.setHuggingFaceToken(token)) {
                Toast.makeText(
                    application,
                    "Could not store the token securely on this device; it was not saved",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    fun setContextualAnalysis(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setContextualAnalysis(enabled)
        }
    }

    fun setBatchAnalysis(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setBatchAnalysis(enabled)
        }
    }

    fun setTrackFeedback(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setTrackFeedback(enabled)
        }
    }

    fun setFalsePositiveFiltering(enabled: Boolean) {
        viewModelScope.launch {
            aiSettingsRepository.setFalsePositiveFiltering(enabled)
            // Schedule or cancel background analysis based on current AI state
            if (enabled && aiSettings.value.enabled) {
                BackgroundAnalysisWorker.schedule(application)
                BackgroundAnalysisWorker.schedulePendingAnalysis(application)
                Log.d(TAG, "Scheduled background analysis workers (FP filtering enabled)")
            } else if (!enabled) {
                BackgroundAnalysisWorker.cancel(application)
                Log.d(TAG, "Cancelled background analysis workers (FP filtering disabled)")
            }
        }
    }

    fun setPreferredEngine(engineId: String) {
        viewModelScope.launch {
            aiSettingsRepository.setPreferredEngine(engineId)
            // Re-initialize with the new engine preference
            detectionAnalyzer.initializeModel()
        }
    }

    /**
     * Reset MediaPipe crash tracking and health state.
     * Re-enables MediaPipe if it was disabled due to repeated crashes.
     */
    fun resetMediaPipeHealth() {
        viewModelScope.launch {
            detectionAnalyzer.resetMediaPipeHealth()
            // Re-initialize to try MediaPipe again
            detectionAnalyzer.initializeModel()
            Toast.makeText(
                application,
                "MediaPipe reset - retrying initialization",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun selectModelForDownload(model: AiModel) {
        _selectedModelForDownload.value = model
    }

    fun clearSelectedModel() {
        _selectedModelForDownload.value = null
    }

    fun downloadModel(model: AiModel = _selectedModelForDownload.value ?: AiModel.RULE_BASED) {
        viewModelScope.launch {
            // Guard against concurrent downloads / imports
            if (isDownloading.value) {
                Toast.makeText(
                    application,
                    "Download already in progress",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            _downloadError.value = null
            modelDownloadManager.clearError()

            if (model == AiModel.RULE_BASED) {
                // No download needed for rule-based
                aiSettingsRepository.setSelectedModel(model.id)
                detectionAnalyzer.selectModel(model.id)
                Toast.makeText(
                    application,
                    "Using rule-based analysis",
                    Toast.LENGTH_SHORT
                ).show()
                _selectedModelForDownload.value = null
                return@launch
            }

            // Runs in the application-scoped manager: survives leaving this screen
            if (!modelDownloadManager.start(model)) {
                Toast.makeText(
                    application,
                    "Download already in progress",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            _selectedModelForDownload.value = null
        }
    }

    fun clearDownloadError() {
        _downloadError.value = null
        modelDownloadManager.clearError()
    }

    /**
     * Cancel an ongoing model download. Waits for the download to stop writing before the
     * UI leaves the "downloading" state, so a new download cannot overlap it.
     */
    fun cancelDownload() {
        viewModelScope.launch {
            modelDownloadManager.cancelAndJoin()
            loadDownloadedModels()
            Toast.makeText(
                application,
                "Download cancelled",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * Get storage info for a downloaded model.
     */
    fun getModelStorageInfo(modelId: String): String? {
        return detectionAnalyzer.getModelStorageInfo(modelId)
    }

    fun selectModel(model: AiModel) {
        viewModelScope.launch {
            // Coordinate engine preference with model selection so the correct
            // engine is used during initialization
            val engineId = when (model.modelFormat) {
                ModelFormat.TASK -> "mediapipe"
                ModelFormat.MLKIT_GENAI, ModelFormat.AICORE -> "gemini-nano"
                ModelFormat.NONE -> "rule-based"
            }
            aiSettingsRepository.setPreferredEngine(engineId)

            val success = detectionAnalyzer.selectModel(model.id)
            if (success) {
                Toast.makeText(
                    application,
                    "Switched to ${model.displayName}",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                // Model not downloaded, prompt download
                _selectedModelForDownload.value = model
                Toast.makeText(
                    application,
                    "${model.displayName} not downloaded",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun deleteModel() {
        viewModelScope.launch {
            val success = detectionAnalyzer.deleteModel()
            loadDownloadedModels()
            if (success) {
                Toast.makeText(
                    application,
                    "Model deleted, using rule-based analysis",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun initializeModel() {
        viewModelScope.launch {
            val success = detectionAnalyzer.initializeModel()
            if (success) {
                Toast.makeText(
                    application,
                    "Model initialized",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    application,
                    "Failed to initialize model",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun testAnalysis() {
        viewModelScope.launch {
            Log.i(TAG, "=== testAnalysis START ===")

            // Create a test detection
            val testDetection = Detection(
                protocol = DetectionProtocol.WIFI,
                detectionMethod = DetectionMethod.SSID_PATTERN,
                deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
                deviceName = "FLOCK-TEST-001",
                ssid = "Flock-Camera-A1B2C3",
                rssi = -65,
                signalStrength = SignalStrength.GOOD,
                threatLevel = ThreatLevel.HIGH,
                threatScore = 85,
                manufacturer = "Flock Safety"
            )

            Log.d(TAG, "Calling detectionAnalyzer.analyzeDetection()...")
            val result = detectionAnalyzer.analyzeDetection(testDetection)
            Log.i(TAG, "testAnalysis result: success=${result.success}, model=${result.modelUsed}, error=${result.error}")

            when {
                result.success -> {
                    _testResult.value = result.analysis
                    val modelInfo = if (result.modelUsed == "rule-based") "rule-based" else result.modelUsed
                    Log.i(TAG, "Test analysis succeeded with model: $modelInfo")
                    Toast.makeText(
                        application,
                        "Analysis completed in ${result.processingTimeMs}ms ($modelInfo)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                result.wasCancelled -> {
                    _testResult.value = null
                    Log.d(TAG, "Test analysis was cancelled")
                    // No toast for cancellation - user initiated it
                }
                else -> {
                    _testResult.value = null
                    Log.w(TAG, "Test analysis failed: ${result.error}")
                    Toast.makeText(
                        application,
                        result.error ?: "Analysis failed",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun submitFeedback(detectionId: String, feedbackType: FeedbackType, wasHelpful: Boolean) {
        viewModelScope.launch {
            val feedback = AnalysisFeedback(
                detectionId = detectionId,
                analysisTimestamp = System.currentTimeMillis(),
                wasHelpful = wasHelpful,
                feedbackType = feedbackType
            )
            detectionAnalyzer.recordFeedback(feedback)
            Toast.makeText(
                application,
                "Feedback recorded - thank you!",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun clearTestResult() {
        _testResult.value = null
    }

    /**
     * Cancel any ongoing AI analysis.
     */
    fun cancelAnalysis() {
        detectionAnalyzer.cancelAnalysis()
    }

    /**
     * Import a model file from a Uri (e.g., from file picker).
     */
    fun importModel(uri: android.net.Uri, model: AiModel) {
        viewModelScope.launch {
            if (isDownloading.value) {
                Toast.makeText(
                    application,
                    "Import already in progress",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            _isDownloading.value = true
            _downloadProgress.value = 0
            _downloadError.value = null

            try {
                val success = detectionAnalyzer.importModel(uri, model.id) { progress ->
                    _downloadProgress.value = progress
                }

                if (success) {
                    // Set engine preference to match the imported model
                    val engineId = when (model.modelFormat) {
                        ModelFormat.TASK -> "mediapipe"
                        ModelFormat.MLKIT_GENAI, ModelFormat.AICORE -> "gemini-nano"
                        ModelFormat.NONE -> "rule-based"
                    }
                    aiSettingsRepository.setPreferredEngine(engineId)
                    // Enable AI analysis after successful import
                    aiSettingsRepository.setEnabled(true)
                    Toast.makeText(
                        application,
                        "${model.displayName} imported successfully",
                        Toast.LENGTH_SHORT
                    ).show()
                    // Note: DetectionAnalyzer.importModel() already calls initializeModel()
                } else {
                    val reason = (detectionAnalyzer.modelStatus.value as? AiModelStatus.Error)?.message
                    val errorMsg = reason ?: "Failed to import ${model.displayName}"
                    _downloadError.value = errorMsg
                    Toast.makeText(
                        application,
                        errorMsg,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                _isDownloading.value = false
                _selectedModelForDownload.value = null
                // Keep the "downloaded" markers in sync with what is on disk
                loadDownloadedModels()
            }
        }
    }

    /**
     * Get the models directory path for manual file placement instructions.
     */
    fun getModelsDirectoryPath(): String {
        return detectionAnalyzer.getModelsDirectory().absolutePath
    }

    // ==================== GEMINI NANO DIAGNOSTICS ====================

    private val _geminiNanoDiagnostics = MutableStateFlow<com.flockyou.ai.GeminiNanoDiagnostics?>(null)
    val geminiNanoDiagnostics: StateFlow<com.flockyou.ai.GeminiNanoDiagnostics?> = _geminiNanoDiagnostics.asStateFlow()

    val geminiNanoStatus: StateFlow<com.flockyou.ai.GeminiNanoStatus> = detectionAnalyzer.geminiNanoModelStatus
    val geminiNanoDownloadProgress: StateFlow<Int> = detectionAnalyzer.geminiNanoDownloadProgress

    /**
     * Load detailed Gemini Nano diagnostics for troubleshooting.
     */
    fun loadGeminiNanoDiagnostics() {
        viewModelScope.launch {
            val diagnostics = detectionAnalyzer.getGeminiNanoDiagnostics()
            _geminiNanoDiagnostics.value = diagnostics
            Log.d(TAG, "Gemini Nano diagnostics loaded:\n${diagnostics.toDetailedReport()}")
        }
    }

    /**
     * Get user-friendly status message for Gemini Nano.
     */
    fun getGeminiNanoStatusMessage(): String {
        return detectionAnalyzer.getGeminiNanoStatusMessage()
    }

    /**
     * Force retry Gemini Nano download and initialization.
     * Use this when the user wants to retry after a failure.
     */
    fun forceRetryGeminiNano() {
        viewModelScope.launch {
            if (isDownloading.value) {
                Toast.makeText(
                    application,
                    "Download already in progress",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            _isDownloading.value = true
            _downloadProgress.value = 0
            _downloadError.value = null

            try {
                Log.i(TAG, "Starting Gemini Nano force retry...")
                val success = detectionAnalyzer.forceRetryGeminiNano { progress ->
                    _downloadProgress.value = progress
                }

                if (success) {
                    Log.i(TAG, "Gemini Nano force retry succeeded!")
                    Toast.makeText(
                        application,
                        "Gemini Nano is ready!",
                        Toast.LENGTH_SHORT
                    ).show()
                    // Refresh diagnostics
                    loadGeminiNanoDiagnostics()
                } else {
                    val diagnostics = detectionAnalyzer.getGeminiNanoDiagnostics()
                    val errorMsg = diagnostics.lastError ?: diagnostics.getSummary()
                    _downloadError.value = errorMsg
                    Log.w(TAG, "Gemini Nano force retry failed: $errorMsg")
                    Toast.makeText(
                        application,
                        errorMsg,
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                _isDownloading.value = false
            }
        }
    }

    /**
     * Check if Gemini Nano is supported on this device.
     */
    fun isGeminiNanoSupported(): Boolean {
        return detectionAnalyzer.isGeminiNanoSupported()
    }

    /**
     * Check if AICore is available on this device.
     */
    fun checkAiCoreAvailability() {
        viewModelScope.launch {
            val available = detectionAnalyzer.isAiCoreAvailable()
            Log.d(TAG, "AICore available: $available")
            // Say nothing on phones where Gemini Nano does not exist (no AICore, no Play services)
            val message = if (available) null else geminiNanoUnavailableMessage(
                aiCoreInstalled = false,
                playServicesInstalled = isPlayServicesInstalled(application),
                deviceSupported = detectionAnalyzer.isGeminiNanoSupported()
            )
            if (message != null) {
                Toast.makeText(application, message, Toast.LENGTH_LONG).show()
            }
        }
    }
}
