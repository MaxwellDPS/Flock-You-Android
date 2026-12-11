package com.flockyou.ui.components.sensor

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One hour of a sensor's history.
 *
 * @param count events (scans, cells, anomalies...) in the hour; drives the bar height.
 * @param severity worst [ThreatLevel.severity] in the hour, 0 (INFO) .. 4 (CRITICAL); null = no data.
 * @param label short category for the hour, e.g. "5G"; used by [colorFor] and the content description.
 */
@Immutable
data class SensorHourBucket(val hourStartMs: Long, val count: Int, val severity: Int?, val label: String?)

/** Smallest bar for an hour with data, as a fraction of the strip height, so a low count stays visible. */
private const val MIN_DATA_BAR_FRACTION = 0.25f

/** Height of the tick drawn for an hour without data. */
private const val NO_DATA_BAR_FRACTION = 0.08f

/**
 * Bar height fractions (0..1) for [buckets]: hours without data get a small tick, hours with data scale from
 * [MIN_DATA_BAR_FRACTION] to 1 with their count relative to the busiest hour. Pure, for tests and the strip.
 */
internal fun sensorBarFractions(buckets: List<SensorHourBucket>): List<Float> {
    val max = buckets.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
    return buckets.map { bucket ->
        val hasData = bucket.severity != null || bucket.count > 0
        if (!hasData) {
            NO_DATA_BAR_FRACTION
        } else {
            MIN_DATA_BAR_FRACTION + (1f - MIN_DATA_BAR_FRACTION) * (bucket.count.coerceAtLeast(0).toFloat() / max)
        }
    }
}

private val HOUR_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/**
 * Spoken summary of the strip (the bars are drawn, so this is their only spoken form), e.g.
 * "Last 24 hours: 37 events in 18 of 24 hours. Busiest hour: 6 (5G). Most events at 14:00. Seen: 5G, 4G."
 *
 * - No buckets: "Last 24 hours: no data."
 * - Buckets but no events and no data: "Last 24 hours: no events in 24 hours."
 * - [summary] (e.g. "12 towers · 1 new") is appended last.
 *
 * [zone] formats the busiest hour's start; the strip uses the device zone. Pure, for tests.
 */
internal fun sensorHistoryDescription(
    title: String,
    buckets: List<SensorHourBucket>,
    summary: String?,
    zone: ZoneId = ZoneId.systemDefault()
): String {
    val total = buckets.sumOf { it.count.coerceAtLeast(0) }
    val withData = buckets.count { it.severity != null || it.count > 0 }
    val busiest = buckets.maxByOrNull { it.count }?.takeIf { it.count > 0 }
    val labels = buckets.mapNotNull { it.label }.distinct()
    return buildString {
        when {
            buckets.isEmpty() -> append("$title: no data.")
            withData == 0 -> append("$title: no events in ${buckets.size} hours.")
            else -> append("$title: $total events in $withData of ${buckets.size} hours.")
        }
        if (busiest != null) {
            append(" Busiest hour: ${busiest.count}")
            if (busiest.label != null) append(" (${busiest.label})")
            append('.')
            append(" Most events at ${HOUR_FORMAT.format(Instant.ofEpochMilli(busiest.hourStartMs).atZone(zone))}.")
        }
        if (labels.isNotEmpty()) append(" Seen: ${labels.joinToString(", ")}.")
        if (!summary.isNullOrBlank()) append(" $summary")
    }
}

/**
 * "Last 24 hours" bar strip: one bar per [SensorHourBucket], all drawn in a single draw pass (no per-bar
 * composables), coloured by [colorFor] (e.g. network generation or severity). Below it a [legend] of
 * colour + label pairs, an optional [summary] ("12 towers · 1 new") and a [seeAllLabel] link when [onSeeAll] is set.
 *
 * The strip is one accessibility node with a summary description.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SensorHistoryStrip(
    buckets: List<SensorHourBucket>,
    legend: List<Pair<String, Color>>,
    summary: String?,
    colorFor: @Composable (SensorHourBucket) -> Color,
    onSeeAll: (() -> Unit)?,
    seeAllLabel: String = "See all",
    modifier: Modifier = Modifier,
    title: String = "Last 24 hours"
) {
    val fractions = remember(buckets) { sensorBarFractions(buckets) }
    // outline, not outlineVariant: the no-data tick is a mark and needs 3:1 on the surface.
    val noDataColor = MaterialTheme.colorScheme.outline
    // Colours resolved in composition (colorFor reads the theme); the draw block only reads this list.
    val barColors = buckets.map { bucket ->
        if (bucket.severity == null && bucket.count <= 0) noDataColor else colorFor(bucket)
    }
    val gap = FlockTheme.spacing.xxs
    val corner = FlockTheme.spacing.xxs

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.headingSemantics()
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FlockTheme.sizes.touchTarget)
                    // Built from the buckets when the semantics tree is read (accessibility on), not in composition.
                    .clearAndSetSemantics { contentDescription = sensorHistoryDescription(title, buckets, summary) }
                    .drawBehind {
                        val n = fractions.size
                        if (n == 0) return@drawBehind
                        val gapPx = gap.toPx()
                        val barWidth = ((size.width - gapPx * (n - 1)) / n).coerceAtLeast(1f)
                        val radius = CornerRadius(corner.toPx(), corner.toPx())
                        for (i in 0 until n) {
                            val h = size.height * fractions[i]
                            drawRoundRect(
                                color = barColors[i],
                                topLeft = Offset(i * (barWidth + gapPx), size.height - h),
                                size = Size(barWidth, h),
                                cornerRadius = radius
                            )
                        }
                    }
            )
            if (legend.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                ) {
                    legend.forEach { (label, color) -> LegendItem(label = label, color = color) }
                }
            }
            if (!summary.isNullOrBlank() || onSeeAll != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = summary.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (onSeeAll != null) {
                        TextButton(
                            onClick = onSeeAll,
                            modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                        ) {
                            Text(seeAllLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Box(
            modifier = Modifier
                .size(FlockTheme.sizes.statusDot)
                .clip(FlockTheme.shapes.full)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// region Previews

private val previewBuckets: List<SensorHourBucket> = List(24) { i ->
    val start = i * 3_600_000L
    when {
        i == 23 -> SensorHourBucket(start, 2, ThreatLevel.HIGH.severity, "2G")
        i % 7 == 3 -> SensorHourBucket(start, 4, ThreatLevel.INFO.severity, "4G")
        i in 5..7 -> SensorHourBucket(start, 0, null, null)
        else -> SensorHourBucket(start, 6, ThreatLevel.INFO.severity, "5G")
    }
}

@Composable
private fun StripGallery() {
    val c = FlockTheme.colors
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        SensorHistoryStrip(
            buckets = previewBuckets,
            legend = listOf("5G" to c.network5G, "4G" to c.network4G, "2G" to c.network2G),
            summary = "12 towers · 1 new",
            colorFor = { bucket ->
                when (bucket.label) {
                    "5G" -> FlockTheme.colors.network5G
                    "4G" -> FlockTheme.colors.network4G
                    "3G" -> FlockTheme.colors.network3G
                    else -> FlockTheme.colors.network2G
                }
            },
            onSeeAll = {},
            seeAllLabel = "See all towers"
        )
    }
}

@Composable
private fun SeverityStripGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        SensorHistoryStrip(
            buckets = previewBuckets,
            legend = listOf("High" to ThreatLevel.HIGH.toColor(), "Info" to ThreatLevel.INFO.toColor()),
            summary = null,
            colorFor = { bucket ->
                val level = ThreatLevel.entries.firstOrNull { it.severity == bucket.severity } ?: ThreatLevel.INFO
                level.toColor()
            },
            onSeeAll = null
        )
    }
}

@Preview(name = "SensorHistoryStrip - dark", widthDp = 390)
@Composable
private fun StripDarkPreview() {
    FlockYouTheme { StripGallery() }
}

@Preview(name = "SensorHistoryStrip - light", widthDp = 390)
@Composable
private fun StripLightPreview() {
    FlockYouTheme(darkTheme = false) { StripGallery() }
}

@Preview(name = "SensorHistoryStrip - advanced, severity", widthDp = 390)
@Composable
private fun StripAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { SeverityStripGallery() } }
}

@Preview(name = "SensorHistoryStrip - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun StripLargeFontPreview() {
    FlockYouTheme { StripGallery() }
}

// endregion
