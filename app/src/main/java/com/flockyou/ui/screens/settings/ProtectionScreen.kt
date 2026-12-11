@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.MicPermissionState
import com.flockyou.ui.components.openAppPermissionSettings
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.settings.PresetSelectionPolicy
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Protection page (Protection.dc.html): preset cards, the "Sensors" card with per-sensor switch, sensitivity,
 * quiet trackers (Bluetooth LE) and a link to each sensor's device list; in advanced mode a "Technical details"
 * section with every detection setting. Registered for [Route.Protection] and the legacy [Route.DetectionSettings].
 */
@Composable
fun ProtectionScreen(
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit,
    viewModel: ProtectionViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val consentNeeded by viewModel.ultrasonicConsentNeeded.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Consent given but no microphone: ask for it right here, then retry the same enable call.
    val micGate = rememberUltrasonicEnableGate { on ->
        viewModel.setSensorEnabled(ProtectionSensors.ULTRASONIC, on)
    }

    ProtectionContent(
        state = state,
        privilegeMode = viewModel.privilegeMode,
        onNavigateBack = onNavigateBack,
        onApplyPreset = viewModel::applyPreset,
        onSensorEnabled = { id, on ->
            if (id == ProtectionSensors.ULTRASONIC) micGate.set(on) else viewModel.setSensorEnabled(id, on)
        },
        onSensitivity = viewModel::setSensitivity,
        onOpenSensor = { id -> onNavigate(Route.ProtectionSensor(id)) },
        onResetAll = viewModel::resetAllToDefaults,
        resyncKey = consentNeeded to micGate.resync,
        micDenial = micGate.denial,
        onOpenMicSettings = { openAppPermissionSettings(context) }
    )

    if (consentNeeded) {
        UltrasonicConsentDialog(
            onOpenPrivacy = {
                viewModel.dismissUltrasonicConsent()
                onNavigate(Route.Privacy)
            },
            onDismiss = viewModel::dismissUltrasonicConsent
        )
    }
}

@Composable
private fun ProtectionContent(
    state: ProtectionUiState?,
    privilegeMode: PrivilegeMode,
    onNavigateBack: () -> Unit,
    onApplyPreset: (ProtectionPreset) -> Unit,
    onSensorEnabled: (String, Boolean) -> Unit,
    onSensitivity: (String, Int) -> Unit,
    onOpenSensor: (String) -> Unit,
    onResetAll: () -> Unit = {},
    resyncKey: Any? = null,
    micDenial: MicPermissionState? = null,
    onOpenMicSettings: () -> Unit = {},
    initiallyExpanded: List<String> = listOf(ProtectionSensors.BLE)
) {
    val advanced = LocalAdvancedMode.current
    // Bluetooth LE starts expanded (as drawn); the set survives rotation and process death.
    val expandedIds = rememberSaveable(
        saver = listSaver<SnapshotStateList<String>, String>(
            save = { it.toList() },
            restore = { it.toMutableStateList() }
        )
    ) { initiallyExpanded.toMutableStateList() }
    var pendingPreset by rememberSaveable { mutableStateOf<ProtectionPreset?>(null) }
    var confirmResetAll by rememberSaveable { mutableStateOf(false) }

    val onPresetTapped: (ProtectionPreset) -> Unit = { tapped ->
        val s = state
        if (s != null) {
            when (PresetSelectionPolicy.decide(s.currentPreset, tapped, s.isCustomized)) {
                PresetSelectionPolicy.Action.IGNORE -> Unit
                // The repository's applyPreset(CUSTOM) only records the label.
                PresetSelectionPolicy.Action.MARK_CUSTOM_ONLY -> onApplyPreset(tapped)
                PresetSelectionPolicy.Action.APPLY -> onApplyPreset(tapped)
                PresetSelectionPolicy.Action.CONFIRM_THEN_APPLY -> pendingPreset = tapped
            }
        }
    }

    Scaffold(
        topBar = { FlockTopBar(title = "Protection level", onBack = onNavigateBack) }
    ) { padding ->
        if (state == null) {
            LoadingState(modifier = Modifier.padding(padding), message = "Loading protection settings")
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "legend", contentType = "legend") {
                // The legend of the preset radio group: a heading, so TalkBack can jump to the group.
                Text(
                    text = PROTECTION_LEGEND,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.headingSemantics()
                )
            }
            item(key = "presets", contentType = "presets") {
                ProtectionPresetCards(
                    currentPreset = state.currentPreset,
                    onPresetTapped = onPresetTapped
                )
            }
            val ultrasonicOn = state.rows.any { it.summary.id == ProtectionSensors.ULTRASONIC && it.summary.enabled }
            if (micDenial != null && !ultrasonicOn) {
                item(key = "mic_denied", contentType = "mic_denied") {
                    UltrasonicMicDeniedLine(denial = micDenial, onOpenSettings = onOpenMicSettings)
                }
            }
            // One card: SettingsGroup draws the rows on a single surface. Seven rows at most, and the
            // quiet-trackers block inside is a single ViewModel-backed block, not one per row.
            item(key = "sensors", contentType = "sensors") {
                ProtectionSensorsCard(
                    rows = state.rows,
                    expandedIds = expandedIds,
                    onToggleExpanded = { id ->
                        if (id in expandedIds) expandedIds.remove(id) else expandedIds.add(id)
                    },
                    onSensorEnabled = onSensorEnabled,
                    onSensitivity = onSensitivity,
                    onOpenSensor = onOpenSensor,
                    resyncKey = resyncKey
                )
            }
            if (advanced) {
                item(key = "technical", contentType = "technical") {
                    ProtectionTechnicalDetails(
                        settings = state.settings,
                        rawFields = state.rawFields,
                        isCustomized = state.isCustomized,
                        privilegeMode = privilegeMode
                    )
                }
                item(key = "reset_all", contentType = "reset_all") {
                    OutlinedButton(
                        onClick = { confirmResetAll = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = null)
                        Spacer(Modifier.width(FlockTheme.spacing.sm))
                        Text("Reset all detection settings to defaults")
                    }
                }
            }
        }
    }

    if (confirmResetAll) {
        ConfirmDialog(
            title = "Reset all detection settings?",
            message = "Every sensor switch, pattern, threshold and the protection level go back to the " +
                "built-in defaults. This cannot be undone.",
            confirmLabel = "Reset",
            dismissLabel = "Cancel",
            destructive = true,
            icon = Icons.Filled.Warning,
            onConfirm = {
                confirmResetAll = false
                onResetAll()
            },
            onDismiss = { confirmResetAll = false }
        )
    }

    pendingPreset?.let { preset ->
        ConfirmDialog(
            title = "Replace your settings?",
            message = "Switching to ${preset.displayName} replaces every detection pattern and threshold you " +
                "have changed. This cannot be undone.",
            confirmLabel = "Replace",
            dismissLabel = "Keep mine",
            destructive = true,
            icon = Icons.Filled.Warning,
            onConfirm = {
                pendingPreset = null
                onApplyPreset(preset)
            },
            onDismiss = { pendingPreset = null }
        )
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun ProtectionPreviewContent(settings: DetectionSettings) {
    ProtectionContent(
        state = protectionUiState(settings),
        privilegeMode = PrivilegeMode.Sideload,
        onNavigateBack = {},
        onApplyPreset = {},
        onSensorEnabled = { _, _ -> },
        onSensitivity = { _, _ -> },
        onOpenSensor = {},
        // Collapsed: the expanded Bluetooth LE row hosts QuietTrackersSetting, which needs Hilt.
        initiallyExpanded = emptyList()
    )
}

@Preview(name = "Protection - dark")
@Composable
private fun ProtectionDarkPreview() {
    FlockYouTheme { ProtectionPreviewContent(DetectionSettings()) }
}

@Preview(name = "Protection - light, custom preset")
@Composable
private fun ProtectionCustomLightPreview() {
    FlockYouTheme(darkTheme = false) {
        ProtectionPreviewContent(DetectionSettings(currentPreset = ProtectionPreset.CUSTOM))
    }
}

@Preview(name = "Protection - advanced")
@Composable
private fun ProtectionAdvancedPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) { ProtectionPreviewContent(DetectionSettings()) }
    }
}
