package com.flockyou.ui.components.sensor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.screens.HardwareState
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/*
 * "Hardware" card of the sensor screens (Wi-Fi, Bluetooth LE, RF): the phone's own radio plus every ESP32 USB sniffer
 * board whose role covers that radio. Stateless; the screens feed it MainViewModel.hardwareState through
 * [sensorHardwareSection], which collects the flow only inside the list item that shows it.
 *
 * A board's "doing" text (EspBoardRoles.describe in the :scanning process) is shown as given. The only thing read
 * from it is which radio it names, using the same words describe() writes ([boardCoversRadio]).
 */

/** Which radio a sensor screen's Hardware card is about. */
enum class SensorHardwareRadio(
    /** Built-in phone radio row, or null when the phone has no such radio. */
    val phoneRadio: String?,
    /** Radio name in plain words, for "No board is capturing ..." */
    val label: String
) {
    WIFI(phoneRadio = "Built-in Wi-Fi", label = "Wi-Fi"),
    BLE(phoneRadio = "Built-in Bluetooth", label = "Bluetooth LE"),
    SUB_GHZ_NRF24(phoneRadio = null, label = "sub-GHz or 2.4 GHz channel energy")
}

/**
 * Words EspBoardRoles.describe() writes for each role. Keep in step with that function: a board whose doing text
 * names none of these covers no radio (e.g. "Standing by").
 */
private val RADIO_WORDS: Map<SensorHardwareRadio, List<String>> = mapOf(
    SensorHardwareRadio.WIFI to listOf("WiFi", "Wi-Fi"),
    SensorHardwareRadio.BLE to listOf("Bluetooth LE"),
    SensorHardwareRadio.SUB_GHZ_NRF24 to listOf("sub-GHz", "2.4 GHz channel energy")
)

/** True when the board's doing text names [radio]. Pure. */
internal fun boardCoversRadio(board: EspBoardStatus, radio: SensorHardwareRadio): Boolean =
    RADIO_WORDS.getValue(radio).any { board.doing.contains(it, ignoreCase = true) }

/**
 * True for a board the manager could not open (no chip reported): its doing text is the problem. Such a board is
 * listed on every Hardware card, since it may be the one meant for this radio.
 */
internal fun boardHasProblem(board: EspBoardStatus): Boolean = board.chip.isBlank() && !board.capturing

/** The boards of one Hardware card. */
@Immutable
internal data class SensorHardwareBoards(
    /** Boards covering the radio, then boards with a problem. */
    val forRadio: List<EspBoardStatus>,
    /** Every other board (advanced mode only). */
    val other: List<EspBoardStatus>
)

/** Pure: splits [status]' boards for [radio]. */
internal fun sensorHardwareBoards(status: EspSnifferStatus, radio: SensorHardwareRadio): SensorHardwareBoards {
    val covering = status.boards.filter { boardCoversRadio(it, radio) }
    val problems = status.boards.filter { it !in covering && boardHasProblem(it) }
    val shown = covering + problems
    return SensorHardwareBoards(forRadio = shown, other = status.boards.filter { it !in shown })
}

/** True when the card draws anything: the flag is on and the sniffer runs or has boards. Pure. */
fun sensorHardwareVisible(status: EspSnifferStatus): Boolean =
    OemFeatureFlags.ESP32_SNIFFER_ENABLED && (status.running || status.boards.isNotEmpty())

/** Status chip of one board. */
internal fun boardChip(board: EspBoardStatus): Pair<String, StatusTone> = when {
    board.capturing -> "Capturing" to StatusTone.ACTIVE
    boardHasProblem(board) -> "Not working" to StatusTone.WARNING
    else -> "Not capturing" to StatusTone.INACTIVE
}

/**
 * The Hardware card. Draws nothing without [OemFeatureFlags.ESP32_SNIFFER_ENABLED], or when the sniffer is not
 * running and has no boards. Advanced mode adds each board's port, firmware and record counts, the other boards and
 * every sniffer field.
 */
@Composable
fun SensorHardwareCard(
    status: EspSnifferStatus,
    radio: SensorHardwareRadio,
    modifier: Modifier = Modifier
) {
    if (!sensorHardwareVisible(status)) return
    val advanced = LocalAdvancedMode.current
    val boards = remember(status, radio) { sensorHardwareBoards(status, radio) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = "Hardware",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.headingSemantics()
            )
            radio.phoneRadio?.let { phone ->
                HardwareRow(icon = { HardwareIcon(Icons.Filled.PhoneAndroid) }, title = "This phone", subtitle = phone)
            }
            if (status.waitingForPermission) {
                HardwareRow(
                    icon = { HardwareIcon(Icons.Filled.HourglassEmpty) },
                    title = "Waiting for USB permission",
                    subtitle = "Allow the sniffer board in the Android prompt",
                    chip = "Waiting" to StatusTone.WARNING
                )
            }
            boards.forRadio.forEach { board ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                BoardRow(board = board, advanced = advanced)
            }
            if (boards.forRadio.isEmpty()) {
                Text(
                    text = "No ESP32 board is capturing ${radio.label}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (advanced) {
                if (boards.other.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = "Other boards",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.headingSemantics()
                    )
                    boards.other.forEach { board -> BoardRow(board = board, advanced = true) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                KeyValueRow(label = "Sniffer running", value = if (status.running) "Yes" else "No")
                KeyValueRow(label = "Boards", value = status.boards.size.toString())
                KeyValueRow(
                    label = "Waiting for USB permission",
                    value = if (status.waitingForPermission) "Yes" else "No"
                )
                RawFieldsSection(obj = status, title = "All sniffer fields")
            }
        }
    }
}

/** One ESP32 board: chip, doing text, capturing state; advanced adds port, firmware and record counts. */
@Composable
private fun BoardRow(board: EspBoardStatus, advanced: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        HardwareRow(
            icon = { HardwareIcon(Icons.Filled.Memory) },
            title = if (board.chip.isNotBlank()) "ESP32 board · ${board.chip}" else "USB board",
            subtitle = board.doing,
            chip = boardChip(board)
        )
        if (advanced) {
            KeyValueRow(label = "Port", value = board.port)
            KeyValueRow(label = "Firmware", value = board.firmware)
            KeyValueRow(label = "Records received", value = board.recordsReceived.toString())
            KeyValueRow(label = "Records dropped", value = board.recordsDropped.toString())
        }
    }
}

@Composable
private fun HardwareIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(FlockTheme.sizes.iconMd)
    )
}

@Composable
private fun HardwareRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    chip: Pair<String, StatusTone>? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            // One node per row; the board's status chip is spoken as the row's state ("Capturing", "Not working").
            .semantics(mergeDescendants = true) { if (chip != null) stateDescription = chip.first },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        icon()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (chip != null) {
            StatusChip(label = chip.first, tone = chip.second, modifier = Modifier.clearAndSetSemantics { })
        }
    }
}

/**
 * Adds the Hardware card to a sensor screen list, only while [visible] (so the list has no empty gap). The full
 * [hardware] flow is collected inside the item; the screen collects only the visibility (see
 * [rememberSensorHardwareVisible]).
 */
fun LazyListScope.sensorHardwareSection(
    visible: Boolean,
    hardware: Flow<HardwareState>,
    initial: HardwareState,
    radio: SensorHardwareRadio,
    key: String = "hardware"
) {
    if (!visible) return
    sensorSection(key = key, contentType = "sensor-hardware") {
        val state by hardware.collectAsStateWithLifecycle(initialValue = initial)
        SensorHardwareCard(status = state.espSnifferStatus, radio = radio)
    }
}

/**
 * Whether the Hardware card has anything to draw, collected as a distinct boolean so a sniffer tick does not
 * recompose the screen. Always false (and nothing collected) without [OemFeatureFlags.ESP32_SNIFFER_ENABLED].
 */
@Composable
fun rememberSensorHardwareVisible(hardware: Flow<HardwareState>): Boolean {
    if (!OemFeatureFlags.ESP32_SNIFFER_ENABLED) return false
    val flow = remember(hardware) {
        hardware.map { sensorHardwareVisible(it.espSnifferStatus) }.distinctUntilChanged()
    }
    val visible by flow.collectAsStateWithLifecycle(initialValue = false)
    return visible
}

// region Previews

private val previewStatus = EspSnifferStatus(
    running = true,
    boards = listOf(
        EspBoardStatus(
            port = "/dev/bus/usb/001/002", chip = "ESP32-S3", firmware = "fy-sniffer 1.2.0",
            doing = "WiFi 2.4 GHz", capturing = true, recordsReceived = 18_342, recordsDropped = 12
        ),
        EspBoardStatus(
            port = "/dev/bus/usb/001/003", chip = "ESP32-C6", firmware = "fy-sniffer 1.2.0",
            doing = "Bluetooth LE, Zigbee/Thread", capturing = true, recordsReceived = 5_120
        ),
        EspBoardStatus("/dev/bus/usb/001/004", "", "", "Firmware does not answer", capturing = false)
    ),
    waitingForPermission = true
)

@Preview(name = "Hardware card - Wi-Fi")
@Composable
private fun SensorHardwareCardWifiPreview() {
    FlockYouTheme { SensorHardwareCard(status = previewStatus, radio = SensorHardwareRadio.WIFI) }
}

@Preview(name = "Hardware card - BLE, light, large font", fontScale = 1.5f)
@Composable
private fun SensorHardwareCardBlePreview() {
    FlockYouTheme(darkTheme = false) { SensorHardwareCard(status = previewStatus, radio = SensorHardwareRadio.BLE) }
}

@Preview(name = "Hardware card - RF, advanced")
@Composable
private fun SensorHardwareCardAdvancedPreview() {
    FlockYouTheme {
        CompositionLocalProvider(LocalAdvancedMode provides true) {
            SensorHardwareCard(status = previewStatus, radio = SensorHardwareRadio.SUB_GHZ_NRF24)
        }
    }
}

// endregion
