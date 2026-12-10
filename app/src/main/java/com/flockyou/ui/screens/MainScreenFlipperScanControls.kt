package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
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
import kotlinx.coroutines.delay

/**
 * Format a timestamp as relative time (e.g., "12s ago", "2m ago")
 */
@Composable
private fun formatRelativeTime(timestampMs: Long?): String {
    if (timestampMs == null) return "Never"

    // Use remember with a key that updates every second
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    val diff = now - timestampMs
    return when {
        diff < 1000 -> "Just now"
        diff < 60_000 -> "${diff / 1000}s ago"
        diff < 3600_000 -> "${diff / 60_000}m ago"
        diff < 86400_000 -> "${diff / 3600_000}h ago"
        else -> "${diff / 86400_000}d ago"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FlipperScanSchedulerCard(
    scanSchedulerStatus: com.flockyou.scanner.flipper.ScanSchedulerStatus,
    onTogglePause: () -> Unit = {},
    onTriggerManualScan: (com.flockyou.scanner.flipper.FlipperScanType) -> Unit = {}
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (scanSchedulerStatus.isPaused)
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f)
            else
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            // Header with pause/resume button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (scanSchedulerStatus.isPaused)
                            MaterialTheme.colorScheme.error
                        else
                            MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = if (scanSchedulerStatus.isPaused) "SCANNING PAUSED" else "SCAN SCHEDULER",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (scanSchedulerStatus.isPaused)
                                MaterialTheme.colorScheme.error
                            else
                                MaterialTheme.colorScheme.secondary
                        )
                        if (scanSchedulerStatus.isPaused) {
                            Text(
                                text = "Connection active, scans stopped",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Pause/Resume button
                IconButton(
                    onClick = onTogglePause,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (scanSchedulerStatus.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (scanSchedulerStatus.isPaused) "Resume scanning" else "Pause scanning",
                        tint = if (scanSchedulerStatus.isPaused)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))

            // Active scan loops with scan now buttons and timestamps
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // WiFi scan
                ScanLoopChipWithControls(
                    label = "WiFi",
                    isActive = scanSchedulerStatus.wifiScanActive && !scanSchedulerStatus.isPaused,
                    isScanning = scanSchedulerStatus.isWifiScanning,
                    intervalSeconds = scanSchedulerStatus.wifiScanIntervalSeconds,
                    lastScanTime = scanSchedulerStatus.lastWifiScanTime,
                    cooldownUntil = scanSchedulerStatus.wifiScanCooldownUntil,
                    isPaused = scanSchedulerStatus.isPaused,
                    onScanNow = { onTriggerManualScan(com.flockyou.scanner.flipper.FlipperScanType.WIFI) }
                )
                // Sub-GHz scan
                ScanLoopChipWithControls(
                    label = "Sub-GHz",
                    isActive = scanSchedulerStatus.subGhzScanActive && !scanSchedulerStatus.isPaused,
                    isScanning = scanSchedulerStatus.isSubGhzScanning,
                    intervalSeconds = scanSchedulerStatus.subGhzScanIntervalSeconds,
                    lastScanTime = scanSchedulerStatus.lastSubGhzScanTime,
                    cooldownUntil = scanSchedulerStatus.subGhzScanCooldownUntil,
                    isPaused = scanSchedulerStatus.isPaused,
                    onScanNow = { onTriggerManualScan(com.flockyou.scanner.flipper.FlipperScanType.SUB_GHZ) }
                )
                // BLE scan
                ScanLoopChipWithControls(
                    label = "BLE",
                    isActive = scanSchedulerStatus.bleScanActive && !scanSchedulerStatus.isPaused,
                    isScanning = scanSchedulerStatus.isBleScanning,
                    intervalSeconds = scanSchedulerStatus.bleScanIntervalSeconds,
                    lastScanTime = scanSchedulerStatus.lastBleScanTime,
                    cooldownUntil = scanSchedulerStatus.bleScanCooldownUntil,
                    isPaused = scanSchedulerStatus.isPaused,
                    onScanNow = { onTriggerManualScan(com.flockyou.scanner.flipper.FlipperScanType.BLE) }
                )
            }

            // Additional info (NFC, IR, WIPS)
            if (scanSchedulerStatus.wipsEnabled || scanSchedulerStatus.nfcScanEnabled || scanSchedulerStatus.irScanEnabled) {
                Spacer(modifier = Modifier.height(8.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (scanSchedulerStatus.nfcScanEnabled) {
                        ScanLoopChipWithControls(
                            label = "NFC",
                            isActive = true,
                            isScanning = scanSchedulerStatus.isNfcScanning,
                            intervalSeconds = null,
                            lastScanTime = scanSchedulerStatus.lastNfcScanTime,
                            cooldownUntil = scanSchedulerStatus.nfcScanCooldownUntil,
                            isPaused = scanSchedulerStatus.isPaused,
                            isOnDemand = true,
                            onScanNow = { onTriggerManualScan(com.flockyou.scanner.flipper.FlipperScanType.NFC) }
                        )
                    }
                    if (scanSchedulerStatus.irScanEnabled) {
                        ScanLoopChipWithControls(
                            label = "IR",
                            isActive = true,
                            isScanning = scanSchedulerStatus.isIrScanning,
                            intervalSeconds = null,
                            lastScanTime = scanSchedulerStatus.lastIrScanTime,
                            cooldownUntil = scanSchedulerStatus.irScanCooldownUntil,
                            isPaused = scanSchedulerStatus.isPaused,
                            isOnDemand = true,
                            onScanNow = { onTriggerManualScan(com.flockyou.scanner.flipper.FlipperScanType.IR) }
                        )
                    }
                    if (scanSchedulerStatus.wipsEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FeatureChip("WIPS", true)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Active monitoring",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Sub-GHz frequency range info
            if (scanSchedulerStatus.subGhzScanActive && !scanSchedulerStatus.isPaused) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Sub-GHz range: ${scanSchedulerStatus.subGhzFrequencyStart / 1_000_000}-${scanSchedulerStatus.subGhzFrequencyEnd / 1_000_000} MHz",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Heartbeat status
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                PulsingDot(
                    isActive = scanSchedulerStatus.heartbeatActive,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Heartbeat: ${scanSchedulerStatus.heartbeatIntervalSeconds}s",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ScanLoopChipWithControls(
    label: String,
    isActive: Boolean,
    isScanning: Boolean,
    intervalSeconds: Int?,
    lastScanTime: Long?,
    cooldownUntil: Long,
    isPaused: Boolean,
    isOnDemand: Boolean = false,
    onScanNow: () -> Unit
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    // A 1 s tick is enough for the "Xs ago" / cooldown labels; a faster tick
    // recomposes every visible chip several times per second for no visible change.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }

    val isOnCooldown = now < cooldownUntil

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = when {
            isPaused -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            isScanning -> MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
            isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Pulsing indicator
            PulsingDot(
                isActive = isActive && !isPaused,
                isScanning = isScanning,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))

            // Label and interval
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        isPaused -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        isActive -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (intervalSeconds != null) {
                        Text(
                            text = "Every ${intervalSeconds}s",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                        Text(
                            text = " | ",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                    } else if (isOnDemand) {
                        Text(
                            text = "On-demand",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                        Text(
                            text = " | ",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                    }
                    Text(
                        text = formatRelativeTime(lastScanTime),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (lastScanTime != null)
                            MaterialTheme.colorScheme.onSurfaceVariant
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                }
            }

            // Scan now button
            IconButton(
                onClick = onScanNow,
                enabled = !isOnCooldown && !isScanning,
                modifier = Modifier.size(32.dp)
            ) {
                if (isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Scan now",
                        modifier = Modifier.size(18.dp),
                        tint = if (isOnCooldown)
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                        else
                            MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun PulsingDot(
    isActive: Boolean,
    isScanning: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")

    // Pulsing animation for actively scanning state
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    // Breathing animation for idle active state
    val breatheAlpha by infiniteTransition.animateFloat(
        initialValue = 0.6f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breatheAlpha"
    )

    Box(
        modifier = Modifier
            .size(10.dp)
            .graphicsLayer {
                if (isScanning) {
                    scaleX = pulseScale
                    scaleY = pulseScale
                    alpha = pulseAlpha
                } else if (isActive) {
                    alpha = breatheAlpha
                }
            }
            .background(
                color = if (isActive) color else color.copy(alpha = 0.3f),
                shape = CircleShape
            )
    )
}

// Keep the original ScanLoopChip for backward compatibility
@Composable
private fun ScanLoopChip(
    label: String,
    isActive: Boolean,
    intervalSeconds: Int
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isActive)
            MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
        else
            MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PulsingDot(
                isActive = isActive,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (isActive)
                    MaterialTheme.colorScheme.primary
                else
                    MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isActive) {
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "${intervalSeconds}s",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FeatureChip(
    label: String,
    isEnabled: Boolean
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isEnabled)
            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.1f)
        else
            MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isEnabled) Icons.Default.Check else Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = if (isEnabled)
                    MaterialTheme.colorScheme.tertiary
                else
                    MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (isEnabled)
                    MaterialTheme.colorScheme.tertiary
                else
                    MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun FlipperScanModulesCard(
    enableWifi: Boolean,
    enableSubGhz: Boolean,
    enableBle: Boolean,
    enableIr: Boolean,
    enableNfc: Boolean,
    onWifiChange: (Boolean) -> Unit,
    onSubGhzChange: (Boolean) -> Unit,
    onBleChange: (Boolean) -> Unit,
    onIrChange: (Boolean) -> Unit,
    onNfcChange: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val enabledCount = listOf(enableWifi, enableSubGhz, enableBle, enableIr, enableNfc).count { it }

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
                    imageVector = Icons.Default.Radar,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "SCAN MODULES",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "$enabledCount/5 enabled",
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
                    ScanModuleToggle("WiFi Scanning", "Scan for WiFi networks", enableWifi, onWifiChange)
                    ScanModuleToggle("Sub-GHz Scanning", "Scan radio frequencies (300-928 MHz)", enableSubGhz, onSubGhzChange)
                    ScanModuleToggle("BLE Scanning", "Scan Bluetooth Low Energy devices", enableBle, onBleChange)
                    ScanModuleToggle("IR Scanning", "Detect infrared signals", enableIr, onIrChange)
                    ScanModuleToggle("NFC Scanning", "Detect NFC devices", enableNfc, onNfcChange)
                }
            }
        }
    }
}

@Composable
private fun ScanModuleToggle(
    title: String,
    description: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onEnabledChange
        )
    }
}

@Composable
internal fun FlipperWipsSettingsCard(
    wipsEnabled: Boolean,
    evilTwinDetection: Boolean,
    deauthDetection: Boolean,
    karmaDetection: Boolean,
    rogueApDetection: Boolean,
    onWipsEnabledChange: (Boolean) -> Unit,
    onEvilTwinChange: (Boolean) -> Unit,
    onDeauthChange: (Boolean) -> Unit,
    onKarmaChange: (Boolean) -> Unit,
    onRogueApChange: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val enabledCount = if (wipsEnabled) {
        listOf(evilTwinDetection, deauthDetection, karmaDetection, rogueApDetection).count { it }
    } else 0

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
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (wipsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "WIPS SETTINGS",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (wipsEnabled) "$enabledCount/4 active" else "Disabled",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (wipsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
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
                        text = "Wireless Intrusion Prevention System",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Master WIPS toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Enable WIPS",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Switch(
                            checked = wipsEnabled,
                            onCheckedChange = onWipsEnabledChange
                        )
                    }

                    if (wipsEnabled) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Divider()
                        Spacer(modifier = Modifier.height(12.dp))

                        WipsToggle("Evil Twin Detection", "Detect AP impersonation attacks", evilTwinDetection, onEvilTwinChange)
                        WipsToggle("Deauth Detection", "Detect deauthentication attacks", deauthDetection, onDeauthChange)
                        WipsToggle("Karma Detection", "Detect Karma/WiFi Pineapple attacks", karmaDetection, onKarmaChange)
                        WipsToggle("Rogue AP Detection", "Detect unauthorized access points", rogueApDetection, onRogueApChange)
                    }
                }
            }
        }
    }
}

@Composable
private fun WipsToggle(
    title: String,
    description: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onEnabledChange
        )
    }
}
