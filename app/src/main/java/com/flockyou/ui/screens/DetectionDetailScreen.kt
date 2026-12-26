@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.PersonOff
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModelStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.storedAnalysisText
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.DetectionTimeline
import com.flockyou.ui.components.EnrichedDataSection
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RelatedDetectionsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.TimelineEvent
import com.flockyou.ui.components.seenSummary
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Callbacks of [DetectionDetailScreen]. A null action is not offered (no menu entry / button).
 *
 * - [onEditNote] / [onDelete] open the note editor / delete confirmation owned by the route.
 * - [onToggleOwnDevice] is null when the detection cannot be tied to a device; [isOwnDevice] picks the label.
 */
@Immutable
internal class DetectionDetailActions(
    val onBack: () -> Unit,
    val onShare: () -> Unit,
    val onExport: () -> Unit,
    val onEditNote: () -> Unit,
    val onDelete: () -> Unit,
    val onMarkSafe: () -> Unit,
    val onMarkThreat: () -> Unit,
    val onOpenRelated: (Detection) -> Unit,
    val onNavigate: (() -> Unit)? = null,
    val onToggleOwnDevice: (() -> Unit)? = null,
    val onLocate: (() -> Unit)? = null,
    /** "Learn this device"; null when the row has no device to recognise. */
    val onLearnDevice: (() -> Unit)? = null,
    val onAnalyze: (() -> Unit)? = null,
    val onPrioritize: (() -> Unit)? = null,
    /** Opens the map's live drone layer; non-null only for Remote ID drones when the map is built in. */
    val onOpenDroneMap: (() -> Unit)? = null,
    /** Opens the phone's mobile network settings; offered for cell detections. */
    val onOpenNetworkSettings: (() -> Unit)? = null,
    /** "Explain this" section, drawn by the route (it has a view model); null when AI is compiled out. */
    val explanation: (@Composable () -> Unit)? = null
)

/**
 * Full-screen detection detail (design: docs/ui-rework/designs/Detail.dc.html). Stateless: the route
 * ([DetectionDetailRoute]) resolves the state and owns dialogs, intents and snackbars.
 *
 * Order: what it is (hero, key facts), "What to do", "Why we think so", where, "What your phone picked up", AI
 * analysis, Remote ID / UWB / reliability; in advanced mode also "Why it was flagged" (score factors), "Evidence"
 * and the rule-based insight. Then the "Location, timeline and raw data" expander (collapsed in simple mode, expanded in
 * advanced), then "Technical details" (raw columns + hex + every Detection field, heuristics and score
 * breakdown, enriched data with every key). Every section of the old detail sheet is present.
 *
 * @param detection the shown detection (the route only calls this once it is found).
 * @param aiResult the AI analysis result requested from this screen, if any.
 * @param aiModelStatus the on-device AI model status (`DetectionAnalyzer.modelStatus`, collected by the
 *   route); shown in the analysis section's advanced Technical details. Null reads "not reported".
 * @param snackbarHostState a host to draw here; null when the app scaffold already draws the shared one.
 */
@Composable
internal fun DetectionDetailScreen(
    detection: Detection,
    state: DetectionDetailUiState,
    actions: DetectionDetailActions,
    modifier: Modifier = Modifier,
    aiResult: AiAnalysisResult? = null,
    aiModelStatus: AiModelStatus? = null,
    ouiVendor: String? = null,
    privilegeMode: PrivilegeMode? = null,
    snackbarHostState: SnackbarHostState? = null
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            FlockTopBar(
                title = if (LocalAdvancedMode.current) "${detection.protocol.displayName} detection" else "Detection",
                onBack = actions.onBack,
                hue = detection.protocol.toColor(),
                actions = {
                    IconButton(onClick = actions.onShare) {
                        Icon(Icons.Default.Share, contentDescription = "Share")
                    }
                    DetectionDetailMoreMenu(detection, state, actions)
                }
            )
        },
        bottomBar = {
            DetectionDetailBottomBar(
                confirmedThreat = detection.confirmedThreat,
                fpCategory = detection.fpCategory,
                onMarkSafe = actions.onMarkSafe,
                onMarkThreat = actions.onMarkThreat
            )
        },
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } }
    ) { innerPadding ->
        DetectionDetailBody(
            detection = detection,
            state = state,
            actions = actions,
            aiResult = aiResult,
            aiModelStatus = aiModelStatus,
            ouiVendor = ouiVendor,
            privilegeMode = privilegeMode,
            contentPadding = innerPadding
        )
    }
}

/** The "More options" overflow menu of the top bar. Every entry is a labelled menu item (its text). */
@Composable
private fun DetectionDetailMoreMenu(
    detection: Detection,
    state: DetectionDetailUiState,
    actions: DetectionDetailActions
) {
    val advanced = LocalAdvancedMode.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.semantics { stateDescription = if (open) "Menu open" else "Menu closed" }
        ) {
            Icon(Icons.Default.MoreVert, contentDescription = MORE_OPTIONS_LABEL)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val pick: (() -> Unit) -> Unit = { action ->
                open = false
                action()
            }
            MenuEntry(
                if (detection.userNote.isNullOrBlank()) "Add note" else "Edit note",
                Icons.Default.NoteAdd
            ) { pick(actions.onEditNote) }
            actions.onNavigate?.let { nav -> MenuEntry("Navigate", Icons.Default.Directions) { pick(nav) } }
            MenuEntry("Export JSON", Icons.Default.FileDownload) { pick(actions.onExport) }
            actions.onToggleOwnDevice?.let { toggle ->
                if (state.isOwnDevice) {
                    MenuEntry("Not mine", Icons.Default.PersonOff) { pick(toggle) }
                } else {
                    MenuEntry("This is mine", Icons.Default.PhoneAndroid) { pick(toggle) }
                }
            }
            actions.onLearnDevice?.let { learn ->
                MenuEntry("Learn this device", Icons.Default.BookmarkAdd) { pick(learn) }
            }
            actions.onLocate?.let { locate -> MenuEntry("Locate tracker", Icons.Default.MyLocation) { pick(locate) } }
            if (advanced) {
                actions.onAnalyze?.let { analyze ->
                    MenuEntry(
                        if (state.isAnalyzing) "Analyzing..." else "Analyze with AI",
                        Icons.Default.AutoAwesome,
                        enabled = !state.isAnalyzing
                    ) { pick(analyze) }
                }
                actions.onPrioritize?.let { prioritize ->
                    MenuEntry(
                        if (state.isEnrichmentQueued) "Enrichment queued" else "Prioritize enrichment",
                        Icons.Default.PriorityHigh,
                        enabled = !state.isEnrichmentQueued
                    ) { pick(prioritize) }
                }
            }
            HorizontalDivider()
            MenuEntry("Delete", Icons.Default.Delete, destructive = true) { pick(actions.onDelete) }
        }
    }
}

@Composable
private fun MenuEntry(
    label: String,
    icon: ImageVector,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        text = { Text(label, color = color) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = color) },
        enabled = enabled,
        onClick = onClick
    )
}

/** Spoken label of the top bar overflow button. */
internal const val MORE_OPTIONS_LABEL = "More options"

/** Precomputed, composition-free inputs of the body (Gson parse, pattern lookups, date formatting). */
@Immutable
private class DetailBodyModel(
    val plain: PlainExplanation,
    val flagReasons: List<FlagReason>,
    val recommendations: List<String>,
    val evidence: List<com.flockyou.ui.components.DetectionField>,
    val remoteId: RemoteIdSnapshot?,
    /** Any Remote ID row (plain broadcast or a flight-pattern method); see DroneFlightPattern.isRemoteIdMethod. */
    val isRemoteIdDrone: Boolean,
    val hasUwb: Boolean,
    /** A surveillance-aircraft row (adsb/detect/): gets the Aircraft section. */
    val isAircraft: Boolean,
    val reliabilityNote: String?,
    val description: String,
    val capabilities: List<String>,
    val privacyConcerns: List<String>,
    val timelineEvents: List<TimelineEvent>,
    /** What is missing from the timeline (history gone, thinned, positions withheld); null when nothing. */
    val sightingNote: String?,
    /** Located sightings in time order; empty when there is no track to draw. */
    val track: List<TrackPoint>,
    val seenSummary: String
)

private fun buildDetailBodyModel(
    detection: Detection,
    state: DetectionDetailUiState,
    privilegeMode: PrivilegeMode?,
    ouiVendor: String?
): DetailBodyModel {
    val info = DetectionPatterns.getDeviceTypeInfo(detection.deviceType)
    return DetailBodyModel(
        plain = buildPlainExplanation(detection, state.enrichedData, ouiVendor, System.currentTimeMillis()),
        flagReasons = detectionFlagReasons(detection, state.enrichedData),
        recommendations = detectionRecommendations(detection),
        evidence = detectionEvidenceFacts(detection, state.enrichedData),
        remoteId = RemoteIdSnapshot.fromRawData(detection.rawData),
        isRemoteIdDrone = com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(detection.detectionMethod),
        hasUwb = com.flockyou.detection.uwb.UwbCapability.trackerUwb(detection.deviceType) != null,
        isAircraft = com.flockyou.adsb.detect.AircraftDetectionText.isAircraft(detection),
        reliabilityNote = detectionReliabilityNote(detection, privilegeMode),
        description = if (com.flockyou.adsb.detect.AircraftDetectionText.isAircraft(detection)) {
            com.flockyou.adsb.detect.AircraftDetectionText.summary(
                detection, com.flockyou.adsb.detect.AircraftSnapshot.fromRawData(detection.rawData)
            ) + "\n\n" + info.fullDescription
        } else info.fullDescription,
        capabilities = info.capabilities,
        privacyConcerns = info.privacyConcerns,
        timelineEvents = sightingTimelineEvents(detection, state.sightings),
        sightingNote = sightingHistoryNote(detection, state.sightings, state.sightingsLoaded),
        track = sightingTrack(state.sightings),
        seenSummary = seenSummary(detection, System.currentTimeMillis())
    )
}

/** First / last sighting events of [detection] for [DetectionTimeline] (one event when seen once). */
internal fun detectionTimelineEvents(detection: Detection): List<TimelineEvent> =
    if (detection.seenCount > 1) {
        listOf(
            TimelineEvent(timestamp = detection.timestamp, signalStrength = detection.rssi, isActive = false),
            TimelineEvent(
                timestamp = detection.lastSeenTimestamp,
                signalStrength = detection.rssi,
                isActive = detection.isActive
            )
        )
    } else {
        listOf(TimelineEvent(timestamp = detection.timestamp, signalStrength = detection.rssi, isActive = detection.isActive))
    }

@Composable
private fun DetectionDetailBody(
    detection: Detection,
    state: DetectionDetailUiState,
    actions: DetectionDetailActions,
    aiResult: AiAnalysisResult?,
    aiModelStatus: AiModelStatus?,
    ouiVendor: String?,
    privilegeMode: PrivilegeMode?,
    contentPadding: PaddingValues
) {
    val advanced = LocalAdvancedMode.current
    val model = remember(detection, state.enrichedData, state.sightings, state.sightingsLoaded, privilegeMode, ouiVendor) {
        buildDetailBodyModel(detection, state, privilegeMode, ouiVendor)
    }
    val tagIdentities by com.flockyou.locate.TagIdentityMemory.identities.collectAsState()
    val tagModel = remember(detection, tagIdentities) { tagFactsModel(detection, tagIdentities, ::nearbyDateTime) }
    val hPad = FlockTheme.spacing.lg

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + FlockTheme.spacing.md,
            bottom = contentPadding.calculateBottomPadding() + FlockTheme.spacing.lg,
            start = hPad,
            end = hPad
        )
    ) {
        detailItem("header") {
            DetectionDetailHeader(detection = detection, enrichedData = state.enrichedData, plain = model.plain)
        }
        detailItem("stats") { PlainStatsSection(model.plain.stats) }
        detailItem("what") { PlainStepsSection(model.plain.steps, stepActions(detection, state, actions)) }
        detailItem("plain_why") { PlainWhySection(model.plain, detection.threatLevel) }
        actions.explanation?.let { explanation -> detailItem("explain") { explanation() } }
        // What a tracker tag's own broadcast says (owner near, battery, ...): TagFactsSection.kt
        tagModel?.let { tag -> detailItem("tag") { TagFactsSection(tag) } }
        // Following detections: the places and times are the evidence, so they show the track
        if (showsFollowingTrack(detection)) {
            detailItem("following_track") {
                DetectionFollowingTrackSection(
                    detection = detection,
                    track = model.track,
                    timelineEvents = model.timelineEvents,
                    sightingNote = model.sightingNote
                )
            }
        } else if (detection.latitude != null && detection.longitude != null &&
            com.flockyou.config.OemFeatureFlags.MAP_ENABLED
        ) {
            detailItem("where") { DetectionWhereSection(detection) }
        }
        detailItem("picked_up") { PlainPickedUpSection(model.plain.pickedUp) }

        // The detector's own wording, score factors and protocol values
        if (advanced && model.flagReasons.isNotEmpty()) {
            detailItem("why") {
                DetectionFlagReasonsSection(reasons = model.flagReasons, threatLevel = detection.threatLevel)
            }
        }
        if (advanced && model.evidence.isNotEmpty()) {
            detailItem("evidence") { DetectionEvidenceSection(model.evidence) }
        }

        // Analysis: simple shows it once analysed; advanced always (state, actions, every AI field)
        // An unchecked row (fpScore null) can still carry an LLM description (analysisText)
        if (detection.fpScore != null || detection.storedAnalysisText() != null || aiResult != null || advanced) {
            detailItem("analysis") {
                DetectionAnalysisSection(
                    detection = detection,
                    isAnalyzing = state.isAnalyzing,
                    isEnrichmentQueued = state.isEnrichmentQueued,
                    onAnalyze = actions.onAnalyze,
                    onPrioritize = actions.onPrioritize,
                    aiResult = aiResult,
                    aiModelStatus = aiModelStatus
                )
            }
        }
        if (advanced) detailItem("insight") { DetectionInsightSection(detection) }

        model.remoteId?.let { remoteId ->
            // Flight track and pattern (approach / circling / following) with the way to the live map
            if (model.isRemoteIdDrone || remoteId.track != null || remoteId.flightStatus != null) {
                detailItem("drone_track") {
                    com.flockyou.ui.components.DroneTrackEntry(detection = detection, onOpenMap = actions.onOpenDroneMap)
                }
            }
            detailItem("remote_id") { DetectionRemoteIdSection(remoteId) }
        }
        if (model.isAircraft) detailItem("aircraft") { DetectionAircraftSection(detection) }
        // Hardware background, not something to act on: simple mode has it in the expander below
        if (advanced && model.hasUwb) detailItem("uwb") { DetectionUwbNote(detection.deviceType) }
        if (model.reliabilityNote != null) detailItem("reliability") { DetectionReliabilityNote(model.reliabilityNote) }
        // active-confirm wiring: WiFi presence check. Draws nothing unless this is a WiFi
        // detection and the scanning service reports the active-probe gate could open.
        if (detection.protocol == com.flockyou.data.model.DetectionProtocol.WIFI &&
            com.flockyou.config.OemFeatureFlags.WIFI_MONITOR_ENABLED
        ) {
            detailItem("active_confirm") { com.flockyou.ui.components.ActiveConfirmSection(detection = detection) }
        }

        detailItem("more") { LocationTimelineRawSection(detection, state, actions, model, ouiVendor, advanced) }

        detailItem("technical") {
            TechnicalDetailsSection(
                title = "Technical details",
                subtitle = "Score, signal, sightings, identity and raw frame",
                initiallyExpanded = false
            ) {
                // Own-device state (the list row's "Yours" marker) is one of the identity facts
                DetectionRawTechnicalSection(detection = detection, ouiVendor = ouiVendor, ownDevice = ownDeviceLabel(state))
                state.enrichedData?.let { EnrichedDataSection(enrichedData = it) }
            }
        }
    }
}

/**
 * Value of the "Own device" row: whether the user marked this detection's device as theirs, or that it cannot be
 * tied to a device ([DetectionDetailUiState.canMarkOwnDevice] false).
 */
internal fun ownDeviceLabel(state: DetectionDetailUiState): String = when {
    state.isOwnDevice -> "Yes (marked as yours)"
    state.canMarkOwnDevice -> "No"
    else -> "No (cannot be tied to a device)"
}

/** "Location, timeline and raw data": collapsed by default in both modes. */
@Composable
private fun LocationTimelineRawSection(
    detection: Detection,
    state: DetectionDetailUiState,
    actions: DetectionDetailActions,
    model: DetailBodyModel,
    ouiVendor: String?,
    advanced: Boolean
) {
    ExpandableSection(
        title = "Location, timeline and raw data",
        initiallyExpanded = false,
        icon = Icons.Default.Timeline,
        badge = if (state.related.isNotEmpty()) "${state.related.size} related" else null
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
            DetectionLocationSection(detection = detection, onNavigate = actions.onNavigate, track = model.track)
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                DetectionTimeline(
                    firstSeen = detection.timestamp,
                    lastSeen = detection.lastSeenTimestamp.takeIf { it != detection.timestamp },
                    events = model.timelineEvents
                )
                Text(
                    text = "${model.seenSummary} · ${detection.seenCount} " +
                        if (detection.seenCount == 1) "sighting" else "sightings",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                model.sightingNote?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            // Every field the old sheet listed under "Detection Details" (identity, method, source, ...)
            DetectionDetailsSection(detection = detection, ouiVendor = ouiVendor)
            DetectionAboutDeviceSection(model.description)
            if (!advanced && model.hasUwb) DetectionUwbNote(detection.deviceType)
            if (model.recommendations.isNotEmpty()) MoreAdviceSection(model.recommendations)
            if (model.capabilities.isNotEmpty()) DetectionCapabilitiesSection(model.capabilities)
            if (model.privacyConcerns.isNotEmpty()) DetectionPrivacyConcernsSection(model.privacyConcerns)
            // Simple mode caps the list with an in-place "See all"; advanced mode lists every related detection
            RelatedDetectionsSection(
                relatedDetections = state.related,
                onDetectionClick = actions.onOpenRelated
            )
        }
    }
}

/** Buttons of the "What to do" card: only those that help with the steps of this kind of detection. */
internal fun stepActions(
    detection: Detection,
    state: DetectionDetailUiState,
    actions: DetectionDetailActions
): List<StepAction> = buildList {
    actions.onLocate?.let { add(StepAction("Find it", primary = true, onClick = it)) }
    val mayBeOwn = com.flockyou.ai.PlainWords.isMovingWithYou(detection.detectionMethod) ||
        com.flockyou.ai.ThreatAdvice.categoryOf(detection.deviceType) == com.flockyou.ai.ThreatAdvice.Category.TRACKER
    if (mayBeOwn) {
        actions.onToggleOwnDevice?.let { add(StepAction(if (state.isOwnDevice) "Not mine" else "This is mine", onClick = it)) }
    }
    if (detection.protocol == DetectionProtocol.CELLULAR) {
        actions.onOpenNetworkSettings?.let { add(StepAction("Open network settings", onClick = it)) }
    }
}

/** The device profile's own, longer advice. The steps to take first are in the "What to do" card. */
@Composable
private fun MoreAdviceSection(recommendations: List<String>) {
    PlainCard(title = "More advice for this kind of device") {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            recommendations.forEach { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/** One body section with a stable key, its own content type and the spacing below it. */
private fun LazyListScope.detailItem(key: String, content: @Composable () -> Unit) {
    item(key = key, contentType = key) {
        Column {
            content()
            Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
        }
    }
}

/** Shell shown while the detection loads or after it is gone: top bar with Back and [content] centred. */
@Composable
internal fun DetectionDetailPlaceholder(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Scaffold(
        modifier = modifier,
        topBar = { FlockTopBar(title = "Detection", onBack = onBack) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) { content() }
    }
}

// ==================== PREVIEWS ====================

private fun previewDetailDetection() = Detection(
    id = "preview-detail",
    timestamp = 1_765_000_000_000L,
    lastSeenTimestamp = 1_765_000_900_000L,
    protocol = DetectionProtocol.BLUETOOTH_LE,
    detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
    deviceType = DeviceType.BODY_CAMERA,
    deviceName = "Axon Body 3",
    macAddress = "00:25:DF:12:34:56",
    rssi = -58,
    signalStrength = SignalStrength.GOOD,
    threatLevel = ThreatLevel.HIGH,
    threatScore = 74,
    manufacturer = "Axon Enterprise",
    seenCount = 4,
    userNote = "Parked outside the library."
)

private val previewActions = DetectionDetailActions(
    onBack = {}, onShare = {}, onExport = {}, onEditNote = {}, onDelete = {},
    onMarkSafe = {}, onMarkThreat = {}, onOpenRelated = {},
    onToggleOwnDevice = {}, onAnalyze = {}, onPrioritize = {}
)

@Composable
private fun DetailPreviewContent(advanced: Boolean) {
    val detection = previewDetailDetection()
    ProvideAdvancedMode(advancedMode = advanced) {
        DetectionDetailScreen(
            detection = detection,
            state = DetectionDetailUiState(isLoading = false, detection = detection, canMarkOwnDevice = true),
            actions = previewActions,
            ouiVendor = "Axon Enterprise, Inc."
        )
    }
}

@Preview(name = "Detection detail - simple, dark", widthDp = 390, heightDp = 1400)
@Composable
private fun DetectionDetailSimpleDarkPreview() {
    FlockYouTheme { DetailPreviewContent(advanced = false) }
}

@Preview(name = "Detection detail - advanced, dark", widthDp = 390, heightDp = 2400)
@Composable
private fun DetectionDetailAdvancedDarkPreview() {
    FlockYouTheme { DetailPreviewContent(advanced = true) }
}
