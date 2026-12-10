package com.flockyou.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.SecuritySettingsRepository
import com.flockyou.data.SurfaceSettings
import com.flockyou.data.SurfaceSettingsRepository
import com.flockyou.data.model.ThreatLevel
import com.flockyou.surface.SurfaceSignals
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
    val settings by viewModel.settings.collectAsState()
    val appLockEnabled by viewModel.appLockEnabled.collectAsState()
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { SurfaceSectionTitle("WIDGET AND QUICK SETTINGS TILES") }
            item {
                Text(
                    text = "Add the widget from your launcher's widget list and the \"Scan\" and " +
                        "\"Status\" tiles from the Quick Settings editor. They show whether " +
                        "scanning is on and the highest threat level of the last hour.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                SurfaceToggleRow(
                    icon = Icons.Default.VisibilityOff,
                    title = "Discreet mode",
                    subtitle = "Neutral label and icon, a plain level number, no device names " +
                        "and no threat wording on the widget and tiles",
                    checked = settings.discreetSurfaces,
                    onCheckedChange = { on -> viewModel.update { it.copy(discreetSurfaces = on) } }
                )
            }
            item {
                SurfaceToggleRow(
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

            item {
                Spacer(modifier = Modifier.height(16.dp))
                SurfaceSectionTitle("ALERTS ON A WATCH")
            }
            item {
                Text(
                    text = "A paired watch mirrors the phone's alert notifications. No watch app " +
                        "and no Google Play services are involved. Which alerts are raised at " +
                        "all is set under Notifications.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                SurfaceToggleRow(
                    icon = Icons.Default.Watch,
                    title = "Send alerts to a paired watch",
                    subtitle = "Off: alerts stay on the phone",
                    checked = settings.bridgeToWearables,
                    onCheckedChange = { on -> viewModel.update { it.copy(bridgeToWearables = on) } }
                )
            }
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { showLevelDialog = true },
                    enabled = settings.bridgeToWearables
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.FilterList,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column {
                            Text("Lowest level sent to the watch", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = if (settings.wearMinLevel == ThreatLevel.INFO) "All alerts"
                                else "${settings.wearMinLevel.displayName} and above",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            item {
                SurfaceToggleRow(
                    icon = Icons.Default.Vibration,
                    title = "Vibration pattern per threat level",
                    subtitle = "Alerts use notification channels that carry the pattern, so a " +
                        "watch can tell the levels apart. The phone then vibrates through the " +
                        "channel instead of the app. Needs Vibrate on under Notifications",
                    checked = settings.levelVibrationChannels,
                    onCheckedChange = { on -> viewModel.update { it.copy(levelVibrationChannels = on) } }
                )
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
                SurfaceSectionTitle("ALERT NOTIFICATIONS (PHONE AND WATCH)")
            }
            item {
                SurfaceToggleRow(
                    icon = Icons.Default.VisibilityOff,
                    title = "Discreet alert text",
                    subtitle = "Alerts read \"New alert\" with a neutral icon; open the app to " +
                        "see what was detected",
                    checked = settings.discreetAlerts,
                    onCheckedChange = { on -> viewModel.update { it.copy(discreetAlerts = on) } }
                )
            }
            item {
                SurfaceToggleRow(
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

@Composable
private fun SurfaceSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun SurfaceToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = title, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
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
            Column {
                // Least severe first; severity, not ordinal (the enum is most-severe-first)
                ThreatLevel.entries.sortedBy { it.severity }.forEach { level ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = level == current, onClick = { onSelect(level) })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = level == current, onClick = { onSelect(level) })
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (level == ThreatLevel.INFO) "All alerts" else "${level.displayName} and above")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
