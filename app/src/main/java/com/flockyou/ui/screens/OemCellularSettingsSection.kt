package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.OemCellularSettings
import com.flockyou.data.OemCellularSettingsRepository
import com.flockyou.data.TwoGLockoutRecord
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.service.telephony.TwoGLockout
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Settings card for the privileged cellular features (`service/telephony/`).
 *
 * Self-contained: reads and writes [OemCellularSettingsRepository] directly, so it can be
 * dropped into any settings screen as `OemCellularSettingsSection()`. Renders nothing on
 * builds without system/OEM privileges.
 */
@OptIn(ExperimentalMaterial3Api::class) // FilterChip in the Material3 version this app pins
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

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Privileged cellular monitoring",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Available because this build has system privileges. Everything stays on the device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OemToggleRow(
                title = "Modem security reports",
                description = "Use the modem's own reports of unencrypted connections and of your IMSI/IMEI being sent in the clear. Needs Android 15 or later and a supporting modem.",
                checked = settings.modemSecurityEventsEnabled,
                onChange = { scope.launch { repository.setModemSecurityEventsEnabled(it) } }
            )
            OemToggleRow(
                title = "Network rejects and barring",
                description = "Watch for registration rejects that can force a downgrade or deny service, and for cells that bar normal use. Routine causes are ignored.",
                checked = settings.registrationEventsEnabled,
                onChange = { scope.launch { repository.setRegistrationEventsEnabled(it) } }
            )
            OemToggleRow(
                title = "Scan nearby cells after an alert",
                description = "After a high-severity cellular alert, scan for surrounding cells to see whether they support it. At most once every 10 minutes; mobile data may pause for a few seconds.",
                checked = settings.networkScanOnAnomalyEnabled,
                onChange = { scope.launch { repository.setNetworkScanOnAnomalyEnabled(it) } }
            )
            OemToggleRow(
                title = "Check emergency alerts",
                description = "Flag emergency alerts that arrive in circumstances typical of a forged broadcast. Ordinary alerts are not reported.",
                checked = settings.emergencyAlertChecksEnabled,
                onChange = { scope.launch { repository.setEmergencyAlertChecksEnabled(it) } }
            )

            Divider(modifier = Modifier.padding(vertical = 8.dp))

            OemToggleRow(
                title = "Temporarily disable 2G after a forced downgrade",
                description = if (lockoutSupported) {
                    "Off by default. When a forced downgrade is detected, turns the system \"Allow 2G\" setting off, " +
                        "notifies you, and restores your previous setting afterwards. In areas with only 2G coverage " +
                        "you will have no service during that time. Skipped if 2G is the only network type allowed."
                } else {
                    "Not available: this build lacks the phone-state privileges or Android version (13+) it needs."
                },
                checked = settings.auto2gLockoutEnabled && lockoutSupported,
                enabled = lockoutSupported,
                onChange = { scope.launch { repository.setAuto2gLockoutEnabled(it) } }
            )

            if (settings.auto2gLockoutEnabled && lockoutSupported) {
                Text(
                    text = "Restore 2G after",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LOCKOUT_CHOICES_MINUTES.forEach { minutes ->
                        FilterChip(
                            selected = settings.auto2gLockoutMinutes == minutes,
                            onClick = { scope.launch { repository.setAuto2gLockoutMinutes(minutes) } },
                            label = { Text(formatMinutes(minutes)) }
                        )
                    }
                }
            }

            lockout?.let { record ->
                ActiveLockoutRow(record) {
                    scope.launch { revertMessage = TwoGLockout.revert(context.applicationContext, repository) }
                }
            }
            revertMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "2G is disabled until $until",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onRestoreNow) { Text("Restore now") }
    }
}

@Composable
private fun OemToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
