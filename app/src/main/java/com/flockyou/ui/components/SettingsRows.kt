package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlin.math.roundToInt

/*
 * Settings building blocks. A settings screen is:
 *
 *   SettingsGroup(title = "Scanning") {
 *       SwitchRow(...)            // optimistic toggle
 *       SettingsDivider()
 *       SliderRow(...)            // local state while dragging, saved on release
 *       SettingsDivider()
 *       SettingsRow(...)          // navigates or opens a dialog
 *       SettingsDivider()
 *       SettingsNavRow(...)       // navigates; optional flag chip such as "ARMED"
 *   }
 *
 * Rows are at least `sizes.rowMinHeight` tall, the whole row is the touch target, and a switch row exposes
 * one toggle to accessibility services (title + subtitle + state), not a separate text and switch.
 */

/**
 * Card that groups related settings rows, with hairline dividers between them supplied by the caller via
 * [SettingsDivider] where wanted.
 *
 * @param title optional group title, rendered as a [SectionHeader] above the card
 */
@Composable
fun SettingsGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (title == null) {
        SettingsGroupCard(modifier = modifier, content = content)
    } else {
        Column(modifier = modifier.fillMaxWidth()) {
            SectionHeader(title = title)
            SettingsGroupCard(modifier = Modifier, content = content)
        }
    }
}

@Composable
private fun SettingsGroupCard(
    modifier: Modifier,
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
    HorizontalDivider(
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
        // A read-only row is still one node ("Privilege mode, Sideload, Limited"), not three.
        modifier.semantics(mergeDescendants = true) { }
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
 * Settings row that navigates to another page: optional leading icon, title, optional subtitle and a trailing
 * chevron. When [flag] is set, a [StatusChip] in the error tone shows it before the chevron, e.g. "ARMED" on
 * the Emergency wipe row of the Settings hub.
 *
 * The whole row is one button (Role.Button). Accessibility services read title, subtitle and "Status: <flag>",
 * so the flag is never conveyed by colour alone.
 */
@Composable
fun SettingsNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    flag: String? = null,
    enabled: Boolean = true
) {
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled
    SettingsRowLayout(
        title = title,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled,
        modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    ) {
        if (flag != null) {
            // The chip is a child node: its own text is replaced by an explicit description, which the row's
            // merged semantics then reads after the title and subtitle.
            Box(
                modifier = Modifier
                    .alpha(contentAlpha)
                    .clearAndSetSemantics { contentDescription = settingsFlagDescription(flag) }
            ) {
                StatusChip(label = flag, tone = StatusTone.ERROR)
            }
        }
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alpha(contentAlpha)
        )
    }
}

/** Spoken form of a [SettingsNavRow] flag. */
internal fun settingsFlagDescription(flag: String): String = "Status: $flag"

/**
 * The canonical settings switch. The whole row toggles (role Switch) and is announced as a single switch
 * with title, subtitle and state; the inner [Switch] is not a separate focus target.
 *
 * The row is optimistic: a tap flips the shown state immediately and calls [onCheckedChange], so the switch
 * never waits for the DataStore round trip. When [checked] changes (the persisted value arrives, or a write
 * was rejected and the caller passes the old value again with a new identity) the local state resyncs.
 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    var local by remember(checked) { mutableStateOf(checked) }
    SettingsRowLayout(
        title = title,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = local,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { newValue ->
                local = newValue
                onCheckedChange(newValue)
            }
        )
    ) {
        // onCheckedChange = null: the row owns the interaction, so there is one focus target.
        Switch(checked = local, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * Settings row with a switch. Kept for existing callers; delegates to [SwitchRow].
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
    SwitchRow(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled
    )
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
    var advanced by remember { mutableStateOf(false) }
    var rssi by remember { mutableFloatStateOf(-80f) }
    var minutes by remember { mutableIntStateOf(5) }
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        SettingsGroup(title = "Scanning") {
            SwitchRow(
                title = "Ultrasonic detection",
                subtitle = "Listen for 17.5-22 kHz tracking beacons",
                icon = Icons.Default.Tune,
                checked = on,
                onCheckedChange = { on = it }
            )
            SettingsDivider()
            SliderRow(
                title = "Minimum signal",
                subtitle = "Ignore devices weaker than this",
                value = rssi,
                onValueChangeFinished = { rssi = it },
                valueRange = -100f..-40f,
                steps = 11,
                valueLabel = { "${it.roundToInt()} dBm" }
            )
            SettingsDivider()
            SliderRow(
                title = "Re-alert after",
                value = minutes,
                onValueChangeFinished = { minutes = it },
                valueRange = 1..30,
                valueLabel = { "$it min" }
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
            SettingsNavRow(
                title = "Protection level",
                subtitle = "Balanced",
                icon = Icons.Default.Security,
                onClick = {}
            )
            SettingsDivider()
            SettingsNavRow(
                title = "Emergency wipe",
                subtitle = "Duress PIN, dead-man switch",
                icon = Icons.Default.DeleteForever,
                flag = "ARMED",
                onClick = {}
            )
            SettingsDivider()
            SettingsNavRow(
                title = "Flipper Zero",
                subtitle = "Not available in this build",
                onClick = {},
                enabled = false
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = "RF analysis",
                subtitle = "Requires Flipper Zero",
                checked = false,
                onCheckedChange = {},
                enabled = false
            )
            SettingsDivider()
            SliderRow(
                title = "RF sensitivity",
                value = 0.5f,
                onValueChangeFinished = {},
                enabled = false,
                valueLabel = { "${(it * 100).roundToInt()}%" }
            )
        }
        SettingsGroup(title = "Developer") {
            SwitchRow(
                title = "Advanced mode",
                subtitle = "Show identifiers, raw data and technical details everywhere",
                checked = advanced,
                onCheckedChange = { advanced = it }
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
