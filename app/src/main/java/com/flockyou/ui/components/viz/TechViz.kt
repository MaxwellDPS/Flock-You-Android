package com.flockyou.ui.components.viz

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.severityStripe
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer
import kotlin.math.abs

/*
 * Renderers for the TechModel blocks. Tokens only (design-system/ADOPTION.md): colours come from the threat,
 * signal and status scales, sizes from FlockTheme. Meaning never rests on colour: every band, flag and chip also
 * carries its word, and each block is one TalkBack node that reads its value.
 */

// region Tone -> token

/** Accent colour of a tone (stripes, marks, icons; 3:1 on the surfaces). */
@Composable
@ReadOnlyComposable
fun TechTone.accent(): Color = when (this) {
    TechTone.CRITICAL -> FlockTheme.colors.threat(ThreatLevel.CRITICAL).accent
    TechTone.HIGH -> FlockTheme.colors.threat(ThreatLevel.HIGH).accent
    TechTone.MEDIUM -> FlockTheme.colors.threat(ThreatLevel.MEDIUM).accent
    TechTone.LOW -> FlockTheme.colors.threat(ThreatLevel.LOW).accent
    TechTone.INFO -> FlockTheme.colors.threat(ThreatLevel.INFO).accent
    TechTone.GOOD -> FlockTheme.colors.statusActive
    TechTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    TechTone.SIGNAL_EXCELLENT -> FlockTheme.colors.signal(SignalStrength.EXCELLENT)
    TechTone.SIGNAL_GOOD -> FlockTheme.colors.signal(SignalStrength.GOOD)
    TechTone.SIGNAL_MEDIUM -> FlockTheme.colors.signal(SignalStrength.MEDIUM)
    TechTone.SIGNAL_WEAK -> FlockTheme.colors.signal(SignalStrength.WEAK)
    TechTone.SIGNAL_VERY_WEAK -> FlockTheme.colors.signal(SignalStrength.VERY_WEAK)
}

/** Text colour of a tone (4.5:1 on the surfaces). Threat tones use their text role; the rest read as accent. */
@Composable
@ReadOnlyComposable
fun TechTone.text(): Color = when (this) {
    TechTone.CRITICAL -> FlockTheme.colors.threat(ThreatLevel.CRITICAL).text
    TechTone.HIGH -> FlockTheme.colors.threat(ThreatLevel.HIGH).text
    TechTone.MEDIUM -> FlockTheme.colors.threat(ThreatLevel.MEDIUM).text
    TechTone.LOW -> FlockTheme.colors.threat(ThreatLevel.LOW).text
    TechTone.INFO -> FlockTheme.colors.threat(ThreatLevel.INFO).text
    TechTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
    else -> accent()
}

// endregion

// region Groups

/**
 * Draws [groups] one after another: a heading per group, its blocks [FlockTheme.spacing.md] apart, and a divider
 * between groups.
 */
@Composable
fun TechGroups(groups: List<TechGroup>, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)) {
        groups.forEachIndexed { index, group ->
            if (index > 0) Divider(color = MaterialTheme.colorScheme.outlineVariant)
            TechGroupView(group)
        }
    }
}

@Composable
fun TechGroupView(group: TechGroup, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
        Text(
            text = group.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.headingSemantics()
        )
        group.blocks.forEach { TechBlockView(it) }
    }
}

@Composable
fun TechBlockView(block: TechBlock, modifier: Modifier = Modifier) {
    when (block) {
        is TechBlock.Gauge -> TechGauge(block, modifier)
        is TechBlock.Stats -> TechStats(block, modifier)
        is TechBlock.Flags -> TechFlags(block, modifier)
        is TechBlock.Chain -> TechChain(block, modifier)
        is TechBlock.Chips -> TechChips(block, modifier)
        is TechBlock.Contributions -> TechContributions(block, modifier)
        is TechBlock.Distribution -> TechDistribution(block, modifier)
        is TechBlock.Span -> TechSpan(block, modifier)
        is TechBlock.Note -> TechNote(block, modifier)
        is TechBlock.Bullets -> TechBullets(block, modifier)
        is TechBlock.Fields -> Column(modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
            block.rows.forEach { (label, value) -> KeyValueRow(label = label, value = value) }
        }
    }
}

// endregion

// region Blocks

@Composable
private fun BlockLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

/**
 * Banded scale: each band drawn in its tone (the band holding the value at full strength, the rest faded), a
 * marker at the value, band words under the track, and the value in the band's text colour.
 */
@Composable
fun TechGauge(gauge: TechBlock.Gauge, modifier: Modifier = Modifier) {
    val band = gauge.band
    val tone = band?.tone ?: TechTone.NEUTRAL
    val span = (gauge.max - gauge.min).takeIf { it > 0f } ?: 1f
    val fraction = ((gauge.value - gauge.min) / span).coerceIn(0f, 1f)
    val description = buildString {
        append(gauge.label).append(", ").append(gauge.valueText)
        band?.let { append(", ").append(it.label) }
        append(". Scale ").append(gauge.bands.joinToString(", ") { it.label })
    }
    val faded = FlockTheme.opacity.tint
    val bandColors = gauge.bands.map { it.tone.accent() to (it == band) }
    val markerColor = MaterialTheme.colorScheme.onSurface
    val trackHeight = 8.dp
    val markerHeight = 16.dp

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            BlockLabel(gauge.label, Modifier.weight(1f))
            Text(
                text = gauge.valueText,
                style = FlockTheme.typography.dataMedium,
                fontWeight = FontWeight.Bold,
                color = tone.text()
            )
            band?.takeUnless { gauge.valueText.contains(it.label, ignoreCase = true) }?.let {
                Text(
                    text = " · ${it.label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = tone.text()
                )
            }
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(markerHeight)
        ) {
            val top = (size.height - trackHeight.toPx()) / 2f
            val h = trackHeight.toPx()
            val gap = 2.dp.toPx()
            gauge.bands.forEachIndexed { i, b ->
                val x0 = ((b.from - gauge.min) / span).coerceIn(0f, 1f) * size.width
                val x1 = ((b.to - gauge.min) / span).coerceIn(0f, 1f) * size.width
                val (color, active) = bandColors[i]
                val w = (x1 - x0 - if (i < gauge.bands.lastIndex) gap else 0f).coerceAtLeast(0f)
                drawRoundRect(
                    color = if (active) color else color.copy(alpha = faded),
                    topLeft = Offset(x0, top),
                    size = Size(w, h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2f)
                )
            }
            // Marker: a bar across the track with a notch above it
            val x = fraction * size.width
            val mw = 3.dp.toPx()
            drawRect(markerColor, topLeft = Offset(x - mw / 2f, 0f), size = Size(mw, size.height))
        }
        if (gauge.bands.size in 2..5) {
            BandLabels(gauge)
        }
        gauge.caption?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Band words placed under their segment; each is only drawn when it fits. */
@Composable
private fun BandLabels(gauge: TechBlock.Gauge) {
    val span = (gauge.max - gauge.min).takeIf { it > 0f } ?: 1f
    val active = gauge.band
    Row(modifier = Modifier.fillMaxWidth()) {
        gauge.bands.forEach { b ->
            val weight = ((b.to - b.from) / span).coerceAtLeast(0.01f)
            // A word that does not fit its segment is hidden, never clipped; the value line names the band anyway
            var fits by remember(b.label) { mutableStateOf(true) }
            Text(
                text = b.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (b == active) FontWeight.Bold else FontWeight.Normal,
                color = if (b == active) b.tone.text() else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
                textAlign = TextAlign.Center,
                onTextLayout = { fits = !it.hasVisualOverflow },
                modifier = Modifier
                    .weight(weight)
                    .alpha(if (fits) 1f else 0f)
            )
        }
    }
}

/** Tiles: value large in mono, label under it. Wraps to as many rows as needed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TechStats(stats: TechBlock.Stats, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        stats.items.forEach { stat ->
            Surface(
                shape = FlockTheme.shapes.sm,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .widthIn(min = 96.dp)
                    .clearAndSetSemantics { contentDescription = "${stat.label}: ${stat.value}" }
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                ) {
                    Text(
                        text = stat.value,
                        style = MaterialTheme.typography.titleMedium.merge(FlockTheme.typography.dataMedium)
                            .copy(fontSize = MaterialTheme.typography.titleMedium.fontSize),
                        fontWeight = FontWeight.SemiBold,
                        color = stat.tone.text()
                    )
                    Text(
                        text = stat.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Yes/no chips: a set flag is filled in its tone with an icon; an unset one is outlined and muted. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TechFlags(flags: TechBlock.Flags, modifier: Modifier = Modifier) {
    // Set flags first: they are the ones that explain the finding
    val ordered = flags.items.sortedByDescending { it.on }
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        ordered.forEach { flag -> FlagChip(flag) }
    }
}

@Composable
private fun FlagChip(flag: TechFlag) {
    val description = "${flag.label}: ${if (flag.on) "yes" else "no"}"
    if (flag.on) {
        val color = flag.onTone.accent()
        Surface(
            shape = FlockTheme.shapes.sm,
            color = color.tintedContainer(),
            modifier = Modifier.clearAndSetSemantics { contentDescription = description }
        ) {
            ChipContent(
                icon = when (flag.onTone) {
                    TechTone.GOOD -> Icons.Filled.CheckCircle
                    TechTone.INFO, TechTone.NEUTRAL -> Icons.Filled.Info
                    else -> Icons.Filled.Warning
                },
                iconTint = color,
                text = flag.label,
                textColor = flag.onTone.text(),
                bold = true
            )
        }
    } else {
        Box(
            modifier = Modifier
                .clip(FlockTheme.shapes.sm)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, FlockTheme.shapes.sm)
                .clearAndSetSemantics { contentDescription = description }
        ) {
            ChipContent(
                icon = Icons.Filled.Remove,
                iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                text = flag.label,
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                bold = false
            )
        }
    }
}

@Composable
private fun ChipContent(
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    iconTint: Color,
    text: String,
    textColor: Color,
    bold: Boolean,
    mono: Boolean = false
) {
    Row(
        modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(FlockTheme.sizes.iconXs))
        }
        Text(
            text = text,
            style = if (mono) FlockTheme.typography.dataSmall else MaterialTheme.typography.labelMedium,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor
        )
    }
}

/** Steps as pills joined by arrows; the last step is the current state and carries the tone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TechChain(chain: TechBlock.Chain, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = "${chain.label}: " +
                    if (chain.steps.isEmpty()) "none" else chain.steps.joinToString(", then ")
            },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        BlockLabel(chain.label)
        if (chain.steps.isEmpty()) {
            Text("none", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            chain.steps.forEachIndexed { i, step ->
                val last = i == chain.steps.lastIndex
                val color = if (last) chain.tone.accent() else MaterialTheme.colorScheme.onSurfaceVariant
                Surface(
                    shape = FlockTheme.shapes.sm,
                    color = if (last) color.tintedContainer() else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    ChipContent(
                        icon = null,
                        iconTint = color,
                        text = step,
                        textColor = if (last) chain.tone.text() else MaterialTheme.colorScheme.onSurface,
                        bold = last,
                        mono = true
                    )
                }
                if (!last) {
                    Icon(
                        Icons.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(FlockTheme.sizes.iconXs)
                            .align(Alignment.CenterVertically)
                    )
                }
            }
        }
    }
}

/** Token chips under a label; selectable so identifiers can be copied. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TechChips(chips: TechBlock.Chips, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
        BlockLabel(chips.label)
        if (chips.items.isEmpty()) {
            Text("none", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        SelectionContainer {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                chips.items.forEach { chip ->
                    val neutral = chip.tone == TechTone.NEUTRAL
                    val color = chip.tone.accent()
                    Surface(
                        shape = FlockTheme.shapes.sm,
                        color = if (neutral) MaterialTheme.colorScheme.surfaceVariant else color.tintedContainer()
                    ) {
                        ChipContent(
                            icon = null,
                            iconTint = color,
                            text = chip.text,
                            textColor = chip.tone.text(),
                            bold = !neutral,
                            mono = chips.mono
                        )
                    }
                }
            }
        }
    }
}

/**
 * Diverging bars: zero in the middle, a raise to the right in the info tone, a cut to the left, muted.
 * The signed value and the note are always written next to the bar.
 */
@Composable
fun TechContributions(block: TechBlock.Contributions, modifier: Modifier = Modifier) {
    val range = block.range.coerceAtLeast(1).toFloat()
    // Confidence adjustments, not threats: a raise in the info tone, a cut muted
    val raise = TechTone.INFO.accent()
    val cut = MaterialTheme.colorScheme.onSurfaceVariant
    val axis = MaterialTheme.colorScheme.outlineVariant
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        block.items.forEach { item ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics { contentDescription = "${item.label}: ${item.valueText}. ${item.note}" },
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        item.valueText,
                        style = FlockTheme.typography.dataMedium,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            item.deltaPercent > 0 -> TechTone.INFO.text()
                            item.deltaPercent < 0 -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                ) {
                    val mid = size.width / 2f
                    drawRoundRect(track, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f))
                    val f = (abs(item.deltaPercent) / range).coerceIn(0f, 1f) * mid
                    if (item.deltaPercent > 0) {
                        drawRect(raise, topLeft = Offset(mid, 0f), size = Size(f, size.height))
                    } else if (item.deltaPercent < 0) {
                        drawRect(cut, topLeft = Offset(mid - f, 0f), size = Size(f, size.height))
                    }
                    drawRect(axis, topLeft = Offset(mid - 1.dp.toPx(), 0f), size = Size(2.dp.toPx(), size.height))
                }
                Text(item.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Bars relative to the largest value: label, bar, count. */
@Composable
fun TechDistribution(block: TechBlock.Distribution, modifier: Modifier = Modifier) {
    val maxValue = block.bars.maxOfOrNull { it.value }?.takeIf { it > 0f } ?: 1f
    val barColor = TechTone.INFO.accent()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = "${block.label}: " +
                    if (block.bars.isEmpty()) "none" else block.bars.joinToString(", ") { "${it.label} ${it.valueText}" }
            },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        BlockLabel(block.label)
        if (block.bars.isEmpty()) {
            Text("none", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        block.bars.forEach { bar ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                Text(
                    bar.label,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(0.35f)
                )
                Box(
                    modifier = Modifier
                        .weight(0.5f)
                        .height(8.dp)
                        .clip(FlockTheme.shapes.full)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth((bar.value / maxValue).coerceIn(0f, 1f))
                            .background(barColor)
                    )
                }
                Text(
                    bar.valueText,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(0.15f)
                )
            }
        }
    }
}

/** First/last sighting as two dots on a line with the time between them above it. */
@Composable
fun TechSpan(span: TechBlock.Span, modifier: Modifier = Modifier) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val dot = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = "${span.startLabel} ${span.start}, ${span.endLabel} ${span.end}, ${span.middle}"
            },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Text(
            span.middle,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
        ) {
            val r = 5.dp.toPx()
            val y = size.height / 2f
            drawLine(line, Offset(r, y), Offset(size.width - r, y), strokeWidth = 2.dp.toPx())
            drawCircle(dot, r, Offset(r, y))
            drawCircle(dot, r, Offset(size.width - r, y))
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            SpanEnd(span.startLabel, span.start, Alignment.Start, Modifier.weight(1f))
            SpanEnd(span.endLabel, span.end, Alignment.End, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SpanEnd(label: String, value: String, align: Alignment.Horizontal, modifier: Modifier) {
    Column(modifier = modifier, horizontalAlignment = align) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = FlockTheme.typography.dataSmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Prose under a label, on an inset; a toned note gets a stripe in its tone. */
@Composable
fun TechNote(note: TechBlock.Note, modifier: Modifier = Modifier) {
    val stripe = if (note.tone == TechTone.NEUTRAL) MaterialTheme.colorScheme.outlineVariant else note.tone.accent()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = FlockTheme.shapes.sm,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(modifier = Modifier.severityStripe(stripe, 3.dp)) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                BlockLabel(note.label)
                Text(
                    text = note.text?.takeIf { it.isNotBlank() } ?: "—",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/** Indicator lines with a tone dot each. */
@Composable
fun TechBullets(bullets: TechBlock.Bullets, modifier: Modifier = Modifier) {
    val dot = bullets.tone.accent()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        BlockLabel(bullets.label)
        if (bullets.items.isEmpty()) {
            Text("none", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        bullets.items.forEach { item ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                Box(
                    Modifier
                        .padding(top = 7.dp)
                        .size(FlockTheme.sizes.statusDot)
                        .clip(FlockTheme.shapes.full)
                        .background(dot)
                )
                Text(item, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

// endregion

// region Previews

internal val previewTechGroups = listOf(
    TechGroup(
        "Score",
        listOf(
            TechBlock.Gauge("Threat score", 78f, 0f, 100f, "78/100", TechBands.threatScore),
            TechBlock.Contributions(
                listOf(
                    TechContribution("Signal confidence", 5, "+5%", "Good signal: -58 dBm"),
                    TechContribution("Persistence", -20, "-20%", "Only seen once - lower confidence")
                )
            )
        )
    ),
    TechGroup(
        "Encryption",
        listOf(
            TechBlock.Chain("Encryption chain", listOf("128-NEA2", "A5/3", "A5/1"), TechTone.HIGH),
            TechBlock.Flags(
                listOf(
                    TechFlag("Downgrade with new tower", true),
                    TechFlag("LAC/TAC changed", true, TechTone.MEDIUM),
                    TechFlag("Roaming", false),
                    TechFlag("Likely normal handoff", false, TechTone.GOOD)
                )
            ),
            TechBlock.Stats(listOf(TechStat("Cell trust", "12/100", TechTone.HIGH), TechStat("Cell seen count", "1"))),
            TechBlock.Distribution(
                "Hidden: 2.4 / 5 / 6 GHz",
                listOf(TechBar("2.4 GHz", 6f, "6"), TechBar("5 GHz", 2f, "2"), TechBar("6 GHz", 0f, "0")),
                "6 / 2 / 0"
            ),
            TechBlock.Span("First seen", "13:58:04", "Last seen", "14:02:41", "4m 37s · seen 3×")
        )
    )
)

@Preview(name = "TechGroups - dark", widthDp = 390)
@Composable
private fun TechGroupsDarkPreview() {
    FlockYouTheme {
        Surface(color = MaterialTheme.colorScheme.surface) {
            TechGroups(previewTechGroups, Modifier.padding(FlockTheme.spacing.lg))
        }
    }
}

@Preview(name = "TechGroups - light", widthDp = 390)
@Composable
private fun TechGroupsLightPreview() {
    FlockYouTheme(darkTheme = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            TechGroups(previewTechGroups, Modifier.padding(FlockTheme.spacing.lg))
        }
    }
}

@Preview(name = "TechGroups - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun TechGroupsLargeFontPreview() {
    FlockYouTheme {
        Surface(color = MaterialTheme.colorScheme.surface) {
            TechGroups(previewTechGroups, Modifier.padding(FlockTheme.spacing.lg))
        }
    }
}

// endregion
