package com.flockyou.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

private const val CHEVRON_EXPANDED_DEGREES = 180f
private const val CHEVRON_COLLAPSED_DEGREES = 0f

/**
 * A titled container whose body expands and collapses. State is hoisted: the caller owns [expanded].
 *
 * - Header: at least `sizes.touchTarget` tall, clickable with `Role.Button`, state description
 *   "Expanded" / "Collapsed" and an "Expand" / "Collapse" click label; marked as a heading.
 * - Chevron rotates in the layer phase only; the body uses expandVertically + fadeIn.
 * - With animations turned off ([rememberReducedMotion]) both snap.
 *
 * @param badge optional short text (e.g. a count) shown next to the title.
 */
@Composable
fun ExpandableSection(
    title: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    badge: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val reducedMotion = rememberReducedMotion()
    val duration = FlockTheme.motion.standard
    val chevronRotation = animateFloatAsState(
        targetValue = if (expanded) CHEVRON_EXPANDED_DEGREES else CHEVRON_COLLAPSED_DEGREES,
        animationSpec = if (reducedMotion) snap() else tween(durationMillis = duration),
        label = "expandableSectionChevron"
    )
    val stateText = if (expanded) "Expanded" else "Collapsed"
    val actionText = if (expanded) "Collapse" else "Expand"

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = actionText,
                        onClick = { onExpandedChange(!expanded) }
                    )
                    .semantics {
                        stateDescription = stateText
                        heading()
                    }
                    .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlockTheme.sizes.iconMd)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (badge != null) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceVariant, FlockTheme.shapes.xs)
                            .padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
                    )
                }
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(FlockTheme.sizes.iconMd)
                        .graphicsLayer { rotationZ = chevronRotation.value }
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reducedMotion) {
                    EnterTransition.None
                } else {
                    expandVertically(animationSpec = tween(durationMillis = duration)) +
                        fadeIn(animationSpec = tween(durationMillis = duration))
                },
                exit = if (reducedMotion) {
                    ExitTransition.None
                } else {
                    shrinkVertically(animationSpec = tween(durationMillis = duration)) +
                        fadeOut(animationSpec = tween(durationMillis = duration))
                }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = FlockTheme.spacing.lg,
                            end = FlockTheme.spacing.lg,
                            bottom = FlockTheme.spacing.lg
                        ),
                    content = content
                )
            }
        }
    }
}

/**
 * Self-managed [ExpandableSection]: the expanded state is kept in `rememberSaveable`, keyed on
 * [initiallyExpanded] so a change of the default (e.g. a mode switch) resets it.
 */
@Composable
fun ExpandableSection(
    title: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
    subtitle: String? = null,
    icon: ImageVector? = null,
    badge: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by rememberSaveable(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    ExpandableSection(
        title = title,
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
        subtitle = subtitle,
        icon = icon,
        badge = badge,
        content = content
    )
}

// region Previews

@Composable
private fun ExpandableSectionGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        ExpandableSection(
            title = "Signal",
            subtitle = "Last 10 minutes",
            icon = Icons.Filled.Memory,
            badge = "3",
            initiallyExpanded = true
        ) {
            KeyValueRow(label = "RSSI", value = "-62 dBm")
            KeyValueRow(label = "Seen", value = "14 times")
        }
        ExpandableSection(title = "Collapsed section", initiallyExpanded = false) {
            KeyValueRow(label = "Hidden", value = "value")
        }
    }
}

@Preview(name = "ExpandableSection - dark")
@Composable
private fun ExpandableSectionDarkPreview() {
    FlockYouTheme { ExpandableSectionGallery() }
}

@Preview(name = "ExpandableSection - light")
@Composable
private fun ExpandableSectionLightPreview() {
    FlockYouTheme(darkTheme = false) { ExpandableSectionGallery() }
}

@Preview(name = "ExpandableSection - font scale 1.5", fontScale = 1.5f)
@Composable
private fun ExpandableSectionLargeFontPreview() {
    FlockYouTheme { ExpandableSectionGallery() }
}

// endregion
