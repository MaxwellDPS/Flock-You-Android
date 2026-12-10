package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Divider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flockyou.data.FlipperUiSettings
import com.flockyou.data.FlipperViewMode
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionPreference
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperOnboardingSettings
import com.flockyou.scanner.flipper.FlipperSettings
import com.flockyou.ui.components.rememberPulse
import com.flockyou.ui.components.rememberReducedMotion
import kotlinx.coroutines.delay

@Composable
private fun FlipperConnectionCard(
    connectionState: FlipperConnectionState,
    connectionType: FlipperClient.ConnectionType,
    lastError: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when (connectionState) {
                FlipperConnectionState.READY -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                FlipperConnectionState.ERROR -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                FlipperConnectionState.CONNECTING,
                FlipperConnectionState.CONNECTED,
                FlipperConnectionState.DISCOVERING_SERVICES -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (connectionState) {
                        FlipperConnectionState.READY -> Icons.Default.CheckCircle
                        FlipperConnectionState.ERROR -> Icons.Default.Error
                        FlipperConnectionState.CONNECTING,
                        FlipperConnectionState.CONNECTED,
                        FlipperConnectionState.DISCOVERING_SERVICES -> Icons.Default.Sync
                        else -> Icons.Default.UsbOff
                    },
                    contentDescription = null,
                    tint = when (connectionState) {
                        FlipperConnectionState.READY -> MaterialTheme.colorScheme.primary
                        FlipperConnectionState.ERROR -> MaterialTheme.colorScheme.error
                        FlipperConnectionState.CONNECTING,
                        FlipperConnectionState.CONNECTED,
                        FlipperConnectionState.DISCOVERING_SERVICES -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(32.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Flipper Zero",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when (connectionState) {
                            FlipperConnectionState.READY -> "Connected via ${connectionType.name}"
                            FlipperConnectionState.CONNECTING -> "Connecting..."
                            FlipperConnectionState.CONNECTED -> "Handshaking..."
                            FlipperConnectionState.DISCOVERING_SERVICES -> "Discovering services..."
                            FlipperConnectionState.LAUNCHING_FAP -> "Launching Flock Bridge app..."
                            FlipperConnectionState.ERROR -> lastError ?: "Connection error"
                            FlipperConnectionState.DISCONNECTED -> "Not connected"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // Connection type badge when connected
                if (connectionState == FlipperConnectionState.READY) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (connectionType == FlipperClient.ConnectionType.USB)
                                    Icons.Default.Usb else Icons.Default.Bluetooth,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = connectionType.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Connection control buttons
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (connectionState) {
                    FlipperConnectionState.READY -> {
                        OutlinedButton(
                            onClick = onDisconnect,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.LinkOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Disconnect")
                        }
                    }
                    FlipperConnectionState.DISCONNECTED,
                    FlipperConnectionState.ERROR -> {
                        Button(onClick = onConnect) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Connect")
                        }
                    }
                    else -> {
                        // Connecting states - show a loading indicator
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlipperDisconnectedCard(
    onConnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.UsbOff,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Flipper Zero Not Connected",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Connect your Flipper Zero via USB or Bluetooth to extend scanning capabilities with WiFi Board, Sub-GHz, and more.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onConnect) {
                Icon(
                    imageVector = Icons.Default.Link,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Connect Flipper")
            }
        }
    }
}

@Composable
internal fun FlipperConnectingCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(48.dp),
                color = MaterialTheme.colorScheme.secondary
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Connecting to Flipper Zero...",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Establishing connection and discovering services",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun FlipperErrorCard(
    lastError: String?,
    onRetry: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Connection Error",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = lastError ?: "Failed to connect to Flipper Zero",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onRetry) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Retry Connection")
            }
        }
    }
}

@Composable
internal fun FlipperConnectionPreferencesCard(
    preferredConnection: FlipperConnectionPreference,
    autoConnectUsb: Boolean,
    autoConnectBluetooth: Boolean,
    onPreferredConnectionChange: (FlipperConnectionPreference) -> Unit,
    onAutoConnectUsbChange: (Boolean) -> Unit,
    onAutoConnectBluetoothChange: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Link,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "CONNECTION PREFERENCES",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = when (preferredConnection) {
                        FlipperConnectionPreference.USB_PREFERRED -> "USB"
                        FlipperConnectionPreference.BLUETOOTH_PREFERRED -> "Bluetooth"
                        FlipperConnectionPreference.USB_ONLY -> "USB Only"
                        FlipperConnectionPreference.BLUETOOTH_ONLY -> "BT Only"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    Text(
                        text = "Preferred Connection",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    FlipperConnectionPreference.values().forEach { pref ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPreferredConnectionChange(pref) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = preferredConnection == pref,
                                onClick = { onPreferredConnectionChange(pref) }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when (pref) {
                                    FlipperConnectionPreference.USB_PREFERRED -> "USB Preferred"
                                    FlipperConnectionPreference.BLUETOOTH_PREFERRED -> "Bluetooth Preferred"
                                    FlipperConnectionPreference.USB_ONLY -> "USB Only"
                                    FlipperConnectionPreference.BLUETOOTH_ONLY -> "Bluetooth Only"
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(12.dp))

                    // Auto-connect toggles
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Auto-connect USB",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(
                            checked = autoConnectUsb,
                            onCheckedChange = onAutoConnectUsbChange
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Auto-connect Bluetooth",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(
                            checked = autoConnectBluetooth,
                            onCheckedChange = onAutoConnectBluetoothChange
                        )
                    }
                }
            }
        }
    }
}

// ============================================================================
// Flipper UX Improvements - Device Picker & Enhanced Connection Card
// ============================================================================

/**
 * Enhanced connection card with signal strength indicator and auto-reconnect state.
 */
@Composable
internal fun FlipperConnectionCardEnhanced(
    connectionState: FlipperConnectionState,
    connectionType: FlipperClient.ConnectionType,
    lastError: String?,
    autoReconnectState: com.flockyou.scanner.flipper.AutoReconnectState,
    connectionRssi: Int?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onCancelAutoReconnect: () -> Unit
) {
    // Pulsing animation for reconnecting state: runs only while reconnecting, read only in
    // the icon's graphicsLayer so the card does not recompose per frame.
    val reconnectPulse = rememberPulse(
        active = autoReconnectState.isReconnecting,
        periodMillis = 1600
    )
    val reducedMotion = rememberReducedMotion()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when {
                autoReconnectState.isReconnecting -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f)
                connectionState == FlipperConnectionState.READY -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                connectionState == FlipperConnectionState.ERROR -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                connectionState in listOf(
                    FlipperConnectionState.CONNECTING,
                    FlipperConnectionState.CONNECTED,
                    FlipperConnectionState.DISCOVERING_SERVICES
                ) -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Icon with optional pulse animation for reconnecting
                Box {
                    Icon(
                        imageVector = when {
                            autoReconnectState.isReconnecting -> Icons.Default.Sync
                            connectionState == FlipperConnectionState.READY -> Icons.Default.CheckCircle
                            connectionState == FlipperConnectionState.ERROR -> Icons.Default.Error
                            connectionState in listOf(
                                FlipperConnectionState.CONNECTING,
                                FlipperConnectionState.CONNECTED,
                                FlipperConnectionState.DISCOVERING_SERVICES
                            ) -> Icons.Default.Sync
                            else -> Icons.Default.UsbOff
                        },
                        contentDescription = null,
                        tint = when {
                            autoReconnectState.isReconnecting -> MaterialTheme.colorScheme.tertiary
                            connectionState == FlipperConnectionState.READY -> MaterialTheme.colorScheme.primary
                            connectionState == FlipperConnectionState.ERROR -> MaterialTheme.colorScheme.error
                            connectionState in listOf(
                                FlipperConnectionState.CONNECTING,
                                FlipperConnectionState.CONNECTED,
                                FlipperConnectionState.DISCOVERING_SERVICES
                            ) -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier
                            .size(32.dp)
                            .graphicsLayer {
                                if (autoReconnectState.isReconnecting && !reducedMotion) {
                                    alpha = 0.3f + 0.7f * reconnectPulse.value
                                }
                            }
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Flipper Zero",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            autoReconnectState.isReconnecting ->
                                "Reconnecting... (${autoReconnectState.attemptNumber}/${autoReconnectState.maxAttempts})"
                            connectionState == FlipperConnectionState.READY ->
                                "Connected via ${connectionType.name}"
                            connectionState == FlipperConnectionState.CONNECTING -> "Connecting..."
                            connectionState == FlipperConnectionState.CONNECTED -> "Handshaking..."
                            connectionState == FlipperConnectionState.DISCOVERING_SERVICES -> "Discovering services..."
                            connectionState == FlipperConnectionState.LAUNCHING_FAP -> "Launching Flock Bridge app..."
                            connectionState == FlipperConnectionState.ERROR -> lastError ?: "Connection error"
                            connectionState == FlipperConnectionState.DISCONNECTED -> "Not connected"
                            else -> "Unknown state"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Signal strength indicator (only for Bluetooth when connected)
                if (connectionState == FlipperConnectionState.READY && connectionType == FlipperClient.ConnectionType.BLUETOOTH) {
                    SignalStrengthIndicator(rssi = connectionRssi)
                    Spacer(modifier = Modifier.width(8.dp))
                }

                // Connection type badge when connected
                if (connectionState == FlipperConnectionState.READY) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (connectionType == FlipperClient.ConnectionType.USB)
                                    Icons.Default.Usb else Icons.Default.Bluetooth,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = connectionType.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Connection control buttons
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    autoReconnectState.isReconnecting -> {
                        // Show cancel button during auto-reconnect
                        OutlinedButton(
                            onClick = onCancelAutoReconnect,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel")
                        }
                    }
                    connectionState == FlipperConnectionState.READY -> {
                        OutlinedButton(
                            onClick = onDisconnect,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.LinkOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Disconnect")
                        }
                    }
                    connectionState == FlipperConnectionState.DISCONNECTED ||
                    connectionState == FlipperConnectionState.ERROR -> {
                        Button(onClick = onConnect) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan for Devices")
                        }
                    }
                    else -> {
                        // Connecting states - show a loading indicator
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }
        }
    }
}

/**
 * Signal strength indicator based on RSSI.
 */
@Composable
private fun SignalStrengthIndicator(rssi: Int?) {
    val signalLevel = when {
        rssi == null -> 0
        rssi >= -50 -> 4  // Excellent
        rssi >= -60 -> 3  // Good
        rssi >= -70 -> 2  // Fair
        rssi >= -80 -> 1  // Weak
        else -> 0         // Very weak
    }

    val barColor = when (signalLevel) {
        4 -> Color(0xFF4CAF50)  // Green
        3 -> Color(0xFF8BC34A)  // Light Green
        2 -> Color(0xFFFFC107)  // Amber
        1 -> Color(0xFFFF9800)  // Orange
        else -> Color(0xFFF44336)  // Red
    }

    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height((8 + i * 4).dp)
                    .background(
                        if (i <= signalLevel) barColor else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                        RoundedCornerShape(2.dp)
                    )
            )
        }
    }

    // Show RSSI value in tooltip or small text
    rssi?.let {
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "${it}dBm",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Bottom sheet dialog for scanning and selecting Flipper devices.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FlipperDevicePickerBottomSheet(
    discoveredDevices: List<com.flockyou.scanner.flipper.DiscoveredFlipperDevice>,
    recentDevices: List<com.flockyou.scanner.flipper.RecentFlipperDevice>,
    isScanning: Boolean,
    onDismiss: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onSelectDiscovered: (com.flockyou.scanner.flipper.DiscoveredFlipperDevice) -> Unit,
    onSelectRecent: (com.flockyou.scanner.flipper.RecentFlipperDevice) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onConnectUsb: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Keep rows in first-seen order (the scanner re-sorts by RSSI on every
    // advertisement, which moved rows under the user's finger).
    // Plain (non-snapshot) holder: only read/written inside the remember below.
    val firstSeenOrder = remember { mutableListOf<String>() }
    val orderedDevices = remember(discoveredDevices) {
        val merged = com.flockyou.ui.components.mergeFirstSeenOrder(
            firstSeenOrder.toList(),
            discoveredDevices.map { it.address }
        )
        firstSeenOrder.clear()
        firstSeenOrder.addAll(merged)
        val byAddress = discoveredDevices.associateBy { it.address }
        merged.mapNotNull { byAddress[it] }
    }
    val distinctRecentDevices = remember(recentDevices) { recentDevices.distinctBy { it.address } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        // Lazy + scrollable so every row is reachable however many devices are found.
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp)
        ) {
          item(key = "header", contentType = "header") { Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Connect to Flipper",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close"
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
          } }

            // Recent Devices Section
            if (distinctRecentDevices.isNotEmpty()) {
              item(key = "recent_header", contentType = "recent_header") { Column(Modifier.fillMaxWidth()) {
                Text(
                    text = "RECENT DEVICES",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
              } }

                items(distinctRecentDevices, key = { "recent_${it.address}" }, contentType = { "recent_device" }) { device ->
                    RecentDeviceItem(
                        device = device,
                        onSelect = { onSelectRecent(device) },
                        onRemove = { onRemoveRecent(device.address) }
                    )
                }

              item(key = "recent_divider", contentType = "recent_divider") { Column(Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(16.dp))
                Divider()
                Spacer(modifier = Modifier.height(16.dp))
              } }
            }

            // Bluetooth Scan Section
          item(key = "nearby_header", contentType = "nearby_header") { Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "NEARBY DEVICES",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isScanning) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(onClick = onStopScan) {
                            Text("Stop")
                        }
                    }
                } else {
                    TextButton(onClick = onStartScan) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Scan")
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
          } }

            // Discovered devices list
            if (orderedDevices.isEmpty()) {
              item(key = "nearby_empty", contentType = "nearby_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.BluetoothSearching,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (isScanning) "Scanning for Flipper devices..." else "No devices found",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!isScanning) {
                            Text(
                                text = "Make sure your Flipper is powered on",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
              }
            } else {
                items(orderedDevices, key = { "found_${it.address}" }, contentType = { "found_device" }) { device ->
                    DiscoveredDeviceItem(
                        device = device,
                        onSelect = { onSelectDiscovered(device) }
                    )
                }
            }

          item(key = "other_options", contentType = "other_options") { Column(Modifier.fillMaxWidth()) {
            Spacer(modifier = Modifier.height(16.dp))

            // USB connection option
            Divider()
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "OTHER OPTIONS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                onClick = onConnectUsb,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Usb,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "USB Connection",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Connect Flipper via USB cable",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
          } }
        }
    }
}

/**
 * List item for a recently connected device.
 */
@Composable
private fun RecentDeviceItem(
    device: com.flockyou.scanner.flipper.RecentFlipperDevice,
    onSelect: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = onSelect,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (device.connectionType == "BLUETOOTH")
                    Icons.Default.Bluetooth else Icons.Default.Usb,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = device.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace
                )
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Remove",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    Spacer(modifier = Modifier.height(8.dp))
}

/**
 * List item for a discovered Bluetooth device.
 */
@Composable
private fun DiscoveredDeviceItem(
    device: com.flockyou.scanner.flipper.DiscoveredFlipperDevice,
    onSelect: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = onSelect,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Bluetooth,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = device.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace
                )
            }
            // Signal strength
            SignalStrengthIndicator(rssi = device.rssi)
        }
    }
    Spacer(modifier = Modifier.height(8.dp))
}
