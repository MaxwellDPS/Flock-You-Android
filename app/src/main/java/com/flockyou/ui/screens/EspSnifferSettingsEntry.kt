package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.flockyou.data.EspSnifferSettings
import com.flockyou.data.EspSnifferSettingsRepository
import com.flockyou.scanner.esp.EspUsbTransport
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Settings entry for ESP32 USB sniffer boards (`docs/ESP32_SNIFFER_PROTOCOL.md`): one row that
 * opens a dialog with the master switch and what the boards should capture. Self-contained
 * so the settings screen only needs one call; it reads and writes [EspSnifferSettingsRepository],
 * which the scanning service follows.
 */
@Composable
fun EspSnifferSettingsEntry() {
    val context = LocalContext.current
    val repository = remember { EspSnifferSettingsRepository(context) }
    val settings by repository.settings.collectAsState(initial = EspSnifferSettings())
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(false) }

    SettingsItem(
        icon = Icons.Default.Usb,
        title = "USB sniffer board (ESP32)",
        subtitle = if (settings.enabled) "On: used when a board is plugged in" else "Off",
        onClick = { open = true }
    )

    if (!open) return
    fun save(changed: EspSnifferSettings) { scope.launch { repository.update(changed) } }

    // USB serial devices plugged in now that are not Espressif's own: the user says which is a board
    var adapters by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(Unit) {
        val usb = context.getSystemService(android.content.Context.USB_SERVICE) as? android.hardware.usb.UsbManager
        while (true) {
            adapters = try {
                usb?.deviceList?.values.orEmpty()
                    .filter { it.vendorId != EspUsbTransport.ESPRESSIF_VENDOR_ID && EspUsbTransport.isSerialDevice(it) }
                    .map { EspUsbTransport.deviceKey(it) to (it.productName ?: "USB serial device") }
                    .distinctBy { it.first }
            } catch (e: Exception) {
                emptyList()
            }
            delay(2_000)
        }
    }
    val unplugged = settings.chosenDevices - adapters.map { it.first }.toSet()

    AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        title = { Text("USB sniffer board") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "An ESP32 board with the Flock-You sniffer firmware, plugged into the USB port, " +
                        "listens to raw WiFi frames, Bluetooth advertisements and radio levels. It only " +
                        "receives, and what it hears stays on this phone. The phone keeps its own WiFi " +
                        "connection. Android asks you to allow the USB device when you plug it in.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(FlockTheme.spacing.md))
                SettingsSwitchRow(
                    title = "Use sniffer boards",
                    subtitle = "While scanning is on",
                    checked = settings.enabled,
                    onCheckedChange = { save(settings.copy(enabled = it)) }
                )
                SettingsDivider()
                SettingsSwitchRow(
                    title = "WiFi frames",
                    subtitle = "Deauthentication floods, client devices, networks between phone scans",
                    checked = settings.wifi, enabled = settings.enabled,
                    onCheckedChange = { save(settings.copy(wifi = it)) }
                )
                SettingsSwitchRow(
                    title = "Bluetooth advertisements",
                    subtitle = "Continuous listening, including long-range advertising",
                    checked = settings.ble, enabled = settings.enabled,
                    onCheckedChange = { save(settings.copy(ble = it)) }
                )
                SettingsSwitchRow(
                    title = "Zigbee and Thread",
                    subtitle = "Counted only. Needs an ESP32-C5 or C6 and a second board",
                    checked = settings.ieee154, enabled = settings.enabled,
                    onCheckedChange = { save(settings.copy(ieee154 = it)) }
                )
                SettingsSwitchRow(
                    title = "Sub-GHz jammer check",
                    subtitle = "Needs a CC1101 module on the board",
                    checked = settings.subGhz, enabled = settings.enabled,
                    onCheckedChange = { save(settings.copy(subGhz = it)) }
                )
                SettingsSwitchRow(
                    title = "2.4 GHz jammer check",
                    subtitle = "Needs an nRF24L01+ module on the board",
                    checked = settings.nrf24, enabled = settings.enabled,
                    onCheckedChange = { save(settings.copy(nrf24 = it)) }
                )
                SettingsDivider()
                Text(
                    text = "A board with its own USB port is found by itself. A board on a USB-serial " +
                        "adapter chip looks like any other serial gadget, so the app does not talk to it " +
                        "until you say it is a sniffer board. Plug it in and switch it on here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                for ((key, name) in adapters) {
                    SettingsSwitchRow(
                        title = "Use as a sniffer board: $name",
                        subtitle = "USB id $key. Only switch on for an ESP32 board",
                        checked = key in settings.chosenDevices, enabled = settings.enabled,
                        onCheckedChange = { on ->
                            save(settings.copy(chosenDevices = if (on) settings.chosenDevices + key else settings.chosenDevices - key))
                        }
                    )
                }
                for (key in unplugged) {
                    SettingsSwitchRow(
                        title = "Use as a sniffer board: USB id $key",
                        subtitle = "Not plugged in. Switch off to forget it",
                        checked = true, enabled = true,
                        onCheckedChange = { save(settings.copy(chosenDevices = settings.chosenDevices - key)) }
                    )
                }
            }
        }
    )
}
