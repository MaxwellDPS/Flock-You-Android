package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.flockyou.scanner.flipper.DiscoveredFlipperDevice
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.RecentFlipperDevice
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.mergeFirstSeenOrder
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer

// Flipper connection: the connection card, connecting / error cards, BLE link bars, and the device picker sheet.

/** Connection status line: reconnecting n/max, connected via, handshaking, ... Pure, for tests. */
internal fun flipperConnectionStatusText(flipper: FlipperUiState): String {
    val reconnect = flipper.autoReconnectState
    return when {
        reconnect.isReconnecting -> "Reconnecting... (${reconnect.attemptNumber}/${reconnect.maxAttempts})"
        else -> when (flipper.connectionState) {
            FlipperConnectionState.READY -> "Connected via ${flipper.connectionType.name}"
            FlipperConnectionState.CONNECTING -> "Connecting..."
            FlipperConnectionState.CONNECTED -> "Handshaking..."
            FlipperConnectionState.DISCOVERING_SERVICES -> "Discovering services..."
            FlipperConnectionState.LAUNCHING_FAP -> "Launching Flock Bridge app..."
            FlipperConnectionState.ERROR -> flipper.lastError ?: "Connection error"
            FlipperConnectionState.DISCONNECTED -> "Not connected"
        }
    }
}

/** Shown while connecting: the step in progress. */
@Composable
internal fun FlipperConnectingCard(connectionState: FlipperConnectionState) {
    FlipperStateCard(
        tone = StatusTone.INFO,
        title = "Connecting to Flipper Zero...",
        body = when (connectionState) {
            FlipperConnectionState.CONNECTED -> "Handshaking with Flock Bridge"
            FlipperConnectionState.DISCOVERING_SERVICES -> "Discovering services"
            FlipperConnectionState.LAUNCHING_FAP -> "Launching the Flock Bridge app on the Flipper"
            else -> "Establishing connection and discovering services"
        },
        leading = { CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconXl)) }
    )
}

/** Shown after a failed connection: the last error and a retry. */
@Composable
internal fun FlipperErrorCard(lastError: String?, onRetry: () -> Unit) {
    FlipperStateCard(
        tone = StatusTone.ERROR,
        title = "Connection error",
        body = lastError ?: "Failed to connect to Flipper Zero",
        leading = {
            Icon(
                imageVector = Icons.Filled.Error,
                contentDescription = null,
                tint = StatusTone.ERROR.color(),
                modifier = Modifier.size(FlockTheme.sizes.iconXl)
            )
        },
        action = {
            Button(onClick = onRetry) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Text("Retry connection")
            }
        }
    )
}

@Composable
private fun FlipperStateCard(
    tone: StatusTone,
    title: String,
    body: String,
    leading: @Composable () -> Unit,
    action: (@Composable () -> Unit)? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = tone.color().tintedContainer())
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            leading()
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            action?.invoke()
        }
    }
}

/** Signal level 0..4 from an RSSI in dBm. Pure, for tests. */
internal fun flipperSignalLevel(rssi: Int?): Int = when {
    rssi == null -> 0
    rssi >= -50 -> 4
    rssi >= -60 -> 3
    rssi >= -70 -> 2
    rssi >= -80 -> 1
    else -> 0
}

private fun signalLevelWord(level: Int): String = when (level) {
    4 -> "Excellent"
    3 -> "Good"
    2 -> "Fair"
    1 -> "Weak"
    else -> "Very weak"
}

/** Four signal bars plus the dBm value; colours from the status tokens. */
@Composable
internal fun FlipperSignalBars(rssi: Int?) {
    val level = flipperSignalLevel(rssi)
    val barColor: Color = when (level) {
        4, 3 -> StatusTone.ACTIVE.color()
        2 -> FlockTheme.colors.statusDisabled
        1 -> StatusTone.WARNING.color()
        else -> StatusTone.ERROR.color()
    }
    val idle = MaterialTheme.colorScheme.outlineVariant
    val description = rssi?.let { "$it dBm, ${signalLevelWord(level)}" } ?: "Signal unknown"
    Row(
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(FlockTheme.spacing.xs)
                    .height(FlockTheme.spacing.sm * (1 + i) / 2)
                    .background(if (i <= level) barColor else idle, FlockTheme.shapes.xs)
            )
        }
        if (rssi != null) {
            Spacer(Modifier.width(FlockTheme.spacing.xs))
            Text(
                text = "$rssi dBm",
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ============================================================================
// Device picker
// ============================================================================

/** Bottom sheet to scan for and pick a Flipper: recent devices, nearby devices, USB. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FlipperDevicePickerBottomSheet(
    discoveredDevices: List<DiscoveredFlipperDevice>,
    recentDevices: List<RecentFlipperDevice>,
    isScanning: Boolean,
    onDismiss: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onSelectDiscovered: (DiscoveredFlipperDevice) -> Unit,
    onSelectRecent: (RecentFlipperDevice) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onConnectUsb: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val advanced = LocalAdvancedMode.current
    val now = rememberTickingNow()

    // Keep rows in first-seen order (the scanner re-sorts by RSSI on every advertisement, which moved rows under
    // the user's finger). Plain (non-snapshot) holder: only read/written inside the remember below.
    val firstSeenOrder = remember { mutableListOf<String>() }
    val orderedDevices = remember(discoveredDevices) {
        val merged = mergeFirstSeenOrder(firstSeenOrder.toList(), discoveredDevices.map { it.address })
        firstSeenOrder.clear()
        firstSeenOrder.addAll(merged)
        val byAddress = discoveredDevices.associateBy { it.address }
        merged.mapNotNull { byAddress[it] }
    }
    val distinctRecentDevices = remember(recentDevices) { recentDevices.distinctBy { it.address } }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            item(key = "header", contentType = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Connect to Flipper",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.headingSemantics()
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close device picker")
                    }
                }
            }

            if (distinctRecentDevices.isNotEmpty()) {
                item(key = "recent_header", contentType = "picker_label") { PickerLabel("Recent devices") }
                items(distinctRecentDevices, key = { "recent_${it.address}" }, contentType = { "recent_device" }) { device ->
                    RecentDeviceItem(
                        device = device,
                        now = now,
                        onSelect = { onSelectRecent(device) },
                        onRemove = { onRemoveRecent(device.address) }
                    )
                }
                item(key = "recent_divider", contentType = "divider") {
                    Divider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = FlockTheme.spacing.sm)
                    )
                }
            }

            item(key = "nearby_header", contentType = "nearby_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PickerLabel("Nearby devices")
                    if (isScanning) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(FlockTheme.sizes.iconXs)
                                    .clearAndSetSemantics { }
                            )
                            Spacer(Modifier.width(FlockTheme.spacing.sm))
                            TextButton(onClick = onStopScan) {
                                Text("Stop", modifier = Modifier.clearAndSetSemantics { contentDescription = "Stop scanning" })
                            }
                        }
                    } else {
                        TextButton(onClick = onStartScan) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                            Spacer(Modifier.width(FlockTheme.spacing.xs))
                            Text(
                                "Scan",
                                modifier = Modifier.clearAndSetSemantics {
                                    contentDescription = "Scan for nearby devices"
                                }
                            )
                        }
                    }
                }
            }

            if (orderedDevices.isEmpty()) {
                item(key = "nearby_empty", contentType = "nearby_empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = FlockTheme.spacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BluetoothSearching,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconLg),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (isScanning) "Scanning for Flipper devices..." else "No devices found",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!isScanning) {
                            Text(
                                text = "Make sure your Flipper is powered on",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(orderedDevices, key = { "found_${it.address}" }, contentType = { "found_device" }) { device ->
                    DiscoveredDeviceItem(
                        device = device,
                        lastSeenText = if (advanced) "Seen ${sensorRelativeTime(device.lastSeen, now)}" else null,
                        onSelect = { onSelectDiscovered(device) }
                    )
                }
            }

            item(key = "other_options", contentType = "other_options") {
                Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                    Divider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = FlockTheme.spacing.sm)
                    )
                    PickerLabel("Other options")
                    PickerRow(
                        icon = Icons.Filled.Usb,
                        title = "USB connection",
                        subtitle = "Connect Flipper via USB cable",
                        onClick = onConnectUsb
                    )
                    Spacer(Modifier.height(FlockTheme.spacing.xl))
                }
            }
        }
    }
}

@Composable
private fun PickerLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.headingSemantics()
    )
}

@Composable
private fun PickerRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    supporting: List<String> = emptyList(),
    trailing: @Composable () -> Unit = {}
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics { role = Role.Button },
        onClick = onClick,
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconMd),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(FlockTheme.spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                supporting.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            trailing()
        }
    }
}

/** A recently connected device: name, address, connection type, last connected; tap to connect, X to forget. */
@Composable
private fun RecentDeviceItem(
    device: RecentFlipperDevice,
    now: Long,
    onSelect: () -> Unit,
    onRemove: () -> Unit
) {
    val isBluetooth = device.connectionType == "BLUETOOTH"
    PickerRow(
        icon = if (isBluetooth) Icons.Filled.Bluetooth else Icons.Filled.Usb,
        title = device.name,
        subtitle = null,
        onClick = onSelect,
        supporting = listOf(
            device.address,
            "${if (isBluetooth) "Bluetooth" else "USB"} · last connected " +
                sensorRelativeTime(device.lastConnectedTimestamp, now)
        )
    ) {
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Forget ${device.name}",
                modifier = Modifier.size(FlockTheme.sizes.iconSm),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** A nearby Flipper: name, address, signal; advanced mode adds when it was last heard. */
@Composable
private fun DiscoveredDeviceItem(
    device: DiscoveredFlipperDevice,
    lastSeenText: String?,
    onSelect: () -> Unit
) {
    PickerRow(
        icon = Icons.Filled.Bluetooth,
        title = device.name,
        subtitle = null,
        onClick = onSelect,
        supporting = listOfNotNull(device.address, lastSeenText)
    ) {
        FlipperSignalBars(rssi = device.rssi)
    }
}
