package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.flockyou.data.NotificationSettings
import com.flockyou.data.VibratePattern
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Sections of the Notifications page (NotificationSettingsScreen.kt): threat-level rows, the
 * "Full-screen alerts" group and the dialogs.
 */

/** Threat levels most severe first, by severity (never ordinal). */
internal val notificationThreatLevels: List<ThreatLevel> =
    ThreatLevel.entries.sortedByDescending { it.severity }

internal fun threatLevelAlertDescription(level: ThreatLevel): String = when (level) {
    ThreatLevel.CRITICAL -> "Audio surveillance, StingRay detected"
    ThreatLevel.HIGH -> "Confirmed surveillance cameras"
    ThreatLevel.MEDIUM -> "Likely surveillance equipment"
    ThreatLevel.LOW -> "Possible surveillance"
    ThreatLevel.INFO -> "Devices of interest"
}

internal fun NotificationSettings.alertsEnabledFor(level: ThreatLevel): Boolean = when (level) {
    ThreatLevel.CRITICAL -> criticalAlertsEnabled
    ThreatLevel.HIGH -> highAlertsEnabled
    ThreatLevel.MEDIUM -> mediumAlertsEnabled
    ThreatLevel.LOW -> lowAlertsEnabled
    ThreatLevel.INFO -> infoAlertsEnabled
}

internal fun NotificationSettings.withAlertsEnabled(level: ThreatLevel, enabled: Boolean): NotificationSettings =
    when (level) {
        ThreatLevel.CRITICAL -> copy(criticalAlertsEnabled = enabled)
        ThreatLevel.HIGH -> copy(highAlertsEnabled = enabled)
        ThreatLevel.MEDIUM -> copy(mediumAlertsEnabled = enabled)
        ThreatLevel.LOW -> copy(lowAlertsEnabled = enabled)
        ThreatLevel.INFO -> copy(infoAlertsEnabled = enabled)
    }

internal fun formatHour(hour: Int): String = when {
    hour == 0 -> "12 AM"
    hour < 12 -> "$hour AM"
    hour == 12 -> "12 PM"
    else -> "${hour - 12} PM"
}

/**
 * Switch row led by the threat-level badge. Optimistic like [SwitchRow]: the whole row is one
 * switch for accessibility and the shown state moves on tap.
 */
@Composable
internal fun ThreatLevelSwitchRow(
    level: ThreatLevel,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    var local by remember(checked) { mutableStateOf(checked) }
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = local,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = {
                    local = it
                    onCheckedChange(it)
                }
            )
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        ThreatBadge(threatLevel = level, compact = true, modifier = Modifier.alpha(contentAlpha))
        Text(
            text = threatLevelAlertDescription(level),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .alpha(contentAlpha)
        )
        Switch(checked = local, onCheckedChange = null, enabled = enabled)
    }
}

private fun overlayPermissionIntent(context: Context): Intent = Intent(
    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
    Uri.parse("package:${context.packageName}")
)

/**
 * "Full-screen alerts": the CMAS/WEA-style emergency popup for CRITICAL threats, its overlay
 * permission, quiet-hours behaviour and the protocols allowed to use it.
 */
@Composable
internal fun FullScreenAlertsGroup(
    settings: NotificationSettings,
    onUpdate: ((NotificationSettings) -> NotificationSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    // Re-check when returning from the system overlay-permission screen; otherwise the
    // cached "false" sends the user back to system settings on every tap.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    FullScreenAlertsGroupContent(
        settings = settings,
        hasOverlayPermission = hasOverlayPermission,
        onRequestPermission = { context.startActivity(overlayPermissionIntent(context)) },
        onUpdate = onUpdate,
        modifier = modifier
    )
}

@Composable
private fun FullScreenAlertsGroupContent(
    settings: NotificationSettings,
    hasOverlayPermission: Boolean,
    onRequestPermission: () -> Unit,
    onUpdate: ((NotificationSettings) -> NotificationSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val popupOn = settings.emergencyPopupEnabled
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        SettingsGroup(title = "Full-screen alerts") {
            // Not an optimistic SwitchRow: turning it on without the overlay permission opens the
            // system permission screen instead, and the switch must stay off.
            // A switch row for accessibility (role Switch, On / Off), controlled rather than optimistic.
            SettingsRow(
                title = "Emergency popup",
                subtitle = "Full-screen CMAS/WEA-style alert for critical threats",
                icon = Icons.Default.Warning,
                modifier = Modifier.toggleable(
                    value = popupOn,
                    role = Role.Switch,
                    onValueChange = {
                        if (!popupOn && !hasOverlayPermission) onRequestPermission()
                        else onUpdate { it.copy(emergencyPopupEnabled = !popupOn) }
                    }
                ),
                trailing = { Switch(checked = popupOn, onCheckedChange = null) }
            )
            if (popupOn && !hasOverlayPermission) {
                OverlayPermissionWarning(onGrant = onRequestPermission)
            }
            SettingsDivider()
            SwitchRow(
                title = "Full-screen alert during quiet hours",
                subtitle = "Off: critical threats during quiet hours post a normal notification " +
                    "instead of taking over the screen",
                checked = settings.emergencyPopupDuringQuietHours,
                enabled = popupOn,
                onCheckedChange = { checked -> onUpdate { it.copy(emergencyPopupDuringQuietHours = checked) } }
            )
        }
        SettingsGroup(title = "Full-screen alert allowed for") {
            DetectionProtocol.entries.forEachIndexed { index, protocol ->
                if (index > 0) SettingsDivider()
                SwitchRow(
                    title = protocol.displayName,
                    checked = protocol.name !in settings.emergencyPopupDisabledProtocols,
                    enabled = popupOn,
                    onCheckedChange = { allowed ->
                        onUpdate { current ->
                            val disabled = current.emergencyPopupDisabledProtocols.toMutableSet()
                            if (allowed) disabled.remove(protocol.name) else disabled.add(protocol.name)
                            current.copy(emergencyPopupDisabledProtocols = disabled)
                        }
                    }
                )
            }
        }
        Text(
            text = "Shows a full-screen alert like government emergency broadcasts when CRITICAL " +
                "surveillance threats are detected. Displays above lock screen.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun OverlayPermissionWarning(onGrant: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs),
        color = MaterialTheme.colorScheme.errorContainer,
        shape = FlockTheme.shapes.sm
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {}
            ) {
                Text(
                    text = "Permission required",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    text = "Allow \"Display over other apps\" to show emergency alerts",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            TextButton(
                onClick = onGrant,
                modifier = Modifier.semantics { contentDescription = "Grant display over other apps permission" }
            ) { Text("Grant") }
        }
    }
}

@Composable
internal fun VibratePatternDialog(
    current: VibratePattern,
    onSelect: (VibratePattern) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Vibration pattern", modifier = Modifier.headingSemantics()) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                VibratePattern.entries.forEach { pattern ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = FlockTheme.sizes.touchTarget)
                            .selectable(
                                selected = current == pattern,
                                role = Role.RadioButton,
                                onClick = { onSelect(pattern) }
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
                    ) {
                        RadioButton(selected = current == pattern, onClick = null)
                        Text(pattern.displayName, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun QuietHoursDialog(
    startHour: Int,
    endHour: Int,
    onDismiss: () -> Unit,
    onConfirm: (start: Int, end: Int) -> Unit
) {
    var selectedStart by remember { mutableIntStateOf(startHour) }
    var selectedEnd by remember { mutableIntStateOf(endHour) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quiet hours", modifier = Modifier.headingSemantics()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                Text(
                    text = "Only CRITICAL alerts will vibrate/sound during quiet hours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Start time", style = MaterialTheme.typography.labelMedium, modifier = Modifier.headingSemantics())
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    hourChoices(listOf(21, 22, 23, 0), startHour).forEach { hour ->
                        FilterChip(
                            selected = selectedStart == hour,
                            onClick = { selectedStart = hour },
                            label = { Text(formatHour(hour)) }
                        )
                    }
                }
                Text("End time", style = MaterialTheme.typography.labelMedium, modifier = Modifier.headingSemantics())
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    hourChoices(listOf(6, 7, 8, 9), endHour).forEach { hour ->
                        FilterChip(
                            selected = selectedEnd == hour,
                            onClick = { selectedEnd = hour },
                            label = { Text(formatHour(hour)) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedStart, selectedEnd) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** The preset hours, plus the stored hour when it is not one of them, so the current value is always visible. */
internal fun hourChoices(presets: List<Int>, current: Int): List<Int> =
    if (current in presets) presets else listOf(current) + presets

// region Previews

@Composable
private fun NotificationSectionsGallery() {
    val settings = NotificationSettings(emergencyPopupDisabledProtocols = setOf(DetectionProtocol.entries.first().name))
    Column(
        modifier = Modifier.padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        SettingsGroup(title = "Alert by threat level") {
            notificationThreatLevels.forEachIndexed { index, level ->
                if (index > 0) SettingsDivider()
                ThreatLevelSwitchRow(level = level, checked = settings.alertsEnabledFor(level), onCheckedChange = {})
            }
        }
        FullScreenAlertsGroupContent(
            settings = settings,
            hasOverlayPermission = false,
            onRequestPermission = {},
            onUpdate = {}
        )
    }
}

@Preview(name = "Notification sections - dark", heightDp = 1400)
@Composable
private fun NotificationSectionsDarkPreview() {
    FlockYouTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ProvideAdvancedMode(advancedMode = false) { NotificationSectionsGallery() }
        }
    }
}

@Preview(name = "Notification sections - light", heightDp = 1400)
@Composable
private fun NotificationSectionsLightPreview() {
    FlockYouTheme(darkTheme = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            ProvideAdvancedMode(advancedMode = false) { NotificationSectionsGallery() }
        }
    }
}

// endregion
