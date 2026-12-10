@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

// Shared Nearby helpers (RSSI colour / wording) and the ultrasonic ("Audio") content of the
// Nearby screen, moved here unchanged from NearbyDevicesScreen.kt. Phase 3 of
// docs/ui-rework-plan.md moves the ultrasonic data to its sensor screen; until then Nearby
// shows it in advanced mode only (extra "Audio" segment). The GNSS and Sat content lives in
// NearbyLegacySensorContent.kt. The device row itself is NearbyDeviceRow.kt.

import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.components.ThreatBadge
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.service.UltrasonicDetector
import com.flockyou.service.UltrasonicDetector.*
import java.util.*

/** Icon tint for a seen device, by RSSI band (fy-signal-* tokens). */
@Composable
@ReadOnlyComposable
internal fun rssiToColor(rssi: Int): Color {
    val colors = FlockTheme.colors
    return when {
        rssi >= -50 -> colors.signalExcellent
        rssi >= -60 -> colors.signalGood
        rssi >= -70 -> colors.signalMedium
        rssi >= -80 -> colors.signalWeak
        else -> colors.signalVeryWeak
    }
}

/** Plain-language wording of a seen device's RSSI. */
internal fun rssiToDescription(rssi: Int): String {
    return when {
        rssi >= -50 -> "Excellent, very close"
        rssi >= -60 -> "Good"
        rssi >= -70 -> "Medium"
        rssi >= -80 -> "Weak"
        else -> "Very weak, far away"
    }
}

@Composable
internal fun UltrasonicStatusContent(
    ultrasonicStatus: UltrasonicStatus?,
    ultrasonicBeacons: List<BeaconDetection>,
    ultrasonicAnomalies: List<UltrasonicAnomaly>,
    /** Pre-ordered and keyed off the main thread by [toNearbyRows]. */
    beaconRows: List<KeyedRow<BeaconDetection>>,
    anomalyRows: List<KeyedRow<UltrasonicAnomaly>>,
    isScanning: Boolean
) {
    val isActive = ultrasonicStatus?.isScanning == true

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Main status card
        item {
            val threatColor = when (val level = ultrasonicStatus?.threatLevel) {
                null, com.flockyou.data.model.ThreatLevel.INFO -> FlockTheme.colors.statusActive
                else -> FlockTheme.colors.threat(level).accent
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (isActive) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp),
                                    tint = if (isActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                isActive -> FlockTheme.colors.statusActive
                                                isScanning -> FlockTheme.colors.statusDisabled
                                                else -> FlockTheme.colors.statusInactive
                                            }
                                        )
                                )
                            }

                            Column {
                                Text(
                                    text = if (isActive) "Ultrasonic Detection Active" else "Ultrasonic Detection",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = when {
                                        isActive -> "Monitoring 18-22 kHz frequencies"
                                        isScanning -> "Starting audio monitoring..."
                                        else -> "Audio monitoring inactive"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Threat level indicator
                        if (ultrasonicStatus != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = threatColor.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = ultrasonicStatus.threatLevel.displayName,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = threatColor,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    if (ultrasonicStatus != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Divider()
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            UltrasonicMetricItem(
                                label = "Noise Floor",
                                value = "${String.format("%.1f", ultrasonicStatus.noiseFloorDb)} dB"
                            )
                            UltrasonicMetricItem(
                                label = "Active Beacons",
                                value = "${ultrasonicStatus.activeBeaconCount}"
                            )
                            ultrasonicStatus.peakFrequency?.let { freq ->
                                UltrasonicMetricItem(
                                    label = "Peak Freq",
                                    value = "${freq} Hz"
                                )
                            } ?: UltrasonicMetricItem(
                                label = "Peak Freq",
                                value = "-"
                            )
                            ultrasonicStatus.peakAmplitudeDb?.let { amp ->
                                UltrasonicMetricItem(
                                    label = "Peak Amp",
                                    value = "${String.format("%.1f", amp)} dB"
                                )
                            } ?: UltrasonicMetricItem(
                                label = "Peak Amp",
                                value = "-"
                            )
                        }

                        // Last scan time
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Last scan: ${nearbyTime(ultrasonicStatus.lastScanTime)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Active beacons section
        if (ultrasonicBeacons.isNotEmpty()) {
            item {
                Text(
                    text = "ACTIVE BEACONS (${ultrasonicBeacons.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(
                items = beaconRows,
                key = { it.key },
                contentType = { "ultrasonic_beacon" }
            ) { row ->
                UltrasonicBeaconCard(beacon = row.item)
            }
        }

        // Anomalies section
        if (ultrasonicAnomalies.isNotEmpty()) {
            item {
                Text(
                    text = "DETECTED ANOMALIES (${ultrasonicAnomalies.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(
                items = anomalyRows,
                key = { it.key },
                contentType = { "ultrasonic_anomaly" }
            ) { row ->
                UltrasonicAnomalyCard(anomaly = row.item)
            }
        }

        // Info card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "About Ultrasonic Detection",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Detects inaudible ultrasonic tones (18-22 kHz) used for:\n" +
                            "• Cross-device tracking (SilverPush, Alphonso)\n" +
                            "• TV ad tracking beacons\n" +
                            "• Retail location tracking\n" +
                            "• Audio fingerprinting\n\n" +
                            "Audio is analyzed in real-time and never stored.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Empty state
        if (!isScanning && ultrasonicBeacons.isEmpty() && ultrasonicAnomalies.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No ultrasonic activity",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Start scanning to detect audio beacons",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun UltrasonicMetricItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun UltrasonicBeaconCard(
    beacon: BeaconDetection
) {
    val sourceColor = when {
        beacon.possibleSource.contains("SilverPush") || beacon.possibleSource.contains("Alphonso") ->
            FlockTheme.colors.statusError
        beacon.possibleSource.contains("Retail") -> FlockTheme.colors.statusWarning
        beacon.possibleSource.contains("Cross-Device") -> FlockTheme.colors.threatHigh.accent
        else -> FlockTheme.colors.statusDisabled
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = sourceColor.copy(alpha = 0.1f)
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "📢",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "${beacon.frequency} Hz",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = beacon.possibleSource,
                            style = MaterialTheme.typography.bodySmall,
                            color = sourceColor
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${String.format("%.1f", beacon.peakAmplitudeDb)} dB",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "${beacon.detectionCount}x detected",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "First: ${nearbyTime(beacon.firstDetected)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Last: ${nearbyTime(beacon.lastDetected)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun UltrasonicAnomalyCard(
    anomaly: UltrasonicAnomaly
) {
    // Severity = colour + glyph + word: opaque level container, ThreatBadge for glyph and word.
    // Text on the container uses the level's on-container colour (4.5:1 in both themes).
    val tones = FlockTheme.colors.threat(anomaly.severity)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = tones.container,
            contentColor = tones.onContainer
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = anomaly.type.emoji,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = anomaly.type.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = nearbyTime(anomaly.timestamp),
                            style = MaterialTheme.typography.labelSmall,
                            color = tones.onContainer
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    anomaly.frequency?.let { freq ->
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "${freq}Hz",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    // Confidence is not severity: neutral chip.
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ) {
                        Text(
                            text = anomaly.confidence.displayName.split(" ").first(),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    ThreatBadge(threatLevel = anomaly.severity, compact = true)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = anomaly.description,
                style = MaterialTheme.typography.bodySmall,
                color = tones.onContainer
            )
        }
    }
}

