package com.flockyou.ui.components.sensor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.accessibleClickable
import com.flockyou.ui.components.color
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/** One cell of a [SensorStatGrid]. [tone] colours the value (status tokens); null = onSurface. */
@Immutable
data class SensorStat(val label: String, val value: String, val tone: StatusTone? = null)

/** At or above this font scale the stat grid uses two columns instead of three. */
private const val NARROW_GRID_FONT_SCALE = 1.3f
private const val STAT_COLUMNS = 3
private const val STAT_COLUMNS_NARROW = 2

/**
 * "What this sensor watches": a plain-language [body] and optional icon [bullets]. Simple-mode friendly; shown
 * the same in advanced mode.
 */
@Composable
fun SensorExplainerCard(
    title: String = "What this sensor watches",
    body: String,
    bullets: List<Pair<ImageVector, String>> = emptyList(),
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.headingSemantics()
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            bullets.forEach { (icon, text) ->
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/**
 * A navigation row: leading [icon], [title], optional [subtitle], optional [trailing] text (e.g. a count) and a
 * chevron. At least 48dp tall; the whole row is one button.
 */
@Composable
fun SensorLinkRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    trailing: String? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clip(FlockTheme.shapes.md)
            .background(MaterialTheme.colorScheme.surface)
            // One button node: title, subtitle and trailing count merge; "Double-tap to open".
            .accessibleClickable(onClickLabel = "open", role = Role.Button, onClick = onClick)
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconMd)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconMd)
        )
    }
}

/** Centered empty state for a sensor list or tab: [icon], [title], [body]. */
@Composable
fun SensorEmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.xxl, horizontal = FlockTheme.spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconXl)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.headingSemantics()
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * A grid of label / value stats (three columns, two at large font scales), each cell one accessibility node read
 * as "label: value".
 */
@Composable
fun SensorStatGrid(
    stats: List<SensorStat>,
    modifier: Modifier = Modifier
) {
    val columns = if (LocalDensity.current.fontScale >= NARROW_GRID_FONT_SCALE) STAT_COLUMNS_NARROW else STAT_COLUMNS
    val rows = remember(stats, columns) { stats.chunked(columns) }
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                    row.forEach { stat -> StatCell(stat, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Box(modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun StatCell(stat: SensorStat, modifier: Modifier) {
    // A toned value ("Paused" in amber) is also spoken with its meaning, not by colour only.
    val toneText = stat.tone?.let { statusToneDescription(it) }?.takeIf { !it.equals(stat.value, ignoreCase = true) }
    Column(
        modifier = modifier.semantics(mergeDescendants = true) { if (toneText != null) stateDescription = toneText },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Text(
            text = stat.value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = stat.tone?.color() ?: MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stat.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// region Previews

@Composable
private fun ExplainerGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        SensorStatGrid(
            stats = listOf(
                SensorStat("Towers today", "12"),
                SensorStat("New", "1", StatusTone.WARNING),
                SensorStat("Anomalies", "0", StatusTone.ACTIVE),
                SensorStat("Status", "Paused", StatusTone.PAUSED)
            )
        )
        SensorLinkRow(
            icon = Icons.Filled.History,
            title = "Cell tower timeline",
            subtitle = "Every handoff and network change",
            onClick = {},
            trailing = "48"
        )
        SensorExplainerCard(
            body = "Fake cell towers (cell-site simulators) often push phones down to 2G, where calls and texts " +
                "are easier to intercept. Flock You flags downgrades, unknown towers and sudden signal jumps while " +
                "you are not moving.",
            bullets = listOf(
                Icons.Filled.Lock to "Encryption downgrades to 2G",
                Icons.Filled.CellTower to "Unknown towers in familiar places",
                Icons.Filled.SignalCellularAlt to "Sudden signal jumps"
            )
        )
        SensorEmptyState(
            icon = Icons.Outlined.Info,
            title = "No anomalies",
            body = "Nothing unusual in the last 24 hours."
        )
    }
}

@Preview(name = "SensorExplainer - dark", widthDp = 390)
@Composable
private fun ExplainerDarkPreview() {
    FlockYouTheme { ExplainerGallery() }
}

@Preview(name = "SensorExplainer - light", widthDp = 390)
@Composable
private fun ExplainerLightPreview() {
    FlockYouTheme(darkTheme = false) { ExplainerGallery() }
}

@Preview(name = "SensorExplainer - advanced", widthDp = 390)
@Composable
private fun ExplainerAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { ExplainerGallery() } }
}

@Preview(name = "SensorExplainer - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun ExplainerLargeFontPreview() {
    FlockYouTheme { ExplainerGallery() }
}

// endregion
