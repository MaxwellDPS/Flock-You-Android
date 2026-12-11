package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ai.GeminiNanoDiagnostics
import com.flockyou.ai.GeminiNanoStatus
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.LlmEnginePreference
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * On-device AI: the advanced-mode "Technical details" section and the delete-model confirmation.
 * Split from AiSettingsScreen.kt so that file does not grow.
 */

/** Everything the AI technical details section shows. Built by the screen from flows it already collects. */
internal data class AiTechnicalState(
    val settings: AiSettings,
    val deviceCapabilities: DetectionAnalyzer.DeviceCapabilities?,
    val playServicesInstalled: Boolean,
    val geminiNanoStatus: GeminiNanoStatus,
    val geminiNanoDiagnostics: GeminiNanoDiagnostics?,
    val activeEngine: String,
    val backendLabel: String,
    val engineNote: String?,
    val modelStatus: AiModelStatus,
    val downloadProgress: Int,
    val isDownloading: Boolean,
    val downloadError: String?,
    val downloadedModels: Set<String>
)

/** Settings fields as raw rows, with the Hugging Face token reduced to set / not set. */
internal fun aiSettingsRawFields(settings: AiSettings): List<RawField> =
    flattenRawFields(settings).map { field ->
        if (field.key == "huggingFaceToken") {
            field.copy(value = if (settings.huggingFaceToken.isNotBlank()) "set" else "not set")
        } else {
            field
        }
    }

internal fun aiModelStatusText(status: AiModelStatus): String = when (status) {
    AiModelStatus.NotDownloaded -> "NotDownloaded"
    is AiModelStatus.Downloading -> "Downloading (${status.progressPercent}%)"
    AiModelStatus.Initializing -> "Initializing"
    AiModelStatus.Ready -> "Ready"
    is AiModelStatus.Error -> "Error: ${status.message}"
}

/**
 * Advanced-only "Technical details" of the on-device AI page: device capabilities, Play services,
 * Gemini Nano status, engines, model and download state, and every AI settings field.
 * Not shown in simple mode; expanded by default in advanced mode.
 */
@Composable
internal fun AiTechnicalDetailsSection(
    state: AiTechnicalState,
    onRunGeminiNanoDiagnostics: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val settingsFields = remember(state.settings) { aiSettingsRawFields(state.settings) }
    val preference = LlmEnginePreference.entries.find { it.id == state.settings.preferredEngine }

    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) {
        val caps = state.deviceCapabilities
        KeyValueRow(label = "isPixel8OrNewer", value = caps?.isPixel8OrNewer?.toString())
        KeyValueRow(label = "hasNpu", value = caps?.hasNpu?.toString())
        KeyValueRow(label = "hasAiCore", value = caps?.hasAiCore?.toString())
        KeyValueRow(label = "totalRamMb", value = caps?.availableRamMb?.toString())
        KeyValueRow(
            label = "supportedModels",
            value = caps?.supportedModels?.joinToString { it.id }
        )
        KeyValueRow(label = "playServicesInstalled", value = state.playServicesInstalled.toString())

        KeyValueRow(label = "AI backend", value = state.backendLabel, mono = false)
        KeyValueRow(label = "Active engine", value = state.activeEngine)
        KeyValueRow(
            label = "Preferred engine",
            value = preference?.let { "${it.name} (${it.id})" } ?: state.settings.preferredEngine
        )
        KeyValueRow(label = "Engine note", value = state.engineNote, mono = false)

        KeyValueRow(label = "Selected model", value = state.settings.selectedModel)
        KeyValueRow(
            label = "Selected model format",
            value = AiModel.fromId(state.settings.selectedModel).modelFormat.name
        )
        KeyValueRow(label = "Model status", value = aiModelStatusText(state.modelStatus))
        KeyValueRow(label = "Downloading", value = state.isDownloading.toString())
        KeyValueRow(label = "Download progress", value = "${state.downloadProgress}%")
        KeyValueRow(label = "Download error", value = state.downloadError, mono = false)
        KeyValueRow(
            label = "Downloaded models",
            value = state.downloadedModels.sorted().joinToString().ifEmpty { "none" }
        )

        KeyValueRow(label = "Gemini Nano status", value = state.geminiNanoStatus.toDisplayString())
        RawFieldsSection(obj = state.geminiNanoStatus, title = "Gemini Nano status object")

        state.geminiNanoDiagnostics?.let { diagnostics ->
            RawFieldsSection(obj = diagnostics, title = "Gemini Nano diagnostics")
        }
        if (onRunGeminiNanoDiagnostics != null) {
            OutlinedButton(
                onClick = onRunGeminiNanoDiagnostics,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text(if (state.geminiNanoDiagnostics == null) "Run Gemini Nano diagnostics" else "Refresh diagnostics")
            }
        }

        RawFieldsSection(fields = settingsFields, title = "AI settings (all fields)")
    }
}

/**
 * Screen item for [AiTechnicalDetailsSection]. Renders nothing in simple mode and collects the
 * advanced-only flows (Play services, Gemini Nano diagnostics) only in advanced mode.
 */
@Composable
internal fun AiSettingsTechnicalItem(
    viewModel: AiSettingsViewModel,
    settings: AiSettings,
    deviceCapabilities: DetectionAnalyzer.DeviceCapabilities?,
    geminiNanoStatus: GeminiNanoStatus,
    activeEngine: String,
    backendLabel: String,
    engineNote: String?,
    modelStatus: AiModelStatus,
    downloadProgress: Int,
    isDownloading: Boolean,
    downloadError: String?,
    downloadedModels: Set<String>
) {
    if (!LocalAdvancedMode.current) return
    val playServicesInstalled by viewModel.playServicesInstalled.collectAsStateWithLifecycle()
    val diagnostics by viewModel.geminiNanoDiagnostics.collectAsStateWithLifecycle()
    val state = AiTechnicalState(
        settings = settings,
        deviceCapabilities = deviceCapabilities,
        playServicesInstalled = playServicesInstalled,
        geminiNanoStatus = geminiNanoStatus,
        geminiNanoDiagnostics = diagnostics,
        activeEngine = activeEngine,
        backendLabel = backendLabel,
        engineNote = engineNote,
        modelStatus = modelStatus,
        downloadProgress = downloadProgress,
        isDownloading = isDownloading,
        downloadError = downloadError,
        downloadedModels = downloadedModels
    )
    AiTechnicalDetailsSection(
        state = state,
        // Diagnostics query AICore: offered only on phones that have it
        onRunGeminiNanoDiagnostics = if (deviceCapabilities?.hasAiCore == true) {
            { viewModel.loadGeminiNanoDiagnostics() }
        } else {
            null
        }
    )
}

/** Confirmation before deleting the downloaded model. */
@Composable
internal fun DeleteModelConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    ConfirmDialog(
        title = "Delete the downloaded model?",
        message = "AI explanations stop until you download it again. Rule-based analysis keeps working.",
        confirmLabel = "Delete",
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        destructive = true,
        icon = Icons.Filled.DeleteForever
    )
}

// region Previews

private val previewTechnicalState = AiTechnicalState(
    settings = AiSettings(enabled = true, selectedModel = "gemma3-1b", huggingFaceToken = "hf_secret"),
    deviceCapabilities = DetectionAnalyzer.DeviceCapabilities(
        isPixel8OrNewer = true,
        hasNpu = true,
        hasAiCore = false,
        availableRamMb = 12_000,
        supportedModels = listOf(AiModel.RULE_BASED)
    ),
    playServicesInstalled = false,
    geminiNanoStatus = GeminiNanoStatus.NotInitialized,
    geminiNanoDiagnostics = null,
    activeEngine = "MediaPipe LLM",
    backendLabel = "Automatic: Gemma (on-device, MediaPipe)",
    engineNote = null,
    modelStatus = AiModelStatus.Ready,
    downloadProgress = 0,
    isDownloading = false,
    downloadError = null,
    downloadedModels = setOf("gemma3-1b")
)

@Composable
private fun AiTechnicalPreviewContent() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        AiTechnicalDetailsSection(state = previewTechnicalState, onRunGeminiNanoDiagnostics = null)
    }
}

@Preview(name = "AI technical details - advanced, dark")
@Composable
private fun AiTechnicalAdvancedDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { AiTechnicalPreviewContent() } }
}

@Preview(name = "AI technical details - advanced, light")
@Composable
private fun AiTechnicalAdvancedLightPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { AiTechnicalPreviewContent() } }
}

@Preview(name = "Delete model confirmation")
@Composable
private fun DeleteModelConfirmPreview() {
    FlockYouTheme { DeleteModelConfirmDialog(onConfirm = {}, onDismiss = {}) }
}

// endregion
