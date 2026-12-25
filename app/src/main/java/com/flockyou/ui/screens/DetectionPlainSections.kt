package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.DetectionField
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.theme.FlockTheme

/** A button of the "What to do" card. At most one is [primary]. */
@Immutable
internal class StepAction(val label: String, val primary: Boolean = false, val onClick: () -> Unit)

/** Titles of the plain cards, shared with the tests. */
internal object PlainCardTitles {
    const val WHAT_TO_DO = "What to do"
    const val WHY = "Why we think so"
    const val PICKED_UP = "What your phone picked up"
    const val HOW_SURE = "How sure we are"
}

@Composable
internal fun PlainCard(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            title?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
            }
            content()
        }
    }
}

/** The two or three key facts. Wraps instead of squeezing at large text sizes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlainStatsSection(stats: List<PlainStat>, modifier: Modifier = Modifier) {
    if (stats.isEmpty()) return
    PlainCard(title = null, modifier = modifier) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            stats.forEach { stat ->
                Column(modifier = Modifier
                    .padding(end = FlockTheme.spacing.md)
                    .semantics(mergeDescendants = true) {}) {
                    Text(
                        text = stat.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stat.value,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

/** "What to do": numbered steps, then the actions that help with them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlainStepsSection(steps: List<String>, actions: List<StepAction>, modifier: Modifier = Modifier) {
    if (steps.isEmpty()) return
    PlainCard(title = PlainCardTitles.WHAT_TO_DO, modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            steps.forEachIndexed { index, step ->
                // Number and text read as one item
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    if (steps.size > 1) {
                        Text(
                            text = "${index + 1}.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = step,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        if (actions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                actions.forEach { action ->
                    val size = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                    if (action.primary) {
                        Button(onClick = action.onClick, modifier = size) { Text(action.label) }
                    } else {
                        OutlinedButton(onClick = action.onClick, modifier = size) { Text(action.label) }
                    }
                }
            }
        }
    }
}

/** Spoken form of the certainty meter: "How sure we are: Likely, 3 of 4. Not proof." */
internal fun certaintySpokenText(certainty: Certainty, note: String): String =
    "${PlainCardTitles.HOW_SURE}: ${certainty.label}, ${certainty.steps} of ${Certainty.entries.size}. $note"

/** "Why we think so": the certainty meter, then what points to it and what points away. */
@Composable
internal fun PlainWhySection(explanation: PlainExplanation, threatLevel: ThreatLevel, modifier: Modifier = Modifier) {
    PlainCard(title = PlainCardTitles.WHY, modifier = modifier) {
        CertaintyMeter(explanation.certainty, explanation.certaintyNote)
        ReasonGroup("Points to it", explanation.pointsTo, Icons.Default.ArrowUpward, threatLevel.toTextColor())
        ReasonGroup(
            "Points away from it",
            explanation.pointsAway,
            Icons.Default.ArrowDownward,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CertaintyMeter(certainty: Certainty, note: String) {
    val spoken = certaintySpokenText(certainty, note)
    Column(
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
            Text(
                text = PlainCardTitles.HOW_SURE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = certainty.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
            repeat(Certainty.entries.size) { index ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(FlockTheme.spacing.sm)
                        .clip(FlockTheme.shapes.full)
                        .background(
                            if (index < certainty.steps) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.outlineVariant
                        )
                )
            }
        }
        Text(
            text = note,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ReasonGroup(label: String, reasons: List<PlainReason>, icon: ImageVector, tint: Color) {
    if (reasons.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() }
        )
        reasons.forEach { reason ->
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = reason.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = reason.detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** "What your phone picked up": the few identifying values, copyable. */
@Composable
internal fun PlainPickedUpSection(fields: List<DetectionField>, modifier: Modifier = Modifier) {
    if (fields.isEmpty()) return
    PlainCard(title = PlainCardTitles.PICKED_UP, modifier = modifier) {
        Column {
            fields.forEach { KeyValueRow(label = it.label, value = it.value, mono = it.monospace) }
        }
    }
}
