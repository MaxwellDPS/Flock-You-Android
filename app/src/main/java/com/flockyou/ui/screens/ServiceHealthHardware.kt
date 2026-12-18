package com.flockyou.ui.screens

import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.percentOf
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroupView
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

// Hardware part of the Service health screen: the raw Wi-Fi capture (monitor mode) and USB sniffer board rows of
// the Sensors card, and the "USB sniffer boards" section (one row per board). Pure helpers first, then composables.

/** Which hardware features this build has (OemFeatureFlags); a feature compiled out has no row and no section. */
@Immutable
internal data class HardwareHealthFeatures(
    val wifiMonitor: Boolean,
    val espSniffer: Boolean
) {
    companion object {
        fun fromBuild(): HardwareHealthFeatures = try {
            HardwareHealthFeatures(
                wifiMonitor = com.flockyou.config.OemFeatureFlags.WIFI_MONITOR_ENABLED,
                espSniffer = com.flockyou.config.OemFeatureFlags.ESP32_SNIFFER_ENABLED
            )
        } catch (e: Throwable) {
            // BuildConfig missing (plain JVM tests): both features are part of the build.
            HardwareHealthFeatures(wifiMonitor = true, espSniffer = true)
        }
    }
}

internal const val WIFI_MONITOR_ROW_KEY = "wifi_monitor"
internal const val ESP_SNIFFER_ROW_KEY = "esp_sniffer"
internal const val WIFI_MONITOR_NAME = "Raw Wi-Fi capture (monitor mode)"
internal const val ESP_SNIFFER_NAME = "USB sniffer boards"

/** Status word of the Wi-Fi monitor subsystem: Idle -> "Off", Active -> "Capturing", Error -> "Error", ... */
internal fun monitorStatusWord(status: SubsystemStatus): String = when (status) {
    is SubsystemStatus.Idle -> "Off"
    is SubsystemStatus.Disabled -> "Off"
    is SubsystemStatus.Active -> "Capturing"
    is SubsystemStatus.Error -> "Error"
    is SubsystemStatus.PermissionDenied -> "Permission needed"
    is SubsystemStatus.Paused -> "Paused"
}

/** User-readable detail of the Wi-Fi monitor status: error message (no code), missing permission, pause reason. */
internal fun monitorStatusDetail(status: SubsystemStatus): String? = when (status) {
    is SubsystemStatus.Error -> status.message
    is SubsystemStatus.PermissionDenied -> status.permission
    is SubsystemStatus.Paused -> status.reason
    else -> null
}?.takeIf { it.isNotBlank() }

private fun monitorTone(status: SubsystemStatus): StatusTone = when (status) {
    is SubsystemStatus.Active -> StatusTone.ACTIVE
    is SubsystemStatus.Idle -> StatusTone.INACTIVE
    is SubsystemStatus.Disabled -> StatusTone.DISABLED
    is SubsystemStatus.Error -> StatusTone.ERROR
    is SubsystemStatus.PermissionDenied -> StatusTone.WARNING
    is SubsystemStatus.Paused -> StatusTone.PAUSED
}

/** "2 capturing" / "No board" / "Waiting for USB permission". */
internal fun snifferStatusWord(status: EspSnifferStatus): String {
    val capturing = status.boards.count { it.capturing }
    return when {
        capturing > 0 -> "$capturing capturing"
        status.waitingForPermission -> "Waiting for USB permission"
        status.boards.isEmpty() -> "No board"
        else -> "0 capturing"
    }
}

/**
 * Sensor rows for the hardware features this build has: the Wi-Fi monitor row (only when [wifiMonitorEnabled]) and
 * the USB sniffer boards row (only when [espSnifferEnabled]). Pure.
 */
internal fun hardwareHealthRows(
    state: HardwareState,
    wifiMonitorEnabled: Boolean,
    espSnifferEnabled: Boolean
): List<HealthSensorRow> {
    val rows = ArrayList<HealthSensorRow>(2)
    if (wifiMonitorEnabled) {
        val status = state.wifiMonitorStatus
        rows += HealthSensorRow(
            key = WIFI_MONITOR_ROW_KEY,
            name = WIFI_MONITOR_NAME,
            statusWord = monitorStatusWord(status),
            detail = monitorStatusDetail(status),
            tone = monitorTone(status),
            running = status is SubsystemStatus.Active || status is SubsystemStatus.Paused,
            needsAttention = status is SubsystemStatus.Error || status is SubsystemStatus.PermissionDenied,
            hasError = status is SubsystemStatus.Error,
            detectorId = null,
            health = null,
            subsystemStatus = status
        )
    }
    if (espSnifferEnabled) {
        val esp = state.espSnifferStatus
        val capturing = esp.boards.count { it.capturing }
        val detail = when {
            capturing > 0 && esp.waitingForPermission -> "Another board is waiting for USB permission"
            capturing == 0 && esp.boards.isNotEmpty() && !esp.waitingForPermission ->
                esp.boards.first().doing.takeIf { it.isNotBlank() }
            capturing == 0 && esp.boards.isEmpty() && !esp.waitingForPermission -> "Plug a sniffer board into USB"
            else -> null
        }
        rows += HealthSensorRow(
            key = ESP_SNIFFER_ROW_KEY,
            name = ESP_SNIFFER_NAME,
            statusWord = snifferStatusWord(esp),
            detail = detail,
            tone = when {
                capturing > 0 -> StatusTone.ACTIVE
                esp.waitingForPermission -> StatusTone.WARNING
                else -> StatusTone.INACTIVE
            },
            running = capturing > 0,
            needsAttention = esp.waitingForPermission,
            hasError = false,
            detectorId = null,
            health = null,
            subsystemStatus = null
        )
    }
    return rows
}

/** One board of the "USB sniffer boards" section. [key] is the port, made unique if two boards report the same. */
@Immutable
internal data class EspBoardRow(
    val key: String,
    val chip: String,
    val doing: String,
    val capturing: Boolean,
    val port: String,
    val firmware: String,
    val recordsReceived: Long,
    val recordsDropped: Long,
    val counts: EspBoardCounts = EspBoardCounts()
)

/** What a board's records were: WiFi frames by band, BLE advertisements. */
@Immutable
internal data class EspBoardCounts(
    val wifi24: Long = 0,
    val wifi5: Long = 0,
    val wifiOtherBand: Long = 0,
    val ble: Long = 0
)

internal fun EspBoardStatus.counts() = EspBoardCounts(wifiFrames24, wifiFrames5, wifiFramesOtherBand, bleAdverts)

/** Board rows in the order the manager reports them; keys are the port (with an occurrence suffix on clashes). */
internal fun espBoardRows(status: EspSnifferStatus): List<EspBoardRow> {
    val seen = HashMap<String, Int>()
    return status.boards.map { board: EspBoardStatus ->
        val n = seen.getOrDefault(board.port, 0)
        seen[board.port] = n + 1
        EspBoardRow(
            key = if (n == 0) "esp_board:${board.port}" else "esp_board:${board.port}#$n",
            chip = board.chip.ifBlank { "Sniffer board" },
            doing = board.doing,
            capturing = board.capturing,
            port = board.port,
            firmware = board.firmware,
            recordsReceived = board.recordsReceived,
            recordsDropped = board.recordsDropped,
            counts = board.counts()
        )
    }
}

/** Advanced summary of the sniffer manager: running, permission wait, boards capturing, Zigbee / Thread counts. */
internal fun snifferSummaryTechGroup(status: EspSnifferStatus, boardCount: Int): TechGroup {
    val capturing = status.boards.count { it.capturing }
    return TechGroup(
        "Sniffer manager",
        listOfNotNull(
            // Only while waiting: a false flag is still drawn (outlined) with its label
            TechBlock.Flags(listOf(TechFlag("Waiting for USB permission", true, TechTone.MEDIUM)))
                .takeIf { status.waitingForPermission },
            TechBlock.Gauge(
                label = "Boards capturing",
                value = percentOf(capturing, boardCount),
                min = 0f,
                max = 100f,
                valueText = "$capturing of $boardCount",
                bands = BOARDS_CAPTURING_BANDS
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Sniffer manager", if (status.running) "Running" else "Stopped", if (status.running) TechTone.GOOD else TechTone.NEUTRAL),
                    TechStat("Zigbee / Thread devices", status.zigbeeThreadDevices.toString()),
                    TechStat("Zigbee / Thread keys", status.zigbeeThreadDeviceKeys.size.toString())
                )
            )
        )
    )
}

/** Share of plugged-in boards that capture: none is worth a look, all is the goal. */
private val BOARDS_CAPTURING_BANDS = listOf(
    TechBand(0f, 1f, TechTone.MEDIUM, "None"),
    TechBand(1f, 100f, TechTone.INFO, "Some"),
    TechBand(100f, 100f, TechTone.GOOD, "All")
)

/**
 * Advanced figures of one sniffer board: record counts as tiles (dropped records stand out), port and firmware as
 * identifiers. Shared by the Service health board cards and the sensor screens' Hardware card.
 */
internal fun espBoardTechGroup(
    port: String,
    firmware: String,
    received: Long,
    dropped: Long,
    counts: EspBoardCounts = EspBoardCounts()
): TechGroup = TechGroup(
    "Board details",
    listOf(
        TechBlock.Stats(
            listOfNotNull(
                TechStat("Records received", received.toString()),
                TechStat("Records dropped", dropped.toString(), if (dropped > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                TechStat("Wi-Fi 2.4 GHz frames", counts.wifi24.toString()),
                TechStat("Wi-Fi 5 GHz frames", counts.wifi5.toString()),
                // Frequency outside both bands or not sent by the board: shown only when it happens
                TechStat("Wi-Fi frames, other band", counts.wifiOtherBand.toString()).takeIf { counts.wifiOtherBand > 0 },
                TechStat("BLE advertisements", counts.ble.toString())
            )
        ),
        TechBlock.Fields(listOf("Port" to port, "Firmware" to firmware))
    )
)

/**
 * The "USB sniffer boards" section as lazy items: title, a summary card (no board / waiting for permission; advanced
 * mode adds manager state and the Zigbee / Thread counts) and one item per board (key = port). Callers add it only
 * when the ESP32 sniffer feature is in the build.
 */
internal fun LazyListScope.usbSnifferBoardsSection(status: EspSnifferStatus, boards: List<EspBoardRow>) {
    item(key = "esp_header", contentType = "section_header") {
        HealthSectionTitle(ESP_SNIFFER_NAME, trailing = boards.size.toString())
    }
    item(key = "esp_summary", contentType = "esp_summary") {
        SnifferSummaryCard(status = status, boardCount = boards.size)
    }
    items(items = boards, key = { it.key }, contentType = { "esp_board" }) { board ->
        EspBoardCard(board)
    }
}

@Composable
private fun SnifferSummaryCard(status: EspSnifferStatus, boardCount: Int) {
    val advanced = LocalAdvancedMode.current
    // Simple mode shows the card only when there is something to say.
    val message = when {
        status.waitingForPermission -> "A USB device is waiting for you to allow it. Check the system prompt."
        boardCount == 0 -> "No board connected. Plug a sniffer board into USB to capture with it."
        else -> null
    }
    if (message == null && !advanced) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
        ) {
            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status.waitingForPermission) StatusTone.WARNING.color()
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (advanced) {
                val group = remember(status, boardCount) { snifferSummaryTechGroup(status, boardCount) }
                TechGroupView(group)
            }
        }
    }
}

/** One board: chip, what it is doing in plain words and a Capturing chip. Advanced adds port, firmware, records. */
@Composable
internal fun EspBoardCard(board: EspBoardRow) {
    val advanced = LocalAdvancedMode.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
        ) {
            // Chip, activity and capture state are read as one node ("ESP32-C6, Capturing Wi-Fi..., Capturing").
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = Icons.Filled.Usb,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = board.chip,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (board.doing.isNotBlank()) {
                        Text(
                            text = board.doing,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (board.capturing) {
                    StatusChip(label = "Capturing", tone = StatusTone.ACTIVE)
                } else {
                    StatusChip(label = "Not capturing", tone = StatusTone.INACTIVE)
                }
            }
            if (advanced) {
                val group = remember(board) {
                    espBoardTechGroup(board.port, board.firmware, board.recordsReceived, board.recordsDropped, board.counts)
                }
                TechGroupView(group)
            }
        }
    }
}

private val previewStatus = EspSnifferStatus(
    running = true,
    boards = listOf(
        EspBoardStatus("/dev/bus/usb/001/002", "ESP32-C6", "1.4.0", "Capturing Wi-Fi on channel 6", true, 12_840, 3),
        EspBoardStatus("/dev/bus/usb/001/003", "ESP32-H2", "1.4.0", "Listening for Zigbee / Thread", false, 0, 0)
    ),
    zigbeeThreadDevices = 4,
    zigbeeThreadDeviceKeys = listOf("1A2B/0011223344556677")
)

@Composable
private fun HardwarePreviewContent(status: EspSnifferStatus) {
    val boards = espBoardRows(status)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        usbSnifferBoardsSection(status, boards)
    }
}

@Preview(name = "USB sniffer boards - simple, dark")
@Composable
private fun UsbSnifferBoardsSimplePreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { HardwarePreviewContent(previewStatus) } }
}

@Preview(name = "USB sniffer boards - waiting for permission")
@Composable
private fun UsbSnifferBoardsWaitingPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            HardwarePreviewContent(EspSnifferStatus(waitingForPermission = true))
        }
    }
}

@Preview(name = "USB sniffer boards - advanced, light")
@Composable
private fun UsbSnifferBoardsAdvancedPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { HardwarePreviewContent(previewStatus) } }
}
