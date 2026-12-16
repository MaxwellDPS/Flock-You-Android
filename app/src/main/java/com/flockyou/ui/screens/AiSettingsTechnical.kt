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
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ai.GeminiNanoDiagnostics
import com.flockyou.ai.GeminiNanoStatus
import com.flockyou.ai.LlmEngine
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.LlmEnginePreference
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.DiagBands
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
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
 * Engines tried for [preferenceId], in order, up to and including [activeEngine] (the engine in use ends the chain).
 * Auto and Gemini Nano try Gemini Nano, then MediaPipe, then rule-based; MediaPipe tries itself first; rule-based
 * runs alone ([LlmEngineManager.fallbackOrder]). When [activeEngine] names none of them, the whole order is shown.
 */
internal fun aiEngineChain(preferenceId: String, activeEngine: String): List<String> {
    val preference = LlmEnginePreference.entries.find { it.id == preferenceId } ?: LlmEnginePreference.AUTO
    val first = when (preference) {
        LlmEnginePreference.MEDIAPIPE -> LlmEngine.MEDIAPIPE
        LlmEnginePreference.RULE_BASED -> LlmEngine.RULE_BASED
        LlmEnginePreference.AUTO, LlmEnginePreference.GEMINI_NANO -> LlmEngine.GEMINI_NANO
    }
    val order = listOf(first) +
        LlmEngineManager.fallbackOrder(first, ruleBasedOnly = preference == LlmEnginePreference.RULE_BASED)
    val activeIndex = order.indexOfFirst { it.displayName == activeEngine || it.name == activeEngine }
    val shown = if (activeIndex >= 0) order.take(activeIndex + 1) else order
    return shown.map { it.displayName }
}

private fun modelStatusTone(status: AiModelStatus): TechTone = when (status) {
    AiModelStatus.Ready -> TechTone.GOOD
    is AiModelStatus.Error -> TechTone.HIGH
    is AiModelStatus.Downloading, AiModelStatus.Initializing -> TechTone.INFO
    AiModelStatus.NotDownloaded -> TechTone.NEUTRAL
}

/**
 * Groups of the AI technical details: what this phone can run, which engine is used and why (with the fallback
 * chain), the model and its download, and Gemini Nano. Pure; the raw objects follow, folded.
 */
internal fun aiTechGroups(state: AiTechnicalState): List<TechGroup> {
    val caps = state.deviceCapabilities
    val preference = LlmEnginePreference.entries.find { it.id == state.settings.preferredEngine }

    val device = TechGroup(
        "What can this phone run?",
        buildList {
            if (caps == null) {
                add(TechBlock.Note("Device capabilities", "Not detected yet."))
                add(
                    TechBlock.Fields(
                        listOf(
                            "isPixel8OrNewer" to null,
                            "hasNpu" to null,
                            "hasAiCore" to null,
                            "availableRamMb" to null,
                            "supportedModels" to null
                        )
                    )
                )
                add(TechBlock.Flags(listOf(TechFlag("playServicesInstalled", state.playServicesInstalled, TechTone.GOOD))))
            } else {
                add(
                    TechBlock.Flags(
                        listOf(
                            TechFlag("isPixel8OrNewer", caps.isPixel8OrNewer, TechTone.GOOD),
                            TechFlag("hasNpu", caps.hasNpu, TechTone.GOOD),
                            TechFlag("hasAiCore", caps.hasAiCore, TechTone.GOOD),
                            TechFlag("playServicesInstalled", state.playServicesInstalled, TechTone.GOOD)
                        )
                    )
                )
                add(TechBlock.Stats(listOf(TechStat("availableRamMb", caps.availableRamMb.toString()))))
                add(
                    TechBlock.Chips(
                        label = "supportedModels",
                        items = caps.supportedModels.map { TechChip(it.id) },
                        mono = true,
                        entryText = caps.supportedModels.joinToString { it.id }
                    )
                )
            }
        }
    )

    val engine = TechGroup(
        "Which AI engine is used and why",
        listOf(
            TechBlock.Chain("Engine fallback", aiEngineChain(state.settings.preferredEngine, state.activeEngine), TechTone.GOOD),
            TechBlock.Stats(
                listOf(
                    TechStat("Active engine", state.activeEngine, TechTone.GOOD),
                    TechStat("Preferred engine", preference?.let { "${it.name} (${it.id})" } ?: state.settings.preferredEngine)
                )
            ),
            TechBlock.Note("AI backend", state.backendLabel),
            TechBlock.Note("Engine note", state.engineNote, if (state.engineNote.isNullOrBlank()) TechTone.NEUTRAL else TechTone.MEDIUM)
        )
    )

    val model = TechGroup(
        "Model and download",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat("Model status", aiModelStatusText(state.modelStatus), modelStatusTone(state.modelStatus)),
                    TechStat("Selected model", state.settings.selectedModel),
                    TechStat("Selected model format", AiModel.fromId(state.settings.selectedModel).modelFormat.name)
                )
            ),
            TechBlock.Flags(listOf(TechFlag("Downloading", state.isDownloading, TechTone.INFO))),
            TechBlock.Gauge(
                label = "Download progress",
                value = state.downloadProgress.toFloat(),
                min = 0f,
                max = 100f,
                valueText = "${state.downloadProgress}%",
                bands = DiagBands.progress
            ),
            TechBlock.Note("Download error", state.downloadError, if (state.downloadError.isNullOrBlank()) TechTone.NEUTRAL else TechTone.HIGH),
            TechBlock.Chips(
                label = "Downloaded models",
                items = state.downloadedModels.sorted().map { TechChip(it) },
                mono = true,
                entryText = state.downloadedModels.sorted().joinToString().ifEmpty { "none" }
            )
        )
    )

    val nano = TechGroup(
        "Gemini Nano",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat(
                        "Gemini Nano status",
                        state.geminiNanoStatus.toDisplayString(),
                        when (state.geminiNanoStatus) {
                            GeminiNanoStatus.Ready -> TechTone.GOOD
                            is GeminiNanoStatus.Error -> TechTone.HIGH
                            else -> TechTone.NEUTRAL
                        }
                    )
                )
            )
        )
    )
    return listOf(device, engine, model, nano)
}

/**
 * Advanced-only "Technical details" of the on-device AI page: device capabilities, Play services,
 * Gemini Nano status, engines, model and download state as visual groups ([aiTechGroups]), then the Gemini Nano
 * objects and every AI settings field, folded. Not shown in simple mode; collapsed by default in advanced mode.
 */
@Composable
internal fun AiTechnicalDetailsSection(
    state: AiTechnicalState,
    onRunGeminiNanoDiagnostics: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val settingsFields = remember(state.settings) { aiSettingsRawFields(state.settings) }

    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) {
        val groups = remember(state) { aiTechGroups(state) }
        TechGroups(groups)

        RawFieldsSection(obj = state.geminiNanoStatus, title = "Gemini Nano status object", initiallyExpanded = false)

        state.geminiNanoDiagnostics?.let { diagnostics ->
            RawFieldsSection(obj = diagnostics, title = "Gemini Nano diagnostics", initiallyExpanded = false)
        }
        if (onRunGeminiNanoDiagnostics != null) {
            OutlinedButton(
                onClick = onRunGeminiNanoDiagnostics,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text(if (state.geminiNanoDiagnostics == null) "Run Gemini Nano diagnostics" else "Refresh diagnostics")
            }
        }

        RawFieldsSection(fields = settingsFields, title = "AI settings (all fields)", initiallyExpanded = false)
    }
}

/**
 * Screen item for [AiTechnicalDetailsSection]. Renders nothing in simple mode. The screen collects
 * the advanced-only flows (Play services, Gemini Nano diagnostics) only in advanced mode and passes
 * plain values here, so no ViewModel reaches this composable.
 */
@Composable
internal fun AiSettingsTechnicalItem(
    playServicesInstalled: Boolean,
    geminiNanoDiagnostics: GeminiNanoDiagnostics?,
    onLoadGeminiNanoDiagnostics: () -> Unit,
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
    val state = AiTechnicalState(
        settings = settings,
        deviceCapabilities = deviceCapabilities,
        playServicesInstalled = playServicesInstalled,
        geminiNanoStatus = geminiNanoStatus,
        geminiNanoDiagnostics = geminiNanoDiagnostics,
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
            onLoadGeminiNanoDiagnostics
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
