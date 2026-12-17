package com.flockyou.ai

import android.content.Context
import android.util.Log
import com.flockyou.R
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.ModelFormat
import com.flockyou.network.TorUnavailableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

// ==================== MODEL DOWNLOAD & MANAGEMENT ====================
// Extension functions on DetectionAnalyzer (split out of DetectionAnalyzer.kt):
// model download / import / delete, storage queries, Gemini Nano diagnostics and the
// "retry AI engine" action.

private const val TAG = "DetectionAnalyzer"
private const val DOWNLOAD_READ_TIMEOUT_SECONDS = 300L
private const val MAX_DOWNLOAD_RETRIES = 3
private const val INITIAL_RETRY_DELAY_MS = 1000L

/**
 * Smallest file accepted as a model. Same floor the engine manager uses when it looks for
 * a model on disk; anything smaller is an error page or a truncated transfer.
 */
internal const val MIN_MODEL_FILE_BYTES = 10_000_000L

/** A download failure that retrying cannot fix (bad credentials, missing file, ...). */
internal class NonRetryableDownloadException(message: String) : IOException(message)

/**
 * Pure decisions about model-download HTTP responses, kept separate so they can be unit
 * tested without a network.
 */
internal object ModelDownloadErrors {

    /** 401/403/404 and other client errors will fail the same way on every attempt. */
    fun isRetryable(httpCode: Int): Boolean = when (httpCode) {
        408, 429 -> true
        in 400..499 -> false
        else -> true
    }

    fun messageFor(httpCode: Int, modelName: String, hasToken: Boolean): String = when (httpCode) {
        401, 403 -> if (hasToken) {
            "Hugging Face refused the token (HTTP $httpCode). Check that the token in AI settings " +
                "is valid and that its account has accepted the licence for $modelName on huggingface.co."
        } else {
            "$modelName is a gated model on Hugging Face (HTTP $httpCode). Accept its licence on " +
                "huggingface.co, create an access token, and paste it into the Hugging Face token " +
                "field in AI settings. You can also use Import to load a file you downloaded yourself."
        }
        404 -> "Model file not found on the server (HTTP 404). The download location may have changed; " +
            "use Import to load a file you downloaded yourself."
        else -> "Download failed: HTTP $httpCode"
    }

    /**
     * Check a finished transfer. Returns an error message, or null when the file is acceptable.
     *
     * No model hashes ship with the app, so this is a size check only: the byte count must
     * match what the server announced, and the file must be large enough to be a model.
     *
     * @param announcedBytes total size from Content-Length / Content-Range, or <= 0 if unknown
     */
    fun verifySize(actualBytes: Long, announcedBytes: Long): String? = when {
        announcedBytes > 0 && actualBytes != announcedBytes ->
            "Download incomplete ($actualBytes of $announcedBytes bytes)"
        actualBytes < MIN_MODEL_FILE_BYTES ->
            "Downloaded file is too small to be a model ($actualBytes bytes)"
        else -> null
    }
}

/**
 * Download selected model with retry logic and resumable download support.
 * Progress callbacks are dispatched to the Main thread for UI safety.
 *
 * The request goes through [com.flockyou.network.TorAwareHttpClient]: when the user has
 * enabled Tor it is routed over Orbot, and if Orbot is not available the download is
 * refused rather than sent over the direct connection.
 */
suspend fun DetectionAnalyzer.downloadModel(
    modelId: String = currentModel.id,
    onProgress: (Int) -> Unit
): Boolean = withContext(Dispatchers.IO) {
    // Wrap progress callback to ensure it runs on Main thread for UI safety
    val safeProgress: suspend (Int) -> Unit = { progress ->
        withContext(Dispatchers.Main) {
            onProgress(progress)
        }
    }

    try {
        val model = AiModel.fromId(modelId)

        if (model == AiModel.RULE_BASED) {
            // No download needed
            safeProgress(100)
            return@withContext true
        }

        if (model == AiModel.GEMINI_NANO) {
            // Gemini Nano is managed by Google Play Services via ML Kit GenAI
            _modelStatus.value = AiModelStatus.Downloading(0)
            val success = downloadGeminiNanoModel { progress ->
                // Post, never block: this callback can arrive on the main thread, where
                // the previous runBlocking { withContext(Main) } deadlocked the download.
                scope.launch(Dispatchers.Main) { onProgress(progress) }
                _modelStatus.value = AiModelStatus.Downloading(progress)
            }

            if (success) {
                geminiNanoInitialized = true
                isModelLoaded = true
                _modelStatus.value = AiModelStatus.Ready
                aiSettingsRepository.setEnabled(true)
                aiSettingsRepository.setSelectedModel(model.id)
                Log.i(TAG, "Gemini Nano download and initialization completed")
            } else {
                _modelStatus.value = AiModelStatus.Error(
                    if (geminiNanoClient.isFeatureUnavailable() || !geminiNanoClient.isDeviceSupported()) {
                        GeminiNanoErrors.FEATURE_UNAVAILABLE_MESSAGE
                    } else {
                        geminiNanoClient.getLastError() ?: "Failed to download Gemini Nano model"
                    }
                )
                Log.w(TAG, "Gemini Nano download/init failed")
            }
            return@withContext success
        }

        // Get download URL via NetworkConfig for OEM customization support
        val downloadUrl = AiModel.getDownloadUrl(model)
        if (downloadUrl == null) {
            Log.w(TAG, "Model ${model.id} requires manual download. ${AiModel.getDownloadInstructions(model)}")
            _modelStatus.value = AiModelStatus.Error("Model requires manual download. Use Import to load the file.")
            return@withContext false
        }

        // Honour the Tor setting. TorUnavailableException means Tor is on but Orbot is not
        // usable: do not fall back to a direct connection.
        val httpClient: OkHttpClient = try {
            torAwareHttpClient.getClient().newBuilder()
                .readTimeout(DOWNLOAD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
        } catch (e: TorUnavailableException) {
            Log.w(TAG, "Model download refused: ${e.message}")
            _modelStatus.value = AiModelStatus.Error(
                "${e.message}. Start Orbot, or turn off Tor in network settings, then try again."
            )
            return@withContext false
        }

        _modelStatus.value = AiModelStatus.Downloading(0)
        safeProgress(0)

        val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)
        // Use the appropriate file extension based on model format
        val fileExtension = AiModel.getFileExtension(model)
        val modelFile = File(modelDir, "${model.id}$fileExtension")
        val tempFile = File(modelDir, "${model.id}$fileExtension.tmp")

        // Get HF token from settings for authenticated downloads
        val hfToken = aiSettingsRepository.settings.first().huggingFaceToken.takeIf { it.isNotBlank() }

        downloadCancelled.set(false)
        // A new or re-downloaded model deserves a clean slate: stale failure counts
        // would make the engine manager skip it for minutes.
        llmEngineManager.resetEngineHealth(LlmEngine.MEDIAPIPE)
        // Importing/downloading a model is the user action that re-enables MediaPipe
        // after it was disabled for repeated native crashes.
        mediaPipeLlmClient.resetCrashTracking()

        // Retry logic with exponential backoff
        var lastException: Exception? = null
        for (attempt in 0 until MAX_DOWNLOAD_RETRIES) {
            try {
                val success = downloadWithResume(
                    httpClient, downloadUrl, tempFile, modelFile,
                    model.sizeMb * 1024 * 1024, model.displayName, safeProgress, hfToken
                )
                if (success) {
                    // Update settings - enable AI and set model
                    aiSettingsRepository.setEnabled(true)  // Enable AI so initializeModel() works
                    aiSettingsRepository.setSelectedModel(model.id)
                    aiSettingsRepository.setModelDownloaded(true, modelFile.length() / (1024 * 1024))
                    currentModel = model
                    Log.i(TAG, "Model download completed, selected model: ${model.displayName}")
                    return@withContext true
                }
            } catch (e: NonRetryableDownloadException) {
                // 401/403 (gated model, bad token), 404, ...: the next attempt would fail
                // identically, so report it now instead of after three backoff delays.
                throw e
            } catch (e: IOException) {
                if (downloadCancelled.get()) throw IOException("Download cancelled")
                lastException = e
                Log.w(TAG, "Download attempt ${attempt + 1} failed: ${e.message}")
                if (attempt < MAX_DOWNLOAD_RETRIES - 1) {
                    val delayMs = INITIAL_RETRY_DELAY_MS * (1 shl attempt) // Exponential backoff
                    Log.d(TAG, "Retrying in ${delayMs}ms...")
                    kotlinx.coroutines.delay(delayMs)
                }
            }
        }

        throw lastException ?: Exception("Download failed after $MAX_DOWNLOAD_RETRIES attempts")
    } catch (e: CancellationException) {
        _modelStatus.value = AiModelStatus.Error("Download cancelled")
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Model download failed", e)
        _modelStatus.value = AiModelStatus.Error(e.message ?: "Download failed")
        false
    }
}

/**
 * Download with resume support for interrupted downloads.
 * @param hfToken Optional Hugging Face token for authenticated downloads
 */
private suspend fun DetectionAnalyzer.downloadWithResume(
    httpClient: OkHttpClient,
    downloadUrl: String,
    tempFile: File,
    finalFile: File,
    expectedSize: Long,
    modelName: String,
    onProgress: suspend (Int) -> Unit,
    hfToken: String? = null,
    allowRestart: Boolean = true
): Boolean {
    // Check for existing partial download. It is only resumed with the validator stored
    // when it was started; without one there is no way to tell it is the same file.
    var existingBytes = if (tempFile.exists()) tempFile.length() else 0L
    val validator = if (existingBytes > 0) DownloadResumeValidator.read(tempFile) else null
    if (existingBytes > 0 && validator == null) {
        Log.d(TAG, "Partial download has no validator, starting from zero")
        tempFile.delete()
        existingBytes = 0L
    }
    val requestBuilder = Request.Builder()
        .url(downloadUrl)
        .addHeader("User-Agent", context.getString(R.string.user_agent))

    // Add Hugging Face authorization header if token is provided
    if (!hfToken.isNullOrBlank()) {
        requestBuilder.addHeader("Authorization", "Bearer $hfToken")
        Log.d(TAG, "Using Hugging Face token for authenticated download")
    }

    // Add Range header for resume if we have partial data
    // If-Range: the server sends the rest (206) only if the file is unchanged, otherwise
    // the whole file (200), which is written from zero below.
    if (existingBytes > 0 && existingBytes < expectedSize && validator != null) {
        requestBuilder.addHeader("Range", "bytes=$existingBytes-")
        requestBuilder.addHeader("If-Range", validator)
        Log.d(TAG, "Resuming download from byte $existingBytes")
    }

    val request = requestBuilder.build()

    if (downloadCancelled.get()) throw IOException("Download cancelled")
    val call = httpClient.newCall(request)
    activeDownloadCall = call
    try {
        call.execute().use { response ->
            // Handle resume response (206) or fresh download (200)
            if (!response.isSuccessful && response.code != 206) {
                // If resume fails with 416 (Range Not Satisfiable), start fresh - once.
                if (response.code == 416 && allowRestart) {
                    tempFile.delete()
                    DownloadResumeValidator.clear(tempFile)
                    return downloadWithResume(
                        httpClient, downloadUrl, tempFile, finalFile, expectedSize,
                        modelName, onProgress, hfToken, allowRestart = false
                    )
                }
                val message = ModelDownloadErrors.messageFor(response.code, modelName, !hfToken.isNullOrBlank())
                if (ModelDownloadErrors.isRetryable(response.code)) {
                    throw IOException(message)
                } else {
                    throw NonRetryableDownloadException(message)
                }
            }

            val body = response.body ?: throw IOException("Empty response")
            val contentLength = body.contentLength()
            // A server may ignore the Range header and answer 200 with the whole file:
            // only a 206 continues from the bytes already on disk.
            val resumed = response.code == 206
            if (resumed && DownloadResumeValidator.contentRangeStart(response.header("Content-Range")) != existingBytes) {
                // Not the range that was asked for: appending it would corrupt the file
                tempFile.delete()
                DownloadResumeValidator.clear(tempFile)
                if (allowRestart) {
                    return downloadWithResume(
                        httpClient, downloadUrl, tempFile, finalFile, expectedSize,
                        modelName, onProgress, hfToken, allowRestart = false
                    )
                }
                throw IOException("Server returned an unexpected byte range")
            }
            if (!resumed) {
                // Fresh file: remember what identifies it, so a later resume can be validated
                DownloadResumeValidator.write(
                    tempFile,
                    DownloadResumeValidator.fromHeaders(response.header("ETag"), response.header("Last-Modified"))
                )
            }
            val startBytes = if (resumed) existingBytes else 0L
            val totalSize = if (contentLength > 0) startBytes + contentLength else -1L

            var lastProgressUpdate = 0L
            var downloadedBytes = startBytes
            FileOutputStream(tempFile, resumed).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var read: Int

                    while (input.read(buffer).also { read = it } != -1) {
                        coroutineContext.ensureActive()
                        output.write(buffer, 0, read)
                        downloadedBytes += read

                        val progress = if (totalSize > 0) {
                            ((downloadedBytes * 100) / totalSize).toInt().coerceIn(0, 99)
                        } else {
                            ((downloadedBytes / (expectedSize.toDouble())) * 100).toInt().coerceIn(0, 99)
                        }

                        // Throttle progress updates to avoid overwhelming the UI (max once per 100ms)
                        val now = System.currentTimeMillis()
                        if (now - lastProgressUpdate > 100) {
                            _modelStatus.value = AiModelStatus.Downloading(progress)
                            onProgress(progress)
                            lastProgressUpdate = now
                        }
                    }
                }
            }

            // Integrity: size only (no hashes are shipped for the models).
            val sizeProblem = ModelDownloadErrors.verifySize(tempFile.length(), totalSize)
            if (sizeProblem != null) {
                if (totalSize > 0 && tempFile.length() < totalSize) {
                    // Short read: keep the partial file so the retry resumes it
                    throw IOException(sizeProblem)
                }
                // Too small, or longer than announced: the file is not the model
                tempFile.delete()
                DownloadResumeValidator.clear(tempFile)
                throw NonRetryableDownloadException(sizeProblem)
            }

            // Rename temp file to final file atomically
            if (tempFile.renameTo(finalFile)) {
                DownloadResumeValidator.clear(tempFile)
                _modelStatus.value = AiModelStatus.Ready
                onProgress(100)
                Log.i(TAG, "Model downloaded: ${finalFile.name} (${finalFile.length() / 1024 / 1024} MB)")
                return true
            } else {
                throw IOException("Failed to rename temp file to final file")
            }
        }
    } finally {
        activeDownloadCall = null
    }
}

/**
 * Download the Gemini Nano model via ML Kit GenAI.
 * This is only needed on Pixel 8+ devices with AICore support.
 */
suspend fun DetectionAnalyzer.downloadGeminiNanoModel(onProgress: (Int) -> Unit): Boolean {
    if (!geminiNanoClient.isDeviceSupported()) {
        Log.w(TAG, "Cannot download Gemini Nano - device not supported")
        return false
    }

    Log.i(TAG, "Starting Gemini Nano model download...")
    val success = geminiNanoClient.downloadModel(onProgress)

    if (success) {
        Log.i(TAG, "Gemini Nano download completed, initializing...")
        // After download, initialize the model
        return geminiNanoClient.initialize()
    }

    return false
}

/**
 * Import a model file from a Uri (e.g., from file picker).
 * Copies the file to the app's internal storage and sets it as the selected model.
 */
suspend fun DetectionAnalyzer.importModel(
    uri: android.net.Uri,
    modelId: String,
    onProgress: (Int) -> Unit
): Boolean = withContext(Dispatchers.IO) {
    try {
        val model = AiModel.fromId(modelId)
        if (model == AiModel.RULE_BASED || model == AiModel.GEMINI_NANO) {
            Log.w(TAG, "Cannot import ${model.id} - not a file-based model")
            return@withContext false
        }

        _modelStatus.value = AiModelStatus.Downloading(0)
        onProgress(0)

        val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)
        val fileExtension = AiModel.getFileExtension(model)
        val modelFile = File(modelDir, "${model.id}$fileExtension")
        // Copy to a temp file and rename when complete: a cancelled or failed copy
        // must not leave a truncated file under the real model name (it would pass
        // the size checks and then fail, or crash, at load time).
        val importTemp = File(modelDir, "${model.id}$fileExtension.import")
        importTemp.delete()

        // input.available() is not the file size; ask the provider instead
        val declaredSize = try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (e: Exception) {
            -1L
        }

        // Copy from Uri to internal storage
        context.contentResolver.openInputStream(uri)?.use { input ->
            val fileSize = if (declaredSize > 0) declaredSize else input.available().toLong().coerceAtLeast(1L)
            var lastImportProgress = -1
            FileOutputStream(importTemp).use { output ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                var totalRead = 0L

                while (input.read(buffer).also { bytesRead = it } != -1) {
                    coroutineContext.ensureActive()
                    output.write(buffer, 0, bytesRead)
                    totalRead += bytesRead
                    val progress = ((totalRead * 100) / fileSize).toInt().coerceIn(0, 99)
                    if (progress != lastImportProgress) {
                        lastImportProgress = progress
                        _modelStatus.value = AiModelStatus.Downloading(progress)
                        onProgress(progress)
                    }
                }
            }
        } ?: run {
            _modelStatus.value = AiModelStatus.Error("Could not open file")
            return@withContext false
        }

        // Verify the copy before it replaces anything
        if (!importTemp.exists() || importTemp.length() < 1000 ||
            (declaredSize > 0 && importTemp.length() != declaredSize)
        ) {
            importTemp.delete()
            _modelStatus.value = AiModelStatus.Error("File copy failed or file too small")
            return@withContext false
        }

        // The file is stored under this model's name and extension, and the extension picks
        // the runtime: a file of the other format would be handed to a runtime that cannot
        // load it. Refuse it here, with a reason, instead of failing at load time.
        val header = ByteArray(8)
        val headerLength = importTemp.inputStream().use { it.read(header) }.coerceAtLeast(0)
        val isLiteRtLmFile = LocalLlmRuntimeKind.isLiteRtLmHeader(header.copyOf(headerLength))
        val wantsLiteRtLmFile = fileExtension == AiModel.LITERTLM_EXTENSION
        if (isLiteRtLmFile != wantsLiteRtLmFile) {
            importTemp.delete()
            _modelStatus.value = AiModelStatus.Error(
                if (isLiteRtLmFile) {
                    "This is a LiteRT-LM (.litertlm) file. Import it under a LiteRT-LM model, " +
                        "for example ${AiModel.GEMMA4_E2B_LITERTLM.displayName}."
                } else {
                    "${model.displayName} needs a .litertlm file, and this file is not one."
                }
            )
            return@withContext false
        }

        // Release the session that may have the old file open, then swap files
        mediaPipeLlmClient.cleanup()
        if (modelFile.exists() && !modelFile.delete()) {
            importTemp.delete()
            _modelStatus.value = AiModelStatus.Error("Could not replace existing model file")
            return@withContext false
        }
        if (!importTemp.renameTo(modelFile)) {
            importTemp.delete()
            _modelStatus.value = AiModelStatus.Error("Could not move imported model into place")
            return@withContext false
        }
        llmEngineManager.resetEngineHealth(LlmEngine.MEDIAPIPE)
        // Importing/downloading a model is the user action that re-enables MediaPipe
        // after it was disabled for repeated native crashes.
        mediaPipeLlmClient.resetCrashTracking()

        Log.i(TAG, "Model imported: ${modelFile.name} (${modelFile.length() / 1024 / 1024} MB)")

        // Update settings - enable AI and set model
        aiSettingsRepository.setEnabled(true)  // Enable AI so initializeModel() works
        aiSettingsRepository.setModelDownloaded(true, modelFile.length() / (1024 * 1024))
        aiSettingsRepository.setSelectedModel(modelId)
        currentModel = model
        _modelStatus.value = AiModelStatus.Ready
        onProgress(100)

        // Initialize the model (AI is now enabled)
        initializeModel()
    } catch (e: CancellationException) {
        // The partial ".import" file is removed at the start of the next import
        _modelStatus.value = AiModelStatus.Error("Import cancelled")
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error importing model", e)
        _modelStatus.value = AiModelStatus.Error("Import failed: ${e.message}")
        false
    }
}

/**
 * Get the path to the models directory for manual placement.
 */
fun DetectionAnalyzer.getModelsDirectory(): File {
    return context.getDir("ai_models", Context.MODE_PRIVATE)
}

/**
 * Cancel an ongoing model download.
 */
fun DetectionAnalyzer.cancelDownload() {
    geminiNanoClient.cancelDownload()
    // Abort the HTTP model download too: cancelling the OkHttp call makes the blocked
    // read throw, and the flag stops the retry loop from starting again. The partial
    // .tmp file is kept so a later download resumes.
    downloadCancelled.set(true)
    activeDownloadCall?.cancel()
    Log.i(TAG, "Download cancellation requested")
}

/**
 * Get the set of downloaded model IDs.
 */
suspend fun DetectionAnalyzer.getDownloadedModelIds(): Set<String> = withContext(Dispatchers.IO) {
    val downloadedModels = mutableSetOf<String>()

    // Rule-based is always "downloaded"
    downloadedModels.add(AiModel.RULE_BASED.id)

    // Check Gemini Nano availability
    if (geminiNanoClient.isReady() || geminiNanoClient.getStatus() == GeminiNanoStatus.Ready) {
        downloadedModels.add(AiModel.GEMINI_NANO.id)
    }

    // Check for downloaded MediaPipe models
    val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)
    AiModel.entries.filter { it.modelFormat == ModelFormat.TASK }.forEach { model ->
        if (AiModel.findLocalFile(modelDir, model, MIN_MODEL_FILE_BYTES) != null) {
            downloadedModels.add(model.id)
        }
    }

    downloadedModels
}

/**
 * Get storage info for a downloaded model.
 * Returns a human-readable string like "529 MB" or null if not downloaded.
 */
fun DetectionAnalyzer.getModelStorageInfo(modelId: String): String? {
    val model = AiModel.fromId(modelId)

    when (model.modelFormat) {
        ModelFormat.NONE -> return "Built-in"
        ModelFormat.MLKIT_GENAI, ModelFormat.AICORE -> {
            return if (geminiNanoClient.isReady()) "Managed by AICore" else null
        }
        ModelFormat.TASK -> {
            val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)
            val file = AiModel.findLocalFile(modelDir, model, minBytes = -1) ?: return null

            val sizeMb = file.length() / (1024 * 1024)
            return "$sizeMb MB"
        }
    }
}

/**
 * Delete downloaded model.
 */
suspend fun DetectionAnalyzer.deleteModel(): Boolean = withContext(Dispatchers.IO) {
    try {
        // Close the native session before removing the file it has mapped
        llmEngineManager.unloadLlmEngines()

        val modelDir = context.getDir("ai_models", Context.MODE_PRIVATE)
        modelDir.listFiles()?.forEach { it.delete() }
        // Compiled-model cache of the LiteRT-LM runtime (LocalLlmRuntimes); model data only
        File(context.cacheDir, "litertlm_cache").deleteRecursively()

        aiSettingsRepository.setModelDownloaded(false, 0)
        aiSettingsRepository.setSelectedModel("rule-based")
        currentModel = AiModel.RULE_BASED
        isModelLoaded = true
        _modelStatus.value = AiModelStatus.Ready
        analysisCache.clear()
        fastPathCache.clear()

        Log.i(TAG, "Model deleted, using rule-based analysis")
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error deleting model", e)
        false
    }
}

// ==================== ENGINE RETRY ====================

/**
 * "Retry AI engine": forget every recorded engine failure (health counters, MediaPipe
 * native-crash lockout, GPU fallback, Gemini Nano's cached "unavailable" answer) and run
 * engine selection again.
 *
 * @return true if AI is enabled and an engine (possibly rule-based) is ready afterwards;
 *         read [DetectionAnalyzer.activeEngineName] / [DetectionAnalyzer.engineNote] for
 *         what was actually selected.
 */
suspend fun DetectionAnalyzer.retryAiEngine(): Boolean {
    Log.i(TAG, "Retry AI engine requested")
    llmEngineManager.resetAllEngineHealth()
    mediaPipeLlmClient.resetCrashTracking()
    mediaPipeLlmClient.resetGpuFailure()
    if (geminiNanoClient.isDeviceSupported()) {
        try {
            geminiNanoClient.forceRetryInitialize()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Gemini Nano retry failed: ${e.message}")
        }
    }
    return initializeModel()
}

/**
 * The user turned AI analysis off: stop the running analysis, release every loaded LLM
 * engine and drop cached LLM results, so no LLM keeps running behind the setting.
 * (Rule-based false-positive scoring does not need any of this and keeps working.)
 */
suspend fun DetectionAnalyzer.onAiDisabled() {
    cancelAnalysis()
    llmEngineManager.unloadLlmEngines()
    isModelLoaded = false
    geminiNanoInitialized = false
    analysisCache.clear()
    fastPathCache.clear()
    Log.i(TAG, "AI disabled: LLM engines released and analysis caches cleared")
}

// ==================== GEMINI NANO DIAGNOSTICS ====================

/**
 * Get detailed diagnostics for Gemini Nano / AICore troubleshooting.
 * Returns comprehensive information about device support, AICore status, and model availability.
 */
suspend fun DetectionAnalyzer.getGeminiNanoDiagnostics(): GeminiNanoDiagnostics {
    return geminiNanoClient.getDiagnostics()
}

/**
 * Get the current Gemini Nano status.
 */
fun DetectionAnalyzer.getGeminiNanoStatus(): GeminiNanoStatus {
    return geminiNanoClient.getStatus()
}

/**
 * Get a user-friendly status message for Gemini Nano.
 */
fun DetectionAnalyzer.getGeminiNanoStatusMessage(): String {
    return geminiNanoClient.getStatusMessage()
}

/**
 * Force retry Gemini Nano model download and initialization.
 * Use this when the user wants to retry after a failed download/initialization.
 *
 * @param onProgress Callback for download progress updates (0-100)
 * @return true if Gemini Nano is ready for inference after this call
 */
suspend fun DetectionAnalyzer.forceRetryGeminiNano(onProgress: (Int) -> Unit = {}): Boolean {
    Log.i(TAG, "Force retry Gemini Nano requested")

    val result = geminiNanoClient.forceRetryDownload(onProgress)

    if (result) {
        // Update local state
        geminiNanoInitialized = true
        isModelLoaded = true
        currentModel = AiModel.GEMINI_NANO
        _modelStatus.value = AiModelStatus.Ready

        // Save the model selection
        aiSettingsRepository.setSelectedModel(AiModel.GEMINI_NANO.id)
        aiSettingsRepository.setEnabled(true)

        // Make the engine manager (and the "Active:" label) pick the engine up
        llmEngineManager.syncActiveEngine()

        Log.i(TAG, "Gemini Nano force retry succeeded!")
    } else {
        Log.w(TAG, "Gemini Nano force retry failed")
    }

    return result
}

/**
 * Check if Gemini Nano is supported on this device.
 */
fun DetectionAnalyzer.isGeminiNanoSupported(): Boolean {
    return geminiNanoClient.isDeviceSupported() && !geminiNanoClient.isFeatureUnavailable()
}

/**
 * Check if AICore service is available on this device.
 */
suspend fun DetectionAnalyzer.isAiCoreAvailable(): Boolean {
    return geminiNanoClient.isAiCoreAvailable()
}
