package com.flockyou.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.theme.FlockFonts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.util.CopyText
import java.text.SimpleDateFormat
import java.util.*

/**
 * Card that groups multiple related detections into a single incident.
 * Shows the correlation type, combined threat level, constituent detections,
 * time span, cross-protocol indicators, and actionable recommendations.
 */
/** Members an incident card lists: all of them except [hiddenMemberIds]. Order is kept. Pure. */
internal fun incidentListedMembers(members: List<Detection>, hiddenMemberIds: Set<String>): List<Detection> =
    if (hiddenMemberIds.isEmpty()) members else members.filterNot { it.id in hiddenMemberIds }

/** "3 quieted trackers not listed. ..." under the member list, or null when none is left out. Pure. */
internal fun incidentHiddenMembersLabel(hidden: Int): String? = when {
    hidden <= 0 -> null
    hidden == 1 -> "1 quieted tracker not listed. Use Show in the filter bar to see it."
    else -> "$hidden quieted trackers not listed. Use Show in the filter bar to see them."
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncidentCard(
    correlatedThreat: CorrelatedThreat,
    onDetectionClick: (Detection) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMemberIds: Set<String> = emptySet()
) {
    // Collapsed by default in both modes; the card opens when tapped.
    var expanded by rememberSaveable(correlatedThreat.id) { mutableStateOf(false) }
    val threatColor = correlatedThreat.combinedThreatLevel.toColor()
    val dateFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    // Time span and cross-protocol indicators (derived once per threat, not per frame)
    val timeSpan = remember(correlatedThreat) { correlationTimeSpanLabel(correlatedThreat.detections) }
    val protocols = remember(correlatedThreat) { correlatedThreat.detections.map { it.protocol }.distinct() }

    Card(
        // Spoken as a button that opens/closes the incident, with its expanded state. This semantics block sits
        // outside the Card's own clickable, so its click label wins; the action is the same toggle.
        modifier = modifier
            .fillMaxWidth()
            .spokenClickLabel(if (expanded) "Hide incident details" else "Show incident details") { expanded = !expanded }
            .expandableSemantics(expanded),
        colors = CardDefaults.cardColors(
            containerColor = threatColor.copy(alpha = 0.08f)
        ),
        shape = RoundedCornerShape(16.dp),
        onClick = { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header row: icon + type + threat badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Correlation type icon
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = threatColor.copy(alpha = 0.15f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = correlatedThreat.correlationType.toIcon(),
                            contentDescription = null,
                            tint = threatColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = correlatedThreat.correlationType.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${CopyText.count(correlatedThreat.detections.size, "detection")} \u00b7 $timeSpan",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Threat badge (spoken as "Threat level: High", not the constant name)
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = threatColor.copy(alpha = 0.2f),
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = threatLevelContentDescription(correlatedThreat.combinedThreatLevel)
                    }
                ) {
                    Text(
                        text = correlatedThreat.combinedThreatLevel.name,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = threatColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Analysis text
            // Markdown subset (headings, bullets, bold); device names stay plain text.
            val literals = remember(correlatedThreat) { correlatedThreat.attackerControlledText() }
            MarkdownLiteText(
                text = correlatedThreat.analysis,
                literals = literals,
                maxBlocks = if (expanded) Int.MAX_VALUE else 2,
                maxLinesPerBlock = if (expanded) Int.MAX_VALUE else 2
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Protocol chips + confidence
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    protocols.forEach { protocol ->
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = protocol.name,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FlockFonts.Mono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            // The score is never shown without what it rests on.
            Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
            Text(
                text = correlatedThreat.scoreLabel(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Expanded section: constituent detections + recommendations
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column {
                    Spacer(modifier = Modifier.height(10.dp))
                    Divider(color = threatColor.copy(alpha = 0.2f))
                    Spacer(modifier = Modifier.height(10.dp))

                    // Constituent detections
                    Text(
                        text = "RELATED DETECTIONS",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    // Quieted trackers (QuietTrackerPolicy) stay out of the member list, as they
                    // stay out of the history list; the line below says how many and how to see them.
                    val listed = remember(correlatedThreat, hiddenMemberIds) {
                        incidentListedMembers(correlatedThreat.detections, hiddenMemberIds)
                    }
                    listed.forEach { detection ->
                        CompactDetectionItem(
                            detection = detection,
                            dateFormat = dateFormat,
                            onClick = { onDetectionClick(detection) }
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    incidentHiddenMembersLabel(correlatedThreat.detections.size - listed.size)?.let { label ->
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    // Recommendations
                    if (correlatedThreat.recommendations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "RECOMMENDATIONS",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        correlatedThreat.recommendations.forEach { rec ->
                            Row(
                                modifier = Modifier.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = threatColor
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = rec,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                )
                            }
                        }
                    }

                    // Metadata
                    correlatedThreat.metadata?.let { meta ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            meta.locationCount?.let {
                                MetadataChip(label = CopyText.count(it, "location"))
                            }
                            correlatedThreat.spatialProximity?.let {
                                MetadataChip(label = "${it.toInt()}m radius")
                            }
                            meta.trackerCount?.let {
                                MetadataChip(label = CopyText.count(it, "tracker"))
                            }
                        }
                    }

                    // Advanced mode: the correlation's own figures and every remaining field.
                    IncidentTechnicalDetails(correlatedThreat)
                }
            }

            // Expand indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    // Decorative: the card's click label and expanded state say this
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * Compact single-line detection item within an incident card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactDetectionItem(
    detection: Detection,
    dateFormat: SimpleDateFormat,
    onClick: () -> Unit
) {
    val threatColor = detection.threatLevel.toColor()

    Surface(
        // Outside the Surface's own clickable, so TalkBack says "Double-tap to open detection".
        modifier = Modifier
            .fillMaxWidth()
            .spokenClickLabel("Open detection", onClick),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Threat dot: its colour is the level, so it carries the level as text for TalkBack
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(threatColor)
                    .semantics { contentDescription = threatLevelContentDescription(detection.threatLevel) }
            )
            Spacer(modifier = Modifier.width(8.dp))

            // Device type + name
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = detection.deviceType.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = detectionIdentifierLine(detection),
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Score + time
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${detection.threatScore}/100",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FlockFonts.Mono,
                    color = threatColor
                )
                Text(
                    text = dateFormat.format(Date(detection.timestamp)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Gives the click of a Material component that has no onClickLabel parameter (Card / Surface onClick) a spoken
 * label. Put it in the component's modifier: this semantics node is outside the component's own clickable, so its
 * label wins; [action] must be the component's own onClick.
 */
private fun Modifier.spokenClickLabel(label: String, action: () -> Unit): Modifier =
    semantics { onClick(label = label) { action(); true } }

@Composable
private fun MetadataChip(label: String) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** Fields of [CorrelatedThreat] that already have a bespoke row on the card. */
private val INCIDENT_BESPOKE_KEYS = setOf("detections", "analysis", "recommendations")

/**
 * "Technical details" of an incident (manifest 2c, 15b): correlation score and time window, the ids involved,
 * then every other field of the [CorrelatedThreat] (metadata included) through [RawFieldsSection]. Advanced only.
 */
@Composable
private fun IncidentTechnicalDetails(correlatedThreat: CorrelatedThreat) {
    val detectionIds = remember(correlatedThreat) { correlatedThreat.detections.joinToString("\n") { it.id } }
    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        KeyValueRow(label = "Correlation score", value = correlationScoreValue(correlatedThreat.correlationScore))
        KeyValueRow(label = "Time window", value = correlationTimeWindowValue(correlatedThreat.timeWindow))
        KeyValueRow(label = "Correlation id", value = correlatedThreat.id)
        KeyValueRow(label = "Correlation type", value = correlatedThreat.correlationType.name)
        KeyValueRow(label = "Combined threat level", value = correlatedThreat.combinedThreatLevel.name)
        KeyValueRow(label = "Detection ids", value = detectionIds)
        RawFieldsSection(obj = correlatedThreat, excludeKeys = INCIDENT_BESPOKE_KEYS)
    }
}

/** "0.823 (82%)": the raw 0..1 score and its percentage. */
internal fun correlationScoreValue(score: Float): String =
    String.format(Locale.ROOT, "%.3f (%d%%)", score, (score.coerceIn(0f, 1f) * 100).toInt())

/** "300000 ms (5m 0s)": the raw window and a readable form. */
internal fun correlationTimeWindowValue(windowMs: Long): String {
    val totalSeconds = windowMs / 1000
    val readable = when {
        totalSeconds < 60 -> "${totalSeconds}s"
        totalSeconds < 3600 -> "${totalSeconds / 60}m ${totalSeconds % 60}s"
        else -> "${totalSeconds / 3600}h ${(totalSeconds % 3600) / 60}m"
    }
    return "$windowMs ms ($readable)"
}

/** "< 1 min", "12m span", "2h 5m span", or "Single event" when fewer than two detections. */
internal fun correlationTimeSpanLabel(detections: List<Detection>): String {
    if (detections.size < 2) return "Single event"
    val durationMin = (detections.maxOf { it.timestamp } - detections.minOf { it.timestamp }) / 60_000
    return when {
        durationMin < 1 -> "< 1 min"
        durationMin < 60 -> "${durationMin}m span"
        else -> "${durationMin / 60}h ${durationMin % 60}m span"
    }
}

/**
 * Icon for each correlation type, used by both IncidentCard and PatternAlertBanner.
 */
fun CorrelationType.toIcon() = when (this) {
    CorrelationType.IMSI_CATCHER_COMBO -> Icons.Default.CellTower
    CorrelationType.FOLLOWING_PATTERN -> Icons.Default.PersonSearch
    CorrelationType.COORDINATED_SURVEILLANCE -> Icons.Default.Groups
    CorrelationType.TRACKER_NETWORK -> Icons.Default.Sensors
    CorrelationType.SPATIAL_CLUSTERING -> Icons.Default.LocationOn
    CorrelationType.TIMING_CORRELATION -> Icons.Default.Schedule
    CorrelationType.MULTI_BAND_JAMMING -> Icons.Default.Warning
}
