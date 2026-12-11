package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Severity badge: severity glyph + upper-case level word on the level's opaque container colour.
 *
 * Severity is carried three ways (glyph shape, text, colour), so it survives colour-vision deficiencies and
 * greyscale. Text and glyph use the level's on-container colour, which is 4.5:1 on the container in both themes
 * (see DesignTokensContrastTest). Flat: no shadow at any level.
 *
 * @param compact tighter padding and a smaller glyph for dense rows (related detections, map callouts)
 * @param showIcon set false only where the glyph is already shown next to the badge
 */
@Composable
fun ThreatBadge(
    threatLevel: ThreatLevel,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showIcon: Boolean = true
) {
    val contentColor = threatLevel.toOnContainerColor()
    val isCriticalOrHigh = threatLevel.severity >= ThreatLevel.HIGH.severity
    val spoken = threatLevelContentDescription(threatLevel)

    Surface(
        modifier = modifier,
        shape = FlockTheme.shapes.xs,
        color = threatLevel.toContainerColor(),
        contentColor = contentColor,
        shadowElevation = FlockTheme.elevation.level0,
        tonalElevation = FlockTheme.elevation.level0
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) FlockTheme.spacing.xs else FlockTheme.spacing.sm,
                vertical = if (compact) FlockTheme.spacing.xxs else FlockTheme.spacing.xs
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                if (compact) FlockTheme.spacing.xxs else FlockTheme.spacing.xs
            )
        ) {
            if (showIcon) {
                Icon(
                    imageVector = threatLevel.toIcon(),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(if (compact) FlockTheme.sizes.iconXs else FlockTheme.sizes.iconSm)
                )
            }
            // Read as "Threat level: High" (the upper-case word alone is read without its meaning). The description
            // sits on the text node, not on a merge boundary, so inside a clickable row or card the badge is read as
            // part of that node; the visible word stays in the tree so tests still find "HIGH" by text. The glyph is
            // decorative.
            Text(
                text = threatLevel.name,
                modifier = Modifier.semantics { contentDescription = spoken },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (isCriticalOrHigh) FontWeight.Bold else FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun ThreatBadgeGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            ThreatLevel.entries.forEach { ThreatBadge(threatLevel = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            ThreatLevel.entries.forEach { ThreatBadge(threatLevel = it, compact = true) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            ThreatLevel.entries.forEach { ThreatBadge(threatLevel = it, compact = true, showIcon = false) }
        }
    }
}

@Preview(name = "ThreatBadge - dark", widthDp = 520)
@Composable
private fun ThreatBadgeDarkPreview() {
    FlockYouTheme { ThreatBadgeGallery() }
}

@Preview(name = "ThreatBadge - light", widthDp = 520)
@Composable
private fun ThreatBadgeLightPreview() {
    FlockYouTheme(darkTheme = false) { ThreatBadgeGallery() }
}

@Preview(name = "ThreatBadge - font scale 1.5", widthDp = 520, fontScale = 1.5f)
@Composable
private fun ThreatBadgeFontScalePreview() {
    FlockYouTheme { ThreatBadgeGallery() }
}
