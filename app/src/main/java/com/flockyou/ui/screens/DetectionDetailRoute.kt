package com.flockyou.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel as entryViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.flockyou.R
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModelStatus
import com.flockyou.data.model.Detection
import com.flockyou.locate.TrackerLocate
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.LocalOwnDeviceAction
import com.flockyou.ui.components.LocalPlaceBaseline
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.components.OwnDeviceAction
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.trackerLocate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Host of the full-screen detection detail. Resolves [detectionId] through
 * [MainViewModel.detectionDetailState] (per-id, so stacked details never share state), shows loading /
 * "no longer available", owns the note and delete dialogs, the share / export / navigate intents and the
 * snackbars, and wires every action through [MainViewModel] as the old detail sheet host did.
 *
 * The verdict buttons stay on the screen and show the new state; Delete returns with [onNavigateBack].
 */
@Composable
fun DetectionDetailRoute(
    detectionId: String,
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onOpenDetection: (String) -> Unit,
    onNavigate: (Route) -> Unit
) {
    // Nav-entry-scoped holder: the per-id state survives STOP -> START (app backgrounded, a related
    // detection opened on top) instead of restarting the cold flow and flashing the placeholder.
    val holder: DetectionDetailStateHolder = entryViewModel(
        key = "detection_detail:$detectionId",
        factory = DetectionDetailStateHolder.Factory
    )
    val flow = remember(holder, detectionId) {
        holder.stateFor(detectionId) { viewModel.detectionDetailState(detectionId) }
    }
    val state by flow.collectAsStateWithLifecycle()
    val detection = state.detection

    when {
        detection != null -> DetectionDetailFound(
            detection = detection,
            state = state,
            viewModel = viewModel,
            onNavigateBack = onNavigateBack,
            onOpenDetection = onOpenDetection,
            onNavigate = onNavigate
        )
        state.isLoading -> DetectionDetailPlaceholder(onBack = onNavigateBack) {
            LoadingState(message = "Loading detection...")
        }
        else -> DetectionDetailPlaceholder(onBack = onNavigateBack) {
            // Spoken when it appears (also when an open detection is deleted or expires)
            Box(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                EmptyStateView(
                    icon = Icons.Default.SearchOff,
                    title = DETECTION_GONE_TITLE,
                    message = DETECTION_GONE_MESSAGE,
                    actionLabel = "Back",
                    onAction = onNavigateBack
                )
            }
        }
    }
}

/** Title of the "no longer available" state. */
internal const val DETECTION_GONE_TITLE = "This detection is no longer available"

/** Message of the "no longer available" state. */
internal const val DETECTION_GONE_MESSAGE = "It may have been deleted or cleared by your retention settings."

/**
 * Keeps the detail state of one detection id alive for the lifetime of its navigation entry.
 *
 * The upstream flow is shared with [SharingStarted.WhileSubscribed] (5 s), so a short trip away does not
 * restart it at all. When it does restart (longer in the background), the last shown state is kept
 * through the restart's transient values: a Loading state never replaces a found detection, and the
 * enriched data / related list shown before are kept until the restarted queries deliver theirs.
 * A detection that is really gone (NotFound, isLoading = false) still replaces it.
 */
internal class DetectionDetailStateHolder : ViewModel() {
    private var boundId: String? = null
    private var shared: StateFlow<DetectionDetailUiState>? = null

    @Volatile
    private var lastShown: DetectionDetailUiState? = null

    fun stateFor(id: String, source: () -> Flow<DetectionDetailUiState>): StateFlow<DetectionDetailUiState> {
        val current = shared
        if (current != null && boundId == id) return current
        lastShown = null
        val flow = source()
            .map { next -> keepShown(lastShown, next).also { if (it.detection != null) lastShown = it } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetectionDetailUiState())
        boundId = id
        shared = flow
        return flow
    }

    companion object {
        val Factory = viewModelFactory { initializer { DetectionDetailStateHolder() } }

        /** [next], unless it is a transient value of a restarted flow after [prev] showed a detection. */
        internal fun keepShown(prev: DetectionDetailUiState?, next: DetectionDetailUiState): DetectionDetailUiState {
            val shown = prev?.detection ?: return next
            val nextDetection = next.detection
            if (nextDetection == null) return if (next.isLoading) prev else next
            if (nextDetection.id != shown.id) return next
            return next.copy(
                enrichedData = next.enrichedData ?: prev.enrichedData,
                related = next.related.ifEmpty { prev.related }
            )
        }
    }
}

@Composable
private fun DetectionDetailFound(
    detection: Detection,
    state: DetectionDetailUiState,
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onOpenDetection: (String) -> Unit,
    onNavigate: (Route) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = rememberAppSnackbarHostState()
    // Draw a host here only when the app scaffold does not already draw the shared one
    val localSnackbarHost: SnackbarHostState? =
        if (LocalAppSnackbarHostState.current == null) snackbarHostState else null
    val showMessage: (String) -> Unit = { message -> scope.launch { snackbarHostState.showSnackbar(message) } }

    val ouiVendor = rememberDetailOuiVendor(detection)
    val aiResult = rememberDetailAiResult(detection.id, viewModel)
    val aiModelStatus = if (LocalAdvancedMode.current) rememberDetailAiModelStatus(viewModel) else null

    var showNoteDialog by rememberSaveable(detection.id) { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable(detection.id) { mutableStateOf(false) }

    val ownDeviceAction = if (state.canMarkOwnDevice) {
        OwnDeviceAction(state.isOwnDevice) {
            if (state.isOwnDevice) {
                viewModel.unmarkOwnDevice(detection)
                showMessage("No longer marked as yours")
            } else {
                viewModel.markAsOwnDevice(detection)
                showMessage("Marked as your device")
            }
        }
    } else null

    val locateTarget = remember(detection) { TrackerLocate.targetFor(detection) }
    val hasPosition = detection.latitude != null && detection.longitude != null

    val actions = DetectionDetailActions(
        onBack = onNavigateBack,
        onShare = { shareDetectionText(context, detection) },
        onExport = { exportDetectionJson(context, detection) },
        onEditNote = { showNoteDialog = true },
        onDelete = { showDeleteDialog = true },
        onMarkSafe = {
            viewModel.markAsFalsePositive(detection)
            showMessage("Marked as fine")
        },
        onMarkThreat = {
            viewModel.markAsConfirmedThreat(detection)
            showMessage("Marked as concerning")
        },
        onOpenRelated = { related -> onOpenDetection(related.id) },
        onNavigate = if (hasPosition) ({ openInMaps(context, detection) }) else null,
        onToggleOwnDevice = ownDeviceAction?.onToggle,
        onLocate = locateTarget?.let { target -> { onNavigate(Route.trackerLocate(target)) } },
        onLearnDevice = if (canLearnDevice(detection, state.isOwnDevice)) {
            { scope.launch { snackbarHostState.showSnackbar(viewModel.learnDevice(context, detection).message) } }
        } else null,
        onAnalyze = if (state.aiAvailable) ({ aiResult.request(detection) }) else null,
        onOpenDroneMap = if (com.flockyou.config.OemFeatureFlags.MAP_ENABLED &&
            com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(detection.detectionMethod)
        ) ({ onNavigate(Route.Map) }) else null,
        onOpenNetworkSettings = { openNetworkSettings(context) },
        explanation = if (com.flockyou.config.OemFeatureFlags.AI_ENABLED) {
            { DetectionExplanationSection(detection, state.enrichedData) }
        } else null,
        onPrioritize = {
            showMessage(prioritizeResultMessage(viewModel.prioritizeEnrichment(detection)))
        }
    )

    if (showNoteDialog) {
        DetectionNoteDialog(
            detectionId = detection.id,
            initialNote = detection.userNote,
            onSave = { note ->
                viewModel.updateUserNote(detection, note)
                showNoteDialog = false
                showMessage(if (note == null) "Note removed" else "Note saved")
            },
            onDismiss = { showNoteDialog = false }
        )
    }
    if (showDeleteDialog) {
        ConfirmDialog(
            title = "Delete detection?",
            message = "This removes the detection and its notes from your history. This cannot be undone.",
            confirmLabel = "Delete",
            onConfirm = {
                showDeleteDialog = false
                viewModel.deleteDetection(detection)
                onNavigateBack()
            },
            onDismiss = { showDeleteDialog = false },
            destructive = true,
            icon = Icons.Default.Delete
        )
    }

    CompositionLocalProvider(
        LocalOwnDeviceAction provides ownDeviceAction,
        LocalPlaceBaseline provides state.placeTag
    ) {
        DetectionDetailScreen(
            detection = detection,
            state = state,
            actions = actions,
            aiResult = aiResult.result,
            aiModelStatus = aiModelStatus,
            ouiVendor = ouiVendor,
            privilegeMode = viewModel.privilegeMode,
            snackbarHostState = localSnackbarHost
        )
    }

    // AI result dialog (same as the main scaffold); the inline result stays after it is dismissed
    if (aiResult.requested) AiAnalysisResultHost(viewModel)
}

/** Note editor prefilled with the current note; a blank note clears it. */
@Composable
private fun DetectionNoteDialog(
    detectionId: String,
    initialNote: String?,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    var text by rememberSaveable(detectionId) { mutableStateOf(initialNote.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.NoteAdd, contentDescription = null) },
        title = { Text(if (initialNote.isNullOrBlank()) "Add note" else "Edit note") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Note") },
                placeholder = { Text("Add your notes about this detection...") },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = com.flockyou.ui.theme.FlockTheme.sizes.touchTarget * 2),
                maxLines = 6
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim().takeIf { it.isNotEmpty() }) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * The vendor of [detection]'s MAC prefix from the bundled OUI database: one [OuiLookupViewModel] for the
 * screen, looked up once per MAC. Null with no hardware MAC, while loading, or for an unknown prefix.
 */
@Composable
private fun rememberDetailOuiVendor(detection: Detection): String? {
    val ouiViewModel: OuiLookupViewModel = hiltViewModel()
    val mac = remember(detection) {
        detectionIdentityFields(detection).firstOrNull { it.label == "MAC address" }?.value
    }
    val results by ouiViewModel.lookupResults.collectAsStateWithLifecycle()
    LaunchedEffect(mac) { if (mac != null) ouiViewModel.lookupManufacturer(mac) }
    return remember(mac, results) { mac?.let { ouiViewModel.getCachedManufacturer(it) } }
}

/**
 * AI analysis requested from this screen. [MainViewModel.aiAnalysisState] holds one result without a
 * detection id, so a result is attributed to this detection only when this screen asked for it, no
 * analysis is running any more, and the result is a different object from the one present at the request
 * (a stale result from another screen is never shown). The captured result stays after the dialog clears it.
 */
private class DetailAiResultState(private val viewModel: MainViewModel) {
    var requested by mutableStateOf(false)
    var result by mutableStateOf<AiAnalysisResult?>(null)
    /** The view model's result when the request was made; set from [latest]. */
    var baseline: AiAnalysisResult? = null
    /** The view model's result as last observed in composition. */
    var latest: AiAnalysisResult? = null

    fun request(detection: Detection) {
        requested = true
        baseline = latest
        result = null
        viewModel.analyzeDetection(detection)
    }
}

@Composable
private fun rememberDetailAiResult(detectionId: String, viewModel: MainViewModel): DetailAiResultState {
    val holder = remember(detectionId, viewModel) { DetailAiResultState(viewModel) }
    val ai by viewModel.aiAnalysisState.collectAsStateWithLifecycle()
    SideEffect { holder.latest = ai.analysisResult }
    LaunchedEffect(holder.requested, ai.analyzingDetectionId, ai.analysisResult) {
        val current = ai.analysisResult
        if (holder.requested && ai.analyzingDetectionId == null && current != null && current !== holder.baseline) {
            holder.result = current
        }
    }
    return holder
}

/**
 * The on-device AI model status ([com.flockyou.ai.DetectionAnalyzer.modelStatus]) for the advanced-mode
 * "AI model status" row. Called only in advanced mode, so simple mode does not collect the flow.
 */
@Composable
private fun rememberDetailAiModelStatus(viewModel: MainViewModel): AiModelStatus {
    val status by viewModel.detectionAnalyzer.modelStatus.collectAsStateWithLifecycle()
    return status
}

// ==================== Intents ====================

private fun shareDetectionText(context: Context, detection: Detection) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(
            Intent.EXTRA_SUBJECT,
            "${context.getString(R.string.share_detection_subject)}: ${detection.deviceType.displayName}"
        )
        putExtra(Intent.EXTRA_TEXT, buildDetectionShareText(detection, context))
    }
    startChooser(context, shareIntent, "Share Detection")
}

private fun exportDetectionJson(context: Context, detection: Detection) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.share_detection_export_subject))
        putExtra(Intent.EXTRA_TEXT, buildDetectionExportJson(detection))
    }
    startChooser(context, shareIntent, "Export Detection")
}

private fun startChooser(context: Context, intent: Intent, title: String) {
    try {
        context.startActivity(Intent.createChooser(intent, title))
    } catch (_: ActivityNotFoundException) {
        // No app can receive it; nothing to do
    }
}

/** Mobile network settings, or the general wireless page on phones that do not have that screen. */
private fun openNetworkSettings(context: Context) {
    for (action in listOf(Settings.ACTION_NETWORK_OPERATOR_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS)) {
        try {
            context.startActivity(Intent(action))
            return
        } catch (_: ActivityNotFoundException) {
            // Try the next page
        } catch (_: SecurityException) {
            // Some phones do not let apps open this page
        }
    }
}

private fun openInMaps(context: Context, detection: Detection) {
    val lat = detection.latitude ?: return
    val lon = detection.longitude ?: return
    val label = Uri.encode(detection.deviceType.displayName)
    val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($label)"))
    if (mapIntent.resolveActivity(context.packageManager) != null) {
        context.startActivity(mapIntent)
    }
}
