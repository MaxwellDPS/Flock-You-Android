package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.DeviceAlertMode
import com.flockyou.data.NotificationSettings
import com.flockyou.data.NotificationSettingsRepository
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.OwnDevice
import com.flockyou.data.repository.OwnDeviceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Alert customisation (issue #26): per-device-type alert handling and the list of devices the
 * user marked as their own. Everything here changes ALERTING only. Detections are still
 * recorded and shown with their real threat level.
 */
@HiltViewModel
class AlertCustomizationViewModel @Inject constructor(
    private val notificationRepository: NotificationSettingsRepository,
    private val ownDeviceRepository: OwnDeviceRepository
) : ViewModel() {

    val settings: StateFlow<NotificationSettings> = notificationRepository.settings.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), NotificationSettings()
    )

    /** One entry per "This is mine" action (a device can be stored under several keys). */
    val ownDevices: StateFlow<List<OwnDevice>> = ownDeviceRepository.ownDevices
        .map { rows -> rows.distinctBy { it.groupId } }
        // Database locked / briefly unavailable: keep the last list on screen and re-subscribe
        // with backoff instead of ending the flow (a terminal catch would empty it for good).
        .retryWhen { cause, attempt ->
            if (cause is CancellationException) return@retryWhen false
            android.util.Log.w("AlertCustomization", "Own device list failed (attempt ${attempt + 1}): ${cause.message}")
            delay((1_000L shl attempt.coerceAtMost(5).toInt()).coerceAtMost(30_000L))
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setAlertMode(deviceType: DeviceType, mode: DeviceAlertMode) {
        viewModelScope.launch {
            notificationRepository.updateSettings { current ->
                val modes = current.deviceTypeAlertModes.toMutableMap()
                if (mode == DeviceAlertMode.DEFAULT) modes.remove(deviceType.name) else modes[deviceType.name] = mode
                current.copy(deviceTypeAlertModes = modes)
            }
        }
    }

    fun resetAlertModes() {
        viewModelScope.launch {
            notificationRepository.updateSettings { it.copy(deviceTypeAlertModes = emptyMap()) }
        }
    }

    fun removeOwnDevice(device: OwnDevice) {
        viewModelScope.launch {
            try {
                ownDeviceRepository.remove(device)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("AlertCustomization", "Failed to remove own device: ${e.message}")
            }
        }
    }
}

/** Full-screen dialog; usable from any settings screen without a navigation route. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertCustomizationDialog(
    onDismiss: () -> Unit,
    viewModel: AlertCustomizationViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ownDevices by viewModel.ownDevices.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<OwnDevice?>(null) }

    val deviceTypes = remember(query, settings.deviceTypeAlertModes) {
        val q = query.trim()
        DeviceType.entries
            .filter { q.isEmpty() || it.displayName.contains(q, ignoreCase = true) || it.name.contains(q, ignoreCase = true) }
            // Customised types first so they are easy to review
            .sortedWith(compareBy({ it.name !in settings.deviceTypeAlertModes }, { it.displayName }))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text("Alert customisation") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close")
                        }
                    }
                )
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Text(
                            text = "These settings only change how you are alerted. Every detection is " +
                                "still recorded and shown with its real threat level.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // ---- My devices ----
                    item { SectionLabel("MY DEVICES") }
                    if (ownDevices.isEmpty()) {
                        item {
                            Text(
                                text = "No devices marked as yours. Open a detection and choose " +
                                    "\"This is mine\" from the menu to stop loud alerts for it.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        items(ownDevices, key = { "own_${it.id}" }, contentType = { "own_device" }) { device ->
                            OwnDeviceRow(device = device, onRemove = { pendingRemoval = device })
                        }
                    }
                    item {
                        Text(
                            text = "Your devices alert silently instead of loudly. Following, evil twin, " +
                                "deauth and spam detections always alert normally.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    item(key = "quiet_trackers") { QuietTrackersSetting() } // quiet-trackers wiring

                    // ---- Per device type ----
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.weight(1f)) { SectionLabel("ALERTS BY DEVICE TYPE") }
                            if (settings.deviceTypeAlertModes.isNotEmpty()) {
                                TextButton(onClick = { viewModel.resetAlertModes() }) { Text("Reset all") }
                            }
                        }
                    }
                    item {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            placeholder = { Text("Search device types") }
                        )
                    }
                    items(deviceTypes, key = { "type_${it.name}" }, contentType = { "device_type" }) { type ->
                        DeviceTypeAlertRow(
                            deviceType = type,
                            mode = settings.deviceTypeAlertModes[type.name] ?: DeviceAlertMode.DEFAULT,
                            onModeSelected = { viewModel.setAlertMode(type, it) }
                        )
                    }
                }
            }
            // Inside the dialog window so the confirmation is drawn above it.
            pendingRemoval?.let { device ->
                AlertDialog(
                    onDismissRequest = { pendingRemoval = null },
                    title = { Text("Remove from my devices?") },
                    text = {
                        Text(
                            "\"${device.label ?: device.matchValue}\" will alert normally again when it is detected."
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingRemoval = null
                            viewModel.removeOwnDevice(device)
                        }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") }
                    }
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun OwnDeviceRow(device: OwnDevice, onRemove: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.label ?: device.matchValue,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val typeName = device.deviceType
                    ?.let { name -> DeviceType.entries.firstOrNull { it.name == name }?.displayName }
                val idText = when (device.matchType) {
                    com.flockyou.data.repository.OwnDeviceMatcher.TYPE_BLE_ID -> "matched by name and services"
                    else -> device.matchValue
                }
                Text(
                    text = listOfNotNull(typeName, idText).joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.Delete, contentDescription = "Remove from my devices")
            }
        }
    }
}

@Composable
private fun DeviceTypeAlertRow(
    deviceType: DeviceType,
    mode: DeviceAlertMode,
    onModeSelected: (DeviceAlertMode) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = deviceType.displayName,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box {
            Text(
                text = mode.displayName,
                style = MaterialTheme.typography.labelLarge,
                color = if (mode == DeviceAlertMode.DEFAULT) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.primary
            )
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DeviceAlertMode.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.displayName) },
                        onClick = {
                            expanded = false
                            onModeSelected(option)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Extra emergency popup controls for the notification settings screen: allow/deny the
 * full-screen alert during quiet hours and per protocol.
 */
@Composable
fun EmergencyPopupOptionsCard(
    settings: NotificationSettings,
    onUpdate: ((NotificationSettings) -> NotificationSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Full-screen alert during quiet hours", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "Off: critical threats during quiet hours post a normal notification " +
                            "instead of taking over the screen",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.emergencyPopupDuringQuietHours,
                    enabled = settings.emergencyPopupEnabled,
                    onCheckedChange = { checked ->
                        onUpdate { it.copy(emergencyPopupDuringQuietHours = checked) }
                    }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text("Full-screen alert allowed for", style = MaterialTheme.typography.bodyLarge)
            DetectionProtocol.entries.forEach { protocol ->
                val allowed = protocol.name !in settings.emergencyPopupDisabledProtocols
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = settings.emergencyPopupEnabled) {
                            onUpdate { current ->
                                val disabled = current.emergencyPopupDisabledProtocols.toMutableSet()
                                if (protocol.name in disabled) disabled.remove(protocol.name) else disabled.add(protocol.name)
                                current.copy(emergencyPopupDisabledProtocols = disabled)
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = allowed,
                        enabled = settings.emergencyPopupEnabled,
                        onCheckedChange = null
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(protocol.displayName, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
