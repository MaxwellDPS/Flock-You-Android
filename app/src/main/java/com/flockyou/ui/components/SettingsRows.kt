package com.flockyou.ui.components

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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Settings building blocks. A settings screen is:
 *
 *   SectionHeader("Scanning")
 *   SettingsGroup {
 *       SettingsSwitchRow(...)
 *       SettingsRow(...)          // navigates or opens a dialog
 *   }
 *
 * Rows are at least `sizes.rowMinHeight` tall, the whole row is the touch target, and a switch row exposes
 * one toggle to accessibility services (title + subtitle + state), not a separate text and switch.
 */

/**
 * Card that groups related settings rows, with hairline dividers between them supplied by the caller via
 * [SettingsDivider] where wanted.
 */
@Composable
fun SettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        content = content
    )
}

/** Inset hairline between rows of a [SettingsGroup]. */
@Composable
fun SettingsDivider(modifier: Modifier = Modifier) {
    Divider(
        modifier = modifier.padding(horizontal = FlockTheme.spacing.lg),
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

/**
 * One settings row: optional leading icon, title, optional subtitle, optional trailing content.
 *
 * @param onClick makes the row clickable; when null the row is static (e.g. a read-only value)
 * @param showChevron draws a trailing chevron for rows that navigate; ignored when [trailing] is set
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = false,
    trailing: (@Composable () -> Unit)? = null
) {
    val rowModifier = if (onClick != null) {
        modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        modifier
    }
    SettingsRowLayout(
        title = title,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled,
        modifier = rowModifier
    ) {
        when {
            trailing != null -> trailing()
            showChevron -> Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Settings row with a switch. The whole row toggles and is announced as a single switch.
 */
@Composable
fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    SettingsRowLayout(
        title = title,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange
        )
    ) {
        // onCheckedChange = null: the row owns the interaction, so there is one focus target.
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SettingsRowLayout(
    title: String,
    subtitle: String?,
    icon: ImageVector?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit
) {
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(FlockTheme.sizes.iconMd)
                    .alpha(contentAlpha)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(contentAlpha)
        ) {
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
        trailing()
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun SettingsGallery() {
    var on by remember { mutableStateOf(true) }
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        SectionHeader(title = "Scanning")
        SettingsGroup {
            SettingsSwitchRow(
                title = "Ultrasonic detection",
                subtitle = "Listen for 18-22 kHz tracking beacons",
                icon = Icons.Default.Tune,
                checked = on,
                onCheckedChange = { on = it }
            )
            SettingsDivider()
            SettingsRow(
                title = "Notifications",
                subtitle = "Alerts per threat level",
                icon = Icons.Default.Notifications,
                onClick = {},
                showChevron = true
            )
            SettingsDivider()
            SettingsRow(
                title = "Privilege mode",
                subtitle = "Sideload",
                icon = Icons.Default.Security,
                trailing = { StatusChip("Limited", StatusTone.WARNING) }
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = "RF analysis",
                subtitle = "Requires Flipper Zero",
                checked = false,
                onCheckedChange = {},
                enabled = false
            )
        }
    }
}

@Preview(name = "Settings rows - dark")
@Composable
private fun SettingsGalleryDarkPreview() {
    FlockYouTheme { SettingsGallery() }
}

@Preview(name = "Settings rows - light")
@Composable
private fun SettingsGalleryLightPreview() {
    FlockYouTheme(darkTheme = false) { SettingsGallery() }
}

@Preview(name = "Settings rows - font scale 1.5", fontScale = 1.5f)
@Composable
private fun SettingsGalleryLargeFontPreview() {
    FlockYouTheme { SettingsGallery() }
}
