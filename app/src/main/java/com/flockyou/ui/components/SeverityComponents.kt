package com.flockyou.ui.components

import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer

/**
 * Meaning of a [StatusChip]. Each tone maps to one status colour token.
 *
 * [PAUSED] is "working as designed but held back by the system" (e.g. Wi-Fi scans paused in
 * device idle, `SubsystemStatus.Paused`). It shares the warning colour; the label ("Paused")
 * carries the meaning, never the colour alone.
 */
enum class StatusTone { ACTIVE, WARNING, ERROR, DISABLED, INACTIVE, INFO, PAUSED }

@Composable
internal fun StatusTone.color(): Color = when (this) {
    StatusTone.ACTIVE -> FlockTheme.colors.statusActive
    StatusTone.WARNING -> FlockTheme.colors.statusWarning
    StatusTone.ERROR -> FlockTheme.colors.statusError
    StatusTone.DISABLED -> FlockTheme.colors.statusDisabled
    StatusTone.INACTIVE -> FlockTheme.colors.statusInactive
    StatusTone.INFO -> FlockTheme.colors.threatInfo.text
    StatusTone.PAUSED -> FlockTheme.colors.statusWarning
}

/**
 * Small non-interactive status pill: a dot (or icon) plus a label, e.g. "ACTIVE", "Scanning", "Permission needed".
 * The label carries the meaning; the colour only reinforces it.
 */
@Composable
fun StatusChip(
    label: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    SemanticChip(label = label, color = tone.color(), modifier = modifier, icon = icon)
}

/** Protocol pill: protocol icon + name in the protocol hue. */
@Composable
fun ProtocolChip(
    protocol: DetectionProtocol,
    modifier: Modifier = Modifier,
    label: String = protocol.displayName
) {
    SemanticChip(label = label, color = protocol.toColor(), modifier = modifier, icon = protocol.toIcon())
}

@Composable
private fun SemanticChip(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    // Read as its label (the only text); the dot / icon are decorative and the colour only reinforces it. Not a
    // merge boundary, so inside a clickable row or card it is read as part of that node.
    Surface(
        modifier = modifier,
        shape = FlockTheme.shapes.sm,
        color = color.tintedContainer()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(FlockTheme.sizes.iconXs)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(FlockTheme.sizes.statusDot)
                        .clip(FlockTheme.shapes.full)
                        .background(color)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1
            )
        }
    }
}

/**
 * Draws the severity stripe along the start edge and insets the content by its width.
 *
 * Replaces a stripe-Box + content Row sized by an intrinsic min height, which measured every row
 * twice. The stripe is drawn behind the full height of the element in a single measure pass.
 */
fun Modifier.severityStripe(color: Color, width: Dp): Modifier = this
    .drawBehind { drawRect(color = color, size = Size(width.toPx(), size.height)) }
    .padding(start = width)

/**
 * The standard "finding" container: severity stripe, severity-tinted icon tile, title, optional subtitle,
 * [ThreatBadge], and an optional body slot. Use it for anything that reports a result with a severity
 * (anomalies, audit findings, analysis results) so severity looks the same everywhere.
 *
 * @param icon glyph in the tile; defaults to the severity glyph of [threatLevel]
 * @param meta short right-aligned text under the badge (time, count)
 * @param onClick makes the whole card clickable when non-null
 * @param content optional body below the header, inside the card padding
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindingCard(
    threatLevel: ThreatLevel,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector = threatLevel.toIcon(),
    meta: String? = null,
    onClick: (() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null
) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    val body: @Composable ColumnScope.() -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .severityStripe(threatLevel.toColor(), FlockTheme.sizes.severityStripe)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.md)) {
                // Header is one node: title, subtitle, "Threat level: High", meta. The stripe and the tinted tile
                // are colour only; the badge speaks the level. A clickable card already merges, and a nested
                // merge would split it into two focus stops, so the header merges only when the card is static.
                Row(
                    modifier = if (onClick == null) Modifier.semantics(mergeDescendants = true) { } else Modifier,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(FlockTheme.sizes.avatar)
                            .clip(FlockTheme.shapes.md)
                            .background(threatLevel.toContainerColor()),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = threatLevel.toOnContainerColor(),
                            modifier = Modifier.size(FlockTheme.sizes.iconMd)
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = FlockTheme.spacing.md)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.headingSemantics()
                        )
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                    ) {
                        ThreatBadge(threatLevel = threatLevel)
                        if (meta != null) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (content != null) {
                    Column(
                        modifier = Modifier.padding(top = FlockTheme.spacing.md),
                        content = content
                    )
                }
            }
        }
    }
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), colors = colors, content = body)
    } else {
        Card(modifier = modifier.fillMaxWidth(), colors = colors, content = body)
    }
}

/**
 * Threat score as text, e.g. "85/100", in the level's text colour, with a spoken description.
 */
@Composable
fun ThreatScoreText(
    score: Int,
    threatLevel: ThreatLevel,
    modifier: Modifier = Modifier
) {
    Text(
        text = "$score/100",
        style = FlockTheme.typography.dataSmall,
        fontWeight = FontWeight.Bold,
        color = threatLevel.toTextColor(),
        modifier = modifier.clearAndSetSemantics { contentDescription = "Threat score $score out of 100" }
    )
}

// ==================== PREVIEWS ====================

@Composable
private fun SeverityGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            ThreatLevel.entries.take(3).forEach { ThreatBadge(threatLevel = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            ThreatLevel.entries.drop(3).forEach { ThreatBadge(threatLevel = it) }
            ThreatBadge(threatLevel = ThreatLevel.HIGH, compact = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            StatusChip("ACTIVE", StatusTone.ACTIVE)
            StatusChip("Degraded", StatusTone.WARNING)
            StatusChip("Failed", StatusTone.ERROR)
            StatusChip("Off", StatusTone.INACTIVE)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            StatusChip("Paused", StatusTone.PAUSED)
            StatusChip("Resumed", StatusTone.INFO)
            StatusChip("Disabled", StatusTone.DISABLED)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            ProtocolChip(DetectionProtocol.WIFI)
            ProtocolChip(DetectionProtocol.BLUETOOTH_LE)
            ProtocolChip(DetectionProtocol.CELLULAR)
        }
        FindingCard(
            threatLevel = ThreatLevel.CRITICAL,
            title = "Encryption downgrade",
            subtitle = "5G to 2G while stationary",
            icon = Icons.Default.CellTower,
            meta = "2m ago"
        ) {
            ThreatScoreText(score = 92, threatLevel = ThreatLevel.CRITICAL)
        }
        FindingCard(threatLevel = ThreatLevel.LOW, title = "Retail beacon nearby", onClick = {})
    }
}

@Preview(name = "Severity - dark")
@Composable
private fun SeverityGalleryDarkPreview() {
    FlockYouTheme { SeverityGallery() }
}

@Preview(name = "Severity - light")
@Composable
private fun SeverityGalleryLightPreview() {
    FlockYouTheme(darkTheme = false) { SeverityGallery() }
}

@Preview(name = "Severity - font scale 1.5", fontScale = 1.5f)
@Composable
private fun SeverityGalleryLargeFontPreview() {
    FlockYouTheme { SeverityGallery() }
}
