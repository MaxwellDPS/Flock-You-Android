package com.flockyou.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.StickyNote2
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.util.Locale

/**
 * One detection in a list (Detections "All" and "Needs attention" tabs).
 *
 * Simple mode: severity stripe, protocol tile, the headline ([DetectionRowModel.headline]: the
 * SSID / advertised name / network when there is one, else the device type), a kind line (type
 * and protocol, or protocol and method), the plain-language subtitle, badge, time and signal word,
 * plus the user's own marks (confirmed, note, repeat sightings, related count, seen again).
 *
 * Advanced mode ([LocalAdvancedMode]) adds a labelled grid ([DetectionRowFactGrid]) with every
 * identity value not already in the headline, the measured signal, score, method, first / last
 * seen, false-positive score, analysis state and activity, and under it a "Technical details" section with every field as a
 * [KeyValueRow] (id, protocol / method, threat score, location, first / last seen, seen count,
 * service UUIDs, source, all identity fields, FP reason, ...), the [MatchedPatternsBlock], and a
 * [RawFieldsSection] fallback over the whole [Detection] (or the row model when no detection is
 * passed) so no column is ever unreachable from the list.
 *
 * Map the detection with [buildDetectionRowModel] off the main thread and key lazy items by
 * [DetectionRowModel.id] with [DETECTION_ROW_CONTENT_TYPE].
 *
 * @param detection the source detection. Pass it so advanced mode can show the columns the row
 *   model does not carry (lat/lon, service UUIDs, matched patterns, source, raw data, both MAC
 *   and SSID). Without it advanced mode still shows every row-model field.
 * @param technicalDetailsInitiallyExpanded default state of the advanced "Technical details"
 *   section. Collapsed by default (Max: technical details must not open by themselves on each
 *   detection); one tap opens it. The section is only drawn in advanced mode, and the user's
 *   choice is kept per row id across recomposition and recycling.
 * @param trailingAction optional slot after the badge column (e.g. an overflow button); it keeps
 *   its own semantics and is not merged into the row description
 * @param safe the user reviewed it or marked it a false positive: simple mode draws a "SAFE" badge
 *   in place of the [ThreatBadge]; advanced mode keeps the threat badge and adds "SAFE" under it
 * @param accessibilityActions TalkBack custom actions (label, handler) set on the row's focused
 *   node, e.g. the swipe marks of [SwipeableDetectionRow]; pass a remembered list
 * @param onPrioritize advanced mode only (manifest 2b): when non-null and
 *   [DetectionRowModel.showPrioritizeAction] is true, the "Technical details" section offers a
 *   Prioritize button that queues the detection's AI enrichment (`MainViewModel.prioritizeEnrichment`).
 *   The live "Analyzing..." / "Queued" state is drawn from [DetectionRowModel.analysisActivityLabel].
 *
 * Stability: [model] is @Immutable; [detection] is a Room entity with only `val` properties
 * (inferred stable); lambdas should be remembered by the caller (DetectionsList does).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetectionRow(
    model: DetectionRowModel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detection: Detection? = null,
    onLongClick: (() -> Unit)? = null,
    technicalDetailsInitiallyExpanded: Boolean = false,
    trailingAction: (@Composable () -> Unit)? = null,
    safe: Boolean = false,
    accessibilityActions: List<Pair<String, () -> Unit>> = emptyList(),
    onPrioritize: (() -> Unit)? = null
) {
    val advanced = LocalAdvancedMode.current
    val spacing = FlockTheme.spacing
    val sizes = FlockTheme.sizes
    val description = remember(model, advanced, safe) {
        detectionRowSpokenSummary(model, advanced, safe = safe)
    }
    val stripeColor = model.threatLevel.toColor()
    // Per-type icon (manifest 2b / 3a): taken from the detection when passed, otherwise resolved
    // once from the row model's raw enum name; null for an unknown name (tile shows only the glyph).
    val deviceType = remember(detection?.deviceType, model.rawTypeName) {
        detection?.deviceType ?: deviceTypeOrNull(model.rawTypeName)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            // Colour only: the severity is spoken through the row description (threat level).
            .severityStripe(stripeColor, sizes.severityStripe)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = DETECTION_ROW_CLICK_LABEL,
                    onLongClickLabel = if (onLongClick != null) DETECTION_ROW_LONG_CLICK_LABEL else null,
                    onClick = onClick,
                    onLongClick = onLongClick
                )
                // One merged node: the clickable merges descendants, the inner content is cleared
                // below, and this description says everything the row draws.
                .semantics { contentDescription = description }
                // Swipe-only actions (mark reviewed / false positive) must sit on this focused node,
                // not on a parent, or TalkBack does not offer them.
                .swipeActionsSemantics(accessibilityActions)
                .heightIn(min = sizes.rowMinHeight)
                .padding(horizontal = spacing.lg, vertical = spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            // Everything except the trailing action is described by the row's single contentDescription.
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics { },
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(spacing.md)
            ) {
                ProtocolTile(protocol = model.protocol, deviceType = deviceType)
                RowBody(model = model, modifier = Modifier.weight(1f))
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    if (!safe || advanced) ThreatBadge(threatLevel = model.threatLevel, compact = true)
                    if (safe) SafeBadge()
                    Text(
                        text = model.timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    SignalIndicator(signal = model.signal)
                }
            }
            if (trailingAction != null) {
                Box(modifier = Modifier.padding(start = spacing.sm)) { trailingAction() }
            }
        }
        if (advanced) {
            val facts = remember(model) { detectionRowFacts(model) }
            DetectionRowFactGrid(
                facts = facts,
                modifier = Modifier
                    .clearAndSetSemantics { }
                    .padding(start = spacing.lg, end = spacing.lg, bottom = spacing.sm)
                    .clip(FlockTheme.shapes.sm)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = spacing.md, vertical = spacing.sm)
            )
            RowTechnicalDetails(
                model = model,
                detection = detection,
                initiallyExpanded = technicalDetailsInitiallyExpanded,
                onPrioritize = onPrioritize,
                modifier = Modifier.padding(start = spacing.lg, end = spacing.lg, bottom = spacing.sm)
            )
        }
    }
}

/**
 * Advanced only: every field of the row as labelled values, the matched patterns, and a raw
 * fallback over the whole detection so a column without a bespoke row is still shown.
 * Fields are built only while the section is open.
 */
@Composable
private fun RowTechnicalDetails(
    model: DetectionRowModel,
    detection: Detection?,
    initiallyExpanded: Boolean,
    onPrioritize: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable(model.id, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    ExpandableSection(
        title = "Technical details",
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
        icon = Icons.Default.Code
    ) {
        val fields = remember(model, detection) { detectionRowTechnicalFields(model, detection) }
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
            fields.forEach { field ->
                KeyValueRow(label = field.label, value = field.value, mono = field.monospace)
            }
            if (onPrioritize != null && model.showPrioritizeAction) {
                PrioritizeButton(onClick = onPrioritize)
            }
            if (detection != null) {
                MatchedPatternsBlock(matchedPatterns = detection.matchedPatterns)
            }
            // Generic fallback: every column of the entity (rawData, manufacturer data, ...), or
            // every row-model field when the caller did not pass the detection.
            RawFieldsSection(obj = detection ?: model, title = "All fields")
        }
    }
}

/**
 * Advanced only (manifest 2b, ported from the old SwipeableDetectionCard): queues this detection's
 * AI enrichment ahead of the background worker. Shown only while [DetectionRowModel.showPrioritizeAction]
 * is true; once queued or analyzing the row's Activity field says so instead.
 */
@Composable
private fun PrioritizeButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.xs)
    ) {
        Icon(
            imageVector = Icons.Default.PriorityHigh,
            contentDescription = null,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
        Text(text = PRIORITIZE_ACTION_LABEL)
    }
}

/** Label of the advanced row's Prioritize action (same text as the detail screen's button). */
internal const val PRIORITIZE_ACTION_LABEL = "Prioritize AI analysis"

/**
 * 40dp tile on surfaceVariant with the protocol glyph in the protocol hue, plus (both modes) a
 * small badge at the bottom-end corner with [DeviceType.toIcon], so a body camera and an AirTag on
 * the same protocol are told apart at a glance (manifest rows 2b / 3a). Decorative: the type name
 * is spoken through the row description.
 */
@Composable
internal fun ProtocolTile(protocol: DetectionProtocol, deviceType: DeviceType?) {
    // No 40dp size token exists: iconLg (32) + sm spacing (8) gives the design's 40dp tile.
    val tileSize = FlockTheme.sizes.iconLg + FlockTheme.spacing.sm
    Box(modifier = Modifier.size(tileSize)) {
        Box(
            modifier = Modifier
                .size(tileSize)
                .clip(FlockTheme.shapes.sm)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = protocol.toIcon(),
                contentDescription = null,
                tint = protocol.toColor(),
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
        }
        if (deviceType != null) {
            DeviceTypeBadge(
                deviceType = deviceType,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    // Hang the badge half outside the tile corner; offset does not change layout.
                    .offset(x = FlockTheme.spacing.xs, y = FlockTheme.spacing.xs)
            )
        }
    }
}

/** 18dp round badge with the device-type icon, ringed in the surface colour to lift it off the tile. */
@Composable
private fun DeviceTypeBadge(deviceType: DeviceType, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(FlockTheme.sizes.iconSm)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .padding(FlockTheme.spacing.xxs / 2)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = deviceType.toIcon(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(FlockTheme.sizes.iconXs - FlockTheme.spacing.xxs)
        )
    }
}

/** [DeviceType] for a raw enum name, or null when the name is not a known type. */
internal fun deviceTypeOrNull(rawTypeName: String): DeviceType? =
    DeviceType.entries.firstOrNull { it.name == rawTypeName }

@Composable
private fun RowBody(
    model: DetectionRowModel,
    modifier: Modifier = Modifier
) {
    val spacing = FlockTheme.spacing
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
        // The thing's own name (SSID, advertised name, network) leads; the type goes underneath.
        Text(
            text = model.headline,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = model.kindLineOrMeta,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = model.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        MarksRow(model)
        model.userNote?.let { note ->
            IconLine(icon = Icons.Default.StickyNote2, text = note, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Confirmed chip, repeat sightings, related count, seen-again. Shown in both modes. */
@Composable
private fun MarksRow(model: DetectionRowModel) {
    val hasMarks = model.confirmedThreat || model.seenCount > 1 || model.relatedCount > 0 || model.seenAgain
    if (!hasMarks) return
    Row(
        modifier = Modifier.padding(top = FlockTheme.spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        if (model.confirmedThreat) {
            StatusChip(label = "CONFIRMED", tone = StatusTone.ERROR)
        }
        if (model.seenCount > 1) {
            IconLine(
                icon = Icons.Default.Visibility,
                text = "Seen ${model.seenCount} times",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        if (model.relatedCount > 0) {
            StatusChip(label = "${model.relatedCount} related", tone = StatusTone.INFO, icon = Icons.Default.Link)
        }
        if (model.seenAgain) {
            StatusChip(label = "Seen again", tone = StatusTone.WARNING, icon = Icons.Default.History)
        }
    }
}

@Composable
private fun IconLine(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(FlockTheme.sizes.iconXs)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Activity value when no analysis of the detection is running or queued. */
internal const val ANALYSIS_IDLE_LABEL = "Idle"

private const val ROW_TIME_PATTERN = "MMM dd HH:mm"

/**
 * Every labelled value the advanced "Technical details" section of a row draws. A superset of
 * the expanded history card: identity fields (all of them, MAC and SSID both), protocol / method,
 * threat level and score, signal, location, first / last seen, seen count, service UUIDs, source,
 * id, plus every other row-model field (device name, FP score / category / reason, analysis,
 * active, confirmed, note, related count). Values that are absent are left out; the raw
 * fallback below the list still shows every column.
 */
internal fun detectionRowTechnicalFields(model: DetectionRowModel, detection: Detection?): List<DetectionField> =
    buildList {
        add(DetectionField("ID", model.id, monospace = true))
        add(DetectionField("Device type", model.rawTypeName, monospace = true))
        add(DetectionField("Protocol / Method", "${model.protocol.displayName} / ${model.detectionMethodName}"))
        add(DetectionField("Threat level", model.threatLevel.displayName))
        add(DetectionField("Threat score", "${model.threatScore}/100", monospace = true))
        add(DetectionField("Signal", "${model.signal.label} (${model.signalShortLabel})", monospace = true))
        if (detection != null) {
            addAll(detectionIdentityFields(detection, includeInternal = true))
        } else {
            add(DetectionField("Identifier", model.identifierLine, monospace = true))
            model.deviceName?.takeIf { it.isNotBlank() }?.let { add(DetectionField("Name", it)) }
        }
        if (detection?.latitude != null && detection.longitude != null) {
            add(
                DetectionField(
                    "Location",
                    String.format(Locale.US, "%.5f, %.5f", detection.latitude, detection.longitude),
                    monospace = true
                )
            )
        }
        add(DetectionField("First seen", UiTimeFormat.format(model.firstSeen, ROW_TIME_PATTERN)))
        add(DetectionField("Last seen", UiTimeFormat.format(model.lastSeen, ROW_TIME_PATTERN)))
        add(DetectionField("Seen count", "${model.seenCount}x", monospace = true))
        detection?.serviceUuids?.takeIf { it.isNotBlank() && it != "[]" }?.let {
            add(DetectionField("Service UUIDs", it, monospace = true))
        }
        detection?.let(::detectionSourceLabel)?.let { add(DetectionField("Source", it)) }
        add(DetectionField("Active", if (model.isActive) "Yes" else "No"))
        add(DetectionField("Confirmed threat", if (model.confirmedThreat) "Yes" else "No"))
        add(DetectionField("Analysis", model.enrichmentLabel))
        add(DetectionField("Activity", model.analysisActivityLabel ?: ANALYSIS_IDLE_LABEL))
        if (model.canPrioritize) {
            add(DetectionField("Can prioritize", if (model.showPrioritizeAction) "Yes" else "No (${model.analysisActivityLabel})"))
        }
        model.fpScoreLabel?.let { add(DetectionField("False-positive score", it, monospace = true)) }
        model.fpCategory?.takeIf { it.isNotBlank() }?.let { add(DetectionField("FP category", it, monospace = true)) }
        model.fpReason?.takeIf { it.isNotBlank() }?.let { add(DetectionField("FP reason", it)) }
        if (model.relatedCount > 0) add(DetectionField("Related detections", model.relatedCount.toString()))
        model.userNote?.let { add(DetectionField("Note", it)) }
    }

/** TalkBack action label of a row tap: "Double-tap to open details". */
internal const val DETECTION_ROW_CLICK_LABEL = "open details"

/** TalkBack action label of a row long-press, when the caller handles one. */
internal const val DETECTION_ROW_LONG_CLICK_LABEL = "show actions"

/**
 * What TalkBack reads for a row (its single merged contentDescription), in this order: headline,
 * threat level ("Threat level: High", plus "marked safe" for a reviewed row), kind line,
 * plain-language subtitle, last-seen time, signal ([signalContentDescription]), the user's marks
 * and note; in advanced mode also every cell of the fact grid ([detectionRowFactsSpoken]).
 * Everything the row draws in that mode is spoken; nothing is spoken that the row does not draw.
 *
 * Pure, so it is covered by CoreComponentSemanticsTest.
 */
internal fun detectionRowSpokenSummary(
    model: DetectionRowModel,
    advanced: Boolean,
    safe: Boolean = false
): String = buildList {
    add(model.headline)
    val level = threatLevelContentDescription(model.threatLevel)
    add(if (safe) "$level, marked safe" else level)
    add(model.kindLineOrMeta)
    add(model.subtitle)
    add("Last seen ${model.timeLabel.replaceFirstChar { it.lowercase() }}")
    add(signalContentDescription(model.signal))
    if (model.confirmedThreat) add("Confirmed threat")
    if (model.seenCount > 1) add("Seen ${model.seenCount} times")
    if (model.relatedCount > 0) add("${model.relatedCount} related")
    if (model.seenAgain) add("Seen again")
    model.userNote?.let { add("Note: $it") }
    if (advanced) add(detectionRowFactsSpoken(detectionRowFacts(model)))
}.filter { it.isNotBlank() }.joinToString(". ")

// ---- Previews -------------------------------------------------------------------------------

private const val PREVIEW_NOW = 1_765_000_000_000L

private fun previewDetection(
    level: ThreatLevel,
    type: DeviceType = DeviceType.STINGRAY_IMSI,
    protocol: DetectionProtocol = DetectionProtocol.CELLULAR
) = Detection(
    id = "preview-${level.name}-${type.name}",
    timestamp = PREVIEW_NOW - 40 * 60_000L,
    lastSeenTimestamp = PREVIEW_NOW - 2 * 60_000L,
    protocol = protocol,
    detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
    deviceType = type,
    macAddress = "AA:BB:CC:11:22:33",
    ssid = "Flock-1234",
    manufacturer = "Cell: 310260-1234567",
    rssi = -61,
    signalStrength = SignalStrength.GOOD,
    threatLevel = level,
    seenCount = 4,
    fpScore = 0.12f,
    fpCategory = "LIKELY_THREAT",
    analyzedAt = PREVIEW_NOW - 60_000L,
    llmAnalyzed = level == ThreatLevel.CRITICAL,
    userNote = if (level == ThreatLevel.HIGH) "Parked outside the office again" else null,
    confirmedThreat = level == ThreatLevel.CRITICAL
)

private val previewDetections: List<Detection> = listOf(
    previewDetection(ThreatLevel.CRITICAL),
    previewDetection(ThreatLevel.HIGH, DeviceType.AIRTAG, DetectionProtocol.BLUETOOTH_LE),
    previewDetection(ThreatLevel.MEDIUM, DeviceType.FLOCK_SAFETY_CAMERA, DetectionProtocol.WIFI),
    previewDetection(ThreatLevel.LOW, DeviceType.FLOCK_SAFETY_CAMERA, DetectionProtocol.WIFI),
    previewDetection(ThreatLevel.INFO, DeviceType.AIRTAG, DetectionProtocol.BLUETOOTH_LE),
    previewDetection(ThreatLevel.HIGH)
)

private val previewModels: List<DetectionRowModel> = previewDetections.mapIndexed { index, detection ->
    val model = buildDetectionRowModel(detection, PREVIEW_NOW, relatedCount = if (index == 0) 2 else index % 2)
    when (index) {
        previewDetections.lastIndex ->
            model.copy(title = "An unusually long device title that has to ellipsize before the badge")
        // Live analysis activity (manifest 2b): one row offers Prioritize, one is queued.
        1 -> model.copy(canPrioritize = true)
        2 -> model.copy(canPrioritize = true, isQueued = true)
        else -> model
    }
}

@Composable
private fun DetectionRowGallery(darkTheme: Boolean, advanced: Boolean) {
    FlockYouTheme(darkTheme = darkTheme) {
        ProvideAdvancedMode(advancedMode = advanced) {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                    previewModels.forEachIndexed { index, model ->
                        Surface(color = MaterialTheme.colorScheme.surface) {
                            // Technical details start collapsed; the first row is opened to show
                            // the open state, and the last row has no detection, to show the
                            // model-only fallback.
                            DetectionRow(
                                model = model,
                                onClick = {},
                                detection = previewDetections.getOrNull(index)
                                    ?.takeIf { index < previewModels.lastIndex },
                                technicalDetailsInitiallyExpanded = index == 0,
                                onPrioritize = {}
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "DetectionRow dark simple", widthDp = 360)
@Composable
private fun DetectionRowDarkSimplePreview() = DetectionRowGallery(darkTheme = true, advanced = false)

@Preview(name = "DetectionRow dark advanced", widthDp = 360)
@Composable
private fun DetectionRowDarkAdvancedPreview() = DetectionRowGallery(darkTheme = true, advanced = true)

@Preview(name = "DetectionRow light simple", widthDp = 360)
@Composable
private fun DetectionRowLightSimplePreview() = DetectionRowGallery(darkTheme = false, advanced = false)

@Preview(name = "DetectionRow light advanced", widthDp = 360)
@Composable
private fun DetectionRowLightAdvancedPreview() = DetectionRowGallery(darkTheme = false, advanced = true)

@Preview(name = "DetectionRow font 1.5 simple", widthDp = 360, fontScale = 1.5f)
@Composable
private fun DetectionRowLargeFontSimplePreview() = DetectionRowGallery(darkTheme = true, advanced = false)

@Preview(name = "DetectionRow font 1.5 advanced", widthDp = 360, fontScale = 1.5f)
@Composable
private fun DetectionRowLargeFontAdvancedPreview() = DetectionRowGallery(darkTheme = true, advanced = true)

/** "SAFE" badge of a reviewed / user-marked-false-positive row (secondary container, 4.5:1 text). */
@Composable
internal fun SafeBadge() {
    Surface(
        shape = FlockTheme.shapes.xs,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Text(
            text = "SAFE",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
        )
    }
}

