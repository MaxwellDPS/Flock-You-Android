@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import com.flockyou.ui.components.accessibleClickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.data.DeviceAlertMode
import com.flockyou.data.NotificationSettings
import com.flockyou.data.NotificationSettingsRepository
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.OwnDevice
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.data.repository.OwnDeviceRepository
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Debounce of the device-type search box before the list is filtered again. */
internal const val DEVICE_TYPE_SEARCH_DEBOUNCE_MS = 150L

/**
 * Device types matching [query] (display name or enum name, case-insensitive; blank = all), customised
 * types first so they are easy to review, then by display name. Pure, so it runs off the main thread.
 */
internal fun filterAndSortDeviceTypes(
    query: String,
    alertModes: Map<String, DeviceAlertMode>,
    types: List<DeviceType> = DeviceType.entries
): List<DeviceType> {
    val q = query.trim()
    return types
        .filter { q.isEmpty() || it.displayName.contains(q, ignoreCase = true) || it.name.contains(q, ignoreCase = true) }
        .sortedWith(compareBy({ it.name !in alertModes }, { it.displayName }))
}

/**
 * Alert customisation (issue #26): per-device-type alert handling and the list of devices the
 * user marked as their own. Everything here changes ALERTING only. Detections are still
 * recorded and shown with their real threat level.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class AlertCustomizationViewModel @Inject constructor(
    private val notificationRepository: NotificationSettingsRepository,
    private val ownDeviceRepository: OwnDeviceRepository
) : ViewModel() {

    val settings: StateFlow<NotificationSettings> = notificationRepository.settings.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), NotificationSettings()
    )

    /**
     * Every stored own-device row (a device can be stored under several keys). Shown raw in
     * advanced mode; [ownDevices] is the one-entry-per-tap view.
     */
    val ownDeviceRecords: StateFlow<List<OwnDevice>> = ownDeviceRepository.ownDevices
        // Database locked / briefly unavailable: keep the last list on screen and re-subscribe
        // with backoff instead of ending the flow (a terminal catch would empty it for good).
        .retryWhen { cause, attempt ->
            if (cause is CancellationException) return@retryWhen false
            android.util.Log.w("AlertCustomization", "Own device list failed (attempt ${attempt + 1}): ${cause.message}")
            delay((1_000L shl attempt.coerceAtMost(5).toInt()).coerceAtMost(30_000L))
            true
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** One entry per "This is mine" action. */
    val ownDevices: StateFlow<List<OwnDevice>> = ownDeviceRecords
        .map { rows -> rows.distinctBy { it.groupId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val query = MutableStateFlow("")

    /** Device types for the list: filtered by the search box (debounced) and sorted off the main thread. */
    val deviceTypes: StateFlow<List<DeviceType>> = combine(
        query.debounce(DEVICE_TYPE_SEARCH_DEBOUNCE_MS).distinctUntilChanged(),
        settings.map { it.deviceTypeAlertModes }.distinctUntilChanged()
    ) { q, modes -> filterAndSortDeviceTypes(q, modes) }
        .flowOn(Dispatchers.Default)
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            filterAndSortDeviceTypes("", emptyMap())
        )

    fun setQuery(value: String) {
        query.value = value
    }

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

/** Settings > Alerts > Alerts by device type: the page form (Route.AlertCustomization). */
@Composable
fun AlertCustomizationScreen(
    onNavigateBack: () -> Unit,
    viewModel: AlertCustomizationViewModel = hiltViewModel()
) {
    Scaffold(
        topBar = { FlockTopBar(title = "Alerts by device type", onBack = onNavigateBack) }
    ) { paddingValues ->
        AlertCustomizationContent(
            viewModel = viewModel,
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        )
    }
}

/**
 * Full-screen dialog form of [AlertCustomizationScreen], for callers that have no navigation route yet.
 * Same content.
 */
@Composable
fun AlertCustomizationDialog(
    onDismiss: () -> Unit,
    viewModel: AlertCustomizationViewModel = hiltViewModel()
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                FlockTopBar(
                    title = "Alerts by device type",
                    actions = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close alerts by device type")
                        }
                    }
                )
                // The content draws its confirmations inside this dialog window, above the list.
                AlertCustomizationContent(viewModel = viewModel, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/** Shared body of the page and the dialog: intro, my devices, alerts by device type, technical details. */
@Composable
private fun AlertCustomizationContent(
    viewModel: AlertCustomizationViewModel,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ownDevices by viewModel.ownDevices.collectAsStateWithLifecycle()
    val deviceTypes by viewModel.deviceTypes.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current
    var query by rememberSaveable { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<OwnDevice?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    // After process death the box text is restored but the ViewModel query is not: re-apply it.
    LaunchedEffect(viewModel) { if (query.isNotEmpty()) viewModel.setQuery(query) }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        item(key = "intro", contentType = "note") {
            AlertNote(
                "These settings only change how you are alerted. Every detection is " +
                    "still recorded and shown with its real threat level."
            )
        }

        // ---- My devices ----
        item(key = "own_header", contentType = "header") { SectionHeader(title = "My devices") }
        if (ownDevices.isEmpty()) {
            item(key = "own_empty", contentType = "note") {
                Text(
                    text = "No devices marked as yours. Open a detection and choose " +
                        "\"This is mine\" from the menu to stop loud alerts for it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(ownDevices, key = { "own_${it.id}" }, contentType = { "own_device" }) { device ->
                OwnDeviceRow(device = device, advanced = advanced, onRemove = { pendingRemoval = device })
            }
        }
        item(key = "own_note", contentType = "note") {
            AlertNote(
                "Your devices alert silently instead of loudly. Following, evil twin, " +
                    "deauth and spam detections always alert normally. " +
                    "Quiet trackers: Settings > Protection > Bluetooth LE."
            )
        }

        // ---- Per device type ----
        item(key = "type_header", contentType = "header") {
            SectionHeader(
                title = "Alerts by device type",
                modifier = Modifier.padding(top = FlockTheme.spacing.sm),
                action = {
                    if (settings.deviceTypeAlertModes.isNotEmpty()) {
                        TextButton(
                            onClick = { confirmReset = true },
                            modifier = Modifier.semantics { contentDescription = "Reset all alert modes" }
                        ) { Text("Reset all") }
                    }
                }
            )
        }
        item(key = "type_search", contentType = "search") {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    viewModel.setQuery(it)
                },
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
                advanced = advanced,
                onModeSelected = { viewModel.setAlertMode(type, it) }
            )
        }

        if (advanced) {
            item(key = "technical", contentType = "technical") {
                AlertCustomizationTechnicalDetails(
                    viewModel = viewModel,
                    alertModes = settings.deviceTypeAlertModes,
                    modifier = Modifier.padding(top = FlockTheme.spacing.lg)
                )
            }
        }
    }

    pendingRemoval?.let { device ->
        ConfirmDialog(
            title = "Remove from my devices?",
            message = "\"${device.label ?: device.matchValue}\" will alert normally again when it is detected.",
            confirmLabel = "Remove",
            onConfirm = {
                pendingRemoval = null
                viewModel.removeOwnDevice(device)
            },
            onDismiss = { pendingRemoval = null },
            destructive = true,
            icon = Icons.Default.Delete
        )
    }
    if (confirmReset) {
        ConfirmDialog(
            title = "Reset all alert modes?",
            message = "Every device type goes back to \"Use default\" and alerts by its threat level. " +
                "Your own devices are kept.",
            confirmLabel = "Reset",
            onConfirm = {
                confirmReset = false
                viewModel.resetAlertModes()
            },
            onDismiss = { confirmReset = false },
            destructive = true,
            icon = Icons.Default.RestartAlt
        )
    }
}

/** Advanced only: the raw alert-mode map and every stored own-device record (ids, MACs, groups). */
@Composable
private fun AlertCustomizationTechnicalDetails(
    viewModel: AlertCustomizationViewModel,
    alertModes: Map<String, DeviceAlertMode>,
    modifier: Modifier = Modifier
) {
    // Collected only while this (advanced-only) item is composed.
    val records by viewModel.ownDeviceRecords.collectAsStateWithLifecycle()
    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) {
        KeyValueRow(label = "Customised device types", value = alertModes.size.toString())
        KeyValueRow(label = "Own device records", value = records.size.toString())
        RawFieldsSection(map = alertModes, title = "deviceTypeAlertModes")
        RawFieldsSection(obj = records, title = "Own device records")
    }
}

@Composable
private fun AlertNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun OwnDeviceRow(device: OwnDevice, advanced: Boolean, onRemove: () -> Unit) {
    SettingsGroup {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FlockTheme.sizes.rowMinHeight)
                .padding(start = FlockTheme.spacing.lg, top = FlockTheme.spacing.sm, bottom = FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Name, type and identifier are read as one node; the remove button is its own target.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {}
            ) {
                Text(
                    text = device.label ?: device.matchValue,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val typeName = device.deviceType
                    ?.let { name -> DeviceType.entries.firstOrNull { it.name == name }?.displayName ?: name }
                val idText = when (device.matchType) {
                    OwnDeviceMatcher.TYPE_BLE_ID -> "matched by name and services"
                    else -> device.matchValue
                }
                Text(
                    text = listOfNotNull(typeName, idText).joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (advanced) {
                    // Identifiers: the stored key even when it is a BLE fingerprint, and the record type.
                    Text(
                        text = listOfNotNull(device.matchType, device.matchValue, device.protocol).joinToString(" • "),
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Remove ${device.label ?: device.matchValue} from my devices"
                )
            }
        }
    }
}

@Composable
private fun DeviceTypeAlertRow(
    deviceType: DeviceType,
    mode: DeviceAlertMode,
    advanced: Boolean,
    onModeSelected: (DeviceAlertMode) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .accessibleClickable(onClickLabel = "change alert mode", role = Role.DropdownList) { expanded = true }
            .padding(vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = deviceType.displayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (advanced) {
                Text(
                    text = deviceType.name,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box {
            Text(
                text = if (advanced && mode != DeviceAlertMode.DEFAULT) "${mode.displayName} (${mode.name})" else mode.displayName,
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

// region Previews

private val previewOwnDevice = OwnDevice(
    id = "preview-1",
    matchType = OwnDeviceMatcher.TYPE_BLE_ID,
    matchValue = "ble:4f2a9c",
    label = "My AirTag",
    deviceType = DeviceType.entries.first().name,
    protocol = "BLUETOOTH_LE",
    groupId = "group-1"
)

@Composable
private fun AlertRowsGallery() {
    val advanced = LocalAdvancedMode.current
    Column(
        modifier = Modifier.padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        SectionHeader(title = "My devices")
        OwnDeviceRow(device = previewOwnDevice, advanced = advanced, onRemove = {})
        SectionHeader(title = "Alerts by device type")
        DeviceType.entries.take(3).forEachIndexed { index, type ->
            DeviceTypeAlertRow(
                deviceType = type,
                mode = if (index == 0) DeviceAlertMode.SILENT else DeviceAlertMode.DEFAULT,
                advanced = advanced,
                onModeSelected = {}
            )
        }
    }
}

@Preview(name = "Alert customisation rows - simple")
@Composable
private fun AlertRowsSimplePreview() {
    FlockYouTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ProvideAdvancedMode(advancedMode = false) { AlertRowsGallery() }
        }
    }
}

@Preview(name = "Alert customisation rows - advanced")
@Composable
private fun AlertRowsAdvancedPreview() {
    FlockYouTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ProvideAdvancedMode(advancedMode = true) { AlertRowsGallery() }
        }
    }
}

// endregion
