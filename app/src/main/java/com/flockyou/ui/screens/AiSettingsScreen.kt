package com.flockyou.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.ApiStability
import com.flockyou.data.LlmEnginePreference
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ui.components.SectionHeader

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
            TopAppBar(
                title = { Text("AI Analysis") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Privacy Notice
            item {
                PrivacyNoticeCard()
            }

            // Main Enable Toggle
            item {
                AiEnableCard(
                    enabled = settings.enabled,
                    modelStatus = modelStatus,
                    currentModel = AiModel.fromId(settings.selectedModel),
                    onEnabledChange = { viewModel.setEnabled(it) }
                )
            }

            // Model Selection
            item {
                ModelSelectionCard(
                    settings = settings,
                    modelStatus = modelStatus,
                    downloadProgress = downloadProgress,
                    availableModels = availableModels,
                    deviceCapabilities = deviceCapabilities,
                    downloadError = downloadError,
                    downloadedModels = downloadedModels,
                    activeEngineName = activeEngine,
                    engineNote = engineNote,
                    geminiNanoUnavailable = geminiNanoStatus is com.flockyou.ai.GeminiNanoStatus.NotSupported,
                    isRetryingEngine = isRetryingEngine,
                    onRetryEngine = { viewModel.retryAiEngine() },
                    onSelectModel = {
                        // The list of downloaded models may have changed since the screen opened
                        viewModel.refreshDownloadedModels()
                        showModelSelector = true
                    },
                    onDownload = { viewModel.downloadModel(AiModel.fromId(settings.selectedModel)) },
                    onDelete = { viewModel.deleteModel() },
                    onInitialize = { viewModel.initializeModel() },
                    onImport = { showImportDialog = true },
                    onClearError = { viewModel.clearDownloadError() },
                    onCancelDownload = { viewModel.cancelDownload() }
                )
            }

            // Analysis Capabilities
            if (settings.enabled) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    SectionHeader(title = "Analysis Capabilities")
                }

                item {
                    CapabilitiesCard(
                        settings = settings,
                        onAnalyzeDetectionsChange = { viewModel.setAnalyzeDetections(it) },
                        onThreatAssessmentsChange = { viewModel.setGenerateThreatAssessments(it) },
                        onIdentifyUnknownChange = { viewModel.setIdentifyUnknownDevices(it) },
                        onAutoAnalyzeChange = { viewModel.setAutoAnalyzeNewDetections(it) }
                    )
                }

                // Advanced Features
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    SectionHeader(title = "Advanced Features")
                }

                item {
                    AdvancedFeaturesCard(
                        settings = settings,
                        onContextualAnalysisChange = { viewModel.setContextualAnalysis(it) },
                        onBatchAnalysisChange = { viewModel.setBatchAnalysis(it) },
                        onTrackFeedbackChange = { viewModel.setTrackFeedback(it) },
                        onFalsePositiveFilteringChange = { viewModel.setFalsePositiveFiltering(it) }
                    )
                }

                // Performance Settings
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    SectionHeader(title = "Performance")
                }

                item {
                    PerformanceCard(
                        settings = settings,
                        deviceCapabilities = deviceCapabilities,
                        onGpuChange = { viewModel.setUseGpuAcceleration(it) },
                        onNpuChange = { viewModel.setUseNpuAcceleration(it) }
                    )
                }

                // LLM Engine Selection
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    SectionHeader(title = "LLM Engine")
                }

                item {
                    LlmEngineSelectionCard(
                        currentEngine = settings.preferredEngine,
                        deviceCapabilities = deviceCapabilities,
                        onEngineChange = { viewModel.setPreferredEngine(it) },
                        onResetMediaPipe = { viewModel.resetMediaPipeHealth() }
                    )
                }

                // Hugging Face Token for authenticated downloads
                item {
                    HuggingFaceTokenCard(
                        token = settings.huggingFaceToken,
                        onTokenChange = { viewModel.setHuggingFaceToken(it) }
                    )
                }

                // Test Analysis
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    SectionHeader(title = "Test")
                }

                item {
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

            // Info Card
            item {
                Spacer(modifier = Modifier.height(8.dp))
                InfoCard(availableModels = availableModels)
            }

            item {
                Spacer(modifier = Modifier.height(32.dp))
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

    // Download confirmation dialog - only show when not already downloading
    val isDownloading by viewModel.isDownloading.collectAsStateWithLifecycle()
    if (!isDownloading) {
        selectedModelForDownload?.let { model ->
            if (model != AiModel.RULE_BASED) {
                AlertDialog(
                    onDismissRequest = { viewModel.clearSelectedModel() },
                    title = { Text("Download ${model.displayName}?") },
                    text = {
                        Column {
                            Text("This will download approximately ${model.sizeMb} MB.")
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                model.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(8.dp))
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Download a .task or .bin model file, then select it here to import.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                availableModels.forEach { model ->
                    OutlinedCard(
                        onClick = { onSelectModel(model) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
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

@Composable
private fun PrivacyNoticeCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = "Privacy protection",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = "100% Local & Private",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "All AI analysis runs entirely on your device. Your detection data never leaves your phone - no cloud, no servers, no tracking.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AiEnableCard(
    enabled: Boolean,
    modelStatus: AiModelStatus,
    currentModel: AiModel,
    onEnabledChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (enabled)
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            else
                MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Psychology,
                contentDescription = "AI Analysis",
                modifier = Modifier.size(40.dp),
                tint = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "AI-Powered Analysis",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = when {
                        !enabled -> "Enable to get intelligent threat insights"
                        modelStatus is AiModelStatus.Ready -> "Using ${currentModel.displayName}"
                        modelStatus is AiModelStatus.Downloading -> "Downloading model..."
                        modelStatus is AiModelStatus.Initializing -> "Initializing..."
                        else -> "Ready"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange
            )
        }
    }
}

@Composable
private fun CapabilitiesCard(
    settings: AiSettings,
    onAnalyzeDetectionsChange: (Boolean) -> Unit,
    onThreatAssessmentsChange: (Boolean) -> Unit,
    onIdentifyUnknownChange: (Boolean) -> Unit,
    onAutoAnalyzeChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            CapabilityToggle(
                icon = Icons.Default.Analytics,
                title = "Detection Analysis",
                description = "Explain detected devices and their surveillance capabilities",
                checked = settings.analyzeDetections,
                onCheckedChange = onAnalyzeDetectionsChange
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            CapabilityToggle(
                icon = Icons.Default.Security,
                title = "Threat Assessments",
                description = "Generate contextual risk analysis for your environment",
                checked = settings.generateThreatAssessments,
                onCheckedChange = onThreatAssessmentsChange
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            CapabilityToggle(
                icon = Icons.Default.DeviceUnknown,
                title = "Device Identification",
                description = "Help identify unknown surveillance devices",
                checked = settings.identifyUnknownDevices,
                onCheckedChange = onIdentifyUnknownChange
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            CapabilityToggle(
                icon = Icons.Default.AutoAwesome,
                title = "Auto-Analyze New Detections",
                description = "Automatically analyze when new devices are found",
                checked = settings.autoAnalyzeNewDetections,
                onCheckedChange = onAutoAnalyzeChange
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            CapabilityToggle(
                icon = Icons.Default.VerifiedUser,
                title = "False Positive Filtering",
                description = "Auto-detect and flag likely false positives with AI explanation",
                checked = settings.enableFalsePositiveFiltering,
                onCheckedChange = onFalsePositiveFilteringChange
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            CapabilityToggle(
                icon = Icons.Default.Timeline,
                title = "Contextual Analysis",
                description = "Include location patterns, time correlation, and historical data",
                checked = settings.enableContextualAnalysis,
                onCheckedChange = onContextualAnalysisChange
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            CapabilityToggle(
                icon = Icons.Default.Map,
                title = "Batch Analysis",
                description = "Enable surveillance density mapping and cluster detection",
                checked = settings.enableBatchAnalysis,
                onCheckedChange = onBatchAnalysisChange
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            CapabilityToggle(
                icon = Icons.Default.ThumbUp,
                title = "Feedback Learning",
                description = "Track feedback to improve analysis accuracy over time",
                checked = settings.trackAnalysisFeedback,
                onCheckedChange = onTrackFeedbackChange
            )
        }
    }
}

@Composable
private fun CapabilityToggle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (checked) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            // GPU Acceleration
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Speed,
                    contentDescription = "GPU Acceleration",
                    tint = if (settings.useGpuAcceleration) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GPU Acceleration",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Use GPU for faster LLM inference",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.useGpuAcceleration,
                    onCheckedChange = onGpuChange
                )
            }

            // NPU Acceleration (only show if device supports it)
            if (deviceCapabilities?.hasNpu == true) {
                Divider(modifier = Modifier.padding(vertical = 8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = "NPU Acceleration",
                        tint = if (settings.useNpuAcceleration) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "NPU Acceleration",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            SuggestionChip(
                                onClick = { },
                                label = { Text("Pixel 8+", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                        Text(
                            text = "Use Tensor NPU for Gemini Nano",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.useNpuAcceleration,
                        onCheckedChange = onNpuChange
                    )
                }
            }

            // RAM info
            deviceCapabilities?.let { caps ->
                Divider(modifier = Modifier.padding(vertical = 8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Storage,
                        contentDescription = "Available RAM",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Available RAM",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "${caps.availableRamMb} MB available for model inference",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Test AI Analysis",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Run a test analysis on a sample Flock Safety camera detection to see the AI in action.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (isAnalyzing) {
                // Show cancel button when analyzing
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Cancel Analysis")
                }
            } else {
                Button(
                    onClick = onTest,
                    enabled = modelStatus is AiModelStatus.Ready,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Run test analysis")
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Run Test Analysis")
                }
            }

            // Show test result
            AnimatedVisibility(visible = testResult != null) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Analysis Result",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                IconButton(
                                    onClick = onClearResult,
                                    modifier = Modifier.size(com.flockyou.ui.theme.FlockTheme.sizes.touchTarget)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Close",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = testResult ?: "",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoCard(availableModels: List<AiModel>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "About On-Device AI",
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "About On-Device AI",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "All analysis runs 100% on your device using local LLM inference. Choose from multiple models based on your needs:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            availableModels.take(4).forEach { model ->
                Row(
                    modifier = Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = if (model.sizeMb > 0) "${model.displayName} (~${model.sizeMb} MB)" else model.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = model.description.take(80) + if (model.description.length > 80) "..." else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (availableModels.size > 4) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "+ ${availableModels.size - 4} more models available",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
