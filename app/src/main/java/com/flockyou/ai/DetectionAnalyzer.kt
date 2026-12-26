package com.flockyou.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.flockyou.data.*
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.math.*
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector

/**
 * AI-powered detection analyzer using LOCAL ON-DEVICE LLM inference only.
 * No data is ever sent to cloud services - all analysis happens on the device.
 *
 * Features:
 * 1. Multiple selectable on-device LLM models (MediaPipe and LiteRT-LM)
 * 2. Pixel NPU support for Gemini Nano
 * 3. Comprehensive rule-based analysis for all 50+ device types
 * 4. Contextual analysis (location patterns, time correlation, clustering)
 * 5. Structured output parsing for programmatic use
 * 6. Confidence adjusted by the user's verdicts (AnalysisFeedbackTracker)
 */
@Singleton
class DetectionAnalyzer @Inject constructor(
    // `internal` members below are shared with the extension-function files this class is
    // split into (DetectionAnalyzerModels.kt, PatternAnalyzer.kt, AnalysisHelpers.kt).
    @ApplicationContext internal val context: Context,
    internal val aiSettingsRepository: AiSettingsRepository,
    private val detectionRepository: DetectionRepository,
    internal val geminiNanoClient: GeminiNanoClient,
    internal val mediaPipeLlmClient: MediaPipeLlmClient,
    private val falsePositiveAnalyzer: FalsePositiveAnalyzer,
    internal val llmEngineManager: LlmEngineManager,
    private val feedbackTracker: AnalysisFeedbackTracker,
    private val enrichedDataCache: EnrichedDataCache,
    internal val torAwareHttpClient: com.flockyou.network.TorAwareHttpClient
) {
    companion object {
        private const val TAG = "DetectionAnalyzer"
        private const val DEGRADED_RESULT_CACHE_MS = 60_000L // rule-based fallback while an LLM is loaded
    }

    private val scopeJob = SupervisorJob()
    internal val scope = CoroutineScope(scopeJob + Dispatchers.Default)

    internal val _modelStatus = MutableStateFlow<AiModelStatus>(AiModelStatus.NotDownloaded)
    val modelStatus: StateFlow<AiModelStatus> = _modelStatus.asStateFlow()

    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    // Thread-safe analysis cache with semantic similarity support
    internal val analysisCache = Collections.synchronizedMap(mutableMapOf<String, CacheEntry>())
    internal val cacheMutex = Mutex()

    // Fast-path cache for quick lookups by device type + detection method + protocol
    internal val fastPathCache = java.util.concurrent.ConcurrentHashMap<String, CachedAnalysis>()

    // Cache statistics tracking
    internal val cacheStats = CacheStats()

    // Semantic cache settings
    private val semanticCacheEnabled = true

    // In-flight model download, so cancelDownload() can abort it.
    // (The HTTP client itself comes from TorAwareHttpClient - see DetectionAnalyzerModels.kt.)
    @Volatile internal var activeDownloadCall: okhttp3.Call? = null
    internal val downloadCancelled = AtomicBoolean(false)

    // Privilege mode for feasibility-aware analysis
    private val privilegeMode: PrivilegeMode = PrivilegeModeDetector.detect(context)

    // Thread-safe model state using atomic references
    private val currentModelRef = AtomicReference(AiModel.RULE_BASED)
    private val isModelLoadedRef = AtomicBoolean(false)
    private val geminiNanoInitializedRef = AtomicBoolean(false)
    private val modelStateMutex = Mutex()

    // Current model accessor (for backward compatibility)
    internal var currentModel: AiModel
        get() = currentModelRef.get()
        set(value) = currentModelRef.set(value)

    internal var isModelLoaded: Boolean
        get() = isModelLoadedRef.get()
        set(value) = isModelLoadedRef.set(value)

    internal var geminiNanoInitialized: Boolean
        get() = geminiNanoInitializedRef.get()
        set(value) = geminiNanoInitializedRef.set(value)

    private var currentInferenceConfig: InferenceConfig = InferenceConfig(
        maxTokens = 1024,  // Increased to handle larger prompts (input + output combined)
        temperature = 0.7f,
        useGpuAcceleration = true
    )

    // Current analysis job for cancellation support
    private var currentAnalysisJob: Job? = null

    // Device capabilities
    private val deviceInfo: DeviceCapabilities by lazy { detectDeviceCapabilities() }

    // Initialize FP analyzer with lazy MediaPipe init callback
    init {
        falsePositiveAnalyzer.setLazyInitCallback {
            initializeMediaPipeForFpAnalysis()
        }
        // Set privilege mode on DescriptionGenerator for feasibility-aware confidence adjustments
        DescriptionGenerator.privilegeMode = privilegeMode
    }

    // Mutex for analysis to prevent concurrent analysis operations
    private val analysisMutex = Mutex()

    data class DeviceCapabilities(
        val isPixel8OrNewer: Boolean,
        val hasNpu: Boolean,
        val hasAiCore: Boolean,
        val availableRamMb: Long,
        val supportedModels: List<AiModel>
    )

    private fun detectDeviceCapabilities(): DeviceCapabilities {
        val isPixel8OrNewer = Build.MODEL.lowercase().let { model ->
            model.contains("pixel 8") || model.contains("pixel 9") ||
            model.contains("pixel 10") || model.contains("pixel 11") ||
            model.contains("pixel fold") || model.contains("pixel tablet")
        }

        // NPU available on Pixel 8+ with Tensor G3/G4/G5
        val hasNpu = isPixel8OrNewer && Build.VERSION.SDK_INT >= 34

        // Check if AICore is available for Gemini Nano
        val hasAiCore = try {
            context.packageManager.getPackageInfo("com.google.android.aicore", 0)
            true
        } catch (e: Exception) {
            false
        }

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        // Use totalMem instead of availMem for model compatibility - availMem fluctuates,
        // but we want to show models the device CAN run, not just what fits right now
        val totalRamMb = memInfo.totalMem / (1024 * 1024)

        val supportedModels = AiModel.getAvailableModels(isPixel8OrNewer, hasNpu, totalRamMb)

        return DeviceCapabilities(isPixel8OrNewer, hasNpu, hasAiCore, totalRamMb, supportedModels)
    }

    /**
     * Get device capabilities for UI
     */
    fun getDeviceCapabilities(): DeviceCapabilities = deviceInfo

    /**
     * Initialize the selected AI model for inference.
     * Uses mutex to prevent race conditions during concurrent initialization attempts.
     *
     * The initialization follows a smart fallback chain:
     * 1. ML Kit GenAI (Gemini Nano) - Alpha API, Pixel 8+ only, best quality
     * 2. MediaPipe LLM (Gemma models) - Stable API, works on most devices
     * 3. Rule-based analysis - Always available fallback
     */
    suspend fun initializeModel(): Boolean = modelStateMutex.withLock { initializeModelLocked() }

    /**
     * Body of [initializeModel]. The caller MUST already hold [modelStateMutex]
     * (kotlinx Mutex is not reentrant, so code that holds the lock - e.g. [selectModel] -
     * has to call this instead of [initializeModel], or it deadlocks on itself).
     */
    private suspend fun initializeModelLocked(): Boolean {
        Log.i(TAG, "=== initializeModel START ===")
        return withContext(Dispatchers.IO) {
            try {
                val settings = aiSettingsRepository.settings.first()
                Log.d(TAG, "initializeModel settings: enabled=${settings.enabled}, selectedModel=${settings.selectedModel}")

                if (!settings.enabled) {
                    Log.w(TAG, "AI analysis is disabled in settings - returning false")
                    // AI off means no LLM keeps running: release anything still loaded
                    if (llmEngineManager.isEngineReady(LlmEngine.GEMINI_NANO) ||
                        llmEngineManager.isEngineReady(LlmEngine.MEDIAPIPE)
                    ) {
                        llmEngineManager.unloadLlmEngines()
                    }
                    return@withContext false
                }

                _modelStatus.value = AiModelStatus.Initializing
                // Reset model state before initialization
                isModelLoaded = false
                geminiNanoInitialized = false

                // Read the model from settings - this is the source of truth
                // settings.selectedModel contains the model ID that was saved after download
                val modelFromSettings = AiModel.fromId(settings.selectedModel)
                Log.d(TAG, "Model from settings: ${modelFromSettings.id} (${modelFromSettings.displayName})")
                Log.d(TAG, "Current in-memory model: ${currentModel.id}")

                // Always use the model from settings as the source of truth
                currentModel = modelFromSettings

                // Load inference configuration from settings
                currentInferenceConfig = InferenceConfig.fromSettings(settings)
                Log.d(TAG, "Initializing model: ${currentModel.displayName} (${currentModel.id})")
                Log.d(TAG, "Inference config: maxTokens=${currentInferenceConfig.maxTokens}, " +
                    "temp=${currentInferenceConfig.temperature}, " +
                    "gpu=${currentInferenceConfig.useGpuAcceleration}")

                // Use LlmEngineManager for smart fallback chain initialization
                val initialized = llmEngineManager.initialize(modelFromSettings, settings)

                if (initialized) {
                    // Update local state based on engine manager result
                    val activeEngine = llmEngineManager.activeEngine.value
                    Log.d(TAG, "LlmEngineManager initialized with engine: $activeEngine")

                    when (activeEngine) {
                        LlmEngine.GEMINI_NANO -> {
                            geminiNanoInitialized = true
                            isModelLoaded = true
                            currentModel = AiModel.GEMINI_NANO
                        }
                        LlmEngine.MEDIAPIPE -> {
                            isModelLoaded = true
                            // Keep the model from settings if it's a MediaPipe model
                            if (currentModel.modelFormat != ModelFormat.TASK) {
                                currentModel = AiModel.GEMMA3_1B // Default to smallest
                            }
                        }
                        LlmEngine.RULE_BASED -> {
                            isModelLoaded = true
                            currentModel = AiModel.RULE_BASED
                        }
                    }

                    // Check if user wanted a specific model but got rule-based fallback
                    val wantedGeminiNano = modelFromSettings == AiModel.GEMINI_NANO
                    val gotRuleBasedFallback = activeEngine == LlmEngine.RULE_BASED

                    if (wantedGeminiNano && gotRuleBasedFallback) {
                        // User wanted Gemini Nano but it's not available - check why
                        val nanoStatus = geminiNanoClient.getStatus()
                        Log.w(TAG, "User wanted Gemini Nano but got rule-based fallback. Nano status: $nanoStatus")
                        when (nanoStatus) {
                            is GeminiNanoStatus.NeedsDownload -> {
                                _modelStatus.value = AiModelStatus.NotDownloaded
                                Log.i(TAG, "Gemini Nano needs download - showing NotDownloaded status")
                            }
                            is GeminiNanoStatus.Downloading -> {
                                _modelStatus.value = AiModelStatus.Downloading((nanoStatus as GeminiNanoStatus.Downloading).progress)
                            }
                            is GeminiNanoStatus.Error -> {
                                _modelStatus.value = AiModelStatus.Error((nanoStatus as GeminiNanoStatus.Error).message)
                            }
                            else -> {
                                // Nano might be initializing or in some other state
                                _modelStatus.value = AiModelStatus.Ready
                            }
                        }
                    } else {
                        _modelStatus.value = AiModelStatus.Ready
                    }
                    Log.i(TAG, "Model initialized successfully via LlmEngineManager: $activeEngine, model=${currentModel.displayName}")
                    return@withContext true
                }

                // Fall back to rule-based only if initialization failed (should not happen)
                Log.w(TAG, "LlmEngineManager initialization failed, falling back to rule-based")
                currentModel = AiModel.RULE_BASED
                isModelLoaded = true
                _modelStatus.value = AiModelStatus.Ready
                Log.i(TAG, "Now using rule-based analysis as fallback")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing AI model", e)
                // Reset model state on error to ensure consistent state
                isModelLoaded = false
                geminiNanoInitialized = false
                currentModel = AiModel.RULE_BASED
                _modelStatus.value = AiModelStatus.Error(e.message ?: "Unknown error")
                false
            }
        }
    }

    /**
     * Initialize MediaPipe specifically for FP analysis.
     * This is called lazily when FP analysis needs LLM but MediaPipe isn't ready
     * (e.g., when main model is GeminiNano or rule-based).
     *
     * Tries to find and load any available MediaPipe-compatible model,
     * preferring smaller models (Gemma 1B) for faster FP analysis.
     */
    private suspend fun initializeMediaPipeForFpAnalysis(): Boolean = withContext(Dispatchers.IO) {
        Log.i(TAG, "Attempting lazy MediaPipe initialization for FP analysis")

        // Honour the user's choice: with AI off, or the Rule-Based model/engine selected,
        // never load an LLM behind their back.
        val fpSettings = aiSettingsRepository.settings.first()
        if (!fpSettings.enabled ||
            fpSettings.selectedModel == AiModel.RULE_BASED.id ||
            llmEngineManager.isRuleBasedOnly()
        ) {
            Log.d(TAG, "Rule-based analysis selected or AI disabled - skipping MediaPipe init")
            return@withContext false
        }

        // If MediaPipe is already ready, nothing to do
        if (mediaPipeLlmClient.isReady()) {
            Log.d(TAG, "MediaPipe already ready for FP analysis")
            return@withContext true
        }

        val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)

        // Find available local models (prefer smaller ones)
        for (model in AiModel.LOCAL_MODELS_BY_PREFERENCE) {
            val actualFile = AiModel.findLocalFile(modelDir, model, minBytes = 1000)

            if (actualFile != null) {
                Log.i(TAG, "Found MediaPipe model for FP analysis: ${actualFile.name}")
                val settings = aiSettingsRepository.settings.first()
                val config = InferenceConfig.fromSettings(settings)

                val success = mediaPipeLlmClient.initialize(actualFile, config)
                if (success) {
                    Log.i(TAG, "MediaPipe initialized successfully for FP analysis using ${model.displayName}")
                    return@withContext true
                } else {
                    Log.w(TAG, "Failed to initialize ${model.displayName} for FP analysis")
                }
            }
        }

        // Check if any model file exists that we could try
        val anyModelFile = AiModel.findAnyLocalFile(modelDir, minBytes = 1000)

        if (anyModelFile != null) {
            Log.i(TAG, "Found generic model file for FP analysis: ${anyModelFile.name}")
            val settings = aiSettingsRepository.settings.first()
            val config = InferenceConfig.fromSettings(settings)

            val success = mediaPipeLlmClient.initialize(anyModelFile, config)
            if (success) {
                Log.i(TAG, "MediaPipe initialized with generic model for FP analysis")
                return@withContext true
            }
        }

        Log.w(TAG, "No MediaPipe-compatible model found for FP analysis. " +
            "Download a Gemma model to enable LLM-enhanced FP detection.")
        return@withContext false
    }

    // ==================== CORE ANALYSIS PIPELINE ====================

    /**
     * Analyze a single detection with full context.
     * Supports cancellation - call cancelAnalysis() to abort.
     * Uses mutex to prevent concurrent analysis operations which could overload the model.
     *
     * @param enrichedData The detector's enriched heuristics for this detection, if the
     *   caller has them. [EnrichedDataCache] is per process and is filled in the `:scanning`
     *   process, so in this (UI / WorkManager) process its memory is normally empty: callers
     *   that fetched the data over IPC pass it here. Without it the copy the service stored in
     *   the encrypted database is used, which is how the background worker gets it.
     * @param history The detections to build the context from (same device before, others
     *   nearby) instead of the database. Passed in ephemeral mode, where the database is
     *   empty by design and the list lives in the scanning service's memory: without it a
     *   device seen many times was analysed as never seen. Null reads the database.
     */
    suspend fun analyzeDetection(
        detection: Detection,
        enrichedData: EnrichedDetectorData? = null,
        history: List<Detection>? = null
    ): AiAnalysisResult {
        val result = analyzeWithoutFeedback(detection, enrichedData, history)
        // After the caches, which hold the unadjusted answer: a verdict given or undone since
        // then counts at once, and one detection's cached answer never carries it to another
        return if (result.success && aiSettingsRepository.settings.first().trackAnalysisFeedback) {
            feedbackTracker.adjust(result, detection, history)
        } else {
            result
        }
    }

    private suspend fun analyzeWithoutFeedback(
        detection: Detection,
        enrichedData: EnrichedDetectorData?,
        history: List<Detection>?
    ): AiAnalysisResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        Log.i(TAG, "=== analyzeDetection START ===")
        Log.d(TAG, "Detection: ${detection.id} (${detection.deviceType})")

        // Not kept in this process: the service goes on updating them, and the detail screen
        // would show the old copy
        val enriched = enrichedData ?: enrichedDataCache.load(detection.id)
        val hasEnriched = enriched != null

        // Lazy initialization: ensure model is loaded before analysis
        // This handles cases where model was downloaded but not yet initialized
        val settings = aiSettingsRepository.settings.first()
        val modelFromSettings = AiModel.fromId(settings.selectedModel)

        Log.d(TAG, "Settings check:")
        Log.d(TAG, "  - enabled: ${settings.enabled}")
        Log.d(TAG, "  - analyzeDetections: ${settings.analyzeDetections}")
        Log.d(TAG, "  - selectedModel: ${settings.selectedModel}")
        Log.d(TAG, "  - modelFromSettings: ${modelFromSettings.id} (${modelFromSettings.displayName})")
        Log.d(TAG, "  - currentModel (in-memory): ${currentModel.id}")
        Log.d(TAG, "  - isModelLoaded: $isModelLoaded")
        Log.d(TAG, "  - mediaPipeLlmClient.isReady(): ${mediaPipeLlmClient.isReady()}")

        if (settings.enabled && modelFromSettings != AiModel.RULE_BASED && !isModelLoaded) {
            Log.i(TAG, "Model not loaded, attempting lazy initialization for: ${modelFromSettings.displayName}")
            val initialized = initializeModel()
            Log.d(TAG, "Lazy initialization result: $initialized")
            Log.d(TAG, "After init - isModelLoaded: $isModelLoaded, mediaPipeReady: ${mediaPipeLlmClient.isReady()}")
            if (!initialized) {
                Log.w(TAG, "Lazy initialization failed, will use rule-based fallback")
            }
        } else {
            Log.d(TAG, "Skipping lazy init: enabled=${settings.enabled}, modelFromSettings=${modelFromSettings.id}, isModelLoaded=$isModelLoaded")
        }

        // FAST-PATH: Try fast-path cache first (O(1) lookup by device type + method + protocol).
        // Only when analysis is enabled: a cached result must not be served after the
        // user has turned AI analysis off.
        if (settings.enabled && settings.analyzeDetections) {
            val fastPathResult = tryFastPathCache(detection, fastPathCache, cacheStats, currentModel.id, hasEnriched)
            if (fastPathResult != null) {
                return@withContext fastPathResult.copy(
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }
        }

        // Check if already analyzing - return early with informative message
        if (_isAnalyzing.value) {
            Log.d(TAG, "Analysis already in progress, checking cache for: ${detection.id}")
            // Try to serve from cache even if analysis is in progress (reuse settings from above)
            // Same key as the one results are stored under (it includes the model id)
            val cacheKey = analysisCacheKey(detection, settings, hasEnriched)
            val cached = analysisCache[cacheKey]
            val expiryMs = getCacheExpiryForDevice(detection.deviceType)
            if (cached != null && System.currentTimeMillis() - cached.timestamp < expiryMs) {
                cacheStats.hits++
                return@withContext cached.result.copy(
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }
        }

        // Try to acquire the mutex, or return immediately if another analysis is running
        // Track lock ownership to ensure safe unlock in finally block
        var acquiredLock = false
        try {
            acquiredLock = analysisMutex.tryLock()
            if (!acquiredLock) {
                Log.d(TAG, "Analysis mutex busy, returning busy response for: ${detection.id}")
                return@withContext AiAnalysisResult(
                    success = false,
                    error = "Another analysis is in progress. Please wait.",
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }

            // Store reference to current job for cancellation support
            currentAnalysisJob = coroutineContext[Job]

            // Settings already loaded above for lazy initialization
            if (!settings.enabled || !settings.analyzeDetections) {
                Log.w(TAG, "Returning 'AI analysis is disabled': enabled=${settings.enabled}, analyzeDetections=${settings.analyzeDetections}")
                return@withContext AiAnalysisResult(
                    success = false,
                    error = "AI analysis is disabled"
                )
            }

            // Check for cancellation before expensive operations
            coroutineContext.ensureActive()

            // Check cache first before setting analyzing state (include contextual flag and model to avoid serving stale results)
            val cacheKey = analysisCacheKey(detection, settings, hasEnriched)
            val cached = cacheMutex.withLock {
                val entry = analysisCache[cacheKey]
                if (entry != null && System.currentTimeMillis() - entry.timestamp < entry.expiryMs) {
                    entry.result
                } else null
            }
            if (cached != null) {
                cacheStats.hits++
                return@withContext cached.copy(
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }

            // Try semantic cache lookup for similar detections (when exact cache misses)
            val similarCached = findSimilarCachedResult(detection, analysisCache, cacheStats, semanticCacheEnabled)
            if (similarCached != null) {
                // Statistics already tracked in findSimilarCachedResult
                return@withContext similarCached.copy(
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }

            // Cache miss - track it
            cacheStats.misses++

            _isAnalyzing.value = true

            // Check for cancellation before gathering context
            coroutineContext.ensureActive()

            // Get contextual data if enabled
            val contextualInsights = if (settings.enableContextualAnalysis) {
                gatherContextualInsights(detection, detectionRepository, history)
            } else null

            // Check for cancellation before generating analysis
            coroutineContext.ensureActive()

            // Generate analysis
            val result = generateAnalysis(detection, contextualInsights, settings, enriched)

            // Check for cancellation before FP analysis
            coroutineContext.ensureActive()

            // Run false positive analysis if enabled
            val fpResult = if (settings.enableFalsePositiveFiltering) {
                // Real context (user-marked safe area, time of day) from the FP analyzer
                val contextInfo = falsePositiveAnalyzer.contextFor(detection)
                falsePositiveAnalyzer.analyzeForFalsePositive(detection, contextInfo)
            } else null

            val processingTime = System.currentTimeMillis() - startTime
            val finalResult = result.copy(
                processingTimeMs = processingTime,
                isFalsePositive = fpResult?.isFalsePositive ?: false,
                falsePositiveConfidence = fpResult?.confidence ?: 0f,
                falsePositiveBanner = fpResult?.bannerMessage,
                falsePositiveReasons = fpResult?.allReasons?.map { it.description } ?: emptyList()
            )

            // Check for cancellation before caching
            coroutineContext.ensureActive()

            // Cache result with variable expiry based on device type
            if (finalResult.success) {
                // A rule-based answer produced while an LLM engine is loaded means the LLM
                // failed or timed out this time. Keep it only briefly so the next request
                // retries the LLM instead of serving the fallback for the full expiry.
                val degradedFallback = finalResult.modelUsed?.startsWith("rule-based") == true &&
                    (llmEngineManager.isEngineReady(LlmEngine.GEMINI_NANO) ||
                        llmEngineManager.isEngineReady(LlmEngine.MEDIAPIPE)) &&
                    !llmEngineManager.isRuleBasedOnly()
                val deviceExpiryMs = if (degradedFallback) {
                    DEGRADED_RESULT_CACHE_MS
                } else {
                    getCacheExpiryForDevice(detection.deviceType)
                }
                cacheMutex.withLock {
                    pruneCache(analysisCache, fastPathCache)
                    analysisCache[cacheKey] = CacheEntry(
                        result = finalResult,
                        timestamp = System.currentTimeMillis(),
                        detection = detection,
                        expiryMs = deviceExpiryMs
                    )
                }
                // Also add to fast-path cache for quick lookups
                if (!degradedFallback) {
                    addToFastPathCache(detection, finalResult, fastPathCache, currentModel.id, hasEnriched)
                }
            }

            finalResult
        } catch (e: CancellationException) {
            // Structured concurrency: a cancelled caller must see the cancellation, not a
            // result (cancelAnalysis() callers already treat the job as gone).
            Log.d(TAG, "Analysis cancelled for detection: ${detection.id}")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error analyzing detection", e)
            AiAnalysisResult(
                success = false,
                error = e.message ?: "Analysis failed",
                processingTimeMs = System.currentTimeMillis() - startTime
            )
        } finally {
            _isAnalyzing.value = false
            currentAnalysisJob = null
            // Only unlock if we successfully acquired the lock
            if (acquiredLock) {
                analysisMutex.unlock()
            }
        }
    }

    /**
     * Cancel any ongoing analysis operation.
     * Safe to call even if no analysis is in progress.
     * Note: The mutex will be properly released by the coroutine's finally block
     * when the cancellation is processed.
     */
    fun cancelAnalysis() {
        currentAnalysisJob?.cancel()
        currentAnalysisJob = null
        _isAnalyzing.value = false
        // Note: We don't manually unlock the mutex here because:
        // 1. We can't safely check if WE own the lock (isLocked is not public API)
        // 2. The coroutine's finally block will handle proper unlock when cancelled
        Log.d(TAG, "Analysis cancellation requested")
    }

    // ==================== PROGRESSIVE ANALYSIS ====================

    // ==================== FALSE POSITIVE ====================

    /**
     * Filter a list of detections, removing likely false positives.
     * Returns filtered results with FP explanations.
     *
     * @param detections List of detections to filter
     * @param confidenceThreshold Minimum FP confidence to filter (0.0-1.0, default 0.6)
     */
    suspend fun filterFalsePositives(
        detections: List<Detection>,
        confidenceThreshold: Float = 0.6f
    ): FilteredDetections {
        return falsePositiveAnalyzer.filterFalsePositives(
            detections = detections,
            threshold = confidenceThreshold
        )
    }

    // ==================== ANALYSIS GENERATION ====================

    /**
     * Key of [analysisCache]: everything that changes the result (detection, threat level,
     * contextual flag, model, and whether enriched data was part of the input).
     * Used for both lookups and stores so they always agree.
     */
    private fun analysisCacheKey(detection: Detection, settings: AiSettings, hasEnriched: Boolean): String =
        "${detection.id}_${detection.deviceType}_${detection.threatLevel}_ctx${settings.enableContextualAnalysis}" +
            "_${currentModel.id}_enr$hasEnriched"

    private suspend fun generateAnalysis(
        detection: Detection,
        contextualInsights: ContextualInsights?,
        settings: AiSettings,
        enrichedData: EnrichedDetectorData?
    ): AiAnalysisResult {
        Log.i(TAG, "=== generateAnalysis START ===")
        Log.d(TAG, "State at generateAnalysis:")
        Log.d(TAG, "  - currentModel: ${currentModel.id} (${currentModel.displayName})")
        Log.d(TAG, "  - activeEngine: ${llmEngineManager.activeEngine.value}")
        Log.d(TAG, "  - isModelLoaded: $isModelLoaded")
        Log.d(TAG, "  - geminiNanoClient.isReady(): ${geminiNanoClient.isReady()}")
        Log.d(TAG, "  - mediaPipeLlmClient.isReady(): ${mediaPipeLlmClient.isReady()}")

        // Sync active engine to best available before analysis
        llmEngineManager.syncActiveEngine()

        // Use LlmEngineManager for analysis with automatic fallback
        val activeEngine = llmEngineManager.activeEngine.value
        Log.d(TAG, "Using LlmEngineManager with active engine: $activeEngine")

        // Check if any LLM engine is ready (not just the active one)
        // This allows fallback to work even if the primary engine is rule-based
        val geminiReady = llmEngineManager.isEngineReady(LlmEngine.GEMINI_NANO)
        val mediaPipeReady = llmEngineManager.isEngineReady(LlmEngine.MEDIAPIPE)
        val anyLlmReady = geminiReady || mediaPipeReady
        Log.d(TAG, "  geminiReady=$geminiReady, mediaPipeReady=$mediaPipeReady, anyLlmReady=$anyLlmReady")

        // Try LLM if active engine is LLM OR if any LLM engine is ready
        // The LlmEngineManager will handle the fallback chain internally.
        // An explicit Rule-Based choice (engine or model) means no LLM runs at all.
        val ruleBasedChosen = llmEngineManager.isRuleBasedOnly() ||
            settings.selectedModel == AiModel.RULE_BASED.id
        val shouldTryLlm = !ruleBasedChosen && ((activeEngine != LlmEngine.RULE_BASED) || anyLlmReady)

        if (shouldTryLlm) {
            Log.d(TAG, "Attempting LLM analysis (activeEngine=$activeEngine, anyLlmReady=$anyLlmReady, hasEnrichedData=${enrichedData != null})")
            val llmResult = llmEngineManager.analyzeDetection(detection, enrichedData, privilegeMode)

            if (llmResult.success) {
                Log.i(TAG, "LLM analysis succeeded! Model: ${llmResult.modelUsed}, Response length: ${llmResult.analysis?.length ?: 0}")
                // Enhance with contextual insights if available
                return if (contextualInsights != null) {
                    val contextLines = listOfNotNull(
                        contextualInsights.locationPattern?.let { "- Location: $it" },
                        contextualInsights.timePattern?.let { "- Time Pattern: $it" },
                        contextualInsights.clusterInfo?.let { "- Cluster: $it" },
                        contextualInsights.historicalContext?.let { "- History: $it" }
                    )
                    llmResult.copy(
                        analysis = buildString {
                            append(llmResult.analysis ?: "")
                            // No heading over nothing
                            if (contextLines.isNotEmpty()) {
                                append("\n\n### Where and when\n")
                                append(contextLines.joinToString("\n"))
                            }
                        },
                        structuredData = buildStructuredData(detection, contextualInsights)
                    )
                } else {
                    llmResult.copy(structuredData = buildStructuredData(detection, null))
                }
            }

            // Log fallback reason
            Log.w(TAG, "LLM analysis failed (${llmResult.error}), using rule-based fallback")
        } else {
            Log.d(TAG, "No LLM engines available, using rule-based analysis")
        }

        // Use comprehensive rule-based analysis as fallback
        return generateRuleBasedAnalysis(detection, contextualInsights, enrichedData)
    }

    // ==================== CROSS-DETECTION PATTERN RECOGNITION ====================

    // ==================== USER-FRIENDLY EXPLANATION ====================

    // ==================== USER-FRIENDLY EXPLANATION ====================

    /**
     * Explains [detection] at the given [level] with the on-device model, or with the app's own text when
     * AI is off, no model is loaded or its reply is unusable.
     *
     * @param enrichedData the detector's readings; loaded from the store when null
     */
    suspend fun generateUserFriendlyExplanation(
        detection: Detection,
        level: PromptTemplates.ExplanationLevel = PromptTemplates.ExplanationLevel.SIMPLE,
        enrichedData: EnrichedDetectorData? = null
    ): UserFriendlyExplanation = withContext(Dispatchers.Default) {
        val readings = enrichedData ?: enrichedDataCache.load(detection.id)
        val response = generateText { settings, model ->
            PromptSelector.getUserExplanationPrompt(detection, readings, level, settings, model)
        }
        UserExplanations.fromResponse(response, detection, level)
    }

    /**
     * Free text from the selected on-device model, loading it when needed. Null when AI analysis is
     * switched off, the rule-based engine is selected, or no engine returned text.
     */
    internal suspend fun generateText(buildPrompt: (AiSettings, AiModel) -> String): String? =
        withContext(Dispatchers.IO) {
            val settings = aiSettingsRepository.settings.first()
            if (!settings.enabled || !settings.analyzeDetections) return@withContext null
            if (AiModel.fromId(settings.selectedModel) == AiModel.RULE_BASED) return@withContext null
            if (!isModelLoaded) initializeModel()
            if (!llmEngineManager.isGenerationAvailable()) return@withContext null
            llmEngineManager.generateResponse(buildPrompt(settings, currentModel))
        }

    // ==================== MODEL DOWNLOAD & MANAGEMENT ====================
    // Download / import / delete / storage queries and the Gemini Nano diagnostics live in
    // DetectionAnalyzerModels.kt as extension functions on this class.

    /**
     * Get the name of the currently active LLM engine.
     */
    val activeEngineName: StateFlow<String> = llmEngineManager.activeEngine
        .map { it.displayName }
        .stateIn(scope, SharingStarted.Eagerly, llmEngineManager.activeEngine.value.displayName)

    /**
     * Why the active engine is not the one that was asked for, or the last LLM failure.
     * Null when the engine in use is the one the user selected.
     */
    val engineNote: StateFlow<String?> = llmEngineManager.engineNote

    /**
     * Switch to a different model.
     * Clears the analysis cache to prevent stale results from the previous model.
     */
    suspend fun selectModel(modelId: String): Boolean = modelStateMutex.withLock {
        val model = AiModel.fromId(modelId)

        // Clear both caches when switching models to prevent serving stale results
        analysisCache.clear()
        fastPathCache.clear()
        Log.d(TAG, "Cleared analysis caches for model switch to: ${model.displayName}")

        if (model == AiModel.RULE_BASED) {
            currentModel = model
            isModelLoaded = true
            aiSettingsRepository.setSelectedModel(modelId)
            // Release the native LLM session; otherwise it stays loaded and keeps being used
            llmEngineManager.unloadLlmEngines()
            _modelStatus.value = AiModelStatus.Ready
            return@withLock true
        }

        // Gemini Nano is managed by Google Play Services, no file check needed
        if (model == AiModel.GEMINI_NANO) {
            if (!deviceInfo.isPixel8OrNewer || !deviceInfo.hasNpu) {
                Log.w(TAG, "Device does not support Gemini Nano")
                return@withLock false
            }
            currentModel = model
            aiSettingsRepository.setSelectedModel(modelId)
            return@withLock initializeModelLocked()
        }

        // Check if model file exists
        val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)
        val actualFile = AiModel.findLocalFile(modelDir, model, minBytes = 1000)

        return@withLock if (actualFile != null) {
            currentModel = model
            aiSettingsRepository.setSelectedModel(modelId)
            initializeModelLocked()
        } else {
            Log.d(TAG, "Model file not found for ${model.id} in ${modelDir.absolutePath}")
            false // Need to download first
        }
    }

    // ==================== CACHE API ====================

    suspend fun isAvailable(): Boolean {
        val settings = aiSettingsRepository.settings.first()
        return settings.enabled
    }

    // ==================== MODEL WARM-UP ====================

    // ==================== CLEANUP ====================

    /**
     * Clean up all resources held by the DetectionAnalyzer.
     * Call this when the component is being destroyed to prevent memory leaks.
     */
    suspend fun cleanup() {
        scopeJob.cancel()
        cancelAnalysis()
        falsePositiveAnalyzer.clearLazyInitCallback()
        cacheMutex.withLock {
            analysisCache.clear()
        }
        fastPathCache.clear()
        cacheStats.reset()
        llmEngineManager.cleanup()
        isModelLoaded = false
        geminiNanoInitialized = false
        Log.d(TAG, "DetectionAnalyzer cleanup completed")
    }

    /**
     * Synchronous cleanup for non-suspend contexts (e.g., onDestroy).
     * Marks state as cleaned up immediately.
     */
    fun cleanupSync() {
        cancelAnalysis()
        falsePositiveAnalyzer.clearLazyInitCallback()
        analysisCache.clear()
        fastPathCache.clear()
        llmEngineManager.cleanupSync()
        isModelLoaded = false
        geminiNanoInitialized = false
        Log.d(TAG, "DetectionAnalyzer sync cleanup completed")
    }

    // ==================== GEMINI NANO DIAGNOSTICS ====================

    // Diagnostics / retry helpers are extension functions in DetectionAnalyzerModels.kt.

    /**
     * Expose Gemini Nano model status flow for UI observation.
     */
    val geminiNanoModelStatus: StateFlow<GeminiNanoStatus> = geminiNanoClient.modelStatus

    /**
     * Expose Gemini Nano download progress flow for UI observation.
     */
    val geminiNanoDownloadProgress: StateFlow<Int> = geminiNanoClient.downloadProgress

    /**
     * Reset MediaPipe health tracking and crash counter.
     * Call this when the user wants to re-enable MediaPipe after crashes disabled it.
     */
    suspend fun resetMediaPipeHealth() {
        mediaPipeLlmClient.resetCrashTracking()
        mediaPipeLlmClient.resetGpuFailure()
        llmEngineManager.resetEngineHealth(LlmEngine.MEDIAPIPE)
        Log.i(TAG, "MediaPipe health and crash tracking reset")
    }
}
