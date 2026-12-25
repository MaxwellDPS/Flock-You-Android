@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.screens.LinkStrength
import com.flockyou.ui.screens.LinkedPatternModel
import com.flockyou.ui.screens.linkedPatternsSummary
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * How much ties a pattern together: three dots and the words. Drawn in the content colour, never in
 * a threat colour, so it is not read as a second severity.
 */
@Composable
fun LinkStrengthLabel(strength: LinkStrength, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        // Decorative: the words say the same
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
            repeat(LinkStrength.entries.size) { i ->
                val dot = Modifier.size(FlockTheme.sizes.statusDot)
                Box(
                    if (i < strength.steps) dot.background(color, FlockTheme.shapes.full)
                    else dot.border(1.dp, color, FlockTheme.shapes.full)
                )
            }
        }
        Text(text = strength.label, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * One linked pattern in a list: what it is, how serious, how strong the evidence is, why it was
 * linked. A tap opens its page. Prominent patterns ([LinkedPatternModel.prominent]) are filled with
 * their threat colour; the others have the stripe only. Text wraps and is not cut, except the kinds
 * of device.
 *
 * @param onDismiss draws the dismiss button; null leaves it out
 * @param onRestore draws "Restore" for a dismissed pattern
 */
@Composable
fun LinkedPatternCard(
    model: LinkedPatternModel,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    onRestore: (() -> Unit)? = null
) {
    val spacing = FlockTheme.spacing
    val filled = model.prominent && onRestore == null
    val content = if (filled) model.level.toOnContainerColor() else MaterialTheme.colorScheme.onSurface
    val supporting = if (filled) content else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = if (filled) model.level.toContainerColor() else MaterialTheme.colorScheme.surface,
        contentColor = content
    ) {
        Row(
            modifier = Modifier.severityStripe(model.level.toColor(), FlockTheme.sizes.severityStripe),
            verticalAlignment = Alignment.Top
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .accessibleClickable(onClickLabel = "open pattern", onClick = onOpen)
                    .semantics { contentDescription = model.spokenSummary }
                    .heightIn(min = FlockTheme.sizes.rowMinHeight)
                    .padding(start = spacing.md, top = spacing.md, bottom = spacing.md, end = spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(spacing.md)
            ) {
                Icon(
                    imageVector = model.type.toIcon(),
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Column(
                    // Everything drawn here is in the spoken summary
                    modifier = Modifier.weight(1f).clearAndSetSemantics { },
                    verticalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    Text(
                        text = model.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(text = model.reason, style = MaterialTheme.typography.bodyMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(spacing.md),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs)
                    ) {
                        ThreatBadge(
                            threatLevel = model.level,
                            compact = true,
                            // The badge has the card's own colour when the card is filled
                            modifier = if (filled) Modifier.border(1.dp, content, FlockTheme.shapes.xs) else Modifier
                        )
                        LinkStrengthLabel(model.strength)
                    }
                    Text(
                        text = "${model.countLabel}: ${model.kindsLine}",
                        style = MaterialTheme.typography.bodySmall,
                        color = supporting,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(text = model.timeLabel, style = MaterialTheme.typography.bodySmall, color = supporting)
                }
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(FlockTheme.sizes.touchTarget)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss: ${model.title}",
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                }
            }
            if (onRestore != null) {
                TextButton(
                    onClick = onRestore,
                    modifier = Modifier
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .semantics { contentDescription = "Restore: ${model.title}" }
                ) { Text("Restore") }
            }
        }
    }
}

/** "LINKED PATTERNS · 3" with "See all". */
@Composable
fun LinkedPatternsHeader(count: Int, onOpenAll: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "LINKED PATTERNS \u00b7 $count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .headingSemantics()
                .semantics { contentDescription = "Linked patterns, $count" }
        )
        TextButton(
            onClick = onOpenAll,
            modifier = Modifier.semantics { contentDescription = "See all linked patterns" }
        ) { Text("See all") }
    }
}

/**
 * The block above the Detections list. HIGH, CRITICAL and following patterns are listed one by one;
 * several others share one line that opens the full list.
 */
@Composable
fun LinkedPatternsSummary(
    patterns: List<LinkedPatternModel>,
    onOpen: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onOpenAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (patterns.isEmpty()) return
    val summary = remember(patterns) { linkedPatternsSummary(patterns) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        LinkedPatternsHeader(count = patterns.size, onOpenAll = onOpenAll)
        summary.rows.forEach { model ->
            LinkedPatternCard(
                model = model,
                onOpen = { onOpen(model.id) },
                onDismiss = { onDismiss(model.id) }
            )
        }
        if (summary.rolledUp > 0) RolledUpRow(count = summary.rolledUp, afterOthers = summary.rows.isNotEmpty(), onClick = onOpenAll)
    }
}

@Composable
private fun RolledUpRow(count: Int, afterOthers: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .clip(FlockTheme.shapes.md)
                .accessibleClickable(onClickLabel = "see all linked patterns", onClick = onClick)
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = rolledUpLabel(count, afterOthers),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** "3 more, rated medium or lower"; "more" only below other cards. Pure. */
internal fun rolledUpLabel(count: Int, afterOthers: Boolean): String =
    if (afterOthers) "$count more, rated medium or lower" else "$count patterns, rated medium or lower"

// ==================== PREVIEWS ====================

internal val previewPatterns: List<LinkedPatternModel> = listOf(
    LinkedPatternModel(
        "a", CorrelationType.FOLLOWING_PATTERN, ThreatLevel.HIGH, LinkStrength.STRONG,
        "A device may be following you", "Seen at 4 places where you were, over 41 minutes",
        "1 detection", "Tile Tracker", "Last seen 2m ago", prominent = true
    ),
    LinkedPatternModel(
        "b", CorrelationType.IMSI_CATCHER_COMBO, ThreatLevel.CRITICAL, LinkStrength.MODERATE,
        "Possible fake cell tower with GPS interference", "Cell network and satellite trouble within 3 minutes",
        "2 detections", "Cell Site Simulator, GNSS Jammer", "Last seen just now", prominent = true
    ),
    LinkedPatternModel(
        "c", CorrelationType.SPATIAL_CLUSTERING, ThreatLevel.MEDIUM, LinkStrength.WEAK,
        "Several devices in one area", "Recorded in one area",
        "14 detections", "Surveillance Camera with a very long product name × 6, Ring Doorbell × 4, Body Camera and 3 other kinds",
        "Last seen 9m ago", prominent = false
    )
)

@Composable
private fun PatternSummaryPreviewContent() {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)) {
            LinkedPatternsSummary(previewPatterns, onOpen = {}, onDismiss = {}, onOpenAll = {})
            LinkedPatternsSummary(
                previewPatterns.take(1) + previewPatterns[2] + previewPatterns[2].copy(id = "d"),
                onOpen = {}, onDismiss = {}, onOpenAll = {}
            )
        }
    }
}

@Preview(name = "Linked patterns summary - dark", widthDp = 390)
@Composable
private fun PatternSummaryDarkPreview() {
    FlockYouTheme { PatternSummaryPreviewContent() }
}

@Preview(name = "Linked patterns summary - light", widthDp = 390)
@Composable
private fun PatternSummaryLightPreview() {
    FlockYouTheme(darkTheme = false) { PatternSummaryPreviewContent() }
}

@Preview(name = "Linked patterns summary - 320dp, font scale 2", widthDp = 320, fontScale = 2f)
@Composable
private fun PatternSummaryLargeFontPreview() {
    FlockYouTheme { PatternSummaryPreviewContent() }
}
