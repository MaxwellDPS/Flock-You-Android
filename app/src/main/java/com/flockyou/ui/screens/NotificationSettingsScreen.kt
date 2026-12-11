@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.data.NotificationSettings
import com.flockyou.data.NotificationSettingsRepository
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsNavRow
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NotificationSettingsViewModel @Inject constructor(
    private val repository: NotificationSettingsRepository
) : ViewModel() {

    val settings = repository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        NotificationSettings()
    )

    fun updateSettings(update: (NotificationSettings) -> NotificationSettings) {
        viewModelScope.launch {
            repository.updateSettings(update)
        }
    }
}

/**
 * Settings > Alerts > Notifications. Two parts: "Notifications" (master switch, per threat level,
 * sound and vibration, lock screen and Do Not Disturb, quiet hours, system channels) and
 * "Full-screen alerts" (the emergency popup). Per-device-type alerting and "my devices" live on
 * their own page, reached through [onNavigateToAlertCustomization].
 */
@Composable
fun NotificationSettingsScreen(
    viewModel: NotificationSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToAlertCustomization: () -> Unit = {}
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current
    val context = LocalContext.current
    var showVibratePatternDialog by rememberSaveable { mutableStateOf(false) }
    var showQuietHoursDialog by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = { FlockTopBar(title = "Notifications", onBack = onNavigateBack) }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "master", contentType = "group") {
                SettingsGroup(title = "Notifications") {
                    SwitchRow(
                        title = "Notifications",
                        subtitle = if (settings.enabled) "Detection alerts are enabled" else "All alerts are disabled",
                        icon = Icons.Default.Notifications,
                        checked = settings.enabled,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(enabled = on) } }
                    )
                }
            }

            item(key = "threat_levels", contentType = "group") {
                SettingsGroup(title = "Alert by threat level") {
                    notificationThreatLevels.forEachIndexed { index, level ->
                        if (index > 0) SettingsDivider()
                        ThreatLevelSwitchRow(
                            level = level,
                            checked = settings.alertsEnabledFor(level),
                            onCheckedChange = { on -> viewModel.updateSettings { it.withAlertsEnabled(level, on) } }
                        )
                    }
                }
            }

            item(key = "sound", contentType = "group") {
                SettingsGroup(title = "Sound and vibration") {
                    SwitchRow(
                        title = "Sound",
                        subtitle = "Play alert sound",
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        checked = settings.sound,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(sound = on) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = "Vibration",
                        subtitle = "Vibrate on detection",
                        icon = Icons.Default.Vibration,
                        checked = settings.vibrate,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(vibrate = on) } }
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = "Vibration pattern",
                        subtitle = if (settings.vibrate) settings.vibratePattern.displayName
                        else "Turn on Vibration to change this",
                        enabled = settings.vibrate,
                        onClick = { showVibratePatternDialog = true },
                        showChevron = true
                    )
                }
            }

            item(key = "display", contentType = "group") {
                // No "Persistent notification" switch: Android requires the scanning foreground
                // service to show its notification, so the stored value controlled nothing.
                SettingsGroup(title = "Lock screen and Do Not Disturb") {
                    SwitchRow(
                        title = "Show on lock screen",
                        subtitle = "Display alerts when phone is locked",
                        icon = Icons.Default.Lock,
                        checked = settings.showOnLockScreen,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(showOnLockScreen = on) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = "Bypass Do Not Disturb",
                        subtitle = "Critical alerts sound even in DND mode",
                        icon = Icons.Default.DoNotDisturb,
                        checked = settings.bypassDnd,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(bypassDnd = on) } }
                    )
                }
            }

            item(key = "quiet_hours", contentType = "group") {
                SettingsGroup(title = "Quiet hours") {
                    SwitchRow(
                        title = "Quiet hours",
                        subtitle = if (settings.quietHoursEnabled) {
                            "${formatHour(settings.quietHoursStart)} - ${formatHour(settings.quietHoursEnd)}"
                        } else {
                            "Silence non-critical alerts at night"
                        },
                        icon = Icons.Default.DoNotDisturb,
                        checked = settings.quietHoursEnabled,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(quietHoursEnabled = on) } }
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = "Quiet hours schedule",
                        subtitle = if (settings.quietHoursEnabled) "CRITICAL alerts still come through"
                        else "Turn on Quiet hours to change this",
                        icon = Icons.Default.Schedule,
                        enabled = settings.quietHoursEnabled,
                        onClick = { showQuietHoursDialog = true },
                        showChevron = true
                    )
                }
            }

            item(key = "channels", contentType = "group") {
                SettingsGroup(title = "Channels") {
                    SettingsRow(
                        title = "System notification channels",
                        subtitle = "Per-channel sound, importance and pop-up in Android settings",
                        icon = Icons.Default.NotificationsActive,
                        onClick = {
                            // Local system settings screen; nothing leaves the device.
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(intent) }
                        },
                        showChevron = true
                    )
                }
            }

            item(key = "full_screen", contentType = "full_screen") {
                FullScreenAlertsGroup(
                    settings = settings,
                    onUpdate = { update -> viewModel.updateSettings(update) }
                )
            }

            item(key = "alert_customization", contentType = "group") {
                SettingsGroup(title = "Alert customisation") {
                    val customised = settings.deviceTypeAlertModes.size
                    SettingsNavRow(
                        title = "Alerts by device type and my devices",
                        subtitle = if (customised > 0) "$customised device types customised"
                        else "Mute, silence or re-level alerts per device type",
                        icon = Icons.Default.Category,
                        onClick = onNavigateToAlertCustomization
                    )
                }
            }

            if (advanced) {
                item(key = "technical", contentType = "technical") {
                    TechnicalDetailsSection(visibleInSimpleMode = false) {
                        KeyValueRow(label = "deviceTypeAlertModes", value = settings.deviceTypeAlertModes.size.toString())
                        KeyValueRow(
                            label = "emergencyPopupDisabledProtocols",
                            value = settings.emergencyPopupDisabledProtocols.joinToString().ifEmpty { "none" }
                        )
                        RawFieldsSection(obj = settings, title = "NotificationSettings")
                    }
                }
            }
        }
    }

    if (showVibratePatternDialog) {
        VibratePatternDialog(
            current = settings.vibratePattern,
            onSelect = { pattern ->
                viewModel.updateSettings { it.copy(vibratePattern = pattern) }
                showVibratePatternDialog = false
            },
            onDismiss = { showVibratePatternDialog = false }
        )
    }

    if (showQuietHoursDialog) {
        QuietHoursDialog(
            startHour = settings.quietHoursStart,
            endHour = settings.quietHoursEnd,
            onDismiss = { showQuietHoursDialog = false },
            onConfirm = { start, end ->
                viewModel.updateSettings { it.copy(quietHoursStart = start, quietHoursEnd = end) }
                showQuietHoursDialog = false
            }
        )
    }
}
