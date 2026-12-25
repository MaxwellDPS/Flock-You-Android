package com.flockyou.ui.screens

import androidx.compose.animation.*
import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Enhanced disconnected card with better empty state UX, helpful tips, and action buttons.
 */
@Composable
fun FlipperDisconnectedCardEnhanced(
    hasEverConnected: Boolean,
    onConnect: () -> Unit,
    onShowSetupWizard: () -> Unit,
    onLearnMore: () -> Unit,
    onTroubleshooting: () -> Unit
) {
    var showTip by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Main disconnected state card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Larger illustration with device icon
                Surface(
                    modifier = Modifier.size(100.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SmartToy,
                            contentDescription = "Flipper Zero",
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = if (hasEverConnected) "Flipper Zero Disconnected" else "Connect Your Flipper Zero",
                    modifier = Modifier.headingSemantics(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(12.dp))

                // More helpful description based on user's experience
                Text(
                    text = if (hasEverConnected) {
                        "Your Flipper Zero is not connected. Reconnect to resume extended RF scanning and surveillance detection."
                    } else {
                        "Unlock powerful surveillance detection capabilities by connecting your Flipper Zero. Scan WiFi networks, detect RF transmitters, find Bluetooth trackers, and more."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                // Feature highlights (only for first-time users)
                if (!hasEverConnected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        FlipperFeatureHighlight(
                            icon = Icons.Default.Wifi,
                            label = "WiFi"
                        )
                        FlipperFeatureHighlight(
                            icon = Icons.Default.SettingsInputAntenna,
                            label = "Sub-GHz"
                        )
                        FlipperFeatureHighlight(
                            icon = Icons.Default.Bluetooth,
                            label = "BLE"
                        )
                        FlipperFeatureHighlight(
                            icon = Icons.Default.Nfc,
                            label = "NFC"
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))
                }

                // Primary action button
                Button(
                    onClick = onConnect,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (hasEverConnected) "Reconnect" else "Connect Flipper Zero",
                        fontWeight = FontWeight.Bold
                    )
                }

                // Secondary actions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!hasEverConnected) {
                        OutlinedButton(
                            onClick = onShowSetupWizard,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.School,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Setup Guide")
                        }
                    }
                    OutlinedButton(
                        onClick = onTroubleshooting,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Help,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Troubleshoot")
                    }
                }
            }
        }

        // Quick tip card (dismissable)
        AnimatedVisibility(
            visible = showTip,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Lightbulb,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "Tip: Make sure Flock Bridge is running",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Launch the Flock Bridge app on your Flipper Zero before connecting. For USB connections, it will auto-launch if installed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                    IconButton(
                        onClick = { showTip = false },
                        modifier = Modifier.size(com.flockyou.ui.theme.FlockTheme.sizes.touchTarget)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss tip",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }
        }

        // Learn more link
        TextButton(
            onClick = onLearnMore,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text("Learn more about Flipper Zero integration")
            Spacer(modifier = Modifier.width(4.dp))
            // Opens the in-app setup guide (no external link)
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun FlipperFeatureHighlight(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        ) {
            Box(
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Offline troubleshooting checklist for a Flipper that will not connect.
 */
@Composable
fun FlipperTroubleshootingDialog(onDismiss: () -> Unit) {
    val steps = listOf(
        "Flock Bridge must be installed on the Flipper (Apps > Tools) and running before you connect.",
        "USB: use a data-capable cable, and accept the USB permission prompt on the phone.",
        "Bluetooth: turn Bluetooth on for both devices and grant the Nearby devices permission to Flock You.",
        "Bluetooth: close the official Flipper mobile app; only one app can hold the Flipper's Bluetooth link.",
        "If the Flipper was paired before, try forgetting it in Android Bluetooth settings and reconnecting.",
        "Still stuck: restart Flock Bridge on the Flipper, then tap Connect again."
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Help, contentDescription = null) },
        title = { Text("Connection troubleshooting") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                steps.forEachIndexed { index, step ->
                    Text(
                        text = "${index + 1}. $step",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
