package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.*
import com.flockyou.ui.components.accessibleClickable
import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.ApiStability
import com.flockyou.data.ModelFormat
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.theme.FlockTheme

@Composable
internal fun ModelSelectionCard(
    settings: AiSettings,
    modelStatus: AiModelStatus,
    // Read only by the small progress composables below, so a progress tick does not recompose the card.
    downloadProgress: () -> Int,
    availableModels: List<AiModel>,
    deviceCapabilities: DetectionAnalyzer.DeviceCapabilities?,
    downloadError: String?,
    downloadedModels: Set<String>,
    activeEngineName: String,
    engineNote: String?,
    geminiNanoUnavailable: Boolean,
    hasAiCore: Boolean,
    isRetryingEngine: Boolean,
    onRetryEngine: () -> Unit,
    onSelectModel: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onInitialize: () -> Unit,
    onImport: () -> Unit,
    onClearError: () -> Unit,
    onCancelDownload: () -> Unit
) {
    val currentModel = AiModel.fromId(settings.selectedModel)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
            // Current model info
            // Polite live region: the merged row text changes only on status transitions
            // (download finished, ready, error); the per-tick percentage is hidden from it below.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .accessibleClickable(onClickLabel = "choose model", enabled = settings.enabled, onClick = onSelectModel)
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (modelStatus) {
                        is AiModelStatus.Ready -> Icons.Default.CheckCircle
                        is AiModelStatus.Downloading -> Icons.Default.Download
                        is AiModelStatus.Initializing -> Icons.Default.Refresh
                        is AiModelStatus.Error -> Icons.Default.Error
                        else -> Icons.Default.Memory
                    },
                    contentDescription = when (modelStatus) {
                        is AiModelStatus.Ready -> "Model ready"
                        is AiModelStatus.Downloading -> "Downloading model"
                        is AiModelStatus.Initializing -> "Initializing model"
                        is AiModelStatus.Error -> "Model error"
                        else -> "Model not downloaded"
                    },
                    tint = when (modelStatus) {
                        is AiModelStatus.Ready -> MaterialTheme.colorScheme.primary
                        is AiModelStatus.Error -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentModel.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    if (modelStatus is AiModelStatus.Downloading) {
                        DownloadPercentText(
                            progress = downloadProgress,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = "Downloading" }
                        )
                    } else {
                        Text(
                            text = when (modelStatus) {
                                is AiModelStatus.NotDownloaded -> "Not downloaded"
                                is AiModelStatus.Initializing -> "Initializing..."
                                is AiModelStatus.Ready -> if (settings.modelSizeMb > 0) "${settings.modelSizeMb} MB" else "Ready"
                                is AiModelStatus.Error -> modelStatus.message
                                else -> ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (modelStatus is AiModelStatus.Error)
                                MaterialTheme.colorScheme.error
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (settings.enabled) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Download progress with cancel button
            AnimatedVisibility(visible = modelStatus is AiModelStatus.Downloading) {
                Column {
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            ModelDownloadProgressBar(progress = downloadProgress)
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                            DownloadPercentText(
                                progress = downloadProgress,
                                style = MaterialTheme.typography.labelSmall,
                                // The progress bar above already speaks the percentage
                                modifier = Modifier.clearAndSetSemantics {}
                            )
                        }
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
                        OutlinedButton(
                            onClick = onCancelDownload,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Cancel download",
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                        }
                    }
                }
            }

            // Always show the engine that is actually doing the analysis. It can differ
            // from the selected model (fallback), and it stays valid when a download of
            // another model fails, so it is not tied to the model status above.
            val engineBusy = modelStatus is AiModelStatus.Downloading || modelStatus is AiModelStatus.Initializing
            AnimatedVisibility(visible = settings.enabled && !engineBusy) {
                Column {
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
                                FlockTheme.shapes.sm
                            )
                            .padding(FlockTheme.spacing.sm)
                    ) {
                        Icon(
                            imageVector = if (engineNote == null) Icons.Default.CheckCircle else Icons.Default.Info,
                            contentDescription = "Engine active",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                        Text(
                            text = "Active: $activeEngineName",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    // Why the active engine is not the requested one / last LLM failure
                    if (engineNote != null) {
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                        Text(
                            text = engineNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                        TextButton(
                            onClick = onRetryEngine,
                            enabled = !isRetryingEngine,
                            contentPadding = PaddingValues(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
                        ) {
                            if (isRetryingEngine) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(FlockTheme.sizes.iconXs),
                                    strokeWidth = FlockTheme.spacing.xxs
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                )
                            }
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                            Text("Retry AI engine")
                        }
                    }
                }
            }

            // Model capabilities
            if (currentModel != AiModel.RULE_BASED && settings.enabled) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    currentModel.capabilities.take(3).forEach { capability ->
                        SuggestionChip(
                            onClick = { },
                            label = { Text(capability, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }

            // Device capabilities info
            deviceCapabilities?.let { caps ->
                if (settings.enabled) {
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))

                    // NPU status
                    if (caps.hasNpu) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = FlockTheme.spacing.xxs)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = "Tensor NPU available",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                            Text(
                                text = "Tensor NPU available",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }

                    // AICore is mentioned only where it exists; elsewhere name the Gemma backend
                    // instead of presenting AICore as missing.
                    val backendText = when {
                        caps.hasAiCore -> "Google AICore ready"
                        currentModel.modelFormat == ModelFormat.TASK -> "AI backend: Gemma (on-device)"
                        else -> null
                    }
                    if (backendText != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = FlockTheme.spacing.xxs)) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                            Text(backendText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            // Download error message
            AnimatedVisibility(visible = downloadError != null) {
                Column {
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(FlockTheme.spacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Download error:",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                            Text(
                                text = downloadError ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onClearError,
                                modifier = Modifier.size(FlockTheme.sizes.touchTarget)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss error",
                                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                )
                            }
                        }
                    }
                }
            }

            // Action buttons
            if (settings.enabled) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    when {
                        modelStatus is AiModelStatus.Downloading || modelStatus is AiModelStatus.Initializing -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(FlockTheme.sizes.iconMd),
                                strokeWidth = FlockTheme.spacing.xxs
                            )
                        }
                        currentModel == AiModel.RULE_BASED -> {
                            OutlinedButton(
                                onClick = onSelectModel,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null)
                                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                Text("Download LLM")
                            }
                            OutlinedButton(onClick = onImport) {
                                Icon(Icons.Default.FileOpen, contentDescription = "Import model")
                            }
                        }
                        // Gemini Nano does not exist on this device (no AICore, AICore 606 /
                        // unsupported hardware): there is nothing to download, so offer another model.
                        currentModel == AiModel.GEMINI_NANO && (geminiNanoUnavailable || !hasAiCore) -> {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Gemini Nano is not available on this phone. Choose the on-device Gemma model or rule-based analysis.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                                OutlinedButton(onClick = onSelectModel) {
                                    Icon(Icons.Default.Memory, contentDescription = null)
                                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                    Text("Choose another model")
                                }
                            }
                        }
                        // Gemini Nano: show download button if not ready (managed by AICore, sizeMb=0)
                        currentModel == AiModel.GEMINI_NANO && modelStatus !is AiModelStatus.Ready -> {
                            OutlinedButton(
                                onClick = onDownload,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null)
                                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                Text("Download Gemini Nano")
                            }
                        }
                        // Gemini Nano: show reinitialize when ready
                        currentModel == AiModel.GEMINI_NANO && modelStatus is AiModelStatus.Ready -> {
                            OutlinedButton(
                                onClick = onInitialize,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Reinitialize model")
                                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                Text("Reinitialize")
                            }
                        }
                        modelStatus is AiModelStatus.Ready && settings.modelSizeMb > 0 -> {
                            OutlinedButton(
                                onClick = onInitialize,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Reinitialize model")
                                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                Text("Reinitialize")
                            }
                            OutlinedButton(
                                onClick = onDelete,
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete model")
                            }
                        }
                        modelStatus is AiModelStatus.NotDownloaded || modelStatus is AiModelStatus.Error -> {
                            OutlinedButton(
                                onClick = onDownload,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null)
                                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                Text("Download")
                            }
                            OutlinedButton(onClick = onImport) {
                                Icon(Icons.Default.FileOpen, contentDescription = "Import model")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSelectorDialog(
    availableModels: List<AiModel>,
    currentModelId: String,
    deviceCapabilities: DetectionAnalyzer.DeviceCapabilities?,
    downloadedModels: Set<String>,
    hasAiCore: Boolean,
    onSelectModel: (AiModel) -> Unit,
    onDownloadModel: (AiModel) -> Unit,
    onDismiss: () -> Unit
) {
    // Categorize models
    val builtInModels = availableModels.filter { it == AiModel.RULE_BASED }
    // Gemini Nano is listed only on phones with AICore; elsewhere it does not exist
    val googleAiModels = if (hasAiCore) availableModels.filter { it == AiModel.GEMINI_NANO } else emptyList()
    val downloadableModels = availableModels.filter {
        it != AiModel.RULE_BASED && it != AiModel.GEMINI_NANO
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Select AI Engine")
                Text(
                    text = "Choose how detection analysis is performed",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                // Built-in section
                if (builtInModels.isNotEmpty()) {
                    item(key = "hdr-builtin", contentType = "header") {
                        EngineCategoryHeader(
                            title = "Built-in",
                            subtitle = "No download required",
                            icon = Icons.Default.CheckCircle
                        )
                    }
                    items(builtInModels, key = { it.id }, contentType = { "engine" }) { model ->
                        EngineOptionCard(
                            model = model,
                            isSelected = model.id == currentModelId,
                            isRecommended = true,
                            recommendedReason = "Works everywhere",
                            onSelect = { onSelectModel(model) }
                        )
                    }
                }

                // Google AI section (Gemini Nano via ML Kit)
                if (googleAiModels.isNotEmpty()) {
                    item(key = "hdr-google", contentType = "header") {
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                        EngineCategoryHeader(
                            title = "Google AI (On-Device)",
                            subtitle = "Gemini Nano via ML Kit GenAI • Pixel 8+ only",
                            icon = Icons.Default.AutoAwesome
                        )
                    }
                    items(googleAiModels, key = { it.id }, contentType = { "engine" }) { model ->
                        val isPixel8 = deviceCapabilities?.isPixel8OrNewer == true
                        val isAvailable = isPixel8
                        EngineOptionCard(
                            model = model,
                            isSelected = model.id == currentModelId,
                            isRecommended = isAvailable,
                            recommendedReason = if (isAvailable) "Best for Pixel 8+" else null,
                            isAvailable = isAvailable,
                            unavailableReason = if (!isPixel8) "Requires Pixel 8+ device" else null,
                            onSelect = { if (isAvailable) onSelectModel(model) }
                        )
                    }
                }

                // Downloadable Models section (MediaPipe format)
                if (downloadableModels.isNotEmpty()) {
                    item(key = "hdr-download", contentType = "header") {
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                        EngineCategoryHeader(
                            title = "Downloadable Models",
                            subtitle = "MediaPipe or LiteRT-LM model file • Runs on the phone",
                            icon = Icons.Default.Download
                        )
                    }

                    // Small models (< 800MB)
                    val smallModels = downloadableModels.filter { it.sizeMb < 800 }
                    val largeModels = downloadableModels.filter { it.sizeMb >= 800 }

                    if (smallModels.isNotEmpty()) {
                        item(key = "hdr-small", contentType = "header") {
                            Text(
                                text = "Lightweight (< 600 MB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.headingSemantics().padding(start = FlockTheme.spacing.xs, top = FlockTheme.spacing.xs)
                            )
                        }
                        items(smallModels, key = { it.id }, contentType = { "engine" }) { model ->
                            val isDownloaded = downloadedModels.contains(model.id)
                            EngineOptionCard(
                                model = model,
                                isSelected = model.id == currentModelId,
                                isRecommended = model == AiModel.GEMMA3_1B,
                                recommendedReason = if (model == AiModel.GEMMA3_1B) "Recommended" else null,
                                showDownloadIcon = !isDownloaded,
                                isDownloaded = isDownloaded,
                                onSelect = {
                                    if (isDownloaded) onSelectModel(model) else onDownloadModel(model)
                                }
                            )
                        }
                    }

                    if (largeModels.isNotEmpty()) {
                        item(key = "hdr-large", contentType = "header") {
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                            Text(
                                text = "Full-Size (500+ MB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.headingSemantics().padding(start = FlockTheme.spacing.xs, top = FlockTheme.spacing.xs)
                            )
                        }
                        items(largeModels, key = { it.id }, contentType = { "engine" }) { model ->
                            val hasEnoughRam = (deviceCapabilities?.availableRamMb ?: 0) > model.sizeMb * 1.5
                            val isDownloaded = downloadedModels.contains(model.id)
                            EngineOptionCard(
                                model = model,
                                isSelected = model.id == currentModelId,
                                isRecommended = model == AiModel.GEMMA_2B_GPU && hasEnoughRam,
                                recommendedReason = if (model == AiModel.GEMMA_2B_GPU && hasEnoughRam) "Best quality" else null,
                                isAvailable = hasEnoughRam || isDownloaded,
                                unavailableReason = if (!hasEnoughRam && !isDownloaded) "Needs ${(model.sizeMb * 1.5).toInt()} MB RAM" else null,
                                showDownloadIcon = !isDownloaded,
                                isDownloaded = isDownloaded,
                                onSelect = {
                                    if (isDownloaded) onSelectModel(model)
                                    else if (hasEnoughRam) onDownloadModel(model)
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun EngineCategoryHeader(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { heading() }
            .padding(vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EngineOptionCard(
    model: AiModel,
    isSelected: Boolean,
    isRecommended: Boolean = false,
    recommendedReason: String? = null,
    isAvailable: Boolean = true,
    unavailableReason: String? = null,
    showDownloadIcon: Boolean = false,
    isDownloaded: Boolean = false,
    onSelect: () -> Unit
) {
    val alpha = if (isAvailable) 1f else 0.5f

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = isSelected, enabled = isAvailable, role = Role.RadioButton, onClick = onSelect),
        colors = CardDefaults.cardColors(
            containerColor = when {
                isSelected -> MaterialTheme.colorScheme.primaryContainer
                isRecommended && isAvailable -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)
            }
        ),
        border = when {
            isSelected -> BorderStroke(FlockTheme.spacing.xxs, MaterialTheme.colorScheme.primary)
            isRecommended && isAvailable -> BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
            else -> null
        }
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = model.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
                        )
                        // API Stability indicator (Alpha/Beta): a maturity note, not an error
                        val stabilityLabel = when (model.apiStability) {
                            ApiStability.ALPHA -> "ALPHA"
                            ApiStability.BETA -> "BETA"
                            else -> null
                        }
                        if (stabilityLabel != null) {
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                            StatusChip(label = stabilityLabel, tone = StatusTone.WARNING)
                        }
                        if (model.requiresNpu) {
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                            StatusChip(label = "NPU", tone = StatusTone.INFO)
                        }
                        if (isRecommended && recommendedReason != null) {
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                            StatusChip(label = recommendedReason, tone = StatusTone.ACTIVE)
                        }
                    }
                    if (model.sizeMb > 0) {
                        Text(
                            text = "${model.sizeMb} MB • ${model.quantization}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
                        )
                    }
                }
                when {
                    isSelected -> Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null, // selected state is spoken by the selectable card
                        tint = MaterialTheme.colorScheme.primary
                    )
                    !isAvailable -> Icon(
                        imageVector = Icons.Default.Block,
                        contentDescription = "Unavailable",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                    isDownloaded -> Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Downloaded",
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                    showDownloadIcon -> Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Download required",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))

            Text(
                text = if (!isAvailable && unavailableReason != null) unavailableReason else model.description,
                style = MaterialTheme.typography.bodySmall,
                color = if (!isAvailable) MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
            )

            // Show capabilities for non-rule-based models
            if (model != AiModel.RULE_BASED && isAvailable) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                ) {
                    model.capabilities.take(3).forEach { cap ->
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = cap,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Determinate model download bar; reads [progress] here so only this node recomposes per tick. */
@Composable
private fun ModelDownloadProgressBar(progress: () -> Int) {
    val percent = progress()
    LinearProgressIndicator(
        progress = percent / 100f,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "Model download"
                progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f)
                stateDescription = "$percent percent"
            }
    )
}

/** "Downloading... n%", reading [progress] in its own scope. */
@Composable
private fun DownloadPercentText(
    progress: () -> Int,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier
) {
    Text(
        text = "Downloading... ${progress()}%",
        style = style,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
