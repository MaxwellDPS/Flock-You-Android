package com.flockyou.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.FlockTheme

/** `contentType` of [DetectionStackRow] items in lazy lists. */
const val DETECTION_STACK_CONTENT_TYPE = "detection_stack"

/**
 * Several detections that read the same, as one row (rules: ui/screens/DetectionStacks.kt).
 *
 * @property id unique in the list; holds no name or address
 * @property threatLevel the level every member has
 * @property timeLabel when the most recently heard member was last seen
 * @property recentLine how many members were heard in the last minutes
 * @property noteLine what the count does not say, or null
 * @property safe the user judged all of them (dimmed like their rows)
 */
@Immutable
data class DetectionStackModel(
    val id: String,
    val title: String,
    val count: Int,
    val threatLevel: ThreatLevel,
    val protocol: DetectionProtocol,
    val deviceType: DeviceType,
    val timeLabel: String,
    val recentLine: String,
    val noteLine: String? = null,
    val safe: Boolean = false
) {
    val headline: String get() = "$title × $count"

    /** Everything the row draws, as one sentence list for TalkBack. */
    val spokenSummary: String
        get() = listOfNotNull(
            "$count detections: $title",
            if (safe) "Marked safe" else threatLevelContentDescription(threatLevel),
            recentLine,
            "Last seen $timeLabel",
            noteLine
        ).joinToString(". ")
}

/** The closed or open head of a stack. The members are drawn by the list, below it. */
@Composable
fun DetectionStackRow(
    model: DetectionStackModel,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = FlockTheme.spacing
    Row(
        modifier = modifier
            .fillMaxWidth()
            .severityStripe(model.threatLevel.toColor(), FlockTheme.sizes.severityStripe)
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "Hide the separate entries" else "Show the separate entries",
                onClick = onToggle
            )
            .semantics { contentDescription = model.spokenSummary }
            .expandableSemantics(expanded)
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(horizontal = spacing.lg, vertical = spacing.md)
    ) {
        Row(
            modifier = Modifier.weight(1f).clearAndSetSemantics { },
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            ProtocolTile(protocol = model.protocol, deviceType = model.deviceType)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
                Text(
                    text = model.headline,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = model.recentLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                model.noteLine?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                if (model.safe) SafeBadge() else ThreatBadge(threatLevel = model.threatLevel, compact = true)
                Text(
                    text = model.timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
            }
        }
    }
}
