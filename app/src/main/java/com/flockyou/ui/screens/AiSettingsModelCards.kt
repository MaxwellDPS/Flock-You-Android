package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.flockyou.ai.DetectionAnalyzer

@Composable
internal fun ModelSelectionCard(
    settings: AiSettings,
    modelStatus: AiModelStatus,
    downloadProgress: Int,
    availableModels: List<AiModel>,
    deviceCapabilities: DetectionAnalyzer.DeviceCapabilities?,
    downloadError: String?,
    downloadedModels: Set<String>,
    activeEngineName: String,
    engineNote: String?,
    geminiNanoUnavailable: Boolean,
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
        Column(modifier = Modifier.padding(16.dp)) {
            // Current model info
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = settings.enabled) { onSelectModel() },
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
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentModel.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = when (modelStatus) {
                            is AiModelStatus.NotDownloaded -> "Not downloaded"
                            is AiModelStatus.Downloading -> "Downloading... $downloadProgress%"
                            is AiModelStatus.Initializing -> "Initializing..."
                            is AiModelStatus.Ready -> if (settings.modelSizeMb > 0) "${settings.modelSizeMb} MB" else "Ready"
                            is AiModelStatus.Error -> modelStatus.message
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (modelStatus is AiModelStatus.Error)
                            MaterialTheme.colorScheme.error
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (settings.enabled) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowRight,
                        contentDescription = "Select model",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Download progress with cancel button
            AnimatedVisibility(visible = modelStatus is AiModelStatus.Downloading) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            LinearProgressIndicator(
                                progress = downloadProgress / 100f,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Downloading... $downloadProgress%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        OutlinedButton(
                            onClick = onCancelDownload,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Cancel download",
                                modifier = Modifier.size(18.dp)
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
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(8.dp)
                    ) {
                        Icon(
                            imageVector = if (engineNote == null) Icons.Default.CheckCircle else Icons.Default.Info,
                            contentDescription = "Engine active",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Active: $activeEngineName",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    // Why the active engine is not the requested one / last LLM failure
                    if (engineNote != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = engineNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(
                            onClick = onRetryEngine,
                            enabled = !isRetryingEngine,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            if (isRetryingEngine) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Retry AI engine")
                        }
                    }
                }
            }

            // Model capabilities
            if (currentModel != AiModel.RULE_BASED && settings.enabled) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                    Spacer(modifier = Modifier.height(8.dp))

                    // NPU status
                    if (caps.hasNpu) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = "Tensor NPU available",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Tensor NPU available",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }

                    // AICore status (for Gemini Nano)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = if (caps.hasAiCore) Icons.Default.CheckCircle else Icons.Default.Info,
                            contentDescription = if (caps.hasAiCore) "Google AICore ready" else "AICore not installed",
                            tint = if (caps.hasAiCore) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (caps.hasAiCore) "Google AICore ready" else "AICore not installed",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (caps.hasAiCore) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Download error message
            AnimatedVisibility(visible = downloadError != null) {
                Column {
                    Spacer(modifier = Modifier.height(8.dp))
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Download error",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = downloadError ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onClearError,
                                modifier = Modifier.size(com.flockyou.ui.theme.FlockTheme.sizes.touchTarget)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Action buttons
            if (settings.enabled) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when {
                        modelStatus is AiModelStatus.Downloading || modelStatus is AiModelStatus.Initializing -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                        }
                        currentModel == AiModel.RULE_BASED -> {
                            OutlinedButton(
                                onClick = onSelectModel,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = "Download LLM")
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Download LLM")
                            }
                            OutlinedButton(onClick = onImport) {
                                Icon(Icons.Default.FileOpen, contentDescription = "Import model")
                            }
                        }
                        // Gemini Nano does not exist on this device (AICore 606 / unsupported
                        // hardware): there is nothing to download, so offer another model.
                        currentModel == AiModel.GEMINI_NANO && geminiNanoUnavailable -> {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Gemini Nano is not available on this device.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                OutlinedButton(onClick = onSelectModel) {
                                    Icon(Icons.Default.Memory, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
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
                                Icon(Icons.Default.Download, contentDescription = "Download Gemini Nano")
                                Spacer(modifier = Modifier.width(8.dp))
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
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Reinitialize")
                            }
                        }
                        modelStatus is AiModelStatus.Ready && settings.modelSizeMb > 0 -> {
                            OutlinedButton(
                                onClick = onInitialize,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Reinitialize model")
                                Spacer(modifier = Modifier.width(8.dp))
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
                                Icon(Icons.Default.Download, contentDescription = "Download model")
                                Spacer(modifier = Modifier.width(8.dp))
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
    onSelectModel: (AiModel) -> Unit,
    onDownloadModel: (AiModel) -> Unit,
    onDismiss: () -> Unit
) {
    // Categorize models
    val builtInModels = availableModels.filter { it == AiModel.RULE_BASED }
    val googleAiModels = availableModels.filter { it == AiModel.GEMINI_NANO }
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
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Built-in section
                if (builtInModels.isNotEmpty()) {
                    item {
                        EngineCategoryHeader(
                            title = "Built-in",
                            subtitle = "No download required",
                            icon = Icons.Default.CheckCircle
                        )
                    }
                    items(builtInModels) { model ->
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
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        EngineCategoryHeader(
                            title = "Google AI (On-Device)",
                            subtitle = "Gemini Nano via ML Kit GenAI • Pixel 8+ only",
                            icon = Icons.Default.AutoAwesome
                        )
                    }
                    items(googleAiModels) { model ->
                        val hasAiCore = deviceCapabilities?.hasAiCore == true
                        val isPixel8 = deviceCapabilities?.isPixel8OrNewer == true
                        val isAvailable = hasAiCore && isPixel8
                        EngineOptionCard(
                            model = model,
                            isSelected = model.id == currentModelId,
                            isRecommended = isAvailable,
                            recommendedReason = if (isAvailable) "Best for Pixel 8+" else null,
                            isAvailable = isAvailable,
                            unavailableReason = when {
                                !isPixel8 -> "Requires Pixel 8+ device"
                                !hasAiCore -> "AICore not installed"
                                else -> null
                            },
                            onSelect = { if (isAvailable) onSelectModel(model) }
                        )
                    }
                }

                // Downloadable Models section (MediaPipe format)
                if (downloadableModels.isNotEmpty()) {
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        EngineCategoryHeader(
                            title = "Downloadable Models",
                            subtitle = "MediaPipe format • Runs on any device",
                            icon = Icons.Default.Download
                        )
                    }

                    // Small models (< 800MB)
                    val smallModels = downloadableModels.filter { it.sizeMb < 800 }
                    val largeModels = downloadableModels.filter { it.sizeMb >= 800 }

                    if (smallModels.isNotEmpty()) {
                        item {
                            Text(
                                text = "Lightweight (< 600 MB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                            )
                        }
                        items(smallModels) { model ->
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
                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Full-Size (500+ MB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                            )
                        }
                        items(largeModels) { model ->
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
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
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
            .clickable(enabled = isAvailable) { onSelect() },
        colors = CardDefaults.cardColors(
            containerColor = when {
                isSelected -> MaterialTheme.colorScheme.primaryContainer
                isRecommended && isAvailable -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)
            }
        ),
        border = when {
            isSelected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            isRecommended && isAvailable -> BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
            else -> null
        }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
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
                        // API Stability indicator (Alpha/Beta)
                        if (model.apiStability != ApiStability.STABLE) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = when (model.apiStability) {
                                    ApiStability.ALPHA -> MaterialTheme.colorScheme.error.copy(alpha = 0.15f)
                                    ApiStability.BETA -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f)
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                }
                            ) {
                                Text(
                                    text = when (model.apiStability) {
                                        ApiStability.ALPHA -> "ALPHA"
                                        ApiStability.BETA -> "BETA"
                                        else -> ""
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = when (model.apiStability) {
                                        ApiStability.ALPHA -> MaterialTheme.colorScheme.error
                                        ApiStability.BETA -> MaterialTheme.colorScheme.tertiary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (model.requiresNpu) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "NPU",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (isRecommended && recommendedReason != null) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    text = recommendedReason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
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
                        contentDescription = "Selected",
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

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (!isAvailable && unavailableReason != null) unavailableReason else model.description,
                style = MaterialTheme.typography.bodySmall,
                color = if (!isAvailable) MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
            )

            // Show capabilities for non-rule-based models
            if (model != AiModel.RULE_BASED && isAvailable) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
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
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
