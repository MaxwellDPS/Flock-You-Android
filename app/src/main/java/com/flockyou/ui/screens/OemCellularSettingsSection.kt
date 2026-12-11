package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.OemCellularSettings
import com.flockyou.data.OemCellularSettingsRepository
import com.flockyou.data.TwoGLockoutRecord
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.service.telephony.TwoGLockout
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Settings group for the privileged cellular features (`service/telephony/`).
 *
 * Self-contained: reads and writes [OemCellularSettingsRepository] directly, so it can be
 * dropped into any settings screen as `OemCellularSettingsSection()`. Renders nothing on
 * builds without system/OEM privileges.
 */
@Composable
fun OemCellularSettingsSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val privileged = remember {
        try {
            PrivilegeModeDetector.detect(context).isPrivileged
        } catch (t: Throwable) {
            false
        }
    }
    if (!privileged) return

    val repository = remember { OemCellularSettingsRepository(context) }
    val settings by repository.settings.collectAsStateWithLifecycle(initialValue = OemCellularSettings())
    val lockout by repository.activeLockout.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val lockoutSupported = remember { TwoGLockout.isSupported(context) }
    var revertMessage by remember { mutableStateOf<String?>(null) }

    OemCellularSettingsContent(
        settings = settings,
        lockout = lockout,
        lockoutSupported = lockoutSupported,
        revertMessage = revertMessage,
        modifier = modifier,
        onModemSecurityEvents = { scope.launch { repository.setModemSecurityEventsEnabled(it) } },
        onRegistrationEvents = { scope.launch { repository.setRegistrationEventsEnabled(it) } },
        onNetworkScanOnAnomaly = { scope.launch { repository.setNetworkScanOnAnomalyEnabled(it) } },
        onEmergencyAlertChecks = { scope.launch { repository.setEmergencyAlertChecksEnabled(it) } },
        onAuto2gLockout = { scope.launch { repository.setAuto2gLockoutEnabled(it) } },
        onLockoutMinutes = { scope.launch { repository.setAuto2gLockoutMinutes(it) } },
        onRestoreNow = {
            scope.launch { revertMessage = TwoGLockout.revert(context.applicationContext, repository) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OemCellularSettingsContent(
    settings: OemCellularSettings,
    lockout: TwoGLockoutRecord?,
    lockoutSupported: Boolean,
    revertMessage: String?,
    modifier: Modifier,
    onModemSecurityEvents: (Boolean) -> Unit,
    onRegistrationEvents: (Boolean) -> Unit,
    onNetworkScanOnAnomaly: (Boolean) -> Unit,
    onEmergencyAlertChecks: (Boolean) -> Unit,
    onAuto2gLockout: (Boolean) -> Unit,
    onLockoutMinutes: (Int) -> Unit,
    onRestoreNow: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    SettingsGroup(modifier = modifier, title = "Privileged cellular options") {
        SettingsInlineNote(
            text = "Available because this build has system privileges. Everything stays on the device."
        )
        SettingsDivider()
        SwitchRow(
            title = "Modem security reports",
            subtitle = "Use the modem's own reports of unencrypted connections and of your IMSI/IMEI being sent " +
                "in the clear. Needs Android 15 or later and a supporting modem.",
            icon = Icons.Default.CellTower,
            checked = settings.modemSecurityEventsEnabled,
            onCheckedChange = onModemSecurityEvents
        )
        SettingsDivider()
        SwitchRow(
            title = "Network rejects and barring",
            subtitle = "Watch for registration rejects that can force a downgrade or deny service, and for cells " +
                "that bar normal use. Routine causes are ignored.",
            icon = Icons.Default.Block,
            checked = settings.registrationEventsEnabled,
            onCheckedChange = onRegistrationEvents
        )
        SettingsDivider()
        SwitchRow(
            title = "Scan nearby cells after an alert",
            subtitle = "After a high-severity cellular alert, scan for surrounding cells to see whether they " +
                "support it. At most once every 10 minutes; mobile data may pause for a few seconds.",
            icon = Icons.Default.NetworkCheck,
            checked = settings.networkScanOnAnomalyEnabled,
            onCheckedChange = onNetworkScanOnAnomaly
        )
        SettingsDivider()
        SwitchRow(
            title = "Check emergency alerts",
            subtitle = "Flag emergency alerts that arrive in circumstances typical of a forged broadcast. " +
                "Ordinary alerts are not reported.",
            icon = Icons.Default.Emergency,
            checked = settings.emergencyAlertChecksEnabled,
            onCheckedChange = onEmergencyAlertChecks
        )
        SettingsDivider()
        SwitchRow(
            title = "Temporarily disable 2G after a forced downgrade",
            subtitle = if (lockoutSupported) {
                "Off by default. When a forced downgrade is detected, turns the system \"Allow 2G\" setting off, " +
                    "notifies you, and restores your previous setting afterwards. In areas with only 2G coverage " +
                    "you will have no service during that time. Skipped if 2G is the only network type allowed."
            } else {
                "Not available: this build lacks the phone-state privileges or Android version (13+) it needs."
            },
            icon = Icons.Default.SignalCellularOff,
            checked = settings.auto2gLockoutEnabled && lockoutSupported,
            enabled = lockoutSupported,
            onCheckedChange = onAuto2gLockout
        )

        if (settings.auto2gLockoutEnabled && lockoutSupported) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Text(
                    text = "Restore 2G after",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.headingSemantics()
                )
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    LOCKOUT_CHOICES_MINUTES.forEach { minutes ->
                        FilterChip(
                            selected = settings.auto2gLockoutMinutes == minutes,
                            onClick = { onLockoutMinutes(minutes) },
                            label = { Text(formatMinutes(minutes)) }
                        )
                    }
                }
            }
        }

        lockout?.let { record ->
            SettingsDivider()
            ActiveLockoutRow(record = record, onRestoreNow = onRestoreNow)
        }
        // Polite live region: the result of "Restore now".
        revertMessage?.let {
            SettingsInlineNote(text = it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }

        if (advanced) {
            val fields = remember(settings, lockout, lockoutSupported) {
                rawFieldsOf(
                    "settings" to settings,
                    "activeLockout" to lockout,
                    "lockoutSupported" to lockoutSupported
                )
            }
            SettingsDivider()
            Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)) {
                RawFieldsSection(fields = fields, title = "Privileged cellular (all fields)")
            }
        }
    }
}

private val LOCKOUT_CHOICES_MINUTES = listOf(15, 30, 60, 240)

private fun formatMinutes(minutes: Int): String =
    if (minutes % 60 == 0) "${minutes / 60} h" else "$minutes min"

@Composable
private fun ActiveLockoutRow(record: TwoGLockoutRecord, onRestoreNow: () -> Unit) {
    val until = remember(record.untilMs) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(record.untilMs))
    }
    SettingsRow(
        title = "2G is disabled until $until",
        icon = Icons.Default.Timer,
        trailing = {
            StatusChip(label = "Active", tone = StatusTone.WARNING)
            TextButton(
                onClick = onRestoreNow,
                modifier = Modifier.semantics { contentDescription = "Restore 2G now" }
            ) { Text("Restore now") }
        }
    )
}

// ==================== PREVIEWS ====================

@Composable
private fun OemCellularPreviewContent() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        OemCellularSettingsContent(
            settings = OemCellularSettings(auto2gLockoutEnabled = true),
            lockout = TwoGLockoutRecord(
                subscriptionId = 1,
                previousMask = 0L,
                appliedMask = 0L,
                untilMs = 1_765_400_000_000L
            ),
            lockoutSupported = true,
            revertMessage = null,
            modifier = Modifier,
            onModemSecurityEvents = {},
            onRegistrationEvents = {},
            onNetworkScanOnAnomaly = {},
            onEmergencyAlertChecks = {},
            onAuto2gLockout = {},
            onLockoutMinutes = {},
            onRestoreNow = {}
        )
    }
}

@Preview(name = "Privileged cellular - simple, dark")
@Composable
private fun OemCellularSimplePreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { OemCellularPreviewContent() } }
}

@Preview(name = "Privileged cellular - advanced, light")
@Composable
private fun OemCellularAdvancedPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { OemCellularPreviewContent() } }
}
