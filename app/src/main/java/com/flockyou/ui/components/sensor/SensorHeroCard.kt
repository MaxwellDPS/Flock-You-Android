package com.flockyou.ui.components.sensor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.toContainerColor
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.components.toOnContainerColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer

/**
 * Spoken meaning of a [StatusTone], for badges whose tone is otherwise shown only by colour (e.g. a red "2G").
 * Pure, for tests.
 */
internal fun statusToneDescription(tone: StatusTone): String = when (tone) {
    StatusTone.ACTIVE -> "OK"
    StatusTone.WARNING -> "Warning"
    StatusTone.ERROR -> "Alert"
    StatusTone.DISABLED -> "Off"
    StatusTone.INACTIVE -> "Inactive"
    StatusTone.INFO -> "Info"
    StatusTone.PAUSED -> "Paused"
}

/** At or above this font scale the field grid collapses to one column. */
private const val SINGLE_COLUMN_FONT_SCALE = 1.3f

/**
 * The "Connected now" card at the top of a sensor screen: a short [title] label, a large [badge] (e.g. the network
 * generation "2G") tinted by [badgeTone], a [headline] and [supporting] line, then [fields] as a two-column grid of
 * [KeyValueRow]s (one column at large font scales).
 *
 * A null field value renders the KeyValueRow em dash ("not available"); pass "Unknown" to show the word.
 * [footer] is placed under the grid (e.g. an advanced-only Technical details section).
 */
@Composable
fun SensorHeroCard(
    title: String = "Connected now",
    badge: String?,
    badgeTone: StatusTone?,
    headline: String,
    supporting: String?,
    fields: List<Pair<String, String?>>,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    footer: @Composable ColumnScope.() -> Unit = {}
) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.headingSemantics()
            )
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                if (badge != null) HeroBadge(text = badge, tone = badgeTone)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!supporting.isNullOrBlank()) {
                        Text(
                            text = supporting,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (fields.isNotEmpty()) HeroFieldGrid(fields)
            footer()
        }
    }
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), colors = colors, content = body)
    } else {
        Card(modifier = modifier.fillMaxWidth(), colors = colors, content = body)
    }
}

@Composable
private fun HeroBadge(text: String, tone: StatusTone?) {
    val content = tone?.color() ?: MaterialTheme.colorScheme.onSurfaceVariant
    val container = tone?.color()?.tintedContainer() ?: MaterialTheme.colorScheme.surfaceVariant
    // The tone is colour only, so it is also spoken: "2G, Alert".
    val toneText = tone?.let { statusToneDescription(it) }
    Box(
        modifier = Modifier
            .semantics { if (toneText != null) stateDescription = toneText }
            .sizeIn(minWidth = FlockTheme.sizes.touchTarget, minHeight = FlockTheme.sizes.touchTarget)
            .background(container, FlockTheme.shapes.md)
            .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = content
        )
    }
}

@Composable
private fun HeroFieldGrid(fields: List<Pair<String, String?>>) {
    val singleColumn = LocalDensity.current.fontScale >= SINGLE_COLUMN_FONT_SCALE
    if (singleColumn) {
        Column {
            fields.forEach { (label, value) -> KeyValueRow(label = label, value = value) }
        }
        return
    }
    val rows = remember(fields) { fields.chunked(2) }
    Column {
        rows.forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)) {
                pair.forEach { (label, value) ->
                    KeyValueRow(label = label, value = value, modifier = Modifier.weight(1f))
                }
                if (pair.size == 1) Box(modifier = Modifier.weight(1f))
            }
        }
    }
}

/** Separator between the severity word and the rest of a [SensorAlertBanner] title. */
private const val SEVERITY_SEPARATOR = " · "

/**
 * The title [SensorAlertBanner] shows: the severity word ([ThreatLevel.name], e.g. "HIGH") followed by [title], so a
 * banner always carries glyph + word whatever the caller passes. A caller-supplied leading severity word (either
 * "HIGH · " or "High · ") is dropped first, so the word never appears twice.
 */
internal fun sensorAlertTitle(level: ThreatLevel, title: String): String {
    val rest = listOf(level.name, level.displayName)
        .map { it + SEVERITY_SEPARATOR }
        .firstOrNull { title.startsWith(it, ignoreCase = true) }
        ?.let { title.substring(it.length) }
        ?: title
    return if (rest.isBlank()) level.name else level.name + SEVERITY_SEPARATOR + rest
}

/**
 * Severity banner at the top of a sensor screen (e.g. "HIGH · 1 open" / "Possible cell-site simulator 4 min ago").
 * Background and content use the level's container / on-container tokens; the severity glyph plus the severity word
 * (rendered here from [level], so callers pass [title] without it, e.g. "1 open") keep it readable without colour.
 * [actionLabel] + [onAction] add a trailing text button (e.g. "Open detection").
 */
@Composable
fun SensorAlertBanner(
    level: ThreatLevel,
    title: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val content = level.toOnContainerColor()
    val shownTitle = remember(level, title) { sensorAlertTitle(level, title) }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = FlockTheme.shapes.lg,
        color = level.toContainerColor(),
        contentColor = content
    ) {
        Row(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.sm,
                top = FlockTheme.spacing.md,
                bottom = if (actionLabel != null && onAction != null) FlockTheme.spacing.xs else FlockTheme.spacing.md
            ),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = level.toIcon(),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = shownTitle,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = content
                )
                Text(text = body, style = MaterialTheme.typography.bodyMedium, color = content)
                if (actionLabel != null && onAction != null) {
                    TextButton(
                        onClick = onAction,
                        modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                    ) {
                        Text(text = actionLabel, color = content, fontWeight = FontWeight.Bold)
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = content,
                            modifier = Modifier
                                .padding(start = FlockTheme.spacing.xs)
                                .size(FlockTheme.sizes.iconSm)
                        )
                    }
                }
            }
        }
    }
}

// region Previews

@Composable
private fun HeroGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        SensorAlertBanner(
            level = ThreatLevel.HIGH,
            title = "1 open",
            body = "Possible cell-site simulator 4 min ago. Your phone is still on 2G.",
            actionLabel = "Open detection",
            onAction = {}
        )
        SensorAlertBanner(
            level = ThreatLevel.INFO,
            title = "Paused",
            body = "Wi-Fi scans are paused while the device is idle.",
            actionLabel = null,
            onAction = null
        )
        SensorHeroCard(
            badge = "2G",
            badgeTone = StatusTone.ERROR,
            headline = "GSM · T-Mobile",
            supporting = "Was 5G 4 min ago",
            fields = listOf(
                "Signal" to "-61 dBm",
                "Tower" to "48211 · new",
                "MCC-MNC" to "310-260",
                "Radio" to "2G (cipher unknown)",
                "LAC" to null
            ),
            onClick = {}
        )
        SensorHeroCard(
            badge = null,
            badgeTone = null,
            headline = "Not connected",
            supporting = null,
            fields = listOf("Signal" to "Unknown")
        )
    }
}

@Preview(name = "SensorHeroCard - dark", widthDp = 390)
@Composable
private fun HeroDarkPreview() {
    FlockYouTheme { HeroGallery() }
}

@Preview(name = "SensorHeroCard - light", widthDp = 390)
@Composable
private fun HeroLightPreview() {
    FlockYouTheme(darkTheme = false) { HeroGallery() }
}

@Preview(name = "SensorHeroCard - advanced", widthDp = 390)
@Composable
private fun HeroAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { HeroGallery() } }
}

@Preview(name = "SensorHeroCard - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun HeroLargeFontPreview() {
    FlockYouTheme { HeroGallery() }
}

// endregion
