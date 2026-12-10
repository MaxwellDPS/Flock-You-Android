package com.flockyou.ai

import android.content.Context
import android.util.Log
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModel
import com.flockyou.data.AiSettings
import com.flockyou.data.InferenceConfig
import com.flockyou.data.LlmEnginePreference
import com.flockyou.data.ModelFormat
import com.flockyou.data.model.Detection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM Engine Manager - Central coordinator for all on-device LLM inference.
 *
 * Implements a smart fallback chain:
 * 1. ML Kit GenAI (Gemini Nano) - Alpha API, Pixel 8+ only, best quality
 * 2. MediaPipe LLM (Gemma models) - Stable API, works on most devices
 * 3. Rule-based analysis - Always available fallback
 *
 * The manager automatically selects the best available engine based on:
 * - Device capabilities (Pixel 8+ for Gemini Nano)
 * - Model availability (downloaded models)
 * - Engine health status (tracks failures and recovers)
 *
 * Note: ML Kit GenAI is alpha and may have breaking changes. MediaPipe is stable.
 */
@Singleton
class LlmEngineManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val geminiNanoClient: GeminiNanoClient,
    private val mediaPipeLlmClient: MediaPipeLlmClient
) {
    companion object {
        private const val TAG = "LlmEngineManager"

        // Engine health thresholds
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val FAILURE_RESET_INTERVAL_MS = 300000L // 5 minutes

        // Timeout constants for AI operations. Each engine gets its own limit, well under
        // the overall budget, so a hung primary engine leaves time for the fallback.
        internal const val ENGINE_TIMEOUT_MS = 40_000L       // one engine, one request
        internal const val ANALYSIS_TIMEOUT_MS = 95_000L     // whole fallback chain (2 engines)
        private const val GENERATION_TIMEOUT_MS = 95_000L    // whole fallback chain (2 engines)

        /**
         * Engines to try after [currentEngine] failed. Empty when the user explicitly chose
         * the Rule-Based engine: that choice means no LLM runs at all.
         */
        internal fun fallbackOrder(currentEngine: LlmEngine, ruleBasedOnly: Boolean): List<LlmEngine> {
            if (ruleBasedOnly) return emptyList()
            return when (currentEngine) {
                LlmEngine.GEMINI_NANO -> listOf(LlmEngine.MEDIAPIPE, LlmEngine.RULE_BASED)
                LlmEngine.MEDIAPIPE -> listOf(LlmEngine.GEMINI_NANO, LlmEngine.RULE_BASED)
                LlmEngine.RULE_BASED -> listOf(LlmEngine.GEMINI_NANO, LlmEngine.MEDIAPIPE)
            }
        }

        /**
         * Explain, for the settings screen, why [active] is not what the user asked for.
         * Returns null when the active engine matches the request (so nothing to explain).
         *
         * @param notes per-engine reason it could not be used, as recorded during init
         */
        internal fun describeFallback(
            preference: LlmEnginePreference,
            active: LlmEngine,
            notes: Map<LlmEngine, String>
        ): String? {
            val wanted = when (preference) {
                LlmEnginePreference.RULE_BASED -> return null
                LlmEnginePreference.GEMINI_NANO -> listOf(LlmEngine.GEMINI_NANO)
                LlmEnginePreference.MEDIAPIPE -> listOf(LlmEngine.MEDIAPIPE)
                LlmEnginePreference.AUTO -> listOf(LlmEngine.GEMINI_NANO, LlmEngine.MEDIAPIPE)
            }
            if (preference == LlmEnginePreference.AUTO && active != LlmEngine.RULE_BASED) return null
            if (active in wanted) return null

            // Ended on rule-based: every LLM engine was tried, so explain each of them.
            val toExplain = if (active == LlmEngine.RULE_BASED) {
                listOf(LlmEngine.GEMINI_NANO, LlmEngine.MEDIAPIPE)
            } else {
                wanted
            }
            val reasons = toExplain.mapNotNull { engine ->
                notes[engine]?.let { "${engine.displayName}: $it" }
            }
            return if (reasons.isEmpty()) {
                "Using ${active.displayName}."
            } else {
                "Using ${active.displayName}. " + reasons.joinToString("; ")
            }
        }
    }

    // Current engine status
    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.NotInitialized)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

    // Active engine tracking
    private val _activeEngine = MutableStateFlow<LlmEngine>(LlmEngine.RULE_BASED)
    val activeEngine: StateFlow<LlmEngine> = _activeEngine.asStateFlow()

    // Every change of the active engine goes through here so the process-wide
    // "is an LLM active" flag used by the detection cards can never drift from it.
    private var activeEngineValue: LlmEngine
        get() = _activeEngine.value
        set(value) {
            _activeEngine.value = value
            EnrichmentStatus.setLlmEngineActive(value != LlmEngine.RULE_BASED)
        }

    // Why each LLM engine is not in use (last init or inference problem), for the UI.
    private val engineNotes = java.util.concurrent.ConcurrentHashMap<LlmEngine, String>()

    private val _engineNote = MutableStateFlow<String?>(null)

    /**
     * Human-readable reason the active engine is not the one the user asked for, or the
     * last inference failure of an LLM engine. Null when everything is as requested.
     */
    val engineNote: StateFlow<String?> = _engineNote.asStateFlow()

    // Engine health tracking
    private val engineHealth = mutableMapOf<LlmEngine, EngineHealth>()
    private val healthMutex = Mutex()

    // Initialization mutex
    private val initMutex = Mutex()
    private var isInitialized = false

    // Track the currently loaded model (for MediaPipe)
    private var _currentModel: AiModel = AiModel.RULE_BASED

    // True when the user explicitly chose the Rule-Based engine. While set, no code path
    // may "upgrade" the active engine to an LLM just because one happens to be loaded.
    @Volatile
    private var ruleBasedOnly = false

    /** Whether the user has explicitly restricted analysis to the rule-based engine. */
    fun isRuleBasedOnly(): Boolean = ruleBasedOnly

    // Track user's explicit engine preference so syncActiveEngine() respects it
    private var _userEnginePreference = LlmEnginePreference.AUTO

    init {
        // Initialize health tracking for all engines
        LlmEngine.entries.forEach { engine ->
            engineHealth[engine] = EngineHealth()
        }
    }

    /**
     * Initialize the LLM engine manager.
     * Respects the user's engine preference from settings.
     *
     * @param preferredModel The model user has selected (may influence engine choice)
     * @param settings Current AI settings
     * @return true if at least one engine is ready (even rule-based)
     */
    suspend fun initialize(
        preferredModel: AiModel,
        settings: AiSettings
    ): Boolean = initMutex.withLock {
        Log.i(TAG, "=== LlmEngineManager.initialize START ===")
        Log.d(TAG, "Preferred model: ${preferredModel.id} (${preferredModel.displayName})")
        Log.d(TAG, "Model format: ${preferredModel.modelFormat}")
        Log.d(TAG, "Engine preference: ${settings.preferredEngine}")

        _engineStatus.value = EngineStatus.Initializing

        // Parse the engine preference
        val enginePreference = LlmEnginePreference.entries.find { it.id == settings.preferredEngine }
            ?: LlmEnginePreference.AUTO
        ruleBasedOnly = enginePreference == LlmEnginePreference.RULE_BASED

        // Store user preference so syncActiveEngine() won't override it
        _userEnginePreference = enginePreference

        // Determine the engine based on user preference
        val initResult = when (enginePreference) {
            LlmEnginePreference.GEMINI_NANO -> {
                // User explicitly wants Gemini Nano
                Log.i(TAG, "User selected Gemini Nano engine")
                tryInitializeGeminiNano()
            }
            LlmEnginePreference.MEDIAPIPE -> {
                // User explicitly wants MediaPipe
                Log.i(TAG, "User selected MediaPipe engine")
                tryInitializeMediaPipe(settings, preferredModel)
            }
            LlmEnginePreference.RULE_BASED -> {
                // User explicitly wants rule-based only: release any LLM that is still
                // loaded from an earlier choice, so it is neither used nor holding memory
                Log.i(TAG, "User selected Rule-Based engine")
                if (geminiNanoClient.isReady()) geminiNanoClient.cleanup()
                if (mediaPipeLlmClient.isReady()) mediaPipeLlmClient.cleanup()
                EngineInitResult(LlmEngine.RULE_BASED, true)
            }
            LlmEnginePreference.AUTO -> {
                // Auto mode: try best available LLM engine regardless of selected model
                // The selected model preference is only used when a specific engine is chosen
                Log.i(TAG, "Auto mode: trying best available LLM engine")
                when (preferredModel.modelFormat) {
                    ModelFormat.MLKIT_GENAI, ModelFormat.AICORE -> {
                        // User selected Gemini Nano model - try that first
                        tryInitializeGeminiNano() ?: tryInitializeMediaPipe(settings)
                    }
                    ModelFormat.TASK -> {
                        // User explicitly selected a MediaPipe model - try that first
                        tryInitializeMediaPipe(settings, preferredModel) ?: tryInitializeGeminiNano()
                    }
                    ModelFormat.NONE -> {
                        // No specific model selected - try all engines in preference order
                        // This is the key fix: AUTO mode should try LLMs before rule-based
                        Log.i(TAG, "Auto mode with no model preference - trying all LLM engines")
                        tryInitializeGeminiNano() ?: tryInitializeMediaPipe(settings)
                    }
                }
            }
        }

        // Determine final result with fallback handling
        val finalResult = when {
            // If initialization succeeded, use it
            initResult != null && initResult.success -> initResult

            // AUTO mode - try the full fallback chain
            enginePreference == LlmEnginePreference.AUTO -> tryFallbackChain(settings)

            // Specific engine requested but failed - try other LLM engines before rule-based
            else -> {
                Log.w(TAG, "Requested engine ${enginePreference.displayName} failed to initialize, trying other LLM engines")
                // Try other LLM engines before giving up - user likely wants ANY LLM, not just rule-based
                when (enginePreference) {
                    LlmEnginePreference.GEMINI_NANO -> tryInitializeMediaPipe(settings)
                    LlmEnginePreference.MEDIAPIPE -> tryInitializeGeminiNano()
                    else -> null
                }
            }
        }

        if (finalResult != null && finalResult.success) {
            activeEngineValue = finalResult.engine
            _currentModel = finalResult.model ?: when (finalResult.engine) {
                LlmEngine.GEMINI_NANO -> AiModel.GEMINI_NANO
                LlmEngine.MEDIAPIPE -> AiModel.GEMMA3_1B // Default MediaPipe model
                LlmEngine.RULE_BASED -> AiModel.RULE_BASED
            }
            _engineStatus.value = EngineStatus.Ready(finalResult.engine)
            isInitialized = true
            _engineNote.value = describeFallback(enginePreference, finalResult.engine, engineNotes)
            Log.i(TAG, "Engine manager initialized successfully with: ${finalResult.engine}, model: ${_currentModel.displayName}")
            return@withLock true
        }

        // Always have rule-based as final fallback
        activeEngineValue = LlmEngine.RULE_BASED
        _currentModel = AiModel.RULE_BASED
        _engineStatus.value = EngineStatus.Ready(LlmEngine.RULE_BASED)
        isInitialized = true
        _engineNote.value = describeFallback(enginePreference, LlmEngine.RULE_BASED, engineNotes)
        Log.w(TAG, "No LLM engine available, using rule-based fallback")
        return@withLock true
    }

    /**
     * Try to initialize Gemini Nano via ML Kit GenAI.
     */
    private suspend fun tryInitializeGeminiNano(): EngineInitResult? = withContext(Dispatchers.IO) {
        Log.d(TAG, "Attempting Gemini Nano initialization...")

        // Check if engine is healthy
        val health = engineHealth[LlmEngine.GEMINI_NANO]
        if (health != null && !health.isHealthy()) {
            Log.w(TAG, "Gemini Nano engine marked unhealthy, skipping (failures: ${health.consecutiveFailures})")
            engineNotes[LlmEngine.GEMINI_NANO] =
                "paused after ${health.consecutiveFailures} failures (${health.lastError ?: "unknown error"})"
            return@withContext null
        }

        // Check device support
        if (!geminiNanoClient.isDeviceSupported()) {
            Log.d(TAG, "Device does not support Gemini Nano")
            engineNotes[LlmEngine.GEMINI_NANO] = "needs a Pixel 8 or newer on Android 14+"
            return@withContext null
        }

        // Check model availability
        val modelStatus = geminiNanoClient.checkModelAvailability()
        Log.d(TAG, "Gemini Nano model status: $modelStatus")

        // Try to initialize
        val initialized = geminiNanoClient.initialize()
        if (initialized && geminiNanoClient.isReady()) {
            Log.i(TAG, "Gemini Nano initialized successfully!")
            recordSuccess(LlmEngine.GEMINI_NANO)
            return@withContext EngineInitResult(LlmEngine.GEMINI_NANO, true)
        }

        val nanoStatus = geminiNanoClient.getStatus()
        Log.w(TAG, "Gemini Nano initialization failed: $nanoStatus")
        val reason = when {
            geminiNanoClient.isFeatureUnavailable() -> "not available on this device"
            nanoStatus is GeminiNanoStatus.NeedsDownload -> "model not downloaded yet"
            nanoStatus is GeminiNanoStatus.Downloading -> "model is still downloading"
            nanoStatus is GeminiNanoStatus.NotSupported -> "not available on this device"
            else -> geminiNanoClient.getLastError() ?: "initialization failed"
        }
        // Only a real error counts against the engine's health. "Not on this device" and
        // "not downloaded yet" are states, and counting them paused the engine for five
        // minutes right when the user finished the download.
        if (nanoStatus is GeminiNanoStatus.Error) {
            recordFailure(LlmEngine.GEMINI_NANO, reason)
        }
        engineNotes[LlmEngine.GEMINI_NANO] = reason
        null
    }

    /**
     * Try to initialize MediaPipe LLM with the specified or best available model.
     */
    private suspend fun tryInitializeMediaPipe(
        settings: AiSettings,
        preferredModel: AiModel? = null
    ): EngineInitResult? = withContext(Dispatchers.IO) {
        Log.d(TAG, "Attempting MediaPipe initialization...")

        // Check if engine is healthy
        val health = engineHealth[LlmEngine.MEDIAPIPE]
        if (health != null && !health.isHealthy()) {
            Log.w(TAG, "MediaPipe engine marked unhealthy, skipping (failures: ${health.consecutiveFailures})")
            engineNotes[LlmEngine.MEDIAPIPE] =
                "paused after ${health.consecutiveFailures} failures (${health.lastError ?: "unknown error"})"
            return@withContext null
        }

        val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)

        // Determine which model to use
        val modelsToTry = if (preferredModel != null && preferredModel.modelFormat == ModelFormat.TASK) {
            listOf(preferredModel) + getMediaPipeModelsByPreference()
        } else {
            getMediaPipeModelsByPreference()
        }

        var attemptedLoad = false
        for (model in modelsToTry) {
            val modelFile = findModelFile(modelDir, model)
            if (modelFile != null) {
                attemptedLoad = true
                Log.d(TAG, "Found model file: ${modelFile.name} for ${model.displayName}")

                val config = InferenceConfig.fromSettings(settings)
                val initialized = mediaPipeLlmClient.initialize(modelFile, config)

                if (initialized && mediaPipeLlmClient.isReady()) {
                    Log.i(TAG, "MediaPipe initialized with ${model.displayName}")
                    recordSuccess(LlmEngine.MEDIAPIPE)
                    return@withContext EngineInitResult(LlmEngine.MEDIAPIPE, true, model)
                }

                Log.w(TAG, "MediaPipe initialization failed for ${model.displayName}")
            }
        }

        if (attemptedLoad) {
            val loadError = (mediaPipeLlmClient.getStatus() as? MediaPipeLlmStatus.Error)?.message
            recordFailure(LlmEngine.MEDIAPIPE, loadError ?: "Model file present but failed to load")
            engineNotes[LlmEngine.MEDIAPIPE] = "model failed to load" + (loadError?.let { " ($it)" } ?: "")
        } else {
            engineNotes[LlmEngine.MEDIAPIPE] = "no model downloaded"
            // Nothing downloaded yet. That is not an engine fault: counting it as one
            // marked MediaPipe "unhealthy" and made the init that runs right after the
            // user downloads a model skip it for the next five minutes.
            Log.w(TAG, "No MediaPipe-compatible models found")
        }
        null
    }

    /**
     * Try fallback chain when primary engine fails.
     */
    private suspend fun tryFallbackChain(settings: AiSettings): EngineInitResult? {
        Log.d(TAG, "Trying fallback chain...")

        // Try Gemini Nano first (if not already tried)
        val geminiResult = tryInitializeGeminiNano()
        if (geminiResult != null) return geminiResult

        // Try MediaPipe
        val mediaPipeResult = tryInitializeMediaPipe(settings)
        if (mediaPipeResult != null) return mediaPipeResult

        // Rule-based is always available
        return EngineInitResult(LlmEngine.RULE_BASED, true)
    }

    /**
     * Get list of MediaPipe models ordered by preference (smaller/faster first).
     */
    private fun getMediaPipeModelsByPreference(): List<AiModel> = listOf(
        AiModel.GEMMA3_1B,    // Smallest, fastest
        AiModel.GEMMA_2B_CPU, // CPU optimized
        AiModel.GEMMA_2B_GPU  // Larger, better quality
    )

    /**
     * Find the model file for a given model.
     */
    private fun findModelFile(modelDir: File, model: AiModel): File? {
        val extension = AiModel.getFileExtension(model)
        val primaryFile = File(modelDir, "${model.id}$extension")

        if (primaryFile.exists() && primaryFile.length() > 10_000_000) { // > 10MB
            return primaryFile
        }

        // Try alternate extension
        val alternateExtension = if (extension == ".task") ".bin" else ".task"
        val alternateFile = File(modelDir, "${model.id}$alternateExtension")

        if (alternateFile.exists() && alternateFile.length() > 10_000_000) {
            return alternateFile
        }

        return null
    }

    /**
     * Sync the active engine to the best available one.
     * Call this before analysis to ensure we use the best engine that's ready.
     * This handles the case where an engine becomes ready after initial initialization.
     *
     * IMPORTANT: Respects the user's explicit engine preference. Only upgrades
     * engines automatically in AUTO mode. When the user explicitly selected an
     * engine, only allows recovery from RULE_BASED back to their chosen engine.
     */
    fun syncActiveEngine() {
        val geminiReady = geminiNanoClient.isReady()
        val mediaPipeReady = mediaPipeLlmClient.isReady()
        val currentActive = _activeEngine.value

        Log.d(TAG, "syncActiveEngine: geminiReady=$geminiReady, mediaPipeReady=$mediaPipeReady, current=$currentActive, userPref=$_userEnginePreference")

        // Honour an explicit Rule-Based choice: never upgrade away from it.
        if (ruleBasedOnly) return

        // The active engine went away (AICore withdrew the feature, the model was
        // unloaded): stop reporting it as active. The upgrade rules below then pick
        // whatever is still ready.
        if (currentActive != LlmEngine.RULE_BASED && !isEngineReady(currentActive)) {
            val replacement = when {
                geminiReady -> LlmEngine.GEMINI_NANO
                mediaPipeReady -> LlmEngine.MEDIAPIPE
                else -> LlmEngine.RULE_BASED
            }
            Log.w(TAG, "Active engine $currentActive is no longer ready, switching to $replacement")
            activeEngineValue = replacement
            _currentModel = when (replacement) {
                LlmEngine.GEMINI_NANO -> AiModel.GEMINI_NANO
                LlmEngine.MEDIAPIPE -> if (_currentModel.modelFormat == ModelFormat.TASK) _currentModel else AiModel.GEMMA3_1B
                LlmEngine.RULE_BASED -> AiModel.RULE_BASED
            }
            _engineStatus.value = EngineStatus.Ready(replacement)
            _engineNote.value = "${currentActive.displayName} stopped being available" +
                (engineNotes[currentActive]?.let { " ($it)" } ?: "") +
                ". Using ${replacement.displayName}."
            return
        }

        // Upgrade to a better engine only in AUTO mode; with an explicit choice, only
        // recover from RULE_BASED back to the chosen engine (from main b3a2030).
        when {
            geminiReady && currentActive != LlmEngine.GEMINI_NANO &&
                (_userEnginePreference == LlmEnginePreference.AUTO ||
                    (_userEnginePreference == LlmEnginePreference.GEMINI_NANO && currentActive == LlmEngine.RULE_BASED)) -> {
                Log.i(TAG, "Upgrading active engine from $currentActive to GEMINI_NANO")
                activeEngineValue = LlmEngine.GEMINI_NANO
                _currentModel = AiModel.GEMINI_NANO
                _engineStatus.value = EngineStatus.Ready(LlmEngine.GEMINI_NANO)
                _engineNote.value = null
            }
            mediaPipeReady && currentActive == LlmEngine.RULE_BASED &&
                (_userEnginePreference == LlmEnginePreference.AUTO ||
                    _userEnginePreference == LlmEnginePreference.MEDIAPIPE) -> {
                Log.i(TAG, "Upgrading active engine from RULE_BASED to MEDIAPIPE")
                activeEngineValue = LlmEngine.MEDIAPIPE
                if (_currentModel == AiModel.RULE_BASED) {
                    _currentModel = AiModel.GEMMA3_1B
                }
                _engineStatus.value = EngineStatus.Ready(LlmEngine.MEDIAPIPE)
                _engineNote.value = null
            }
        }
    }

    /**
     * Analyze a detection using the best available engine with automatic fallback.
     *
     * Includes timeout protection to prevent indefinite hangs during AI analysis.
     *
     * @param detection The detection to analyze
     * @param enrichedData Optional enriched heuristics data from the detector that created this detection.
     *                     When provided, enables more accurate and contextual LLM analysis.
     */
    suspend fun analyzeDetection(
        detection: Detection,
        enrichedData: EnrichedDetectorData? = null,
        privilegeMode: com.flockyou.privilege.PrivilegeMode? = null
    ): AiAnalysisResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()

        // Explicit Rule-Based choice: no LLM runs (the caller produces the rule-based result)
        if (ruleBasedOnly) {
            return@withContext AiAnalysisResult(
                success = false,
                error = "Rule-based analysis selected",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = "none"
            )
        }

        // Ensure initialized
        if (!isInitialized) {
            Log.w(TAG, "Engine manager not initialized, returning error")
            return@withContext AiAnalysisResult(
                success = false,
                error = "LLM engine not initialized",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = "none"
            )
        }

        // Sync active engine to best available before analysis
        syncActiveEngine()

        val currentEngine = _activeEngine.value
        Log.d(TAG, "analyzeDetection: starting with active engine = $currentEngine")
        Log.d(TAG, "  geminiNanoClient.isReady() = ${geminiNanoClient.isReady()}")
        Log.d(TAG, "  mediaPipeLlmClient.isReady() = ${mediaPipeLlmClient.isReady()}")

        try {
            // Wrap entire analysis in timeout to prevent indefinite hangs
            val result = withTimeoutOrNull(ANALYSIS_TIMEOUT_MS) {
                // Try current active engine first
                var analysisResult = tryAnalyzeWithEngine(currentEngine, detection, enrichedData, privilegeMode)
                Log.d(TAG, "  tryAnalyzeWithEngine($currentEngine) returned: success=${analysisResult?.success}, error=${analysisResult?.error}")

                // If failed, try fallback chain
                if (analysisResult == null || !analysisResult.success) {
                    Log.w(TAG, "Primary engine $currentEngine failed, trying fallback chain")

                    for (engine in getFallbackOrder(currentEngine)) {
                        Log.d(TAG, "  Trying fallback engine: $engine")
                        analysisResult = tryAnalyzeWithEngine(engine, detection, enrichedData, privilegeMode)
                        Log.d(TAG, "    Result: success=${analysisResult?.success}, error=${analysisResult?.error}")
                        if (analysisResult != null && analysisResult.success) {
                            Log.i(TAG, "Fallback to $engine succeeded!")
                            // Only permanently switch active engine in AUTO mode.
                            // When user explicitly selected an engine, use fallback for this request only.
                            if (engine != LlmEngine.RULE_BASED && engine != currentEngine) {
                                if (_userEnginePreference == LlmEnginePreference.AUTO) {
                                    Log.i(TAG, "AUTO mode: Updating active engine to $engine after successful fallback")
                                    activeEngineValue = engine
                                } else {
                                    Log.i(TAG, "User selected ${_userEnginePreference.displayName}, using $engine for this request only")
                                }
                            }
                            break
                        }
                    }
                }
                analysisResult
            }

            // Return result or timeout error
            result ?: AiAnalysisResult(
                success = false,
                error = "Analysis timed out after ${ANALYSIS_TIMEOUT_MS / 1000} seconds",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = "none"
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Detection analysis timed out after ${ANALYSIS_TIMEOUT_MS}ms")
            AiAnalysisResult(
                success = false,
                error = "Analysis timed out",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = "none"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Detection analysis failed with exception: ${e.message}", e)
            AiAnalysisResult(
                success = false,
                error = "Analysis failed: ${e.message}",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = "none"
            )
        }
    }

    /**
     * Try to analyze with a specific engine.
     *
     * @param engine The LLM engine to use
     * @param detection The detection to analyze
     * @param enrichedData Optional enriched heuristics data for more accurate analysis
     */
    private suspend fun tryAnalyzeWithEngine(
        engine: LlmEngine,
        detection: Detection,
        enrichedData: EnrichedDetectorData? = null,
        privilegeMode: com.flockyou.privilege.PrivilegeMode? = null
    ): AiAnalysisResult? {
        if (ruleBasedOnly && engine != LlmEngine.RULE_BASED) return null
        return try {
            withTimeout(ENGINE_TIMEOUT_MS) { when (engine) {
                LlmEngine.GEMINI_NANO -> {
                    val isReady = geminiNanoClient.isReady()
                    Log.d(TAG, "tryAnalyzeWithEngine(GEMINI_NANO): isReady=$isReady, hasEnrichedData=${enrichedData != null}")
                    if (isReady) {
                        Log.d(TAG, "Calling geminiNanoClient.analyzeDetection() with enrichedData=${enrichedData?.javaClass?.simpleName}")
                        val result = geminiNanoClient.analyzeDetection(detection, enrichedData, privilegeMode)
                        Log.d(TAG, "geminiNanoClient.analyzeDetection() returned: success=${result.success}, modelUsed=${result.modelUsed}, error=${result.error}")
                        if (result.success) {
                            recordSuccess(LlmEngine.GEMINI_NANO)
                            Log.i(TAG, "GEMINI_NANO analysis succeeded!")
                        } else {
                            recordFailure(LlmEngine.GEMINI_NANO, result.error ?: "Unknown error")
                            Log.w(TAG, "GEMINI_NANO analysis failed: ${result.error}")
                        }
                        result
                    } else {
                        Log.d(TAG, "GEMINI_NANO not ready, skipping")
                        null
                    }
                }
                LlmEngine.MEDIAPIPE -> {
                    if (mediaPipeLlmClient.isReady()) {
                        Log.d(TAG, "Calling mediaPipeLlmClient.analyzeDetection() with enrichedData=${enrichedData?.javaClass?.simpleName}")
                        val result = mediaPipeLlmClient.analyzeDetection(detection, _currentModel, enrichedData, privilegeMode)
                        if (result.success) {
                            recordSuccess(LlmEngine.MEDIAPIPE)
                        } else {
                            recordFailure(LlmEngine.MEDIAPIPE, result.error ?: "Unknown error")
                            // Check for detokenizer crash - MediaPipe will handle session recreation internally
                            if (result.error?.contains("RET_CHECK") == true ||
                                result.error?.contains("detokenizer") == true) {
                                Log.w(TAG, "MediaPipe detokenizer error detected, session will be recreated on next call")
                            }
                        }
                        result
                    } else null
                }
                LlmEngine.RULE_BASED -> {
                    // Rule-based is handled by DetectionAnalyzer
                    null
                }
            } }
        } catch (e: TimeoutCancellationException) {
            // Either this engine's own ENGINE_TIMEOUT_MS (a failure of this engine), or the
            // caller's overall budget ran out (the caller is cancelled). In the second case
            // the next engine must not be tried or charged a false "timed out" failure.
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Engine $engine timed out")
            recordFailure(engine, "Timed out")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Engine $engine threw exception", e)
            recordFailure(engine, e.message ?: "Exception")
            null
        }
    }

    /**
     * Get the fallback order for engines.
     */
    private fun getFallbackOrder(currentEngine: LlmEngine): List<LlmEngine> =
        fallbackOrder(currentEngine, ruleBasedOnly)

    /**
     * Generate text response using the best available engine.
     * Used for custom prompts (pattern analysis, user explanations, etc.)
     *
     * Includes timeout protection to prevent indefinite hangs during generation.
     */
    suspend fun generateResponse(prompt: String): String? = withContext(Dispatchers.IO) {
        // Explicit Rule-Based choice: no LLM generation
        if (ruleBasedOnly) return@withContext null
        // No generative engine loaded: nothing to wait for (and nothing timed out)
        if (!isGenerationAvailable()) {
            Log.d(TAG, "Text generation skipped: no LLM engine is loaded (rule-based only)")
            return@withContext null
        }
        try {
            // Sentinel: tells "no engine produced a response" apart from a real timeout,
            // which withTimeoutOrNull also reports as null.
            val noResponse = "\u0000no-response"
            val outcome = withTimeoutOrNull(GENERATION_TIMEOUT_MS) {
                // Try with the active engine first
                val activeEng = _activeEngine.value

                when (activeEng) {
                    LlmEngine.GEMINI_NANO -> {
                        if (geminiNanoClient.isReady()) {
                            try {
                                val response = geminiNanoClient.generateResponse(prompt)
                                if (response != null) {
                                    recordSuccess(LlmEngine.GEMINI_NANO)
                                    return@withTimeoutOrNull response
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.e(TAG, "Gemini Nano generation failed", e)
                                recordFailure(LlmEngine.GEMINI_NANO, e.message ?: "Generation failed")
                            }
                        }
                    }
                    LlmEngine.MEDIAPIPE -> {
                        if (mediaPipeLlmClient.isReady()) {
                            try {
                                val response = mediaPipeLlmClient.generateResponse(prompt)
                                if (response != null) {
                                    recordSuccess(LlmEngine.MEDIAPIPE)
                                    return@withTimeoutOrNull response
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.e(TAG, "MediaPipe generation failed", e)
                                recordFailure(LlmEngine.MEDIAPIPE, e.message ?: "Generation failed")
                            }
                        }
                    }
                    LlmEngine.RULE_BASED -> {
                        // Rule-based doesn't support free-form generation
                        Log.d(TAG, "Rule-based engine doesn't support generateResponse")
                    }
                }

                // Try fallback engines
                for (engine in getFallbackOrder(activeEng)) {
                    when (engine) {
                        LlmEngine.GEMINI_NANO -> {
                            if (geminiNanoClient.isReady()) {
                                try {
                                    val response = geminiNanoClient.generateResponse(prompt)
                                    if (response != null) {
                                        recordSuccess(LlmEngine.GEMINI_NANO)
                                        return@withTimeoutOrNull response
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e(TAG, "Gemini Nano fallback generation failed", e)
                                }
                            }
                        }
                        LlmEngine.MEDIAPIPE -> {
                            if (mediaPipeLlmClient.isReady()) {
                                try {
                                    val response = mediaPipeLlmClient.generateResponse(prompt)
                                    if (response != null) {
                                        recordSuccess(LlmEngine.MEDIAPIPE)
                                        return@withTimeoutOrNull response
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e(TAG, "MediaPipe fallback generation failed", e)
                                }
                            }
                        }
                        LlmEngine.RULE_BASED -> {
                            // Skip - doesn't support generation
                        }
                    }
                }

                noResponse
            }
            when (outcome) {
                null -> {
                    Log.w(TAG, "Text generation timed out after ${GENERATION_TIMEOUT_MS}ms")
                    null
                }
                noResponse -> {
                    Log.w(TAG, "Text generation produced no response (no engine returned text)")
                    null
                }
                else -> outcome
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Text generation timed out: ${e.message}")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Text generation failed with exception: ${e.message}", e)
            null
        }
    }

    /**
     * Record a successful operation for an engine.
     */
    private suspend fun recordSuccess(engine: LlmEngine) = healthMutex.withLock {
        engineHealth[engine]?.let { health ->
            health.consecutiveFailures = 0
            health.lastSuccessTime = System.currentTimeMillis()
        }
        // The engine works again: drop its stale failure note.
        if (engineNotes.remove(engine) != null && activeEngineValue == engine) {
            _engineNote.value = null
        }
    }

    /**
     * Record a failure for an engine.
     */
    private suspend fun recordFailure(engine: LlmEngine, error: String) = healthMutex.withLock {
        engineHealth[engine]?.let { health ->
            health.consecutiveFailures++
            health.lastFailureTime = System.currentTimeMillis()
            health.lastError = error
            Log.w(TAG, "Engine $engine failure #${health.consecutiveFailures}: $error")
        }
        if (engine != LlmEngine.RULE_BASED) {
            engineNotes[engine] = error
            // Surface runtime failures too: the result the user just got came from a
            // fallback, and the settings screen should say why.
            if (isInitialized) {
                _engineNote.value = "${engine.displayName} failed: $error"
            }
        }
    }

    /**
     * True when free-form text generation can produce anything: an LLM engine (Gemini Nano or
     * MediaPipe) is loaded and the user has not chosen rule-based only. Callers that build an
     * LLM prompt (correlation enhancement, FP analysis) check this first and skip the work
     * otherwise; the rule-based engine has no generateResponse().
     */
    fun isGenerationAvailable(): Boolean =
        !ruleBasedOnly && (geminiNanoClient.isReady() || mediaPipeLlmClient.isReady())

    /**
     * Check if a specific engine is ready for inference.
     */
    fun isEngineReady(engine: LlmEngine): Boolean {
        return when (engine) {
            LlmEngine.GEMINI_NANO -> geminiNanoClient.isReady()
            LlmEngine.MEDIAPIPE -> mediaPipeLlmClient.isReady()
            LlmEngine.RULE_BASED -> true
        }
    }

    /**
     * Get the status of a specific engine.
     */
    fun getEngineHealth(engine: LlmEngine): EngineHealth? = engineHealth[engine]

    /**
     * Reset health tracking for an engine (e.g., after model re-download).
     */
    suspend fun resetEngineHealth(engine: LlmEngine) = healthMutex.withLock {
        engineHealth[engine] = EngineHealth()
        engineNotes.remove(engine)
        Log.i(TAG, "Reset health for engine: $engine")
    }

    /**
     * Forget every recorded failure so the next [initialize] tries all engines again.
     * Backs the "Retry AI engine" action in AI settings.
     */
    suspend fun resetAllEngineHealth() = healthMutex.withLock {
        LlmEngine.entries.forEach { engineHealth[it] = EngineHealth() }
        engineNotes.clear()
        _engineNote.value = null
        Log.i(TAG, "Reset health for all engines")
    }

    /**
     * Release every LLM engine and fall back to rule-based analysis, keeping the manager
     * usable. Used when the user selects the Rule-Based model or deletes the model file:
     * without this the native session (and roughly 1 GB of model memory) stayed loaded
     * and kept being used.
     */
    suspend fun unloadLlmEngines() {
        geminiNanoClient.cleanup()
        mediaPipeLlmClient.cleanup()
        activeEngineValue = LlmEngine.RULE_BASED
        _currentModel = AiModel.RULE_BASED
        isInitialized = true
        _engineStatus.value = EngineStatus.Ready(LlmEngine.RULE_BASED)
        // Rule-based is what the user asked for here, so there is no fallback to explain
        _engineNote.value = null
        Log.i(TAG, "LLM engines unloaded; using rule-based analysis")
    }

    /**
     * Cleanup resources.
     */
    suspend fun cleanup() {
        geminiNanoClient.cleanup()
        mediaPipeLlmClient.cleanup()
        isInitialized = false
        _engineStatus.value = EngineStatus.NotInitialized
        activeEngineValue = LlmEngine.RULE_BASED
        _currentModel = AiModel.RULE_BASED
        _userEnginePreference = LlmEnginePreference.AUTO
    }

    /**
     * Synchronous cleanup for non-suspend contexts (e.g., onDestroy).
     */
    fun cleanupSync() {
        geminiNanoClient.cleanup()
        mediaPipeLlmClient.cleanupSync()
        isInitialized = false
        _engineStatus.value = EngineStatus.NotInitialized
        activeEngineValue = LlmEngine.RULE_BASED
        _currentModel = AiModel.RULE_BASED
        _userEnginePreference = LlmEnginePreference.AUTO
    }
}

/**
 * Available LLM engines in order of preference.
 */
enum class LlmEngine(val displayName: String, val isAlpha: Boolean) {
    GEMINI_NANO("Gemini Nano (ML Kit)", true),
    MEDIAPIPE("MediaPipe LLM", false),
    RULE_BASED("Rule-Based", false)
}

/**
 * Engine initialization result.
 */
data class EngineInitResult(
    val engine: LlmEngine,
    val success: Boolean,
    val model: AiModel? = null
)

/**
 * Overall engine manager status.
 */
sealed class EngineStatus {
    object NotInitialized : EngineStatus()
    object Initializing : EngineStatus()
    data class Ready(val activeEngine: LlmEngine) : EngineStatus()
    data class Error(val message: String) : EngineStatus()
}

/**
 * Health tracking for individual engines.
 */
data class EngineHealth(
    var consecutiveFailures: Int = 0,
    var lastSuccessTime: Long = 0,
    var lastFailureTime: Long = 0,
    var lastError: String? = null
) {
    /**
     * Check if the engine is considered healthy.
     * An engine is unhealthy if it has too many consecutive failures
     * and hasn't had a recent success.
     */
    fun isHealthy(): Boolean {
        if (consecutiveFailures < LlmEngineManager.MAX_CONSECUTIVE_FAILURES) {
            return true
        }

        // Allow retry after reset interval
        val now = System.currentTimeMillis()
        return now - lastFailureTime > LlmEngineManager.FAILURE_RESET_INTERVAL_MS
    }

    companion object {
        // Make constants accessible
        const val MAX_CONSECUTIVE_FAILURES = 3
        const val FAILURE_RESET_INTERVAL_MS = 300000L
    }
}

// Extension for accessing constants
private val LlmEngineManager.Companion.MAX_CONSECUTIVE_FAILURES: Int
    get() = 3
private val LlmEngineManager.Companion.FAILURE_RESET_INTERVAL_MS: Long
    get() = 300000L
