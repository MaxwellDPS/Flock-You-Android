package com.flockyou.ui.components

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.util.CopyText

/** Blocks and lines of the analysis shown before "Show more": its title and first paragraph. */
private const val COLLAPSED_BLOCKS = 2
private const val COLLAPSED_LINES = 3

/**
 * Banner card shown at the top of the detection list when cross-detection
 * pattern analysis has found correlated threats (coordinated surveillance,
 * following patterns, IMSI catcher combos, etc.).
 *
 * Each correlated threat is shown as a dismissible colored banner with
 * pattern type icon, description, affected detection count, and severity.
 *
 * [compact] draws the Detections design's linked banner instead (docs/ui-rework/designs/Detections.dc.html):
 * "N detections look linked: ... View". Nothing is dropped: type, combined level and score label stay on the
 * banner, and the analysis is one tap away ("Details"). [onView] (when given) adds the "View" action.
 */
@Composable
fun PatternAlertBanner(
    correlatedThreats: List<CorrelatedThreat>,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onView: ((String) -> Unit)? = null
) {
    if (correlatedThreats.isEmpty()) return

    if (compact) {
        CompactPatternAlerts(
            correlatedThreats = correlatedThreats,
            onDismiss = onDismiss,
            onView = onView,
            modifier = modifier
        )
        return
    }

    // The header is tinted with the highest combined level among the alerts, not with fy-error.
    val highestLevel = remember(correlatedThreats) {
        correlatedThreats.maxBy { it.combinedThreatLevel.severity }.combinedThreatLevel
    }
    val headerColors = FlockTheme.colors.threat(highestLevel)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        // Section header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = headerColors.accent,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
            Text(
                text = "PATTERN ALERTS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = headerColors.text,
                modifier = Modifier.headingSemantics()
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
            Surface(
                shape = FlockTheme.shapes.full,
                color = headerColors.container,
                contentColor = headerColors.onContainer,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = countContentDescription(correlatedThreats.size, "pattern alert", "pattern alerts")
                }
            ) {
                Text(
                    text = "${correlatedThreats.size}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = headerColors.onContainer,
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
                )
            }
        }

        // Individual alert cards
        correlatedThreats.forEach { threat ->
            PatternAlertCard(
                correlatedThreat = threat,
                onDismiss = { onDismiss(threat.id) }
            )
        }
    }
}

@Composable
private fun PatternAlertCard(
    correlatedThreat: CorrelatedThreat,
    onDismiss: () -> Unit
) {
    val threatColor = correlatedThreat.combinedThreatLevel.toColor()
    val icon = correlatedThreat.correlationType.toIcon()
    val typeLabel = correlatedThreat.correlationType.toLabel()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = threatColor.copy(alpha = 0.1f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Pattern type icon
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = threatColor.copy(alpha = 0.2f),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        // Decorative: the title next to it reads the type
                        contentDescription = null,
                        tint = threatColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = typeLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        // Text role of the level (4.5:1); the accent is for icons and graphics only
                        color = FlockTheme.colors.threat(correlatedThreat.combinedThreatLevel).text,
                        modifier = Modifier.headingSemantics()
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    // Shared severity badge: glyph + word, spoken as "Threat level: High"
                    ThreatBadge(threatLevel = correlatedThreat.combinedThreatLevel, compact = true)
                }

                Spacer(modifier = Modifier.height(4.dp))

                // The analysis is written in a small markdown subset (headings, bullets, bold).
                // Collapsed: its title and first paragraph. Device names stay plain text.
                var showAll by rememberSaveable(correlatedThreat.id) { mutableStateOf(false) }
                val literals = remember(correlatedThreat) { correlatedThreat.attackerControlledText() }
                val blockCount = remember(correlatedThreat.analysis, literals) {
                    parseMarkdownLite(correlatedThreat.analysis, literals).size
                }
                MarkdownLiteText(
                    text = correlatedThreat.analysis,
                    literals = literals,
                    maxBlocks = if (showAll) Int.MAX_VALUE else COLLAPSED_BLOCKS,
                    maxLinesPerBlock = if (showAll) Int.MAX_VALUE else COLLAPSED_LINES
                )
                if (blockCount > COLLAPSED_BLOCKS) {
                    TextButton(
                        onClick = { showAll = !showAll },
                        contentPadding = PaddingValues(horizontal = FlockTheme.spacing.xs),
                        modifier = Modifier.expandableSemantics(showAll)
                    ) {
                        Text(
                            text = if (showAll) "Show less" else "Show more",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                }

                // What the alert rests on. The score is never shown without its basis.
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) { },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.DeviceHub,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlockTheme.sizes.iconXs)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                    Text(
                        text = correlatedThreat.scoreLabel(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Dismiss button
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(com.flockyou.ui.theme.FlockTheme.sizes.touchTarget)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss pattern alert",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

// toIcon() is defined in IncidentCard.kt as a public extension on CorrelationType

/**
 * Get human-readable label for correlation type
 */
private fun CorrelationType.toLabel(): String = this.displayName

/** "2 detections look linked: Coordinated surveillance, 1 min apart". Pure. */
internal fun linkedBannerText(detectionCount: Int, typeLabel: String, timeSpan: String): String {
    val span = when (timeSpan) {
        "Single event" -> null
        "< 1 min" -> "under 1 min apart"
        else -> timeSpan.removeSuffix(" span") + " apart"
    }
    val head = "${CopyText.count(detectionCount, "detection")} look${if (detectionCount == 1) "s" else ""} linked: $typeLabel"
    return if (span == null) head else "$head, $span"
}

@Composable
private fun CompactPatternAlerts(
    correlatedThreats: List<CorrelatedThreat>,
    onDismiss: (String) -> Unit,
    onView: ((String) -> Unit)?,
    modifier: Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        if (correlatedThreats.size > 1) {
            // The count of pattern alerts, as the full banner's header shows it.
            Text(
                text = "LINKED PATTERNS \u00b7 ${correlatedThreats.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .headingSemantics()
                    .semantics {
                        contentDescription = "Linked patterns, " +
                            countContentDescription(correlatedThreats.size, "alert", "alerts")
                    }
            )
        }
        correlatedThreats.forEach { threat ->
            CompactPatternAlertCard(
                correlatedThreat = threat,
                onDismiss = { onDismiss(threat.id) },
                onView = onView?.let { view -> { view(threat.id) } }
            )
        }
    }
}

@Composable
private fun CompactPatternAlertCard(
    correlatedThreat: CorrelatedThreat,
    onDismiss: () -> Unit,
    onView: (() -> Unit)?
) {
    val colors = FlockTheme.colors.threatInfo
    val typeLabel = correlatedThreat.correlationType.toLabel()
    val text = remember(correlatedThreat) {
        linkedBannerText(
            detectionCount = correlatedThreat.detections.size,
            typeLabel = typeLabel,
            timeSpan = correlationTimeSpanLabel(correlatedThreat.detections)
        )
    }
    var showAnalysis by rememberSaveable(correlatedThreat.id) { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.lg,
        color = colors.container,
        contentColor = colors.onContainer
    ) {
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.xs,
                top = FlockTheme.spacing.sm,
                bottom = FlockTheme.spacing.sm
            )
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = correlatedThreat.correlationType.toIcon(),
                    // Decorative: the banner text names the type
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                if (onView != null) {
                    TextButton(
                        onClick = onView,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onContainer),
                        // Outside the button's own clickable, so this label is the one spoken
                        modifier = Modifier.semantics { onClick(label = "Open incident") { onView(); true } }
                    ) {
                        Text(text = "View", style = MaterialTheme.typography.labelLarge)
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(FlockTheme.sizes.touchTarget)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss linked pattern",
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                }
            }
            // Severity, score basis and the analysis: kept from the full banner.
            Row(
                modifier = Modifier.padding(start = FlockTheme.sizes.iconMd + FlockTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                ThreatBadge(threatLevel = correlatedThreat.combinedThreatLevel, compact = true)
                Text(
                    text = correlatedThreat.scoreLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { showAnalysis = !showAnalysis },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onContainer),
                    contentPadding = PaddingValues(horizontal = FlockTheme.spacing.sm),
                    modifier = Modifier.expandableSemantics(showAnalysis)
                ) {
                    Text(
                        text = if (showAnalysis) "Hide details" else "Details",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            AnimatedVisibility(visible = showAnalysis) {
                val literals = remember(correlatedThreat) { correlatedThreat.attackerControlledText() }
                Column(
                    modifier = Modifier.padding(
                        start = FlockTheme.sizes.iconMd + FlockTheme.spacing.md,
                        end = FlockTheme.spacing.md,
                        top = FlockTheme.spacing.xs
                    )
                ) {
                    MarkdownLiteText(text = correlatedThreat.analysis, literals = literals)
                }
            }
        }
    }
}
