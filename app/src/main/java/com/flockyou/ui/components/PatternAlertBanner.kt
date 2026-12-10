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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme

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
 */
@Composable
fun PatternAlertBanner(
    correlatedThreats: List<CorrelatedThreat>,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (correlatedThreats.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Section header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "PATTERN ALERTS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.2f)
            ) {
                Text(
                    text = "${correlatedThreats.size}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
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
                        contentDescription = typeLabel,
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
                        color = threatColor
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    // Severity badge
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = threatColor.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = correlatedThreat.combinedThreatLevel.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = threatColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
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
                        contentPadding = PaddingValues(horizontal = FlockTheme.spacing.xs)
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
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                    contentDescription = "Dismiss",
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
