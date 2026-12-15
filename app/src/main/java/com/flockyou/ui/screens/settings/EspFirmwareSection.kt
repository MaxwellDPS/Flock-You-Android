package com.flockyou.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.flockyou.scanner.esp.flash.EspFlashCandidate
import com.flockyou.scanner.esp.flash.EspFlashState
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.delay

/** How often the plugged-in boards are listed while the page is resumed. */
private const val BOARD_POLL_MS = 2_000L

/**
 * "Board firmware" group: write the sniffer firmware the app carries to a board on the USB
 * port. Stateful wrapper; [EspFirmwareGroupContent] is the stateless body.
 */
@Composable
fun EspFirmwareGroup(viewModel: EspFirmwareViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val bundled by viewModel.bundled.collectAsStateWithLifecycle()
    val candidates by viewModel.candidates.collectAsStateWithLifecycle()

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refresh()
                delay(BOARD_POLL_MS)
            }
        }
    }

    EspFirmwareGroupContent(
        bundled = bundled,
        candidates = candidates,
        state = state,
        onWrite = viewModel::write,
        onAcknowledge = viewModel::acknowledge
    )
}

@Composable
internal fun EspFirmwareGroupContent(
    bundled: EspBundledFirmware?,
    candidates: List<EspFlashCandidate>,
    state: EspFlashState,
    onWrite: (deviceName: String) -> Unit,
    onAcknowledge: () -> Unit
) {
    var asking by remember { mutableStateOf<EspFlashCandidate?>(null) }
    val working = state is EspFlashState.Working

    SettingsGroup(title = "Board firmware") {
        GroupText(
            if (bundled == null) {
                "This build of the app carries no board firmware. Release builds do; a board can " +
                    "also be flashed from a computer (see esp32_sniffer/README.md)."
            } else {
                "The app carries sniffer firmware ${bundled.version} for ${bundled.chips.joinToString(", ")} " +
                    "and can write it to a board plugged into the USB port: a new board, or one with " +
                    "older firmware. It replaces what is on the board. Nothing is downloaded."
            }
        )
        if (bundled != null) {
            when (state) {
                is EspFlashState.Working -> { SettingsDivider(); WorkingRow(state) }
                is EspFlashState.Done -> {
                    SettingsDivider()
                    OutcomeRow(
                        "Firmware ${state.version} written to the ${state.chip} and verified. The board has " +
                            "restarted; Android may ask to allow it again." + (state.note?.let { " $it" } ?: ""),
                        onAcknowledge
                    )
                }
                is EspFlashState.Failed -> {
                    SettingsDivider()
                    OutcomeRow(
                        "Not written: ${state.message}\n\nIf the write had started, the board has no working " +
                            "firmware until it is written again; it is not damaged.",
                        onAcknowledge
                    )
                }
                EspFlashState.Idle -> Unit
            }
            if (candidates.isEmpty()) {
                SettingsDivider()
                GroupText("No board plugged in.")
            }
            candidates.forEach { candidate ->
                androidx.compose.runtime.key(candidate.deviceName) {
                    SettingsDivider()
                    SettingsRow(
                        title = "Write firmware to ${candidate.label}",
                        subtitle = "USB id ${candidate.usbId}",
                        icon = Icons.Default.Usb,
                        enabled = !working,
                        onClick = { asking = candidate },
                        showChevron = true
                    )
                }
            }
        }
    }

    asking?.let { candidate ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Write firmware to this board?") },
            text = {
                Text(
                    buildString {
                        append("${candidate.label} (USB id ${candidate.usbId}) gets the sniffer firmware ")
                        append("${bundled?.version.orEmpty()}. Whatever is on the board now is replaced.\n\n")
                        if (!candidate.espressif) {
                            append("This is a generic USB-serial adapter. Only go on if an ESP32 board is ")
                            append("behind it: the app toggles its control lines and sends bootloader commands, ")
                            append("which another kind of device could take as something else.\n\n")
                        }
                        append("Keep the board plugged in until it says it is done. When the board restarts, ")
                        append("Android asks again whether the app may use it.")
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { asking = null; onWrite(candidate.deviceName) }) { Text("Write") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun GroupText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
    )
}

@Composable
private fun WorkingRow(state: EspFlashState.Working) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Text(
            text = state.fraction?.let { "${state.message} (${(it * 100).toInt()} %)" } ?: state.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        val fraction = state.fraction
        if (fraction != null) {
            LinearProgressIndicator(progress = fraction.coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun OutcomeRow(text: String, onAcknowledge: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        TextButton(onClick = onAcknowledge) { Text("OK") }
    }
}

@Preview(showBackground = true)
@Composable
private fun EspFirmwareGroupPreview() {
    FlockYouTheme {
        EspFirmwareGroupContent(
            bundled = EspBundledFirmware("0.1.0", listOf("ESP32-C5", "ESP32-C6", "ESP32-S3"), "abc1234"),
            candidates = listOf(EspFlashCandidate("/dev/bus/usb/001/002", "USB JTAG/serial debug unit", "303a:1001", true)),
            state = EspFlashState.Working("Writing the application. Do not unplug the board", 0.42f),
            onWrite = {},
            onAcknowledge = {}
        )
    }
}
