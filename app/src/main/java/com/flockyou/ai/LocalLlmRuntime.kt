package com.flockyou.ai

import android.content.Context
import com.flockyou.data.InferenceConfig
import com.flockyou.litertlm.LiteRtLmBridge
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.File

/** Hardware a local model runs on. */
internal enum class LocalLlmBackend { CPU, GPU }

/**
 * The two runtimes that can load a model file from the app's model folder. The file extension
 * decides which one is used.
 */
internal enum class LocalLlmRuntimeKind(val displayName: String, val extensions: List<String>) {
    /** MediaPipe LLM Inference: `.task` and `.bin` files. */
    MEDIAPIPE("MediaPipe", listOf(".task", ".bin")),

    /** LiteRT-LM: `.litertlm` files, the format Google AI Edge Gallery uses. */
    LITERT_LM("LiteRT-LM", listOf(".litertlm"));

    companion object {
        // Every .litertlm file starts with these eight ASCII bytes.
        private val LITERTLM_SIGNATURE = "LITERTLM".toByteArray(Charsets.US_ASCII)

        fun forFileName(fileName: String): LocalLlmRuntimeKind? =
            entries.firstOrNull { kind -> kind.extensions.any { fileName.endsWith(it, ignoreCase = true) } }

        /**
         * True when [header], the first bytes of a file, starts a LiteRT-LM model file. An
         * imported file is stored under the name of the model it was imported for, so its
         * content is the only thing that says which runtime can load it.
         */
        fun isLiteRtLmHeader(header: ByteArray): Boolean =
            header.size >= LITERTLM_SIGNATURE.size &&
                LITERTLM_SIGNATURE.indices.all { header[it] == LITERTLM_SIGNATURE[it] }
    }
}

/** One loaded model. Calls block; [cancel] may come from another thread. */
internal interface LocalLlmRuntime {
    val kind: LocalLlmRuntimeKind

    /**
     * True when the runtime wraps the prompt in the model's chat template itself. The prompt
     * must then be plain text, without the Gemma turn markers the prompt builders add.
     */
    val appliesChatTemplate: Boolean

    fun generate(prompt: String): String?

    /** Stop a running [generate], if the runtime can. */
    fun cancel() {}

    fun close()
}

internal object LocalLlmRuntimes {

    // Sampling for LiteRT-LM. MediaPipe keeps its own defaults, as before.
    private const val LITERT_LM_TOP_K = 40
    private const val LITERT_LM_TOP_P = 0.95
    private const val LITERT_LM_CACHE_DIR = "litertlm_cache"

    /**
     * Load [modelFile] with the runtime its extension names.
     *
     * Blocks, for up to tens of seconds.
     *
     * @throws Exception when the runtime cannot load the file on [backend]
     */
    fun open(
        context: Context,
        modelFile: File,
        backend: LocalLlmBackend,
        config: InferenceConfig
    ): LocalLlmRuntime {
        val kind = LocalLlmRuntimeKind.forFileName(modelFile.name)
            ?: throw IllegalArgumentException("Unsupported model file: ${modelFile.name}")
        return when (kind) {
            LocalLlmRuntimeKind.MEDIAPIPE -> openMediaPipe(context, modelFile, backend, config)
            LocalLlmRuntimeKind.LITERT_LM -> openLiteRtLm(context, modelFile, backend, config)
        }
    }

    private fun openMediaPipe(
        context: Context,
        modelFile: File,
        backend: LocalLlmBackend,
        config: InferenceConfig
    ): LocalLlmRuntime {
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelFile.absolutePath)
            .setMaxTokens(config.maxTokens)
            // Must be GPU or CPU (not the legacy default) for models with input masks
            .setPreferredBackend(
                if (backend == LocalLlmBackend.GPU) LlmInference.Backend.GPU else LlmInference.Backend.CPU
            )
            .build()
        return MediaPipeRuntime(LlmInference.createFromOptions(context, options))
    }

    private fun openLiteRtLm(
        context: Context,
        modelFile: File,
        backend: LocalLlmBackend,
        config: InferenceConfig
    ): LocalLlmRuntime {
        // The runtime writes compiled-model caches; keep them out of the model folder, which
        // other code lists to find model files. The cache directory is cleared by Android when
        // storage is short, and the runtime rebuilds it.
        val cacheDir = File(context.cacheDir, LITERT_LM_CACHE_DIR).apply { mkdirs() }
        val bridge = try {
            LiteRtLmBridge.open(
                modelFile.absolutePath,
                backend == LocalLlmBackend.GPU,
                config.maxTokens,
                cacheDir.absolutePath
            )
        } catch (e: LinkageError) {
            // The native library ships for 64-bit ARM and x86_64 only. An Error would get
            // past the callers' Exception handling and end the process.
            throw IllegalStateException("LiteRT-LM cannot run on this device: ${e.message}", e)
        }
        return LiteRtLmRuntime(bridge, config.temperature.toDouble().coerceAtLeast(0.0))
    }

    private class MediaPipeRuntime(private val inference: LlmInference) : LocalLlmRuntime {
        override val kind = LocalLlmRuntimeKind.MEDIAPIPE
        override val appliesChatTemplate = false
        override fun generate(prompt: String): String? = inference.generateResponse(prompt)
        override fun close() = inference.close()
    }

    private class LiteRtLmRuntime(
        private val bridge: LiteRtLmBridge,
        private val temperature: Double
    ) : LocalLlmRuntime {
        override val kind = LocalLlmRuntimeKind.LITERT_LM
        override val appliesChatTemplate = true
        override fun generate(prompt: String): String? =
            bridge.generate(prompt, LITERT_LM_TOP_K, LITERT_LM_TOP_P, temperature)
        override fun cancel() = bridge.cancel()
        override fun close() = bridge.close()
    }
}
