package com.flockyou.ai

import android.content.Context
import android.os.Build
import android.util.Log
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModel
import com.flockyou.data.InferenceConfig
import com.flockyou.data.ModelFormat
import com.flockyou.data.model.Detection
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Client for running on-device LLM inference using MediaPipe LLM Inference API.
 * All processing happens entirely on-device with no cloud connectivity.
 *
 * Supports models in MediaPipe .task and .bin formats (e.g., Gemma models).
 * Note: Raw GGUF files are NOT supported - models must be converted to .task/.bin format.
 */
@Singleton
class MediaPipeLlmClient @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "MediaPipeLlmClient"
        private const val MAX_TOKENS = 256 // Reduced from 512 to minimize detokenizer crash window
        // Per request; LlmEngineManager's overall budget leaves room for a fallback engine
        private const val INFERENCE_TIMEOUT_MS = 40_000L
        private const val INIT_TIMEOUT_MS = 30_000L // 30 second timeout for initialization
        private const val PREFS_NAME = "mediapipe_llm_prefs"
        private const val KEY_GPU_FAILED = "gpu_backend_failed"
        private const val KEY_GPU_INIT_IN_PROGRESS = "gpu_init_in_progress"
        private const val KEY_INFERENCE_IN_PROGRESS = "inference_in_progress"
        private const val KEY_INFERENCE_CRASHED = "inference_crashed"
        private const val KEY_CRASH_COUNT = "inference_crash_count"
        private const val MAX_CRASH_COUNT = 5 // Disable after 5 crashes (raised from 2; native crashes are sometimes transient)
        private const val MAX_CONSECUTIVE_ERRORS = 3 // Recreate session after this many errors
        private const val MAX_PROMPT_LENGTH = 1024 // Reduced from 2048 to avoid tokenizer/detokenizer crashes

        // Check if OpenCL is available on this device
        // GPU backend requires OpenCL which may not be available on all devices
        private val isOpenClAvailable: Boolean by lazy {
            try {
                // Try to load OpenCL library - if it fails, GPU won't work
                System.loadLibrary("OpenCL")
                Log.i(TAG, "OpenCL library loaded successfully - GPU backend available")
                true
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "OpenCL library not available: ${e.message}")
                false
            } catch (e: Exception) {
                Log.w(TAG, "Failed to check OpenCL availability: ${e.message}")
                false
            }
        }

        /**
         * Check if GPU acceleration is supported on this device.
         * Returns false if OpenCL is not available.
         *
         * Note: For GPU to work on Android 12+, ensure AndroidManifest.xml includes:
         *   <uses-native-library android:name="libvndksupport.so" android:required="false" />
         *   <uses-native-library android:name="libOpenCL.so" android:required="false" />
         */
        fun isGpuSupported(): Boolean {
            // Build.SOC_MODEL is API 31+; reading it below that throws NoSuchFieldError
            val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "unknown"
            Log.d(TAG, "Checking GPU support on device: ${Build.HARDWARE}/$socModel")

            // Check OpenCL availability
            if (!isOpenClAvailable) {
                Log.d(TAG, "GPU not supported: OpenCL library not available")
                return false
            }

            Log.d(TAG, "GPU supported: OpenCL available on ${Build.HARDWARE}/$socModel")
            return true
        }
    }

    private var llmInference: LlmInference? = null
    private var currentModelPath: String? = null
    private var currentBackend: LlmInference.Backend? = null
    private var currentConfig: InferenceConfig? = null
    @Volatile private var isInitialized = false
    private var initializationError: String? = null
    private val initMutex = Mutex()
    private val inferenceMutex = Mutex()

    // Error tracking for session recreation
    @Volatile private var consecutiveErrors = 0
    @Volatile private var needsSessionRecreation = false

    // Set when cleanupSync() could not take the inference lock; the running inference
    // closes the session itself when it finishes (see generateResponse).
    @Volatile private var closeRequested = false

    // The previous-crash check must run once per process, at first use. Running it on
    // every initialize() made a re-init during a live inference look like a crash.
    private val crashCheckDone = AtomicBoolean(false)

    // Track if GPU has previously failed on this device.
    // The app runs in two processes and both can load this class. The
    // "inference in progress" marker only means "crashed" when read by the process that
    // wrote it, so every process other than the main one gets its own prefs file.
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME + processSuffix(), Context.MODE_PRIVATE)
    }

    private fun processSuffix(): String {
        val processName = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                android.app.Application.getProcessName()
            } else {
                val pid = android.os.Process.myPid()
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
            }
        } catch (e: Exception) {
            null
        }
        // Main process (or unknown): keep the original file so existing state carries over.
        if (processName == null || processName == context.packageName) return ""
        return "_" + processName.substringAfter(':', processName).replace(Regex("[^A-Za-z0-9_]"), "_")
    }

    private fun hasGpuFailed(): Boolean = prefs.getBoolean(KEY_GPU_FAILED, false)

    private fun markGpuFailed() {
        prefs.edit().putBoolean(KEY_GPU_FAILED, true).apply()
        Log.w(TAG, "GPU backend marked as failed - will use CPU for future initializations")
    }

    /**
     * Check if inference previously crashed (app died during inference).
     * Called on initialization to detect and prevent repeated crashes.
     */
    private fun checkAndHandlePreviousCrash(): Boolean {
        // Check for GPU init native crash - if flag is still set, the process died during GPU init
        val gpuInitWasInProgress = prefs.getBoolean(KEY_GPU_INIT_IN_PROGRESS, false)
        if (gpuInitWasInProgress) {
            prefs.edit()
                .putBoolean(KEY_GPU_INIT_IN_PROGRESS, false)
                .putBoolean(KEY_GPU_FAILED, true)
                .commit()
            Log.e(TAG, "Detected native crash during GPU initialization! GPU permanently disabled.")
        }

        val wasInProgress = prefs.getBoolean(KEY_INFERENCE_IN_PROGRESS, false)
        if (wasInProgress) {
            // App crashed during inference
            val crashCount = prefs.getInt(KEY_CRASH_COUNT, 0) + 1
            // Use commit() for synchronous write to ensure crash count persists
            // before potential subsequent crash
            prefs.edit()
                .putBoolean(KEY_INFERENCE_IN_PROGRESS, false)
                .putBoolean(KEY_INFERENCE_CRASHED, true)
                .putInt(KEY_CRASH_COUNT, crashCount)
                .commit()
            Log.e(TAG, "Detected crash during previous inference! Crash count: $crashCount")
            return true
        }
        return false
    }

    /**
     * Check if MediaPipe should be disabled due to repeated crashes.
     */
    private fun isDisabledDueToCrashes(): Boolean {
        val crashCount = prefs.getInt(KEY_CRASH_COUNT, 0)
        val disabled = crashCount >= MAX_CRASH_COUNT
        if (disabled) {
            Log.w(TAG, "MediaPipe disabled due to $crashCount crashes (max: $MAX_CRASH_COUNT)")
        }
        return disabled
    }

    private fun markInferenceStarted() {
        // Use commit() for synchronous write - critical to detect native crashes
        // If we use apply() and the native code crashes immediately, the flag might not be saved
        prefs.edit().putBoolean(KEY_INFERENCE_IN_PROGRESS, true).commit()
    }

    private fun markInferenceCompleted() {
        // Can use apply() here since we've already passed the dangerous point
        prefs.edit().putBoolean(KEY_INFERENCE_IN_PROGRESS, false).apply()
    }

    /**
     * Reset crash tracking (call this to re-enable MediaPipe after user action).
     */
    fun resetCrashTracking() {
        prefs.edit()
            .putBoolean(KEY_INFERENCE_CRASHED, false)
            .putInt(KEY_CRASH_COUNT, 0)
            .apply()
        Log.i(TAG, "Crash tracking reset - MediaPipe re-enabled")
    }

    /**
     * Reset GPU failure flag (call this if user wants to retry GPU)
     */
    fun resetGpuFailure() {
        prefs.edit()
            .putBoolean(KEY_GPU_FAILED, false)
            .putBoolean(KEY_GPU_INIT_IN_PROGRESS, false)
            .apply()
        Log.i(TAG, "GPU failure flag reset - will try GPU on next initialization")
    }

    /**
     * Get the currently active backend
     */
    fun getActiveBackend(): String = currentBackend?.name ?: "NONE"

    /**
     * Initialize the LLM with a specific model file.
     * The model file must be in MediaPipe .task or .bin format.
     */
    suspend fun initialize(modelFile: File, config: InferenceConfig = InferenceConfig(
        maxTokens = MAX_TOKENS,
        temperature = 0.7f,
        useGpuAcceleration = true,
        useNpuAcceleration = false
    )): Boolean = initMutex.withLock {
        // Check for a crash in a previous run - once per process, not on every re-init
        if (crashCheckDone.compareAndSet(false, true)) {
            checkAndHandlePreviousCrash()
        }

        // Don't initialize if disabled due to repeated crashes
        if (isDisabledDueToCrashes()) {
            initializationError = "MediaPipe disabled due to repeated native crashes. Use resetCrashTracking() to re-enable."
            Log.e(TAG, initializationError!!)
            return@withLock false
        }

        if (isInitialized && currentModelPath == modelFile.absolutePath) {
            Log.d(TAG, "Model already initialized: ${modelFile.name}")
            return@withLock true
        }

        // Close existing model if any. Take the inference lock: closing the native
        // session while generateResponse() is still inside it is a use-after-close crash.
        inferenceMutex.withLock { cleanupInternal() }
        initializationError = null

        return@withLock try {
            withTimeout(INIT_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    if (!modelFile.exists()) {
                        initializationError = "Model file not found: ${modelFile.absolutePath}"
                        Log.e(TAG, initializationError!!)
                        return@withContext false
                    }

                    // Verify file has supported extension (.task or .bin)
                    val validExtensions = listOf(".task", ".bin")
                    if (!validExtensions.any { modelFile.name.endsWith(it) }) {
                        initializationError = "Invalid model format. Expected .task or .bin file, got: ${modelFile.name}. " +
                            "MediaPipe requires models in .task or .bin format."
                        Log.e(TAG, initializationError!!)
                        return@withContext false
                    }

                    // Verify minimum file size (at least 10MB for a real model)
                    val minSizeBytes = 10 * 1024 * 1024L
                    if (modelFile.length() < minSizeBytes) {
                        initializationError = "Model file too small (${modelFile.length() / 1024 / 1024} MB). " +
                            "Expected at least ${minSizeBytes / 1024 / 1024} MB for a valid model."
                        Log.e(TAG, initializationError!!)
                        return@withContext false
                    }

                    Log.d(TAG, "Initializing MediaPipe LLM with model: ${modelFile.name} (${modelFile.length() / 1024 / 1024} MB)")

                    // Determine which backends to try
                    // GPU is ~8x faster for prefill but can crash on some devices
                    // Must set PreferredBackend to GPU or CPU (not legacy) for models with input masks
                    val gpuSupported = isGpuSupported()
                    val gpuPreviouslyFailed = hasGpuFailed()
                    val backendsToTry = when {
                        !config.useGpuAcceleration -> {
                            Log.d(TAG, "GPU disabled in config, using CPU only")
                            listOf(LlmInference.Backend.CPU)
                        }
                        !gpuSupported -> {
                            Log.d(TAG, "GPU not supported on this device, using CPU only")
                            listOf(LlmInference.Backend.CPU)
                        }
                        gpuPreviouslyFailed -> {
                            Log.d(TAG, "GPU previously failed on this device, using CPU only")
                            listOf(LlmInference.Backend.CPU)
                        }
                        else -> {
                            Log.d(TAG, "Will try GPU first, then fall back to CPU if needed")
                            listOf(LlmInference.Backend.GPU, LlmInference.Backend.CPU)
                        }
                    }

                    var lastException: Exception? = null
                    for (backend in backendsToTry) {
                        try {
                            Log.d(TAG, "Attempting initialization with backend: $backend")

                            // Before GPU init, set a flag synchronously so we can detect native crashes.
                            // If the GPU driver segfaults, this flag stays set and we'll skip GPU on next launch.
                            if (backend == LlmInference.Backend.GPU) {
                                prefs.edit().putBoolean(KEY_GPU_INIT_IN_PROGRESS, true).commit()
                            }

                            val options = LlmInference.LlmInferenceOptions.builder()
                                .setModelPath(modelFile.absolutePath)
                                .setMaxTokens(config.maxTokens)
                                .setPreferredBackend(backend)
                                .build()

                            llmInference = LlmInference.createFromOptions(context, options)

                            // GPU init survived - clear the flag
                            if (backend == LlmInference.Backend.GPU) {
                                prefs.edit().putBoolean(KEY_GPU_INIT_IN_PROGRESS, false).apply()
                            }

                            currentModelPath = modelFile.absolutePath
                            currentBackend = backend
                            currentConfig = config
                            consecutiveErrors = 0
                            needsSessionRecreation = false
                            isInitialized = true

                            Log.i(TAG, "MediaPipe LLM initialized successfully with $backend backend: ${modelFile.name}")
                            return@withContext true
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to initialize with $backend backend: ${e.message}")
                            lastException = e

                            // If GPU failed, mark it so we don't try again
                            if (backend == LlmInference.Backend.GPU) {
                                prefs.edit().putBoolean(KEY_GPU_INIT_IN_PROGRESS, false).apply()
                                markGpuFailed()
                            }
                            // Continue to try next backend
                        }
                    }

                    // All backends failed
                    initializationError = "Failed to initialize with any backend: ${lastException?.message}"
                    Log.e(TAG, initializationError!!)
                    false
                }
            }
        } catch (e: TimeoutCancellationException) {
            initializationError = "Model initialization timed out after ${INIT_TIMEOUT_MS / 1000} seconds"
            Log.e(TAG, initializationError!!)
            isInitialized = false
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            initializationError = "Failed to initialize MediaPipe LLM: ${e.message}"
            Log.e(TAG, initializationError!!, e)
            isInitialized = false
            false
        }
    }

    /**
     * Generate text completion for the given prompt.
     * Includes timeout protection to prevent indefinite hangs.
     * Uses mutex to prevent race conditions with cleanup().
     * Tracks inference in progress to detect native crashes.
     *
     * If the detokenizer crashes (token ID -1), will recreate the session.
     */
    suspend fun generateResponse(prompt: String): String? = inferenceMutex.withLock {
        try {
            generateResponseLocked(prompt)
        } finally {
            // cleanupSync() asked for a close while we were inside the native call
            if (closeRequested) {
                closeRequested = false
                cleanupInternal()
                Log.d(TAG, "Deferred MediaPipe cleanup completed after inference")
            }
        }
    }

    /** Body of [generateResponse]; the caller holds [inferenceMutex]. */
    private suspend fun generateResponseLocked(prompt: String): String? {
        // Recreate session if needed from previous error
        if (needsSessionRecreation) {
            Log.i(TAG, "Session recreation needed, attempting...")
            recreateSessionInternal()
        }

        // Check inside the lock to prevent race with cleanup()
        val inference = llmInference
        if (inference == null || !isInitialized) {
            Log.w(TAG, "MediaPipe LLM not initialized")
            return null
        }

        // Check if disabled due to previous crashes
        if (isDisabledDueToCrashes()) {
            Log.w(TAG, "MediaPipe disabled due to crashes, skipping inference")
            return null
        }

        // Sanitize prompt to reduce tokenizer issues
        val sanitizedPrompt = sanitizePrompt(prompt)

        return try {
            withTimeout(INFERENCE_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    Log.d(TAG, "Generating response for prompt (${sanitizedPrompt.length} chars)")
                    val startTime = System.currentTimeMillis()

                    // Mark that we're about to call native inference
                    // If app crashes here, we'll detect it on next startup
                    markInferenceStarted()

                    val response = inference.generateResponse(sanitizedPrompt)

                    // Only clear the crash flag after native call returns successfully.
                    // If the process crashes during generateResponse(), this line never
                    // executes and the flag remains set for next-startup detection.
                    markInferenceCompleted()

                    val duration = System.currentTimeMillis() - startTime
                    Log.d(TAG, "Generated response in ${duration}ms (${response?.length ?: 0} chars)")

                    // Success - reset error count
                    consecutiveErrors = 0
                    response
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Inference timed out after ${INFERENCE_TIMEOUT_MS / 1000} seconds")
            // NOTE: the native generateResponse() call is blocking and cannot be
            // interrupted, so this timeout only surfaces AFTER that call has returned
            // (withContext waits for its block). The limit therefore discards a late
            // answer; it does not cut a slow inference short. Because the call did
            // return, the process did not crash: clear the in-progress marker, otherwise
            // a slow-but-working device is counted as crashed on next start and
            // MediaPipe ends up permanently disabled.
            markInferenceCompleted()
            // A caller's timeout (not ours) is a cancellation of the caller, not an error
            // of this engine: rethrow it.
            currentCoroutineContext().ensureActive()
            handleInferenceError("Timeout")
            null
        } catch (e: CancellationException) {
            // Caller cancelled; the native call (if it ran) has returned by now.
            markInferenceCompleted()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error generating response: ${e.message}", e)
            // Java/Kotlin exception (not native crash) - safe to clear the flag
            markInferenceCompleted()
            handleInferenceError(e.message ?: "Unknown error")
            null
        }
    }

    /**
     * Sanitize the prompt to reduce chance of generating invalid tokens.
     * The detokenizer crash (token ID -1) is a native SIGABRT in MediaPipe's JNI layer
     * that kills the process — it cannot be caught by Java try/catch.
     * Aggressive sanitization is critical to prevent this.
     */
    private fun sanitizePrompt(prompt: String): String {
        var cleaned = prompt
            // Remove control characters except newlines and tabs
            .replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]"), "")
            // Strip non-ASCII characters that can confuse the tokenizer/detokenizer
            // and cause the fatal RET_CHECK id >= 0 crash
            .replace(Regex("[^\\x20-\\x7E\\n\\t]"), "")
            // Remove any stray model control tokens that might confuse the tokenizer
            .replace("<eos>", "")
            .replace("<bos>", "")
            .replace("<pad>", "")
            .replace("<start_of_turn>", "")
            .replace("<end_of_turn>", "")
            // Collapse multiple whitespace/newlines
            .replace(Regex("\\n{3,}"), "\n\n")
            .replace(Regex(" {3,}"), "  ")
            .trim()

        // Allow longer prompts when the session was created with a larger token budget
        // (about half the budget for input, at a conservative 3 characters per token).
        val configuredTokens = currentConfig?.maxTokens ?: MAX_TOKENS
        val limit = maxOf(MAX_PROMPT_LENGTH, configuredTokens / 2 * 3)

        if (cleaned.length > limit) {
            cleaned = truncatePreservingFooter(cleaned, limit)
        }

        return cleaned
    }

    /**
     * Shorten an over-long prompt by cutting the MIDDLE (the data section), never the end.
     *
     * The end of every prompt holds the output-format instructions and the
     * `<end_of_turn>` / `<start_of_turn>model` markers. Cutting those off left the model
     * with an unterminated user turn and no format to follow, and whatever it produced
     * then replaced the curated analysis.
     */
    private fun truncatePreservingFooter(prompt: String, limit: Int): String {
        val marker = "\n[...truncated...]\n"

        // Footer = the tail of the prompt, at most ~40% of the budget, starting on a line
        // boundary so no instruction line is split.
        val maxFooter = limit * 2 / 5
        var footerStart = prompt.length - maxFooter
        val lineBreak = prompt.indexOf('\n', footerStart)
        if (lineBreak in footerStart until prompt.length - 1) footerStart = lineBreak + 1
        val footer = prompt.substring(footerStart)

        val headBudget = (limit - footer.length - marker.length).coerceAtLeast(0)
        var head = prompt.take(minOf(headBudget, footerStart))
        // Prefer to end the head on a line boundary if that keeps most of it
        val lastNewline = head.lastIndexOf('\n')
        if (lastNewline > head.length / 2) head = head.substring(0, lastNewline)

        return head + marker + footer
    }

    /**
     * Handle inference errors - track consecutive failures and trigger session recreation.
     */
    private fun handleInferenceError(error: String) {
        consecutiveErrors++
        Log.w(TAG, "Inference error #$consecutiveErrors: $error")

        // Check if this is a detokenizer crash (the specific bug we're fixing)
        val isDetokenizerError = error.contains("RET_CHECK") ||
                error.contains("detokenizer") ||
                error.contains("id >= 0") ||
                error.contains("-1 vs. 0")

        if (isDetokenizerError) {
            Log.e(TAG, "Detected detokenizer crash - marking for session recreation")
            needsSessionRecreation = true
        } else if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
            Log.e(TAG, "Too many consecutive errors ($consecutiveErrors), marking for session recreation")
            needsSessionRecreation = true
        }
    }

    /**
     * Recreate the LLM session after errors.
     * MediaPipe's own error message says "Please create a new Session and start over."
     */
    private fun recreateSessionInternal() {
        Log.i(TAG, "Recreating MediaPipe LLM session...")
        needsSessionRecreation = false

        val modelPath = currentModelPath
        val config = currentConfig
        // Always use CPU when recreating after errors - GPU errors during inference
        // suggest the GPU backend is unstable for this model/device combination
        val safeBackend = LlmInference.Backend.CPU

        if (modelPath == null) {
            Log.e(TAG, "Cannot recreate session - no model path saved")
            return
        }

        // Close existing session
        try {
            llmInference?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing old session: ${e.message}")
        }
        llmInference = null
        isInitialized = false

        // Recreate with CPU backend for stability
        try {
            Log.d(TAG, "Recreating session with backend: $safeBackend (was: $currentBackend)")

            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(config?.maxTokens ?: MAX_TOKENS)
                .setPreferredBackend(safeBackend)
                .build()

            val newInference = LlmInference.createFromOptions(context, options)
            // Only update state after successful creation to avoid race conditions
            llmInference = newInference
            currentBackend = safeBackend
            consecutiveErrors = 0
            isInitialized = true  // Set last, after all resources are ready

            Log.i(TAG, "Session recreated successfully with $safeBackend backend")
        } catch (e: Exception) {
            // Ensure we're in a clean failed state
            isInitialized = false
            llmInference = null
            Log.e(TAG, "Failed to recreate session: ${e.message}", e)
            initializationError = "Session recreation failed: ${e.message}"
        }
    }

    /**
     * Analyze a detection using the LLM.
     *
     * @param detection The detection to analyze
     * @param model The AI model being used
     * @param enrichedData Optional enriched heuristics data for more accurate and contextual analysis
     */
    suspend fun analyzeDetection(
        detection: Detection,
        model: AiModel,
        enrichedData: EnrichedDetectorData? = null,
        privilegeMode: com.flockyou.privilege.PrivilegeMode? = null
    ): AiAnalysisResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()

        if (!isInitialized) {
            return@withContext AiAnalysisResult(
                success = false,
                error = initializationError ?: "MediaPipe LLM not initialized",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = model.id
            )
        }

        try {
            val prompt = buildAnalysisPrompt(detection, enrichedData, privilegeMode)
            Log.d(TAG, "Analyzing detection with prompt length: ${prompt.length}, hasEnrichedData=${enrichedData != null}")
            val response = generateResponse(prompt)

            if (response != null) {
                Log.d(TAG, "LLM generated response: ${response.take(100)}...")
                AiAnalysisResult(
                    success = true,
                    analysis = formatResponse(response, detection),
                    confidence = 0.85f,
                    processingTimeMs = System.currentTimeMillis() - startTime,
                    modelUsed = model.id,
                    wasOnDevice = true
                )
            } else {
                Log.w(TAG, "LLM returned null response")
                AiAnalysisResult(
                    success = false,
                    error = "Failed to generate analysis - model returned empty response",
                    processingTimeMs = System.currentTimeMillis() - startTime,
                    modelUsed = model.id
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error analyzing detection", e)
            AiAnalysisResult(
                success = false,
                error = "Analysis failed: ${e.message}",
                processingTimeMs = System.currentTimeMillis() - startTime,
                modelUsed = model.id
            )
        }
    }

    /**
     * Build the analysis prompt for a detection.
     * Uses compact prompts by default for MediaPipe models (typically smaller).
     *
     * @param detection The detection to analyze
     * @param enrichedData Optional enriched heuristics data to include in the prompt
     */
    private fun buildAnalysisPrompt(
        detection: Detection,
        enrichedData: EnrichedDetectorData? = null,
        privilegeMode: com.flockyou.privilege.PrivilegeMode? = null
    ): String {
        // Use compact prompt format for MediaPipe models (better performance on smaller models)
        // Include enriched heuristics data when available for more accurate analysis
        return CompactPromptTemplates.compactAnalysisPrompt(detection, enrichedData, privilegeMode)
    }

    /**
     * Format and clean up the LLM response.
     */
    private fun formatResponse(response: String, detection: Detection): String {
        // Clean up the response - remove any model control tokens
        var cleaned = response
            .replace("<end_of_turn>", "")
            .replace("<start_of_turn>model", "")
            .replace("<start_of_turn>user", "")
            .replace("<eos>", "")
            .trim()

        // Add a header if the response doesn't have one
        if (!cleaned.startsWith("#") && !cleaned.startsWith("##")) {
            cleaned = "## ${detection.deviceType.displayName} Analysis\n\n$cleaned"
        }

        return cleaned
    }

    /**
     * Check if the LLM is ready for inference.
     */
    fun isReady(): Boolean = isInitialized && llmInference != null

    /**
     * Get the current initialization status.
     */
    fun getStatus(): MediaPipeLlmStatus {
        return when {
            isInitialized -> MediaPipeLlmStatus.Ready(currentModelPath ?: "unknown")
            initializationError != null -> MediaPipeLlmStatus.Error(initializationError!!)
            else -> MediaPipeLlmStatus.NotInitialized
        }
    }

    /**
     * Internal cleanup - does not acquire mutex (for use when mutex is already held).
     */
    private fun cleanupInternal() {
        try {
            llmInference?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing MediaPipe LLM: ${e.message}")
        }
        llmInference = null
        currentModelPath = null
        currentBackend = null
        currentConfig = null
        isInitialized = false
        consecutiveErrors = 0
        needsSessionRecreation = false
        closeRequested = false
    }

    /**
     * Clean up resources.
     * Uses mutex to wait for any ongoing inference to complete before cleanup.
     */
    suspend fun cleanup() = inferenceMutex.withLock {
        cleanupInternal()
    }

    /**
     * Synchronous cleanup for non-suspend contexts (e.g., onDestroy).
     * Marks as not initialized immediately to reject new inference requests,
     * then closes resources directly without blocking.
     *
     * Note: We don't wait for ongoing inference because:
     * 1. runBlocking can cause ANR if inference takes >5 seconds
     * 2. Marking isInitialized = false prevents new requests
     * 3. The LlmInference.close() method is thread-safe
     */
    fun cleanupSync() {
        // Mark as not initialized immediately to reject new requests
        isInitialized = false

        // Close now only if no inference is running. Closing the native session while
        // generateResponse() is inside it crashes the process, so if the lock is taken
        // hand the close to the running inference instead of blocking this thread.
        if (inferenceMutex.tryLock()) {
            try {
                cleanupInternal()
            } finally {
                inferenceMutex.unlock()
            }
            Log.d(TAG, "MediaPipe LLM cleanup completed (sync)")
        } else {
            closeRequested = true
            Log.d(TAG, "MediaPipe LLM busy - cleanup deferred until inference finishes")
        }
    }
}

sealed class MediaPipeLlmStatus {
    object NotInitialized : MediaPipeLlmStatus()
    data class Ready(val modelPath: String) : MediaPipeLlmStatus()
    data class Error(val message: String) : MediaPipeLlmStatus()
}
