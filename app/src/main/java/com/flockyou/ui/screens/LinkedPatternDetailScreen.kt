@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)

package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel as entryViewModel
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationMetadata
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.DetectionRow
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LinkStrengthLabel
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.MarkdownLiteText
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.components.attackerControlledText
import com.flockyou.ui.components.correlationScoreValue
import com.flockyou.ui.components.correlationTimeWindowValue
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.quietedMembersNote
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.components.scoreLabel
import com.flockyou.ui.components.sensor.MapPoint
import com.flockyou.ui.components.sensor.ObservationMap
import com.flockyou.ui.components.toContainerColor
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.components.toOnContainerColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.util.CopyText
import kotlinx.coroutines.launch

/** What the page of a pattern can do. */
internal data class LinkedPatternActions(
    val onNavigateBack: () -> Unit = {},
    val onOpenDetection: (String) -> Unit = {},
    val onOpenAll: () -> Unit = {},
    val onDismiss: (String) -> Unit = {},
    val onRestore: (String) -> Unit = {},
    val onMarkSafe: (String, List<Detection>) -> Unit = { _, _ -> },
    val onToggleOwnDevice: (Detection, Boolean) -> Unit = { _, _ -> },
    val onShowQuieted: () -> Unit = {}
)

/**
 * Page of one linked pattern. Dismiss and Mark as safe stay on the page and show the new state, as
 * the Safe button of a detection does.
 */
@Composable
fun LinkedPatternDetailRoute(
    patternId: String,
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onOpenDetection: (String) -> Unit,
    onOpenAll: () -> Unit
) {
    val holder: LinkedPatternStateHolder = entryViewModel(
        key = "linked_pattern:$patternId",
        factory = LinkedPatternStateHolder.Factory
    )
    val flow = remember(holder) {
        holder.state { viewModel.linkedPatternDetailFlow(LinkedPatternResolver(patternId)) }
    }
    val state by flow.collectAsStateWithLifecycle()
    val snackbar = rememberAppSnackbarHostState()
    val scope = rememberCoroutineScope()
    val actions = remember(viewModel, snackbar, scope, onNavigateBack, onOpenDetection, onOpenAll) {
        LinkedPatternActions(
            onNavigateBack = onNavigateBack,
            onOpenDetection = onOpenDetection,
            onOpenAll = onOpenAll,
            onDismiss = { viewModel.dismissCorrelation(it) },
            onRestore = { viewModel.showCorrelation(it) },
            onMarkSafe = { id, targets ->
                viewModel.markPatternSafe(id, targets)
                scope.launch {
                    val result = snackbar.showSnackbar(
                        message = "Marked ${CopyText.count(targets.size, "detection")} as safe",
                        actionLabel = "Undo",
                        duration = SnackbarDuration.Long
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoMarkPatternSafe(id, targets)
                }
            },
            onToggleOwnDevice = { detection, own ->
                if (own) viewModel.unmarkOwnDevice(detection) else viewModel.markAsOwnDevice(detection)
            },
            onShowQuieted = { viewModel.toggleShowQuietedTrackers() }
        )
    }
    LinkedPatternDetailContent(
        state = state,
        actions = actions,
        snackbarHost = { if (LocalAppSnackbarHostState.current == null) SnackbarHost(snackbar) }
    )
}

@Composable
internal fun LinkedPatternDetailContent(
    state: LinkedPatternDetailUiState,
    actions: LinkedPatternActions,
    snackbarHost: @Composable () -> Unit = {}
) {
    val detail = state.detail
    var confirmSafe by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = snackbarHost,
        topBar = { FlockTopBar(title = "Linked pattern", onBack = actions.onNavigateBack) },
        bottomBar = {
            if (detail != null) PatternBottomBar(
                dismissed = state.dismissed,
                ended = state.status == LinkedPatternStatus.ENDED,
                canMarkSafe = detail.safeTargets.isNotEmpty(),
                onDismiss = { actions.onDismiss(detail.threat.id) },
                onRestore = { actions.onRestore(detail.threat.id) },
                onMarkSafe = { confirmSafe = true }
            )
        }
    ) { inner ->
        when {
            detail != null -> PatternBody(state, detail, actions, Modifier.padding(inner))
            state.status == LinkedPatternStatus.LOADING ->
                LoadingState(modifier = Modifier.padding(inner), message = "Loading pattern...")
            else -> EmptyStateView(
                icon = Icons.Default.Hub,
                title = "This pattern is not in the current list",
                message = "Patterns last only while the app keeps finding them. The detections stay in your list.",
                actionLabel = "All linked patterns",
                onAction = actions.onOpenAll,
                modifier = Modifier.padding(inner)
            )
        }
    }
    if (confirmSafe && detail != null) {
        ConfirmDialog(
            title = "Mark as safe?",
            message = markSafeMessage(detail.safeTargets, detail.confirmedCount, detail.quietedCount),
            confirmLabel = "Mark as safe",
            onConfirm = {
                confirmSafe = false
                if (detail.safeTargets.isNotEmpty()) actions.onMarkSafe(detail.threat.id, detail.safeTargets)
            },
            onDismiss = { confirmSafe = false }
        )
    }
}

/** What changed since the page was opened, or null. Pure. */
internal fun patternStatusNote(status: LinkedPatternStatus, dismissed: Boolean): String? = when {
    status == LinkedPatternStatus.ENDED ->
        "The app no longer finds this pattern. This is how it last looked. That does not mean the devices are gone."
    dismissed -> "You dismissed this pattern. $DISMISSED_NOTE"
    status == LinkedPatternStatus.UPDATED -> "The detections in this pattern changed after you opened it. This is the current version."
    else -> null
}

/** Patterns whose suggestions fit the evidence and are shown open. The others are one tap away. Pure. */
internal fun suggestionsStartOpen(threat: CorrelatedThreat): Boolean =
    threat.combinedThreatLevel == ThreatLevel.CRITICAL || linkStrength(threat) != LinkStrength.WEAK

@Composable
private fun PatternBody(
    state: LinkedPatternDetailUiState,
    detail: LinkedPatternDetail,
    actions: LinkedPatternActions,
    modifier: Modifier
) {
    val spacing = FlockTheme.spacing
    val literals = remember(detail.threat) { detail.threat.attackerControlledText() }
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(UiTestTags.LINKED_PATTERN_DETAIL),
        contentPadding = PaddingValues(start = spacing.lg, end = spacing.lg, bottom = spacing.xl),
        verticalArrangement = Arrangement.spacedBy(spacing.sm)
    ) {
        patternStatusNote(state.status, state.dismissed)?.let { note ->
            item(key = "status") { StatusNote(note) }
        }
        item(key = "hero") { PatternHero(detail.summary) }

        item(key = "why") {
            PatternSection("Why these are linked") {
                detail.facts.forEach { FactRow(it.kind.icon(), it.text) }
            }
        }
        item(key = "limits") {
            PatternSection("What this does not show") {
                detail.limits.forEach { FactRow(Icons.Default.Info, it) }
            }
        }
        detail.timeline?.let { timeline ->
            item(key = "when") { PatternSection("When") { TimelineBlock(timeline) } }
        }
        if (detail.places.places.isNotEmpty() || detail.places.note != null) item(key = "where") { PatternSection("Where your phone was") { PlacesBlock(detail.places) } }

        item(key = "members_header") {
            SectionHeader(
                title = "Detections \u00b7 ${linkedMemberTotal(detail.threat)}",
                modifier = Modifier.padding(top = spacing.sm)
            )
        }
        items(detail.members, key = { "member_${it.row.id}" }, contentType = { "member" }) { member ->
            DetectionRow(
                model = member.row,
                detection = member.detection,
                onClick = { actions.onOpenDetection(member.row.id) },
                safe = isSafeRow(member.row.fpCategory),
                modifier = Modifier
                    .clip(FlockTheme.shapes.md)
                    .background(MaterialTheme.colorScheme.surface)
            )
        }
        detail.omittedNote?.let { item(key = "omitted") { SupportingText(it) } }
        quietedMembersNote(detail.quietedCount)?.let { note ->
            item(key = "quieted") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SupportingText(note, Modifier.weight(1f))
                    TextButton(onClick = actions.onShowQuieted) { Text("Show") }
                }
            }
        }

        detail.ownCandidate?.let { device ->
            item(key = "own") { OwnDeviceBlock(detail.isOwnDevice) { actions.onToggleOwnDevice(device, detail.isOwnDevice) } }
        }
        if (detail.threat.recommendations.isNotEmpty()) item(key = "suggestions") {
            ExpandableSection(
                title = "Suggestions from the app",
                initiallyExpanded = suggestionsStartOpen(detail.threat),
                subtitle = "General advice for this type of pattern"
            ) {
                // A loaded AI model may have written these, so they go through the same safe renderer
                MarkdownLiteText(
                    text = detail.threat.recommendations.joinToString("\n") { "- $it" },
                    literals = literals,
                    comfortable = true
                )
            }
        }
        item(key = "analysis") {
            ExpandableSection(
                title = "The app's full write-up",
                subtitle = "Can sound more certain than the evidence above",
                icon = Icons.AutoMirrored.Filled.Article
            ) {
                MarkdownLiteText(text = detail.threat.analysis, literals = literals, comfortable = true)
            }
        }
        item(key = "technical") { PatternTechnicalDetails(detail.threat) }
    }
}

// ---- Sections ----

@Composable
private fun PatternHero(model: LinkedPatternModel) {
    val content = model.level.toOnContainerColor()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.lg,
        color = model.level.toContainerColor(),
        contentColor = content
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(model.type.toIcon(), contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconLg))
            Text(model.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics())
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                ThreatBadge(model.level, modifier = Modifier.border(1.dp, content, FlockTheme.shapes.xs))
                LinkStrengthLabel(model.strength)
            }
            Text(model.reason, style = MaterialTheme.typography.bodyLarge)
            Text("${model.countLabel} \u00b7 ${model.timeLabel}", style = MaterialTheme.typography.bodyMedium)
            Text(LEVEL_EXPLANATION, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StatusNote(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(FlockTheme.spacing.md))
    }
}

@Composable
private fun PatternSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.padding(top = FlockTheme.spacing.sm)) {
        SectionHeader(title = title)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = FlockTheme.shapes.md,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                content = content
            )
        }
    }
}

private fun LinkFactKind.icon(): ImageVector = when (this) {
    LinkFactKind.TIME -> Icons.Default.Schedule
    LinkFactKind.PLACE -> Icons.Default.LocationOn
    LinkFactKind.MOVEMENT -> Icons.AutoMirrored.Filled.DirectionsWalk
    LinkFactKind.MAKER -> Icons.Default.Business
    LinkFactKind.SIGNAL -> Icons.Default.CellTower
}

@Composable
private fun FactRow(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** Rows drawn before "Show all"; a cluster can have dozens of members. */
internal const val TIMELINE_ROWS = 6

@Composable
private fun TimelineBlock(timeline: PatternTimeline) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    val spans = if (showAll) timeline.spans else timeline.spans.take(TIMELINE_ROWS)
    spans.forEach { span ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = "${span.title}, ${span.timeLabel}" },
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                Text(span.title, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = span.timeLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SpanBar(span)
        }
    }
    if (timeline.startLabel != timeline.endLabel) {
        Row(
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SupportingText(timeline.startLabel)
            SupportingText(timeline.endLabel)
        }
    }
    if (timeline.spans.size > TIMELINE_ROWS) {
        TextButton(onClick = { showAll = !showAll }) {
            Text(if (showAll) "Show fewer" else "Show all ${timeline.spans.size}")
        }
    }
    SupportingText("Each bar runs from first to last time seen. It may have been out of range in between.")
}

@Composable
private fun SpanBar(span: PatternSpan) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val bar = MaterialTheme.colorScheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(FlockTheme.sizes.statusDot)
            .drawBehind {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = radius)
                // At least a dot, also for a device seen once
                val width = ((span.end - span.start) * size.width).coerceAtLeast(size.height)
                val start = (span.start * size.width).coerceAtMost(size.width - width).coerceAtLeast(0f)
                drawRoundRect(
                    color = bar,
                    topLeft = Offset(if (rtl) size.width - start - width else start, 0f),
                    size = Size(width, size.height),
                    cornerRadius = radius
                )
            }
    )
}

private val PLACES_MAP_HEIGHT = 200.dp

@Composable
private fun PlacesBlock(places: PatternPlaces) {
    if (places.places.isNotEmpty()) {
        var selected by remember { mutableStateOf<String?>(null) }
        val points = remember(places) {
            places.places.map { MapPoint(it.id, it.latitude, it.longitude, StatusTone.INFO, it.label) }
        }
        ObservationMap(
            points = points,
            selectedId = selected,
            onSelect = { selected = it },
            modifier = Modifier.fillMaxWidth().height(PLACES_MAP_HEIGHT)
        )
        places.places.forEach { place ->
            KeyValueRow(label = place.label, value = place.detail, mono = false, copyable = false)
        }
        SupportingText("These are your phone's positions, not the devices' own.")
    }
    places.note?.let { SupportingText(it) }
}

@Composable
private fun OwnDeviceBlock(isOwn: Boolean, onToggle: () -> Unit) {
    PatternSection("Is this yours?") {
        Text(
            text = if (isOwn) "You marked this as your device." else "If you know this device is yours, mark it so the app can treat it that way.",
            style = MaterialTheme.typography.bodyMedium
        )
        OutlinedButton(onClick = onToggle, modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)) {
            Text(if (isOwn) "Not mine" else "This is mine")
        }
    }
}

/** Fields of [CorrelatedThreat] with a place of their own on the page. */
private val PATTERN_BESPOKE_KEYS = setOf("detections", "analysis", "recommendations")

/** Advanced mode: the score with its basis, then every field of the pattern. */
@Composable
private fun PatternTechnicalDetails(threat: CorrelatedThreat) {
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        SupportingText(threat.scoreLabel())
        KeyValueRow(label = "Correlation score", value = correlationScoreValue(threat.correlationScore))
        KeyValueRow(label = "Time window", value = correlationTimeWindowValue(threat.timeWindow))
        KeyValueRow(label = "Correlation id", value = threat.id)
        KeyValueRow(label = "Correlation type", value = "${threat.correlationType.name} (${threat.correlationType.displayName})")
        KeyValueRow(label = "Combined threat level", value = threat.combinedThreatLevel.name)
        KeyValueRow(label = "Detection ids", value = threat.detections.joinToString("\n") { it.id })
        RawFieldsSection(obj = threat, excludeKeys = PATTERN_BESPOKE_KEYS)
    }
}

/** From this font scale the two buttons are stacked, so neither label is cut. */
private const val STACK_BUTTONS_FONT_SCALE = 1.3f

@Composable
private fun PatternBottomBar(
    dismissed: Boolean,
    ended: Boolean,
    canMarkSafe: Boolean,
    onDismiss: () -> Unit,
    onRestore: () -> Unit,
    onMarkSafe: () -> Unit
) {
    // An ended pattern is not listed any more: there is nothing to dismiss
    if (ended && !canMarkSafe) return
    val dismiss: @Composable (Modifier) -> Unit = { m ->
        if (!ended) OutlinedButton(
            onClick = if (dismissed) onRestore else onDismiss,
            modifier = m.heightIn(min = FlockTheme.sizes.touchTarget)
        ) { Text(if (dismissed) "Restore" else "Dismiss") }
    }
    val safe: @Composable (Modifier) -> Unit = { m ->
        if (canMarkSafe) Button(onClick = onMarkSafe, modifier = m.heightIn(min = FlockTheme.sizes.touchTarget)) {
            Text("Mark as safe")
        }
    }
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = FlockTheme.elevation.level2) {
        Column(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val padding = Modifier
                .fillMaxWidth()
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)
            if (LocalDensity.current.fontScale >= STACK_BUTTONS_FONT_SCALE) {
                Column(padding) {
                    dismiss(Modifier.fillMaxWidth())
                    safe(Modifier.fillMaxWidth())
                }
            } else {
                Row(padding, horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                    dismiss(Modifier.weight(1f))
                    safe(Modifier.weight(1f))
                }
            }
        }
    }
}

// ==================== PREVIEWS ====================

private const val PREVIEW_NOW = 1_765_000_000_000L

private fun previewDetection(id: String, type: DeviceType, name: String?, agoMin: Int, lastAgoMin: Int) = Detection(
    id = id,
    timestamp = PREVIEW_NOW - agoMin * 60_000L,
    lastSeenTimestamp = PREVIEW_NOW - lastAgoMin * 60_000L,
    protocol = DetectionProtocol.BLUETOOTH_LE,
    detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
    deviceType = type,
    deviceName = name,
    macAddress = "AA:BB:CC:DD:EE:0$id",
    rssi = -63,
    signalStrength = SignalStrength.GOOD,
    threatLevel = ThreatLevel.MEDIUM,
    threatScore = 55
)

private fun previewDetail(): LinkedPatternDetailUiState {
    val members = listOf(
        previewDetection("1", DeviceType.TILE_TRACKER, "A tracker with a name far too long to fit on one line of a small phone", 40, 2),
        previewDetection("2", DeviceType.TILE_TRACKER, null, 22, 5),
        previewDetection("3", DeviceType.TILE_TRACKER, null, 3, 3)
    )
    val threat = CorrelatedThreat(
        id = "tracker-network-preview",
        detections = members,
        correlationType = CorrelationType.TRACKER_NETWORK,
        correlationScore = 0.6f,
        timeWindow = 120_000L,
        spatialProximity = null,
        analysis = "## Multiple Trackers Detected\n\n3 tracking devices detected.",
        combinedThreatLevel = ThreatLevel.HIGH,
        recommendations = listOf("Search bags and coats"),
        timestamp = PREVIEW_NOW,
        metadata = CorrelationMetadata(trackerCount = 3, sharedManufacturer = "Tile, Inc.")
    )
    val state = MainUiState(detections = members, correlatedThreats = listOf(threat))
    return LinkedPatternDetailUiState(LinkedPatternStatus.CURRENT, detail = state.toLinkedPatternDetail(threat, PREVIEW_NOW))
}

@Preview(name = "Linked pattern - dark", widthDp = 390, heightDp = 1900)
@Composable
private fun LinkedPatternDetailDarkPreview() {
    FlockYouTheme { LinkedPatternDetailContent(previewDetail(), LinkedPatternActions()) }
}

@Preview(name = "Linked pattern - light, dismissed", widthDp = 390, heightDp = 1900)
@Composable
private fun LinkedPatternDetailLightPreview() {
    FlockYouTheme(darkTheme = false) { LinkedPatternDetailContent(previewDetail().copy(dismissed = true), LinkedPatternActions()) }
}

@Preview(name = "Linked pattern - 320dp, font scale 2", widthDp = 320, heightDp = 3600, fontScale = 2f)
@Composable
private fun LinkedPatternDetailLargeFontPreview() {
    FlockYouTheme { LinkedPatternDetailContent(previewDetail(), LinkedPatternActions()) }
}
