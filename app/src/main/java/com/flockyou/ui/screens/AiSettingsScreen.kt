package com.flockyou.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.MarkdownLiteText
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.headingSemantics
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.AutoAnalyzeLevel
import com.flockyou.data.ApiStability
import com.flockyou.data.LlmEnginePreference
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: AiSettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.aiSettings.collectAsStateWithLifecycle()
    val modelStatus by viewModel.modelStatus.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val isAnalyzing by viewModel.isAnalyzing.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val availableModels by viewModel.availableModels.collectAsStateWithLifecycle()
    val deviceCapabilities by viewModel.deviceCapabilities.collectAsStateWithLifecycle()
    val selectedModelForDownload by viewModel.selectedModelForDownload.collectAsStateWithLifecycle()
    val downloadError by viewModel.downloadError.collectAsStateWithLifecycle()
    val downloadedModels by viewModel.downloadedModels.collectAsStateWithLifecycle()
    val activeEngine by viewModel.activeEngine.collectAsStateWithLifecycle()
    val engineNote by viewModel.engineNote.collectAsStateWithLifecycle()
    val isRetryingEngine by viewModel.isRetryingEngine.collectAsStateWithLifecycle()
    val geminiNanoStatus by viewModel.geminiNanoStatus.collectAsStateWithLifecycle()
    val hasAiCore by viewModel.hasAiCore.collectAsStateWithLifecycle()
    val backendLabel by viewModel.backendLabel.collectAsStateWithLifecycle()
    val isDownloading by viewModel.isDownloading.collectAsStateWithLifecycle()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // Gemini Nano is not listed on phones without AICore
    val infoModels = remember(availableModels, hasAiCore) {
        if (hasAiCore) availableModels else availableModels.filter { it != AiModel.GEMINI_NANO }
    }

    // Model selection dialog
    var showModelSelector by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    // Saveable: the activity can be recreated while the system file picker is open
    var modelForImport by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<AiModel?>(null) }

    // File picker for model import
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            modelForImport?.let { model ->
                viewModel.importModel(selectedUri, model)
                modelForImport = null
            }
        }
    }

    Scaffold(
        topBar = {
            FlockTopBar(title = "On-device AI", onBack = onNavigateBack, subtitle = { Text(if (settings.enabled) backendLabel else "Off") })
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                top = FlockTheme.spacing.sm,
                bottom = FlockTheme.spacing.xxl
            ),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            // Privacy Notice
            item(key = "privacy", contentType = "group") {
                PrivacyNoticeCard()
            }

            // Main Enable Toggle
            item(key = "enable", contentType = "group") {
                AiEnableCard(
                    enabled = settings.enabled,
                    modelStatus = modelStatus,
                    currentModel = AiModel.fromId(settings.selectedModel),
                    onEnabledChange = { viewModel.setEnabled(it) }
                )
            }

            // Model Selection
            item(key = "model", contentType = "card") {
                ModelSelectionCard(
                    settings = settings,
                    modelStatus = modelStatus,
                    // Deferred read: a progress tick recomposes only the progress nodes, not this item
                    downloadProgress = { downloadProgress },
                    availableModels = availableModels,
                    deviceCapabilities = deviceCapabilities,
                    downloadError = downloadError,
                    downloadedModels = downloadedModels,
                    activeEngineName = activeEngine,
                    engineNote = engineNote,
                    geminiNanoUnavailable = geminiNanoStatus is com.flockyou.ai.GeminiNanoStatus.NotSupported,
                    hasAiCore = hasAiCore,
                    isRetryingEngine = isRetryingEngine,
                    onRetryEngine = { viewModel.retryAiEngine() },
                    onSelectModel = {
                        // The list of downloaded models may have changed since the screen opened
                        viewModel.refreshDownloadedModels()
                        showModelSelector = true
                    },
                    onDownload = { viewModel.downloadModel(AiModel.fromId(settings.selectedModel)) },
                    onDelete = { showDeleteConfirm = true },
                    onInitialize = { viewModel.initializeModel() },
                    onImport = { showImportDialog = true },
                    onClearError = { viewModel.clearDownloadError() },
                    onCancelDownload = { viewModel.cancelDownload() }
                )
            }

            // Analysis Capabilities
            if (settings.enabled) {
                item(key = "capabilities", contentType = "group") {
                    CapabilitiesCard(
                        settings = settings,
                        onAnalyzeDetectionsChange = { viewModel.setAnalyzeDetections(it) },
                        onThreatAssessmentsChange = { viewModel.setGenerateThreatAssessments(it) },
                        onIdentifyUnknownChange = { viewModel.setIdentifyUnknownDevices(it) },
                        onAutoAnalyzeLevelChange = { viewModel.setAutoAnalyzeLevel(it) }
                    )
                }

                item(key = "features", contentType = "group") {
                    AdvancedFeaturesCard(
                        settings = settings,
                        onContextualAnalysisChange = { viewModel.setContextualAnalysis(it) },
                        onBatchAnalysisChange = { viewModel.setBatchAnalysis(it) },
                        onTrackFeedbackChange = { viewModel.setTrackFeedback(it) },
                        onFalsePositiveFilteringChange = { viewModel.setFalsePositiveFiltering(it) }
                    )
                }

                item(key = "performance", contentType = "group") {
                    PerformanceCard(
                        settings = settings,
                        deviceCapabilities = deviceCapabilities,
                        onGpuChange = { viewModel.setUseGpuAcceleration(it) },
                        onNpuChange = { viewModel.setUseNpuAcceleration(it) }
                    )
                }

                item(key = "engine", contentType = "group") {
                    LlmEngineSelectionCard(
                        currentEngine = settings.preferredEngine,
                        activeEngineName = activeEngine,
                        hasAiCore = hasAiCore,
                        onEngineChange = { viewModel.setPreferredEngine(it) },
                        onResetMediaPipe = { viewModel.resetMediaPipeHealth() }
                    )
                }

                // Hugging Face Token for authenticated downloads
                item(key = "hf-token", contentType = "group") {
                    HuggingFaceTokenCard(
                        token = settings.huggingFaceToken,
                        onTokenChange = { viewModel.setHuggingFaceToken(it) }
                    )
                }

                item(key = "test", contentType = "group") {
                    TestAnalysisCard(
                        isAnalyzing = isAnalyzing,
                        modelStatus = modelStatus,
                        testResult = testResult,
                        onTest = { viewModel.testAnalysis() },
                        onCancel = { viewModel.cancelAnalysis() },
                        onClearResult = { viewModel.clearTestResult() }
                    )
                }
            }

            item(key = "info", contentType = "group") {
                InfoCard(availableModels = infoModels)
            }

            // Advanced mode only: every capability, engine, model and settings field
            item(key = "technical", contentType = "technical") {
                // Advanced-only flows are collected only in advanced mode
                if (LocalAdvancedMode.current) {
                val playServicesInstalled by viewModel.playServicesInstalled.collectAsStateWithLifecycle()
                val geminiNanoDiagnostics by viewModel.geminiNanoDiagnostics.collectAsStateWithLifecycle()
                AiSettingsTechnicalItem(
                    playServicesInstalled = playServicesInstalled,
                    geminiNanoDiagnostics = geminiNanoDiagnostics,
                    onLoadGeminiNanoDiagnostics = { viewModel.loadGeminiNanoDiagnostics() },
                    settings = settings,
                    deviceCapabilities = deviceCapabilities,
                    geminiNanoStatus = geminiNanoStatus,
                    activeEngine = activeEngine,
                    backendLabel = backendLabel,
                    engineNote = engineNote,
                    modelStatus = modelStatus,
                    downloadProgress = downloadProgress,
                    isDownloading = isDownloading,
                    downloadError = downloadError,
                    downloadedModels = downloadedModels
                )
                }
            }
        }
    }

    // Model Selection Dialog
    if (showModelSelector) {
        ModelSelectorDialog(
            availableModels = availableModels,
            currentModelId = settings.selectedModel,
            deviceCapabilities = deviceCapabilities,
            downloadedModels = downloadedModels,
            hasAiCore = hasAiCore,
            onSelectModel = { model ->
                viewModel.selectModel(model)
                showModelSelector = false
            },
            onDownloadModel = { model ->
                viewModel.selectModelForDownload(model)
                viewModel.downloadModel(model)
                showModelSelector = false
            },
            onDismiss = { showModelSelector = false }
        )
    }

    if (showDeleteConfirm) {
        DeleteModelConfirmDialog(
            onConfirm = {
                showDeleteConfirm = false
                viewModel.deleteModel()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }

    // Download confirmation dialog - only show when not already downloading
    if (!isDownloading) {
        selectedModelForDownload?.let { model ->
            if (model != AiModel.RULE_BASED) {
                AlertDialog(
                    onDismissRequest = { viewModel.clearSelectedModel() },
                    title = { Text("Download ${model.displayName}?") },
                    text = {
                        Column {
                            Text("This will download approximately ${model.sizeMb} MB.")
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                            Text(
                                model.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                            Text(
                                "Models download from Hugging Face. Gemma models are gated: accept the licence on " +
                                    "huggingface.co and enter your access token below if the download is refused. " +
                                    "The download follows your Tor setting.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    },
                    confirmButton = {
                        Button(onClick = { viewModel.downloadModel(model) }) {
                            Text("Download")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.clearSelectedModel() }) {
                            Text("Cancel")
                        }
                    }
                )
            }
        }
    }

    // Import Model Dialog
    if (showImportDialog) {
        val importableModels = remember(availableModels) {
            availableModels.filter {
                it != AiModel.RULE_BASED && it != AiModel.GEMINI_NANO
            }
        }
        ImportModelDialog(
            availableModels = importableModels,
            onSelectModel = { model ->
                modelForImport = model
                showImportDialog = false
                filePickerLauncher.launch("*/*")
            },
            onDismiss = { showImportDialog = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportModelDialog(
    availableModels: List<AiModel>,
    onSelectModel: (AiModel) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Import Model")
                Text(
                    text = "Select which model you're importing",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                Text(
                    text = "Download a .task, .bin or .litertlm model file, then select the matching model here to import it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                availableModels.forEach { model ->
                    OutlinedCard(
                        onClick = { onSelectModel(model) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(FlockTheme.spacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = model.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${model.sizeMb} MB • ${model.quantization}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.FileOpen,
                                contentDescription = "Select file",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/** Privacy promise: analysis never leaves the device. */
@Composable
private fun PrivacyNoticeCard() {
    SettingsGroup {
        SettingsRow(
            title = "100% Local & Private",
            subtitle = "All AI analysis runs entirely on your device. Your detection data never leaves your phone - no cloud, no servers, no tracking.",
            icon = Icons.Default.Shield
        )
    }
}

@Composable
private fun AiEnableCard(
    enabled: Boolean,
    modelStatus: AiModelStatus,
    currentModel: AiModel,
    onEnabledChange: (Boolean) -> Unit
) {
    SettingsGroup {
        SwitchRow(
            title = "AI-Powered Analysis",
            subtitle = when {
                !enabled -> "Enable to get intelligent threat insights"
                modelStatus is AiModelStatus.Ready -> "Using ${currentModel.displayName}"
                modelStatus is AiModelStatus.Downloading -> "Downloading model..."
                modelStatus is AiModelStatus.Initializing -> "Initializing..."
                else -> "Ready"
            },
            icon = Icons.Default.Psychology,
            checked = enabled,
            onCheckedChange = onEnabledChange
        )
    }
}

@Composable
private fun CapabilitiesCard(
    settings: AiSettings,
    onAnalyzeDetectionsChange: (Boolean) -> Unit,
    onThreatAssessmentsChange: (Boolean) -> Unit,
    onIdentifyUnknownChange: (Boolean) -> Unit,
    onAutoAnalyzeLevelChange: (AutoAnalyzeLevel) -> Unit
) {
    SettingsGroup(title = "Analysis capabilities") {
        SwitchRow(
            title = "Detection Analysis",
            subtitle = "Explain detected devices and their surveillance capabilities",
            icon = Icons.Default.Analytics,
            checked = settings.analyzeDetections,
            onCheckedChange = onAnalyzeDetectionsChange
        )
        SettingsDivider()
        SwitchRow(
            title = "Threat Assessments",
            subtitle = "Generate contextual risk analysis for your environment",
            icon = Icons.Default.Security,
            checked = settings.generateThreatAssessments,
            onCheckedChange = onThreatAssessmentsChange
        )
        SettingsDivider()
        SwitchRow(
            title = "Device Identification",
            subtitle = "Help identify unknown surveillance devices",
            icon = Icons.Default.DeviceUnknown,
            checked = settings.identifyUnknownDevices,
            onCheckedChange = onIdentifyUnknownChange
        )
        SettingsDivider()
        AutoAnalyzeLevelRow(
            current = AutoAnalyzeLevel.fromId(settings.autoAnalyzeLevel),
            onChange = onAutoAnalyzeLevelChange
        )
    }
}

/** "Auto-analyze new detections": the least severe level whose detections are analysed at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutoAnalyzeLevelRow(
    current: AutoAnalyzeLevel,
    onChange: (AutoAnalyzeLevel) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(FlockTheme.spacing.lg)
    ) {
        Text(
            text = "Auto-analyze new detections",
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = "Start AI analysis as soon as a detection of this severity is stored. " +
                "The rest are analysed by the background run, most severe first.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))

        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it }
        ) {
            OutlinedTextField(
                value = current.displayName,
                onValueChange = { },
                readOnly = true,
                label = { Text("Severity") },
                leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor()
            )

            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                AutoAnalyzeLevel.entries.forEach { level ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    if (level == AutoAnalyzeLevel.DEFAULT) "${level.displayName} (default)" else level.displayName
                                )
                                Text(
                                    text = level.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        onClick = {
                            expanded = false
                            if (level != current) onChange(level)
                        }
                    )
                }
            }
        }

        if (current.mayDelaySeriousDetections) {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            Text(
                text = "Low and Info detections are frequent. Analysing each one at once uses more " +
                    "battery and can delay the analysis of serious detections.",
                style = MaterialTheme.typography.bodySmall,
                color = FlockTheme.colors.statusWarning,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun AdvancedFeaturesCard(
    settings: AiSettings,
    onContextualAnalysisChange: (Boolean) -> Unit,
    onBatchAnalysisChange: (Boolean) -> Unit,
    onTrackFeedbackChange: (Boolean) -> Unit,
    onFalsePositiveFilteringChange: (Boolean) -> Unit
) {
    SettingsGroup(title = "Advanced features") {
        SwitchRow(
            title = "False Positive Filtering",
            subtitle = "Auto-detect and flag likely false positives with AI explanation",
            icon = Icons.Default.VerifiedUser,
            checked = settings.enableFalsePositiveFiltering,
            onCheckedChange = onFalsePositiveFilteringChange
        )
        SettingsDivider()
        SwitchRow(
            title = "Contextual Analysis",
            subtitle = "Include location patterns, time correlation, and historical data",
            icon = Icons.Default.Timeline,
            checked = settings.enableContextualAnalysis,
            onCheckedChange = onContextualAnalysisChange
        )
        SettingsDivider()
        SwitchRow(
            title = "Batch Analysis",
            subtitle = "Enable surveillance density mapping and cluster detection",
            icon = Icons.Default.Map,
            checked = settings.enableBatchAnalysis,
            onCheckedChange = onBatchAnalysisChange
        )
        SettingsDivider()
        SwitchRow(
            title = "Feedback Learning",
            subtitle = "Track feedback to improve analysis accuracy over time",
            icon = Icons.Default.ThumbUp,
            checked = settings.trackAnalysisFeedback,
            onCheckedChange = onTrackFeedbackChange
        )
    }
}

@Composable
private fun PerformanceCard(
    settings: AiSettings,
    deviceCapabilities: DetectionAnalyzer.DeviceCapabilities?,
    onGpuChange: (Boolean) -> Unit,
    onNpuChange: (Boolean) -> Unit
) {
    SettingsGroup(title = "Performance") {
        SwitchRow(
            title = "GPU Acceleration",
            subtitle = "Use GPU for faster LLM inference",
            icon = Icons.Default.Speed,
            checked = settings.useGpuAcceleration,
            onCheckedChange = onGpuChange
        )
        // NPU acceleration is for Gemini Nano: only where the NPU exists
        if (deviceCapabilities?.hasNpu == true) {
            SettingsDivider()
            SwitchRow(
                title = "NPU Acceleration (Pixel 8+)",
                subtitle = if (deviceCapabilities?.hasAiCore == true) "Use Tensor NPU for Gemini Nano"
                else "Use the Tensor NPU where the engine supports it",
                icon = Icons.Default.Memory,
                checked = settings.useNpuAcceleration,
                onCheckedChange = onNpuChange
            )
        }
        deviceCapabilities?.let { caps ->
            SettingsDivider()
            SettingsRow(
                title = "Available RAM",
                subtitle = "${caps.availableRamMb} MB available for model inference",
                icon = Icons.Default.Storage
            )
        }
    }
}

@Composable
private fun TestAnalysisCard(
    isAnalyzing: Boolean,
    modelStatus: AiModelStatus,
    testResult: String?,
    onTest: () -> Unit,
    onCancel: () -> Unit,
    onClearResult: () -> Unit
) {
    SettingsGroup(title = "Test AI analysis") {
        SettingsRow(
            title = "Sample detection",
            subtitle = "Run a test analysis on a sample Flock Safety camera detection to see the AI in action.",
            icon = Icons.Default.Science
        )
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                bottom = FlockTheme.spacing.lg
            )
        ) {
            if (isAnalyzing) {
                // Show cancel button when analyzing
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(FlockTheme.sizes.iconSm),
                        strokeWidth = FlockTheme.spacing.xxs
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text("Cancel Analysis")
                }
            } else {
                Button(
                    onClick = onTest,
                    enabled = modelStatus is AiModelStatus.Ready,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text("Run Test Analysis")
                }
            }

            // Show test result
            AnimatedVisibility(visible = testResult != null) {
                Column(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = FlockTheme.shapes.sm,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Analysis Result",
                                    modifier = Modifier.headingSemantics(),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                IconButton(
                                    onClick = onClearResult,
                                    modifier = Modifier.size(FlockTheme.sizes.touchTarget)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Close result",
                                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                            MarkdownLiteText(text = testResult ?: "", comfortable = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoCard(availableModels: List<AiModel>) {
    SettingsGroup(title = "About on-device AI") {
        SettingsRow(
            title = "How it works",
            subtitle = "All analysis runs 100% on your device using local LLM inference. Choose from multiple models based on your needs:",
            icon = Icons.Default.Info
        )
        availableModels.take(4).forEach { model ->
            SettingsDivider()
            SettingsRow(
                title = if (model.sizeMb > 0) "${model.displayName} (~${model.sizeMb} MB)" else model.displayName,
                subtitle = model.description.take(80) + if (model.description.length > 80) "..." else ""
            )
        }
        if (availableModels.size > 4) {
            SettingsDivider()
            Text(
                text = "+ ${availableModels.size - 4} more models available",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(
                    horizontal = FlockTheme.spacing.lg,
                    vertical = FlockTheme.spacing.md
                )
            )
        }
    }
}
