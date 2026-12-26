@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.headingSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DangerZone
import com.flockyou.data.NukeSettings
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.AppLockManager
import com.flockyou.security.DuressAuthenticator
import com.flockyou.service.nuke.NukeTriggerMonitor
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.launch

/*
 * Settings > Privacy and security > Emergency wipe (Route.NukeSettings, only with OemFeatureFlags.NUKE_ENABLED).
 *
 * Triggers are configured first and armed separately: every trigger group is always visible and editable
 * (NukeTriggerSections.kt), and nothing fires until the wipe is armed (each trigger path checks nukeEnabled).
 * Arming asks for confirmation listing the triggers and the wipe scope; it is possible only once a trigger is
 * configured (NukeArmingPolicy). Disarming is immediate. Danger zones are picked on a map (DangerZonePicker.kt).
 */

/** Picker target for a new zone. */
private const val NEW_ZONE = "\u0000new"

@Composable
fun NukeSettingsScreen(
    nukeSettingsRepository: NukeSettingsRepository,
    appLockManager: AppLockManager,
    duressAuthenticator: DuressAuthenticator,
    onNavigateBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settings by nukeSettingsRepository.settings.collectAsStateWithLifecycle(initialValue = NukeSettings())
    val update: NukeUpdate = remember(nukeSettingsRepository, scope) {
        { block -> scope.launch { nukeSettingsRepository.block() } }
    }
    val context = LocalContext.current
    // Arming or switching the trigger on while already offline starts its timer now, not at the next network change
    val updateNetwork: NukeUpdate = remember(nukeSettingsRepository, scope, context) {
        { block ->
            scope.launch {
                nukeSettingsRepository.block()
                NukeTriggerMonitor.recheckNetwork(context)
            }
        }
    }
    val pinLockFlow = remember(appLockManager) { appLockManager.pinLockActive() }
    val pinLock by pinLockFlow.collectAsStateWithLifecycle(initialValue = false)

    // Parsed once per change of the stored value, not on every recomposition
    val zones = remember(settings.dangerZonesJson) { settings.getDangerZones() }
    val enabledTriggers = remember(settings, pinLock) { NukeArmingPolicy.enabledTriggerLabels(settings, pinLock) }
    val incompleteTriggers = remember(settings, pinLock) { NukeArmingPolicy.incompleteTriggers(settings, pinLock) }

    var showDuressPinDialog by remember { mutableStateOf(false) }
    var showRemoveDuressConfirm by remember { mutableStateOf(false) }
    var showArmConfirmDialog by remember { mutableStateOf(false) }
    var zoneToDelete by remember { mutableStateOf<DangerZone?>(null) }
    // Map picker target: null = closed, NEW_ZONE = add, otherwise the id of the zone being edited
    var pickerTarget by rememberSaveable { mutableStateOf<String?>(null) }
    // Coordinate-entry dialog (builds without the map feature): null = closed, NEW_ZONE = add, otherwise zone id
    var coordinatesTarget by rememberSaveable { mutableStateOf<String?>(null) }

    val openZoneEditor: (String) -> Unit = { target ->
        if (OemFeatureFlags.MAP_ENABLED) pickerTarget = target else coordinatesTarget = target
    }
    val saveZone: (DangerZone) -> Unit = { zone ->
        val exists = zones.any { it.id == zone.id }
        scope.launch {
            if (exists) {
                nukeSettingsRepository.setDangerZones(zones.map { if (it.id == zone.id) zone else it })
            } else {
                nukeSettingsRepository.addDangerZone(zone)
            }
        }
    }

    val target = pickerTarget
    if (target != null) {
        DangerZonePicker(
            zones = zones,
            editing = zones.firstOrNull { it.id == target },
            onSave = { zone ->
                saveZone(zone)
                pickerTarget = null
            },
            onEditZone = { pickerTarget = it.id },
            onRequestDelete = { zoneToDelete = it },
            onClose = { pickerTarget = null }
        )
    } else {
        Scaffold(
            topBar = { FlockTopBar(title = "Emergency wipe", onBack = onNavigateBack) }
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                item(key = "arm", contentType = "arm") {
                    ArmCard(
                        armed = settings.nukeEnabled,
                        enabledTriggers = enabledTriggers,
                        incompleteTriggers = incompleteTriggers,
                        blockedReason = NukeArmingPolicy.armBlockedReason(settings, pinLock),
                        onArm = { showArmConfirmDialog = true },
                        onDisarm = { updateNetwork { setNukeEnabled(false) } }
                    )
                }
                item(key = "banner", contentType = "banner") {
                    StateBanner(armed = settings.nukeEnabled)
                }
                item(key = "usb", contentType = "trigger") { UsbTriggerSection(settings, update) }
                item(key = "auth", contentType = "trigger") { FailedAuthTriggerSection(settings, update) }
                item(key = "deadman", contentType = "trigger") { DeadManTriggerSection(settings, update) }
                item(key = "network", contentType = "trigger") { NetworkIsolationTriggerSection(settings, updateNetwork) }
                item(key = "sim", contentType = "trigger") { SimRemovalTriggerSection(settings, update) }
                item(key = "reboot", contentType = "trigger") { RapidRebootTriggerSection(settings, update) }
                item(key = "geofence", contentType = "trigger") {
                    GeofenceTriggerSection(
                        settings = settings,
                        zones = zones,
                        update = update,
                        onAddZone = { openZoneEditor(NEW_ZONE) },
                        onEditZone = { openZoneEditor(it.id) },
                        onDeleteZone = { zoneToDelete = it },
                        onZoneEnabledChange = { zone, enabled ->
                            update { setDangerZones(zones.map { if (it.id == zone.id) it.copy(enabled = enabled) else it }) }
                        }
                    )
                }
                item(key = "duress", contentType = "trigger") {
                    DuressPinSection(
                        settings = settings,
                        update = update,
                        onSetPin = { showDuressPinDialog = true },
                        onRemovePin = { showRemoveDuressConfirm = true }
                    )
                }
                item(key = "wipe", contentType = "wipe") { WipeOptionsSection(settings, update) }
                item(key = "technical", contentType = "technical") { NukeTechnicalDetails(settings, zones, pinLock) }
                item(key = "bottom", contentType = "spacer") { Spacer(modifier = Modifier.height(FlockTheme.spacing.xxl)) }
            }
        }
    }

    if (showArmConfirmDialog) {
        ConfirmDialog(
            title = "Arm emergency wipe?",
            message = NukeArmingPolicy.armConfirmationMessage(settings, pinLock),
            confirmLabel = "Arm",
            destructive = true,
            icon = Icons.Filled.Warning,
            confirmEnabled = NukeArmingPolicy.canArm(settings, pinLock),
            onConfirm = {
                showArmConfirmDialog = false
                if (NukeArmingPolicy.canArm(settings, pinLock)) updateNetwork { setNukeEnabled(true) }
            },
            onDismiss = { showArmConfirmDialog = false }
        )
    }

    if (showRemoveDuressConfirm) {
        ConfirmDialog(
            title = "Remove the duress PIN?",
            message = "Entering it will no longer wipe data, and the duress PIN trigger is switched off. You can " +
                "set a new duress PIN later.",
            confirmLabel = "Remove",
            destructive = true,
            icon = Icons.Filled.DeleteForever,
            onConfirm = {
                showRemoveDuressConfirm = false
                scope.launch { duressAuthenticator.removeDuressPin() }
            },
            onDismiss = { showRemoveDuressConfirm = false }
        )
    }

    zoneToDelete?.let { zone ->
        ConfirmDialog(
            title = "Delete this danger zone?",
            message = "\"${zone.name}\" will no longer trigger a wipe. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            icon = Icons.Filled.DeleteForever,
            onConfirm = {
                zoneToDelete = null
                if (pickerTarget == zone.id) pickerTarget = null
                scope.launch { nukeSettingsRepository.removeDangerZone(zone.id) }
            },
            onDismiss = { zoneToDelete = null }
        )
    }

    if (showDuressPinDialog) {
        SetDuressPinDialog(
            appLockManager = appLockManager,
            duressAuthenticator = duressAuthenticator,
            onDismiss = { showDuressPinDialog = false },
            onPinSet = { showDuressPinDialog = false }
        )
    }

    coordinatesTarget?.let { coordTarget ->
        DangerZoneCoordinatesDialog(
            initial = zones.firstOrNull { it.id == coordTarget },
            onDismiss = { coordinatesTarget = null },
            onSave = { zone ->
                saveZone(zone)
                coordinatesTarget = null
            }
        )
    }
}

/** State of the wipe: ARMED / Not armed, the triggers that are on, and the arm / disarm action. */
@Composable
private fun ArmCard(
    armed: Boolean,
    enabledTriggers: List<String>,
    incompleteTriggers: List<String>,
    blockedReason: String?,
    onArm: () -> Unit,
    onDisarm: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = if (armed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            // One heading node ("Emergency wipe, Triggers are active, ARMED"); polite live region so the
            // arming / disarming result is announced.
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = if (armed) Icons.Filled.Warning else Icons.Filled.Shield,
                    contentDescription = null,
                    tint = if (armed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconLg)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Emergency wipe",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (armed) "Triggers are active" else "No automatic wipe will occur",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (armed) StatusChip("ARMED", StatusTone.ERROR) else StatusChip("Not armed", StatusTone.INACTIVE)
            }

            Text(
                text = if (enabledTriggers.isEmpty()) "No trigger is configured" else "Triggers on",
                modifier = Modifier.headingSemantics(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            enabledTriggers.forEach { label ->
                Text(text = "- $label", style = MaterialTheme.typography.bodySmall)
            }
            incompleteTriggers.forEach { text ->
                Text(
                    text = "Not ready: $text",
                    style = MaterialTheme.typography.bodySmall,
                    color = FlockTheme.colors.statusWarning
                )
            }

            if (armed) {
                OutlinedButton(onClick = onDisarm, modifier = Modifier.fillMaxWidth()) { Text("Disarm") }
            } else {
                if (blockedReason != null) {
                    Text(
                        text = blockedReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = onArm,
                    enabled = blockedReason == null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Arm") }
            }
        }
    }
}

/** While armed: the data-loss warning. While not armed: triggers do nothing until armed. */
@Composable
private fun StateBanner(armed: Boolean) {
    val container = if (armed) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = FlockTheme.opacity.scrim)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(container, FlockTheme.shapes.md)
            .padding(FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Icon(
            imageVector = if (armed) Icons.Filled.Warning else Icons.Filled.Info,
            contentDescription = null,
            tint = if (armed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = if (armed) {
                "Warning: Enabled triggers can permanently destroy your data. Configure carefully to avoid " +
                    "accidental data loss."
            } else {
                "Not armed: the triggers below can be set up now but do nothing until you arm the emergency wipe."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (armed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Advanced mode only: every NukeSettings field. Secrets (duress PIN hash / salt) show as set / not set and the
 * danger zones JSON is shown parsed (NukeArmingPolicy.technicalFields).
 */
@Composable
private fun NukeTechnicalDetails(settings: NukeSettings, zones: List<DangerZone>, pinLock: Boolean) {
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        KeyValueRow(label = "Armed (nukeEnabled)", value = settings.nukeEnabled.toString())
        KeyValueRow(label = "Can arm", value = NukeArmingPolicy.canArm(settings, pinLock).toString())
        KeyValueRow(label = "Any trigger enabled", value = settings.hasAnyTriggerEnabled().toString())
        KeyValueRow(label = "Danger zones", value = zones.size.toString())
        KeyValueRow(label = "Duress PIN", value = if (settings.duressPinHash.isNotBlank()) "set" else "not set")
        val fields = remember(settings) { NukeArmingPolicy.technicalFields(settings) }
        RawFieldsSection(fields = fields, title = "All settings")
    }
}

@Composable
private fun SetDuressPinDialog(
    appLockManager: AppLockManager,
    duressAuthenticator: DuressAuthenticator,
    onDismiss: () -> Unit,
    onPinSet: () -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var step by remember { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(if (step == 1) "Set duress PIN" else "Confirm duress PIN") },
        text = {
            Column {
                Text(
                    text = if (step == 1) {
                        "Enter a 4-8 digit PIN. This PIN will WIPE ALL DATA when used. Must be different from your " +
                            "unlock PIN."
                    } else {
                        "Re-enter the duress PIN to confirm"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
                OutlinedTextField(
                    value = if (step == 1) pin else confirmPin,
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            if (step == 1) pin = value else confirmPin = value
                            error = null
                        }
                    },
                    label = { Text("Duress PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (step == 1) {
                        if (pin.length < 4) error = "PIN must be at least 4 digits" else step = 2
                    } else if (confirmPin != pin) {
                        error = "PINs don't match"
                        confirmPin = ""
                    } else {
                        scope.launch {
                            val success = try {
                                val (normalHash, normalSalt) = appLockManager.getStoredPinCredentials()
                                duressAuthenticator.setDuressPin(
                                    pin = pin,
                                    normalPinHash = normalHash,
                                    normalPinSalt = normalSalt
                                )
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                false
                            }
                            if (success) onPinSet() else error = "Failed to set duress PIN"
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) {
                Text(if (step == 1) "Next" else "Set duress PIN")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (step == 2) {
                    step = 1
                    confirmPin = ""
                    error = null
                } else {
                    onDismiss()
                }
            }) {
                Text(if (step == 2) "Back" else "Cancel")
            }
        }
    )
}

// region Previews

@Composable
private fun ArmCardPreviewContent() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        ArmCard(
            armed = false,
            enabledTriggers = emptyList(),
            incompleteTriggers = listOf("Duress PIN: no PIN set"),
            blockedReason = "Switch on and configure at least one trigger below before arming.",
            onArm = {},
            onDisarm = {}
        )
        StateBanner(armed = false)
        ArmCard(
            armed = true,
            enabledTriggers = listOf(NukeArmingPolicy.LABEL_USB, NukeArmingPolicy.LABEL_DEAD_MAN),
            incompleteTriggers = emptyList(),
            blockedReason = null,
            onArm = {},
            onDisarm = {}
        )
        StateBanner(armed = true)
        NukeTechnicalDetails(NukeSettings(duressPinHash = "secret"), emptyList(), pinLock = true)
    }
}

@Preview(name = "Emergency wipe arm card - dark", widthDp = 390, heightDp = 1400)
@Composable
private fun ArmCardDarkPreview() {
    FlockYouTheme { ArmCardPreviewContent() }
}

@Preview(name = "Emergency wipe arm card - advanced, light", widthDp = 390, heightDp = 1400)
@Composable
private fun ArmCardAdvancedPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { ArmCardPreviewContent() } }
}

// endregion
