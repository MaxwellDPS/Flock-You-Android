@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.data.SecuritySettingsRepository
import com.flockyou.data.SurfaceSettings
import com.flockyou.data.SurfaceSettingsRepository
import com.flockyou.data.model.ThreatLevel
import com.flockyou.surface.SurfaceSignals
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SurfaceSettingsViewModel @Inject constructor(
    private val application: Application,
    private val repository: SurfaceSettingsRepository,
    securitySettingsRepository: SecuritySettingsRepository
) : ViewModel() {

    val settings = repository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SurfaceSettings()
    )

    val appLockEnabled = securitySettingsRepository.settings
        .map { it.appLockEnabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun update(transform: (SurfaceSettings) -> SurfaceSettings) {
        viewModelScope.launch {
            repository.update(transform)
            // The widget and tiles are drawn by the :scanning process, which may not be
            // running: wake it so the change shows at once
            SurfaceSignals.refresh(application)
        }
    }
}

/**
 * Settings for the home-screen widget, the Quick Settings tiles and how detection alerts
 * appear on a paired watch. There are no destructive actions on this page.
 */
@Composable
fun SurfaceSettingsScreen(
    viewModel: SurfaceSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    SurfaceSettingsContent(
        settings = settings,
        appLockEnabled = appLockEnabled,
        onUpdate = viewModel::update,
        onNavigateBack = onNavigateBack
    )
}

@Composable
private fun SurfaceSettingsContent(
    settings: SurfaceSettings,
    appLockEnabled: Boolean,
    onUpdate: ((SurfaceSettings) -> SurfaceSettings) -> Unit,
    onNavigateBack: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    var showLevelDialog by rememberSaveable { mutableStateOf(false) }

    if (showLevelDialog) {
        WearMinLevelDialog(
            current = settings.wearMinLevel,
            onSelect = { level ->
                onUpdate { it.copy(wearMinLevel = level) }
                showLevelDialog = false
            },
            onDismiss = { showLevelDialog = false }
        )
    }

    Scaffold(
        topBar = { FlockTopBar(title = "Widget, tiles and watch", onBack = onNavigateBack) }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            item(key = "widget_group", contentType = "group") {
                SettingsGroup(title = "Widget and Quick Settings tiles") {
                    SwitchRow(
                        icon = Icons.Default.VisibilityOff,
                        title = "Discreet mode",
                        subtitle = "Neutral label and icon, a plain level number, no device names " +
                            "and no threat wording on the widget and tiles",
                        checked = settings.discreetSurfaces,
                        onCheckedChange = { on -> onUpdate { it.copy(discreetSurfaces = on) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        icon = Icons.Default.Lock,
                        title = "Show details while app lock is on",
                        subtitle = if (appLockEnabled) {
                            "Off: the widget and alert notifications hide what was detected, and " +
                                "alerts cannot be marked from a notification"
                        } else {
                            "Only matters with app lock enabled (Security settings)"
                        },
                        checked = settings.showDetailWhenAppLocked,
                        onCheckedChange = { on -> onUpdate { it.copy(showDetailWhenAppLocked = on) } }
                    )
                }
            }
            item(key = "widget_note", contentType = "note") {
                SurfaceSectionNote(
                    "Add the widget from your launcher's widget list and the \"Scan\" and " +
                        "\"Status\" tiles from the Quick Settings editor. They show whether " +
                        "scanning is on and the highest threat level of the last hour."
                )
            }

            item(key = "watch_group", contentType = "group") {
                SettingsGroup(title = "Alerts on a watch") {
                    SwitchRow(
                        icon = Icons.Default.Watch,
                        title = "Send alerts to a paired watch",
                        subtitle = "Off: alerts stay on the phone",
                        checked = settings.bridgeToWearables,
                        onCheckedChange = { on -> onUpdate { it.copy(bridgeToWearables = on) } }
                    )
                    SettingsDivider()
                    SettingsRow(
                        icon = Icons.Default.FilterList,
                        title = "Lowest level sent to the watch",
                        subtitle = when {
                            !settings.bridgeToWearables -> "Turn on \"Send alerts to a paired watch\" to change this"
                            else -> wearMinLevelLabel(settings.wearMinLevel)
                        },
                        enabled = settings.bridgeToWearables,
                        onClick = { showLevelDialog = true },
                        showChevron = true
                    )
                    SettingsDivider()
                    SwitchRow(
                        icon = Icons.Default.Vibration,
                        title = "Vibration pattern per threat level",
                        subtitle = "Alerts use notification channels that carry the pattern, so a " +
                            "watch can tell the levels apart. The phone then vibrates through the " +
                            "channel instead of the app. Needs Vibrate on under Notifications",
                        checked = settings.levelVibrationChannels,
                        onCheckedChange = { on -> onUpdate { it.copy(levelVibrationChannels = on) } }
                    )
                }
            }
            item(key = "watch_note", contentType = "note") {
                SurfaceSectionNote(
                    "A paired watch mirrors the phone's alert notifications. No watch app " +
                        "and no Google Play services are involved. Which alerts are raised at " +
                        "all is set under Notifications."
                )
            }

            item(key = "alert_group", contentType = "group") {
                SettingsGroup(title = "Alert notifications (phone and watch)") {
                    SwitchRow(
                        icon = Icons.Default.VisibilityOff,
                        title = "Discreet alert text",
                        subtitle = "Alerts read \"New alert\" with a neutral icon; open the app to " +
                            "see what was detected",
                        checked = settings.discreetAlerts,
                        onCheckedChange = { on -> onUpdate { it.copy(discreetAlerts = on) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        icon = Icons.Default.TouchApp,
                        title = "Action buttons",
                        subtitle = "\"Mark reviewed\" and \"Mark false positive\" on each alert",
                        checked = settings.alertActionsEnabled,
                        onCheckedChange = { on -> onUpdate { it.copy(alertActionsEnabled = on) } }
                    )
                }
            }

            if (advanced) {
                item(key = "technical", contentType = "technical") {
                    TechnicalDetailsSection(
                        visibleInSimpleMode = false,
                        modifier = Modifier.padding(top = FlockTheme.spacing.lg)
                    ) {
                        KeyValueRow(label = "appLockEnabled", value = appLockEnabled.toString())
                        KeyValueRow(label = "wearMinLevel", value = settings.wearMinLevel.name)
                        RawFieldsSection(obj = settings, title = "SurfaceSettings")
                    }
                }
            }
        }
    }
}

private fun wearMinLevelLabel(level: ThreatLevel): String =
    if (level == ThreatLevel.INFO) "All alerts" else "${level.displayName} and above"

@Composable
private fun SurfaceSectionNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun WearMinLevelDialog(
    current: ThreatLevel,
    onSelect: (ThreatLevel) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lowest level sent to the watch") },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                val levelsBySeverity = remember { ThreatLevel.entries.sortedBy { it.severity } }
                // Least severe first; severity, not ordinal (the enum is most-severe-first)
                levelsBySeverity.forEach { level ->
                    // The row is the one radio control: 48dp high, announced with its label
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = FlockTheme.sizes.touchTarget)
                            .selectable(
                                selected = level == current,
                                role = Role.RadioButton,
                                onClick = { onSelect(level) }
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                    ) {
                        RadioButton(selected = level == current, onClick = null)
                        Text(
                            text = wearMinLevelLabel(level),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// region Previews

@Preview(name = "Widget, tiles and watch - simple")
@Composable
private fun SurfaceSettingsSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            SurfaceSettingsContent(settings = SurfaceSettings(), appLockEnabled = true, onUpdate = {}, onNavigateBack = {})
        }
    }
}

@Preview(name = "Widget, tiles and watch - advanced", heightDp = 1400)
@Composable
private fun SurfaceSettingsAdvancedPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            SurfaceSettingsContent(settings = SurfaceSettings(), appLockEnabled = false, onUpdate = {}, onNavigateBack = {})
        }
    }
}

// endregion
