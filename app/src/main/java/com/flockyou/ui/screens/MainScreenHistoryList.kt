package com.flockyou.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ElevatedAssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.countContentDescription
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

// groupDetectionsByTime / timeGroupHeaderKeys live in DetectionListArrangement.kt.

/** Threat score from which a group header draws the critical (error) dot. */
private const val GROUP_DOT_CRITICAL_SCORE = 90

/** Threat score from which a group header draws a dot at all (high). */
private const val GROUP_DOT_HIGH_SCORE = 70

/**
 * Spoken text of a day group header, with the colour dot put into words:
 * "Today, 5 detections, includes critical". The upper-case display label is spoken in sentence
 * case so TalkBack does not spell it. Pure.
 */
internal fun timeGroupHeaderDescription(label: String, count: Int, highestThreat: Int): String {
    val spokenLabel = label.lowercase(Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }
    val base = "$spokenLabel, ${countContentDescription(count, "detection", "detections")}"
    return when {
        highestThreat >= GROUP_DOT_CRITICAL_SCORE -> "$base, includes critical"
        highestThreat >= GROUP_DOT_HIGH_SCORE -> "$base, includes high"
        else -> base
    }
}

/** Severity a day group header shows (critical, high or none), from the group's highest threat score. Pure. */
internal fun timeGroupHeaderLevel(highestThreat: Int): ThreatLevel? = when {
    highestThreat >= GROUP_DOT_CRITICAL_SCORE -> ThreatLevel.CRITICAL
    highestThreat >= GROUP_DOT_HIGH_SCORE -> ThreatLevel.HIGH
    else -> null
}

/** Spoken text of [ListOrderPill]. */
internal const val LIST_ORDER_PILL_DESCRIPTION = "New activity. Update list order"

/**
 * Sticky header for time-grouped detection list.
 */
@Composable
internal fun TimeGroupHeader(
    label: String,
    count: Int,
    highestThreat: Int
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.95f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // One heading node; the count and the colour dot are spoken as words.
                .clearAndSetSemantics {
                    heading()
                    contentDescription = timeGroupHeaderDescription(label, count, highestThreat)
                }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "$count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
            val groupLevel = timeGroupHeaderLevel(highestThreat)
            if (groupLevel != null) {
                // Dot in the severity token colour plus the shared glyph + word badge, so the group's
                // severity is never shown by colour alone. Both are cleared from semantics above; the
                // heading's description says "includes critical/high".
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Box(
                    modifier = Modifier
                        .size(FlockTheme.sizes.statusDot)
                        .clip(FlockTheme.shapes.full)
                        .background(groupLevel.toColor())
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                ThreatBadge(threatLevel = groupLevel, compact = true)
            }
        }
    }
}

/**
 * Offered over the history list when its order has fallen behind the sorted order. Rows do
 * not move by themselves (see StableListOrder.kt); tapping this applies the sorted order.
 */
@Composable
internal fun ListOrderPill(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.padding(top = FlockTheme.spacing.sm)
    ) {
        ElevatedAssistChip(
            onClick = onClick,
            // Announced once when it appears (the order really fell behind).
            modifier = Modifier.semantics {
                contentDescription = LIST_ORDER_PILL_DESCRIPTION
                liveRegion = LiveRegionMode.Polite
            },
            label = { Text("New activity \u00b7 Update order") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
            }
        )
    }
}
