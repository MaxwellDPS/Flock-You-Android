package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.DangerZone
import com.flockyou.data.NukeSettings
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Trigger groups of the Emergency wipe screen (NukeSettingsScreen). Every group is always visible and editable,
 * armed or not: triggers are configured first and only act once the wipe is armed.
 *
 * Writes go through a [NukeUpdate]: `update { setUsbTriggerEnabled(it) }` launches the repository call in the
 * screen's scope. Switches move immediately (SwitchRow is optimistic); sliders save once, on release (SliderRow).
 */

/** Runs a repository write in the screen's coroutine scope. */
internal typealias NukeUpdate = (suspend NukeSettingsRepository.() -> Unit) -> Unit

/**
 * One trigger: a switch row with the trigger name and description, what happens when it is on / off, then its
 * options (always shown, so the trigger can be set up before switching it on).
 */
@Composable
private fun TriggerGroup(
    title: String,
    description: String,
    icon: ImageVector,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    whenOnText: String,
    whenOffText: String,
    content: @Composable ColumnScope.() -> Unit
) {
    SettingsGroup {
        // The trigger switch doubles as the group heading, so heading navigation jumps trigger to trigger.
        SwitchRow(
            title = title,
            subtitle = description,
            icon = icon,
            checked = enabled,
            onCheckedChange = onEnabledChange,
            modifier = Modifier.semantics { heading() }
        )
        TriggerConsequences(enabled = enabled, whenOnText = whenOnText, whenOffText = whenOffText)
        SettingsDivider()
        content()
    }
}

/** "When on" / "When off" lines; the one matching the current state is emphasised, the other muted. */
@Composable
private fun TriggerConsequences(enabled: Boolean, whenOnText: String, whenOffText: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        ConsequenceLine(
            label = "When on",
            text = whenOnText,
            icon = Icons.Filled.CheckCircle,
            active = enabled,
            accent = MaterialTheme.colorScheme.primary
        )
        ConsequenceLine(
            label = "When off",
            text = whenOffText,
            icon = Icons.Filled.Cancel,
            active = !enabled,
            accent = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun ConsequenceLine(
    label: String,
    text: String,
    icon: ImageVector,
    active: Boolean,
    accent: androidx.compose.ui.graphics.Color
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.disabled)
    // One node per line: "When on: ..., Applies now". The emphasis is otherwise only colour.
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {
            stateDescription = if (active) "Applies now" else "Does not apply now"
        },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) accent else muted,
            modifier = Modifier.size(FlockTheme.sizes.iconXs)
        )
        Column {
            Text(
                text = "$label:",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (active) accent else muted
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (active) MaterialTheme.colorScheme.onSurface else muted
            )
        }
    }
}

@Composable
internal fun UsbTriggerSection(settings: NukeSettings, update: NukeUpdate) {
    TriggerGroup(
        title = "USB / ADB detection",
        description = "Trigger when forensic tools connect via USB",
        icon = Icons.Filled.Usb,
        enabled = settings.usbTriggerEnabled,
        onEnabledChange = { v -> update { setUsbTriggerEnabled(v) } },
        whenOnText = "Data will be wiped if USB debugging or a data connection is detected. Protects against " +
            "forensic extraction tools.",
        whenOffText = "USB connections will not trigger any wipe. The device can be connected to computers " +
            "without protection."
    ) {
        SwitchRow(
            title = "Trigger on data connection",
            checked = settings.usbTriggerOnDataConnection,
            onCheckedChange = { v -> update { setUsbTriggerOnDataConnection(v) } }
        )
        SettingsDivider()
        SwitchRow(
            title = "Trigger when ADB detected",
            checked = settings.usbTriggerOnAdbConnection,
            onCheckedChange = { v -> update { setUsbTriggerOnAdbConnection(v) } }
        )
        SettingsDivider()
        SliderRow(
            title = "Delay before wipe",
            subtitle = "Instant to 1 minute",
            value = settings.usbTriggerDelaySeconds,
            onValueChangeFinished = { v -> update { setUsbTriggerDelaySeconds(v) } },
            valueRange = 0..60,
            valueLabel = { "${it}s" }
        )
    }
}

@Composable
internal fun FailedAuthTriggerSection(settings: NukeSettings, update: NukeUpdate) {
    TriggerGroup(
        title = "Failed authentication",
        description = "Trigger after multiple failed unlock attempts",
        icon = Icons.Filled.Lock,
        enabled = settings.failedAuthTriggerEnabled,
        onEnabledChange = { v -> update { setFailedAuthTriggerEnabled(v) } },
        whenOnText = "Data wiped after ${settings.failedAuthThreshold} failed PIN / password attempts. Protects " +
            "against brute-force attacks.",
        whenOffText = "Unlimited unlock attempts allowed. No protection against someone guessing your PIN."
    ) {
        SliderRow(
            title = "Failed attempts threshold",
            subtitle = "3 to 50 attempts",
            value = settings.failedAuthThreshold,
            onValueChangeFinished = { v -> update { setFailedAuthThreshold(v) } },
            valueRange = 3..50,
            valueLabel = { "$it attempts" }
        )
        SettingsDivider()
        // Same 1..168 h bound as NukeSettingsRepository.setFailedAuthResetHours, whole hours.
        SliderRow(
            title = "Reset counter after",
            subtitle = "1 hour to 7 days",
            value = settings.failedAuthResetHours,
            onValueChangeFinished = { v -> update { setFailedAuthResetHours(v) } },
            valueRange = 1..168,
            valueLabel = { "$it hours" }
        )
    }
}

@Composable
internal fun DeadManTriggerSection(settings: NukeSettings, update: NukeUpdate) {
    TriggerGroup(
        title = "Dead man's switch",
        description = "Wipe if not authenticated within a time limit",
        icon = Icons.Filled.Timer,
        enabled = settings.deadManSwitchEnabled,
        onEnabledChange = { v -> update { setDeadManSwitchEnabled(v) } },
        whenOnText = "Data wiped after ${formatNukeHours(settings.deadManSwitchHours)} without unlocking the app. " +
            "Protects if you become incapacitated.",
        whenOffText = "No time-based protection. Data remains indefinitely even if you cannot access the device."
    ) {
        SliderRow(
            title = "Time until wipe",
            subtitle = "1 hour to 7 days",
            value = settings.deadManSwitchHours.coerceIn(1, 168),
            onValueChangeFinished = { v -> update { setDeadManSwitchHours(v) } },
            valueRange = 1..168,
            valueLabel = { formatNukeHours(it) }
        )
        SettingsDivider()
        SwitchRow(
            title = "Show warning before wipe",
            checked = settings.deadManSwitchWarningEnabled,
            onCheckedChange = { v -> update { setDeadManSwitchWarningEnabled(v) } }
        )
        // The warning has to come before the wipe: lead time below the time until wipe
        val maxWarningHours = (settings.deadManSwitchHours - 1).coerceIn(1, 48)
        if (settings.deadManSwitchWarningEnabled && maxWarningHours > 1) {
            SettingsDivider()
            SliderRow(
                title = "Warning before wipe",
                subtitle = "1 hour to ${formatNukeHours(maxWarningHours)}",
                value = settings.deadManSwitchWarningHours.coerceIn(1, maxWarningHours),
                onValueChangeFinished = { v -> update { setDeadManSwitchWarningHours(v) } },
                valueRange = 1..maxWarningHours,
                valueLabel = { "$it hours" }
            )
        }
    }
}

@Composable
internal fun NetworkIsolationTriggerSection(settings: NukeSettings, update: NukeUpdate) {
    TriggerGroup(
        title = "Network isolation",
        description = "Trigger when the device is isolated from networks",
        icon = Icons.Filled.AirplanemodeActive,
        enabled = settings.networkIsolationTriggerEnabled,
        onEnabledChange = { v -> update { setNetworkIsolationTriggerEnabled(v) } },
        whenOnText = "Data wiped after ${settings.networkIsolationHours} hours of complete network isolation. " +
            "Protects in Faraday cage scenarios.",
        whenOffText = "Airplane mode and network isolation will not trigger a wipe. The device can be isolated " +
            "indefinitely."
    ) {
        SliderRow(
            title = "Hours offline before wipe",
            subtitle = "1 hour to 2 days",
            value = settings.networkIsolationHours.coerceIn(1, 48),
            onValueChangeFinished = { v -> update { setNetworkIsolationHours(v) } },
            valueRange = 1..48,
            valueLabel = { "$it hours" }
        )
        SettingsDivider()
        SwitchRow(
            title = "Require both airplane mode AND no network",
            checked = settings.networkIsolationRequireBoth,
            onCheckedChange = { v -> update { setNetworkIsolationRequireBoth(v) } }
        )
    }
}

@Composable
internal fun SimRemovalTriggerSection(settings: NukeSettings, update: NukeUpdate) {
    TriggerGroup(
        title = "SIM removal",
        description = "Trigger when the SIM card is removed",
        icon = Icons.Filled.SimCard,
        enabled = settings.simRemovalTriggerEnabled,
        onEnabledChange = { v -> update { setSimRemovalTriggerEnabled(v) } },
        whenOnText = "Data wiped ${formatNukeSeconds(settings.simRemovalDelaySeconds)} after SIM removal. " +
            "Protects if someone tries to prevent tracking.",
        whenOffText = "The SIM card can be removed without consequence. A common forensic technique to disable " +
            "tracking."
    ) {
        SliderRow(
            title = "Delay after SIM removal",
            subtitle = "Immediate to 10 minutes",
            value = settings.simRemovalDelaySeconds.coerceIn(0, 600),
            onValueChangeFinished = { v -> update { setSimRemovalDelaySeconds(v) } },
            valueRange = 0..600,
            valueLabel = { formatNukeSeconds(it) }
        )
        SettingsDivider()
        SwitchRow(
            title = "Only if SIM was previously present",
            checked = settings.simRemovalTriggerOnPreviouslyPresent,
            onCheckedChange = { v -> update { setSimRemovalTriggerOnPreviouslyPresent(v) } }
        )
    }
}

@Composable
internal fun RapidRebootTriggerSection(settings: NukeSettings, update: NukeUpdate) {
    TriggerGroup(
        title = "Rapid reboot detection",
        description = "Trigger when the device reboots suspiciously fast",
        icon = Icons.Filled.RestartAlt,
        enabled = settings.rapidRebootTriggerEnabled,
        onEnabledChange = { v -> update { setRapidRebootTriggerEnabled(v) } },
        whenOnText = "Data wiped if the device reboots ${settings.rapidRebootCount} times in " +
            "${settings.rapidRebootWindowMinutes} minutes. Only reboots while armed count, and " +
            "only once the phone has been unlocked after the reboot.",
        whenOffText = "Multiple rapid reboots will not trigger a wipe. Forensic tools may exploit boot sequences."
    ) {
        SliderRow(
            title = "Reboot count threshold",
            value = settings.rapidRebootCount,
            onValueChangeFinished = { v -> update { setRapidRebootCount(v) } },
            valueRange = 2..10,
            valueLabel = { "$it reboots" }
        )
        SettingsDivider()
        SliderRow(
            title = "Time window",
            value = settings.rapidRebootWindowMinutes.coerceIn(1, 30),
            onValueChangeFinished = { v -> update { setRapidRebootWindowMinutes(v) } },
            valueRange = 1..30,
            valueLabel = { "$it minutes" }
        )
    }
}

/**
 * Geofence trigger with its danger zones. [zones] is the parsed [NukeSettings.dangerZonesJson] (parsed once by the
 * caller, not here). Zone rows: name, coarse description ("Zone 1 · 300 m"; coordinates added in advanced mode),
 * enabled switch and delete; tapping a row edits the zone.
 */
@Composable
internal fun GeofenceTriggerSection(
    settings: NukeSettings,
    zones: List<DangerZone>,
    update: NukeUpdate,
    onAddZone: () -> Unit,
    onEditZone: (DangerZone) -> Unit,
    onDeleteZone: (DangerZone) -> Unit,
    onZoneEnabledChange: (DangerZone, Boolean) -> Unit
) {
    val zoneCount = zones.size
    TriggerGroup(
        title = "Geofence (danger zones)",
        description = "Trigger when entering specific locations",
        icon = Icons.Filled.LocationOn,
        enabled = settings.geofenceTriggerEnabled,
        onEnabledChange = { v -> update { setGeofenceTriggerEnabled(v) } },
        whenOnText = "Data wiped when entering " +
            (if (zoneCount > 0) "$zoneCount configured danger zone${if (zoneCount > 1) "s" else ""}" else "configured danger zones") +
            ". Protects at known hostile locations. Leaving the zone during the delay does not stop the wipe; " +
            "disarming does.",
        whenOffText = "Location-based triggers disabled. The device can be taken anywhere without automatic wipe."
    ) {
        SliderRow(
            title = "Delay when entering zone",
            subtitle = "Immediate to 5 minutes",
            value = settings.geofenceTriggerDelaySeconds.coerceIn(0, 300),
            onValueChangeFinished = { v -> update { setGeofenceTriggerDelaySeconds(v) } },
            valueRange = 0..300,
            valueLabel = { formatNukeSeconds(it) }
        )
        SettingsDivider()
        Text(
            text = "Danger zones ($zoneCount)",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.headingSemantics().padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)
        )
        zones.forEachIndexed { index, zone ->
            DangerZoneRow(
                index = index,
                zone = zone,
                onEdit = { onEditZone(zone) },
                onDelete = { onDeleteZone(zone) },
                onEnabledChange = { onZoneEnabledChange(zone, it) }
            )
            SettingsDivider()
        }
        SettingsRow(
            title = "Add danger zone",
            icon = Icons.Filled.Add,
            onClick = onAddZone
        )
    }
}

@Composable
private fun DangerZoneRow(
    index: Int,
    zone: DangerZone,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onEnabledChange: (Boolean) -> Unit
) {
    val advanced = LocalAdvancedMode.current
    val summary = NukeArmingPolicy.zoneSummary(index, zone)
    val subtitle = if (advanced) "$summary · ${NukeArmingPolicy.zoneCoordinates(zone)}" else summary
    var enabled by remember(zone.enabled) { mutableStateOf(zone.enabled) }
    SettingsRow(
        title = zone.name,
        subtitle = subtitle,
        icon = Icons.Filled.LocationOn,
        onClick = onEdit,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        onEnabledChange(it)
                    },
                    modifier = Modifier.semantics { contentDescription = "${zone.name} enabled" }
                )
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "Delete ${zone.name}",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    )
}

/**
 * Duress PIN trigger. The PIN itself is never shown: only "Set" / "Not set". Setting opens the existing
 * SetDuressPinDialog ([onSetPin]); removing asks for confirmation first ([onRemovePin]).
 */
@Composable
internal fun DuressPinSection(
    settings: NukeSettings,
    update: NukeUpdate,
    onSetPin: () -> Unit,
    onRemovePin: () -> Unit
) {
    val isPinSet = settings.duressPinHash.isNotBlank()
    TriggerGroup(
        title = "Duress PIN",
        description = "Secondary PIN that wipes data instead of unlocking",
        icon = Icons.Filled.Warning,
        enabled = settings.duressPinEnabled,
        onEnabledChange = { v -> update { setDuressPinEnabled(v) } },
        whenOnText = "Entering the duress PIN wipes all data and shows a fake app. Use when forced to unlock " +
            "under coercion.",
        whenOffText = "No duress mechanism available. No way to secretly wipe data when forced to unlock."
    ) {
        SettingsRow(
            title = "Duress PIN",
            subtitle = if (isPinSet) "Duress PIN is set" else "No duress PIN set",
            icon = Icons.Filled.Key,
            trailing = {
                if (isPinSet) StatusChip("Set", StatusTone.ACTIVE) else StatusChip("Not set", StatusTone.INACTIVE)
            }
        )
        SettingsDivider()
        SettingsRow(
            title = if (isPinSet) "Change duress PIN" else "Set duress PIN",
            onClick = onSetPin,
            showChevron = true
        )
        if (isPinSet) {
            SettingsDivider()
            SettingsRow(
                title = "Remove duress PIN",
                icon = Icons.Filled.Delete,
                onClick = onRemovePin
            )
        }
        SettingsDivider()
        SwitchRow(
            title = "Show fake empty app after duress",
            checked = settings.duressPinShowFakeApp,
            onCheckedChange = { v -> update { setDuressPinShowFakeApp(v) } }
        )
    }
}

@Composable
internal fun WipeOptionsSection(settings: NukeSettings, update: NukeUpdate) {
    SettingsGroup(title = "Wipe options") {
        SwitchRow(
            title = "Wipe detection database",
            checked = settings.wipeDatabase,
            onCheckedChange = { v -> update { setWipeDatabase(v) } }
        )
        SettingsDivider()
        SwitchRow(
            title = "Wipe app settings",
            checked = settings.wipeSettings,
            onCheckedChange = { v -> update { setWipeSettings(v) } }
        )
        SettingsDivider()
        SwitchRow(
            title = "Wipe cache",
            checked = settings.wipeCache,
            onCheckedChange = { v -> update { setWipeCache(v) } }
        )
        SettingsDivider()
        SwitchRow(
            title = "Secure wipe (overwrite before delete)",
            checked = settings.secureWipe,
            onCheckedChange = { v -> update { setSecureWipe(v) } }
        )
        if (settings.secureWipe) {
            SettingsDivider()
            SliderRow(
                title = "Overwrite passes",
                subtitle = "1 pass to 7 passes (DoD)",
                value = settings.secureWipePasses.coerceIn(1, 7),
                onValueChangeFinished = { v -> update { setSecureWipePasses(v) } },
                valueRange = 1..7,
                valueLabel = { "$it passes" }
            )
            FlashStorageLimitationNotice()
        }
    }
}

/**
 * Secure overwrite is limited on flash storage: wear levelling may keep old data in unmapped blocks.
 */
@Composable
private fun FlashStorageLimitationNotice() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(FlockTheme.spacing.lg)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = FlockTheme.opacity.scrim),
                FlockTheme.shapes.sm
            )
            .padding(FlockTheme.spacing.md),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = Icons.Filled.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
            Text(
                text = "Flash storage limitations",
                modifier = Modifier.headingSemantics(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Modern flash storage (eMMC, UFS) uses wear leveling, which may retain old data in unmapped " +
                    "blocks even after secure overwrite. For maximum security, consider enabling full-disk " +
                    "encryption (which is standard on modern Android) and ensure your device uses hardware-backed " +
                    "encryption keys.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun formatNukeHours(hours: Int): String = when {
    hours < 24 -> "$hours hours"
    hours == 24 -> "1 day"
    hours % 24 == 0 -> "${hours / 24} days"
    else -> "${hours / 24}d ${hours % 24}h"
}

internal fun formatNukeSeconds(seconds: Int): String = when {
    seconds == 0 -> "Immediate"
    seconds < 60 -> "$seconds seconds"
    seconds == 60 -> "1 minute"
    seconds % 60 == 0 -> "${seconds / 60} minutes"
    else -> "${seconds / 60}m ${seconds % 60}s"
}

// region Previews

private val previewZones = listOf(
    DangerZone(id = "a", name = "Border crossing", latitude = 48.9988, longitude = -122.7566, radiusMeters = 300f),
    DangerZone(id = "b", name = "Station", latitude = 47.6062, longitude = -122.3321, radiusMeters = 1500f, enabled = false)
)

@Composable
private fun TriggerSectionsPreviewContent() {
    val settings = NukeSettings(usbTriggerEnabled = true, geofenceTriggerEnabled = true, duressPinHash = "x")
    val noop: NukeUpdate = {}
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        UsbTriggerSection(settings, noop)
        GeofenceTriggerSection(settings, previewZones, noop, {}, {}, {}, { _, _ -> })
        DuressPinSection(settings, noop, {}, {})
        WipeOptionsSection(settings, noop)
    }
}

@Preview(name = "Nuke triggers - dark", widthDp = 390, heightDp = 1800)
@Composable
private fun NukeTriggerSectionsDarkPreview() {
    FlockYouTheme { TriggerSectionsPreviewContent() }
}

@Preview(name = "Nuke triggers - advanced, light", widthDp = 390, heightDp = 1800)
@Composable
private fun NukeTriggerSectionsAdvancedPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { TriggerSectionsPreviewContent() } }
}

// endregion
