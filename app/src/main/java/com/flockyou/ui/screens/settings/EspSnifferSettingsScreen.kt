@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.flockyou.data.EspSnifferSettings
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.screens.MainViewModel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.delay

/** How often the plugged-in USB adapters are listed while the page is resumed. */
private const val ADAPTER_POLL_MS = 2_000L

/** How many Zigbee / Thread device keys the technical details list. */
private const val ZIGBEE_KEYS_SHOWN = 20

/**
 * Settings > Devices and AI > USB sniffer board (ESP32).
 *
 * The master switch, what the boards capture, which USB-serial adapters are sniffer boards,
 * and the boards connected now (from [MainViewModel.hardwareState]). Shown only when
 * `OemFeatureFlags.ESP32_SNIFFER_ENABLED` (the caller registers the route).
 */
@Composable
fun EspSnifferSettingsScreen(
    mainViewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    viewModel: EspSnifferSettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val adapters by viewModel.adapters.collectAsStateWithLifecycle()
    val hardware by mainViewModel.hardwareState.collectAsStateWithLifecycle()

    // List the plugged-in adapters only while the page is on screen
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refreshAdapters()
                delay(ADAPTER_POLL_MS)
            }
        }
    }

    EspSnifferSettingsContent(
        settings = settings,
        status = hardware.espSnifferStatus,
        adapters = adapters,
        onNavigateBack = onNavigateBack,
        onEnabledChange = viewModel::setEnabled,
        onWifiChange = viewModel::setWifi,
        onBleChange = viewModel::setBle,
        onIeee154Change = viewModel::setIeee154,
        onIeee154SharedChange = viewModel::setIeee154OnSharedBoard,
        onKeepScreenOnChange = viewModel::setKeepScreenOnWithUsbRadio,
        onSubGhzChange = viewModel::setSubGhz,
        onNrf24Change = viewModel::setNrf24,
        onAdapterChosenChange = viewModel::setAdapterChosen,
        firmwareGroup = { EspFirmwareGroup() }
    )
}

/** Stateless page body; previews call it with fake data. */
@Composable
internal fun EspSnifferSettingsContent(
    settings: EspSnifferSettings,
    status: EspSnifferStatus,
    adapters: List<EspUsbAdapterRow>,
    onNavigateBack: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onWifiChange: (Boolean) -> Unit,
    onBleChange: (Boolean) -> Unit,
    onIeee154Change: (Boolean) -> Unit,
    onSubGhzChange: (Boolean) -> Unit,
    onNrf24Change: (Boolean) -> Unit,
    onAdapterChosenChange: (key: String, chosen: Boolean) -> Unit,
    onIeee154SharedChange: (Boolean) -> Unit = {},
    onKeepScreenOnChange: (Boolean) -> Unit = {},
    /** The "Board firmware" group ([EspFirmwareGroup]); empty in previews. */
    firmwareGroup: @Composable () -> Unit = {}
) {
    val advanced = LocalAdvancedMode.current
    // Lazy keys must be unique: one row per port
    val boards = remember(status.boards) { status.boards.distinctBy { it.port } }
    val spacing = FlockTheme.spacing

    Scaffold(
        topBar = {
            FlockTopBar(
                title = "USB sniffer board (ESP32)",
                onBack = onNavigateBack,
                subtitle = { Text(if (settings.enabled) "On: used when a board is plugged in" else "Off") }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            item(key = "intro", contentType = "note") {
                NoteText(
                    "An ESP32 board with the Flock-You sniffer firmware, plugged into the USB port, " +
                        "listens to raw WiFi frames, Bluetooth advertisements and radio levels. It only " +
                        "receives, and what it hears stays on this phone. The phone keeps its own WiFi " +
                        "connection. Android asks you to allow the USB device when you plug it in."
                )
            }

            item(key = "master", contentType = "group") {
                SettingsGroup {
                    SettingsSwitchRow(
                        title = "Use ESP32 sniffer boards",
                        subtitle = "While scanning is on",
                        icon = Icons.Default.Usb,
                        checked = settings.enabled,
                        onCheckedChange = onEnabledChange
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        title = "Keep the screen on while a USB radio is plugged in",
                        subtitle = "Sniffer board or RTL-SDR stick. Stops the phone locking, which " +
                            "can cut the USB port. Screen stays dimmed; the power button still locks it",
                        icon = Icons.Default.LightMode,
                        checked = settings.keepScreenOnWithUsbRadio,
                        onCheckedChange = onKeepScreenOnChange
                    )
                }
            }

            item(key = "capture", contentType = "group") {
                CaptureGroup(
                    settings = settings,
                    onWifiChange = onWifiChange,
                    onBleChange = onBleChange,
                    onIeee154Change = onIeee154Change,
                    onIeee154SharedChange = onIeee154SharedChange,
                    onSubGhzChange = onSubGhzChange,
                    onNrf24Change = onNrf24Change
                )
            }

            item(key = "adapters", contentType = "group") {
                AdaptersGroup(
                    adapters = adapters,
                    masterEnabled = settings.enabled,
                    onAdapterChosenChange = onAdapterChosenChange
                )
            }

            item(key = "firmware", contentType = "group") { firmwareGroup() }

            item(key = "boards-header", contentType = "header") {
                SectionHeader("Boards now")
            }

            if (status.waitingForPermission) {
                item(key = "permission", contentType = "banner") { PermissionBanner() }
            }

            if (boards.isEmpty()) {
                item(key = "boards-empty", contentType = "empty") {
                    EmptyStateView(
                        icon = Icons.Default.Usb,
                        title = "No board connected",
                        message = if (settings.enabled) {
                            "Plug a sniffer board into the USB port while scanning is on."
                        } else {
                            "Switch on \"Use ESP32 sniffer boards\", then plug a board in."
                        }
                    )
                }
            } else {
                items(boards, key = { "board:${it.port}" }, contentType = { "board" }) { board ->
                    BoardRow(board = board, advanced = advanced)
                }
            }

            if (advanced) {
                item(key = "technical", contentType = "technical") {
                    EspTechnicalDetails(settings = settings, status = status)
                }
            }

            item(key = "receive-only", contentType = "note") { ReceiveOnlyNote() }
        }
    }
}

@Composable
private fun CaptureGroup(
    settings: EspSnifferSettings,
    onWifiChange: (Boolean) -> Unit,
    onBleChange: (Boolean) -> Unit,
    onIeee154Change: (Boolean) -> Unit,
    onIeee154SharedChange: (Boolean) -> Unit,
    onSubGhzChange: (Boolean) -> Unit,
    onNrf24Change: (Boolean) -> Unit
) {
    SettingsGroup(title = "What boards capture") {
        SettingsSwitchRow(
            title = "WiFi frames",
            subtitle = "Deauthentication floods, client devices, networks between phone scans",
            checked = settings.wifi, enabled = settings.enabled,
            onCheckedChange = onWifiChange
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Bluetooth advertisements",
            subtitle = "Continuous listening, including long-range advertising",
            checked = settings.ble, enabled = settings.enabled,
            onCheckedChange = onBleChange
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Zigbee and Thread",
            subtitle = "IEEE 802.15.4. Counted only. Needs an ESP32-C5 or C6; a board doing WiFi gets it " +
                "only with the switch below",
            checked = settings.ieee154, enabled = settings.enabled,
            onCheckedChange = onIeee154Change
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Zigbee on a shared board",
            subtitle = "With a single board, capture Zigbee and Thread alongside WiFi and Bluetooth. " +
                "Costs WiFi and Bluetooth capture time",
            checked = settings.ieee154OnSharedBoard, enabled = settings.enabled && settings.ieee154,
            onCheckedChange = onIeee154SharedChange
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Sub-GHz jammer check",
            subtitle = "Needs a CC1101 module on the board",
            checked = settings.subGhz, enabled = settings.enabled,
            onCheckedChange = onSubGhzChange
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "2.4 GHz jammer check",
            subtitle = "Needs an nRF24L01+ module on the board",
            checked = settings.nrf24, enabled = settings.enabled,
            onCheckedChange = onNrf24Change
        )
    }
}

@Composable
private fun AdaptersGroup(
    adapters: List<EspUsbAdapterRow>,
    masterEnabled: Boolean,
    onAdapterChosenChange: (key: String, chosen: Boolean) -> Unit
) {
    SettingsGroup(title = "USB adapters") {
        Text(
            text = "A board with its own USB port is found by itself. A board on a USB-serial " +
                "adapter chip looks like any other serial gadget, so the app does not talk to it " +
                "until you say it is a sniffer board. Plug it in and switch it on here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
        )
        if (adapters.isEmpty()) {
            SettingsDivider()
            Text(
                text = "No USB-serial adapter plugged in.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
            )
        }
        adapters.forEach { row ->
            androidx.compose.runtime.key(row.key) {
                SettingsDivider()
                if (row.plugged) {
                    SettingsSwitchRow(
                        title = "Use as a sniffer board: ${row.name}",
                        subtitle = "USB id ${row.key}. Only switch on for an ESP32 board",
                        checked = row.chosen, enabled = masterEnabled,
                        onCheckedChange = { on -> onAdapterChosenChange(row.key, on) }
                    )
                } else {
                    SettingsSwitchRow(
                        title = "Use as a sniffer board: USB id ${row.key}",
                        subtitle = "Not plugged in. Switch off to forget it",
                        checked = true, enabled = true,
                        onCheckedChange = { onAdapterChosenChange(row.key, false) }
                    )
                }
            }
        }
    }
}

@Composable
private fun BoardRow(board: EspBoardStatus, advanced: Boolean) {
    SettingsGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            // Board name and capture state are one node ("ESP32-S3, Capturing").
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Icon(
                    imageVector = Icons.Default.Usb,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = board.chip.ifBlank { "ESP32 board" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                StatusChip(
                    label = if (board.capturing) "Capturing" else "Not capturing",
                    tone = if (board.capturing) StatusTone.ACTIVE else StatusTone.INACTIVE
                )
            }
            if (board.doing.isNotBlank()) {
                Text(
                    text = board.doing,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (advanced) {
                KeyValueRow(label = "Port", value = board.port)
                KeyValueRow(label = "Firmware", value = board.firmware)
                KeyValueRow(label = "Records received", value = board.recordsReceived.toString())
                KeyValueRow(label = "Records dropped", value = board.recordsDropped.toString())
                KeyValueRow(label = "Wi-Fi 2.4 GHz frames", value = board.wifiFrames24.toString())
                KeyValueRow(label = "Wi-Fi 5 GHz frames", value = board.wifiFrames5.toString())
                if (board.wifiFramesOtherBand > 0) {
                    KeyValueRow(label = "Wi-Fi frames, other band", value = board.wifiFramesOtherBand.toString())
                }
                KeyValueRow(label = "BLE advertisements", value = board.bleAdverts.toString())
            }
        }
    }
}

@Composable
private fun EspTechnicalDetails(settings: EspSnifferSettings, status: EspSnifferStatus) {
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        KeyValueRow(label = "Sniffer manager running", value = status.running.toString())
        KeyValueRow(label = "Any board capturing", value = status.capturing.toString())
        KeyValueRow(label = "Waiting for USB permission", value = status.waitingForPermission.toString())
        KeyValueRow(label = "Boards", value = status.boards.size.toString())
        KeyValueRow(label = "Zigbee / Thread devices heard", value = status.zigbeeThreadDevices.toString())
        val keys = status.zigbeeThreadDeviceKeys
        KeyValueRow(
            label = if (keys.size > ZIGBEE_KEYS_SHOWN) {
                "Zigbee / Thread device keys (first $ZIGBEE_KEYS_SHOWN of ${keys.size})"
            } else {
                "Zigbee / Thread device keys"
            },
            value = keys.take(ZIGBEE_KEYS_SHOWN).joinToString("\n").ifEmpty { null }
        )
        KeyValueRow(
            label = "Chosen USB devices",
            value = settings.chosenDevices.sorted().joinToString("\n").ifEmpty { null }
        )
        RawFieldsSection(obj = settings, title = "Settings fields")
        RawFieldsSection(obj = status, title = "Status fields")
    }
}

@Composable
private fun PermissionBanner() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(imageVector = Icons.Default.Usb, contentDescription = null)
            Text(
                text = "Allow the USB device in the system dialog",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun ReceiveOnlyNote() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs)
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        NoteText("Boards only listen. Nothing they capture leaves this phone.")
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = FlockTheme.spacing.xs)
            .semantics { heading() }
    )
}

@Composable
private fun NoteText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

// region Previews

private val previewSettings = EspSnifferSettings(enabled = true, subGhz = false, chosenDevices = setOf("10c4:ea60", "1a86:7523"))

private val previewStatus = EspSnifferStatus(
    running = true,
    boards = listOf(
        EspBoardStatus(
            port = "/dev/bus/usb/001/004",
            chip = "ESP32-C6",
            firmware = "flockyou-sniffer 1.2.0",
            doing = "Capturing WiFi frames on all channels",
            capturing = true,
            recordsReceived = 18_342,
            recordsDropped = 12
        ),
        EspBoardStatus(
            port = "/dev/bus/usb/001/005",
            chip = "ESP32-S3",
            firmware = "flockyou-sniffer 1.1.4",
            doing = "Waiting for a second board to take Zigbee and Thread",
            capturing = false
        )
    ),
    waitingForPermission = true,
    zigbeeThreadDevices = 2,
    zigbeeThreadDeviceKeys = listOf("1A2B/0011223344556677", "1A2B/8899AABBCCDDEEFF")
)

private val previewAdapters = listOf(
    EspUsbAdapterRow("10c4:ea60", "CP2102 USB to UART Bridge", plugged = true, chosen = true),
    EspUsbAdapterRow("0403:6001", "FT232R USB UART", plugged = true, chosen = false),
    EspUsbAdapterRow("1a86:7523", null, plugged = false, chosen = true)
)

@Composable
private fun PreviewPage(advanced: Boolean, status: EspSnifferStatus, settings: EspSnifferSettings = previewSettings) {
    ProvideAdvancedMode(advancedMode = advanced) {
        Column(Modifier.background(MaterialTheme.colorScheme.background)) {
            EspSnifferSettingsContent(
                settings = settings,
                status = status,
                adapters = if (settings.enabled) previewAdapters else emptyList(),
                onNavigateBack = {},
                onEnabledChange = {},
                onWifiChange = {},
                onBleChange = {},
                onIeee154Change = {},
                onSubGhzChange = {},
                onNrf24Change = {},
                onAdapterChosenChange = { _, _ -> }
            )
        }
    }
}

@Preview(name = "ESP32 sniffer - simple, dark", heightDp = 1600)
@Composable
private fun EspSnifferSimpleDarkPreview() {
    FlockYouTheme { PreviewPage(advanced = false, status = previewStatus) }
}

@Preview(name = "ESP32 sniffer - advanced, dark", heightDp = 2200)
@Composable
private fun EspSnifferAdvancedDarkPreview() {
    FlockYouTheme { PreviewPage(advanced = true, status = previewStatus) }
}

@Preview(name = "ESP32 sniffer - off, no boards, light", heightDp = 1400)
@Composable
private fun EspSnifferEmptyLightPreview() {
    FlockYouTheme(darkTheme = false) {
        PreviewPage(advanced = false, status = EspSnifferStatus(), settings = EspSnifferSettings())
    }
}

@Preview(name = "ESP32 sniffer - font scale 1.5", fontScale = 1.5f, heightDp = 2000)
@Composable
private fun EspSnifferLargeFontPreview() {
    FlockYouTheme { PreviewPage(advanced = true, status = previewStatus) }
}

// endregion
