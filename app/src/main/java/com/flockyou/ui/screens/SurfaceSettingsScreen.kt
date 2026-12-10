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
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.theme.FlockTheme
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
 * appear on a paired watch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SurfaceSettingsScreen(
    viewModel: SurfaceSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    var showLevelDialog by remember { mutableStateOf(false) }

    if (showLevelDialog) {
        WearMinLevelDialog(
            current = settings.wearMinLevel,
            onSelect = { level ->
                viewModel.update { it.copy(wearMinLevel = level) }
                showLevelDialog = false
            },
            onDismiss = { showLevelDialog = false }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Widget, Tiles & Watch") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            item { SectionHeader(title = "Widget and Quick Settings tiles") }
            item {
                SurfaceSectionNote(
                    "Add the widget from your launcher's widget list and the \"Scan\" and " +
                        "\"Status\" tiles from the Quick Settings editor. They show whether " +
                        "scanning is on and the highest threat level of the last hour."
                )
            }
            item {
                SettingsGroup {
                    SettingsSwitchRow(
                        icon = Icons.Default.VisibilityOff,
                        title = "Discreet mode",
                        subtitle = "Neutral label and icon, a plain level number, no device names " +
                            "and no threat wording on the widget and tiles",
                        checked = settings.discreetSurfaces,
                        onCheckedChange = { on -> viewModel.update { it.copy(discreetSurfaces = on) } }
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Default.Lock,
                        title = "Show details while app lock is on",
                        subtitle = if (appLockEnabled) {
                            "Off: the widget and alert notifications hide what was detected, and " +
                                "alerts cannot be marked from a notification"
                        } else {
                            "Only matters with app lock enabled (Security settings)"
                        },
                        checked = settings.showDetailWhenAppLocked,
                        onCheckedChange = { on -> viewModel.update { it.copy(showDetailWhenAppLocked = on) } }
                    )
                }
            }

            item {
                SectionHeader(
                    title = "Alerts on a watch",
                    modifier = Modifier.padding(top = FlockTheme.spacing.lg)
                )
            }
            item {
                SurfaceSectionNote(
                    "A paired watch mirrors the phone's alert notifications. No watch app " +
                        "and no Google Play services are involved. Which alerts are raised at " +
                        "all is set under Notifications."
                )
            }
            item {
                SettingsGroup {
                    SettingsSwitchRow(
                        icon = Icons.Default.Watch,
                        title = "Send alerts to a paired watch",
                        subtitle = "Off: alerts stay on the phone",
                        checked = settings.bridgeToWearables,
                        onCheckedChange = { on -> viewModel.update { it.copy(bridgeToWearables = on) } }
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
                    SettingsSwitchRow(
                        icon = Icons.Default.Vibration,
                        title = "Vibration pattern per threat level",
                        subtitle = "Alerts use notification channels that carry the pattern, so a " +
                            "watch can tell the levels apart. The phone then vibrates through the " +
                            "channel instead of the app. Needs Vibrate on under Notifications",
                        checked = settings.levelVibrationChannels,
                        onCheckedChange = { on -> viewModel.update { it.copy(levelVibrationChannels = on) } }
                    )
                }
            }

            item {
                SectionHeader(
                    title = "Alert notifications (phone and watch)",
                    modifier = Modifier.padding(top = FlockTheme.spacing.lg)
                )
            }
            item {
                SettingsGroup {
                    SettingsSwitchRow(
                        icon = Icons.Default.VisibilityOff,
                        title = "Discreet alert text",
                        subtitle = "Alerts read \"New alert\" with a neutral icon; open the app to " +
                            "see what was detected",
                        checked = settings.discreetAlerts,
                        onCheckedChange = { on -> viewModel.update { it.copy(discreetAlerts = on) } }
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Default.TouchApp,
                        title = "Action buttons",
                        subtitle = "\"Mark reviewed\" and \"Mark false positive\" on each alert",
                        checked = settings.alertActionsEnabled,
                        onCheckedChange = { on -> viewModel.update { it.copy(alertActionsEnabled = on) } }
                    )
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
