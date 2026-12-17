package com.flockyou.ui.components.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer

/**
 * Detection category enum representing the seven detection protocols
 */
enum class DetectionCategory {
    CELLULAR,
    SATELLITE,
    BLE,
    WIFI,
    GNSS,
    RF,
    AUDIO
}

/**
 * Get the appropriate Material icon for the detection category
 */
fun DetectionCategory.toIcon(): ImageVector = when (this) {
    DetectionCategory.CELLULAR -> Icons.Default.CellTower
    DetectionCategory.SATELLITE -> Icons.Default.SatelliteAlt
    DetectionCategory.BLE -> Icons.Default.Bluetooth
    DetectionCategory.WIFI -> Icons.Default.Wifi
    DetectionCategory.GNSS -> Icons.Default.GpsFixed
    DetectionCategory.RF -> Icons.Default.Radio
    DetectionCategory.AUDIO -> Icons.Default.Mic
}

/**
 * Get the human-readable display name for the detection category
 */
fun DetectionCategory.toDisplayName(): String = when (this) {
    DetectionCategory.CELLULAR -> "Cellular"
    DetectionCategory.SATELLITE -> "Satellite"
    DetectionCategory.BLE -> "BLE"
    DetectionCategory.WIFI -> "WiFi"
    DetectionCategory.GNSS -> "GNSS/GPS"
    DetectionCategory.RF -> "RF Analysis"
    DetectionCategory.AUDIO -> "Ultrasonic"
}

/**
 * Data class representing a detection pattern item
 */
data class PatternItem(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean
)

/** Spoken pattern count of a category card: "2 of 3 patterns enabled". Pure. */
internal fun categoryPatternCountDescription(enabled: Int, total: Int): String = "$enabled of $total patterns enabled"

/** Title of the reset confirmation for [category]. */
internal fun resetCategoryTitle(category: DetectionCategory): String =
    "Reset ${category.toDisplayName()} to defaults?"

/** Consequence line of the reset confirmation. */
internal fun resetCategoryMessage(category: DetectionCategory): String =
    "The ${category.toDisplayName()} device list and thresholds return to their default values. " +
        "Your changes to this sensor are lost."

/**
 * An expandable card component that displays a detection category with its patterns and thresholds.
 *
 * Collapsed state shows:
 * - Category icon
 * - Category name
 * - Badge showing "X of Y patterns on"
 * - Master toggle for the entire category
 * - Expand/collapse chevron
 *
 * Expanded state additionally shows:
 * - List of pattern toggles with names and descriptions (in advanced mode also the pattern id)
 * - Collapsible thresholds section (expanded by default in advanced mode)
 * - Reset to defaults button, which asks for confirmation before calling [onResetDefaults]
 *
 * @param category The detection category
 * @param categoryEnabled Whether the entire category is enabled
 * @param enabledPatternCount Number of patterns currently enabled
 * @param totalPatternCount Total number of patterns in this category
 * @param expanded Whether the card is currently expanded
 * @param onCategoryToggle Callback when the master category toggle changes
 * @param onExpandClick Callback when the expand/collapse button is clicked
 * @param patterns List of pattern items to display
 * @param onPatternToggle Callback when a pattern toggle changes (pattern id, new enabled state)
 * @param thresholdsContent Slot for threshold controls content
 * @param onResetDefaults Called after the user confirms the reset
 */
@Composable
fun DetectionCategoryCard(
    category: DetectionCategory,
    categoryEnabled: Boolean,
    enabledPatternCount: Int,
    totalPatternCount: Int,
    expanded: Boolean,
    onCategoryToggle: (Boolean) -> Unit,
    onExpandClick: () -> Unit,
    patterns: List<PatternItem>,
    onPatternToggle: (String, Boolean) -> Unit,
    thresholdsContent: @Composable () -> Unit,
    onResetDefaults: () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "chevronRotation"
    )
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val contentColor = if (categoryEnabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = if (categoryEnabled) {
                MaterialTheme.colorScheme.primary.tintedContainer()
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg)
        ) {
            // Header Row - Always visible. Icon, name, count and switch are one toggleable node (the master
            // toggle); the chevron is a separate expand button.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .accessibleToggleable(checked = categoryEnabled, onCheckedChange = onCategoryToggle)
                        .semantics {
                            // "Cellular, 2 of 3 patterns enabled", then the switch state.
                            contentDescription = "${category.toDisplayName()}, " +
                                categoryPatternCountDescription(enabledPatternCount, totalPatternCount)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                ) {
                    Icon(
                        imageVector = category.toIcon(),
                        contentDescription = null,
                        tint = if (categoryEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(FlockTheme.sizes.iconLg)
                    )

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = category.toDisplayName(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = contentColor
                        )
                        Text(
                            text = "$enabledPatternCount of $totalPatternCount patterns on",
                            style = FlockTheme.typography.dataSmall,
                            color = if (categoryEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    // onCheckedChange = null: the row above owns the toggle, so there is one focus target.
                    Switch(
                        checked = categoryEnabled,
                        onCheckedChange = null
                    )
                }

                IconButton(
                    onClick = onExpandClick,
                    modifier = Modifier
                        .size(FlockTheme.sizes.touchTarget)
                        .expandableSemantics(expanded)
                ) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = if (expanded) {
                            "Hide ${category.toDisplayName()} patterns"
                        } else {
                            "Show ${category.toDisplayName()} patterns"
                        },
                        modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Expanded Content
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = FlockTheme.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Text(
                        text = "Detection Patterns",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.headingSemantics()
                    )

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = FlockTheme.shapes.md,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        patterns.forEachIndexed { index, pattern ->
                            if (index > 0) SettingsDivider()
                            PatternToggleRow(
                                pattern = pattern,
                                enabled = categoryEnabled,
                                onToggle = { enabled -> onPatternToggle(pattern.id, enabled) }
                            )
                        }
                    }

                    ThresholdsSubSection(content = thresholdsContent)

                    OutlinedButton(
                        onClick = { confirmReset = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = FlockTheme.sizes.touchTarget)
                            .semantics { contentDescription = "Reset ${category.toDisplayName()} to defaults" },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                        Text(
                            text = "Reset to Defaults",
                            modifier = Modifier.padding(start = FlockTheme.spacing.sm)
                        )
                    }
                }
            }
        }
    }

    if (confirmReset) {
        ConfirmDialog(
            title = resetCategoryTitle(category),
            message = resetCategoryMessage(category),
            confirmLabel = "Reset",
            onConfirm = {
                confirmReset = false
                onResetDefaults()
            },
            onDismiss = { confirmReset = false },
            destructive = true,
            icon = Icons.Default.Refresh
        )
    }
}

/**
 * A row for toggling an individual detection pattern; in advanced mode the pattern id is shown in mono.
 */
@Composable
private fun PatternToggleRow(
    pattern: PatternItem,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val advanced = LocalAdvancedMode.current
    Column(modifier = Modifier.fillMaxWidth()) {
        SwitchRow(
            title = pattern.name,
            subtitle = pattern.description,
            checked = pattern.enabled,
            onCheckedChange = onToggle,
            enabled = enabled
        )
        if (advanced) {
            Text(
                text = pattern.id,
                modifier = Modifier
                    .semantics { contentDescription = "Pattern id ${pattern.id}" }
                    .padding(
                        start = FlockTheme.spacing.lg,
                        end = FlockTheme.spacing.lg,
                        bottom = FlockTheme.spacing.md
                    ),
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * The collapsible threshold controls: collapsed in simple mode, expanded in advanced mode.
 */
@Composable
private fun ThresholdsSubSection(
    content: @Composable () -> Unit
) {
    ExpandableSection(
        title = "Thresholds",
        initiallyExpanded = LocalAdvancedMode.current,
        icon = Icons.Default.Tune
    ) {
        content()
    }
}

// ==================== Previews ====================

@Composable
private fun DetectionCategoryCardPreviewBody() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        DetectionCategoryCard(
            category = DetectionCategory.CELLULAR,
            categoryEnabled = true,
            enabledPatternCount = 2,
            totalPatternCount = 3,
            expanded = true,
            onCategoryToggle = {},
            onExpandClick = {},
            patterns = listOf(
                PatternItem("ENCRYPTION_DOWNGRADE", "Downgrade to 2G", "Phone dropped from 3G/4G/5G to 2G", true),
                PatternItem("SIGNAL_SPIKE", "Signal Spike", "Detects sudden signal strength changes", true),
                PatternItem("LAC_TAC_ANOMALY", "LAC/TAC Anomaly", "Detects location area changes without cell change", false)
            ),
            onPatternToggle = { _, _ -> },
            thresholdsContent = {
                Text(
                    text = "Threshold sliders",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            onResetDefaults = {}
        )
    }
}

@Preview(name = "Detection category card - simple, dark")
@Composable
private fun DetectionCategoryCardSimplePreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { DetectionCategoryCardPreviewBody() } }
}

@Preview(name = "Detection category card - advanced, light")
@Composable
private fun DetectionCategoryCardAdvancedPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { DetectionCategoryCardPreviewBody() } }
}

@Preview(name = "Detection category card - reset confirmation")
@Composable
private fun DetectionCategoryResetDialogPreview() {
    FlockYouTheme {
        ConfirmDialog(
            title = resetCategoryTitle(DetectionCategory.AUDIO),
            message = resetCategoryMessage(DetectionCategory.AUDIO),
            confirmLabel = "Reset",
            onConfirm = {},
            onDismiss = {},
            destructive = true,
            icon = Icons.Default.Refresh
        )
    }
}
