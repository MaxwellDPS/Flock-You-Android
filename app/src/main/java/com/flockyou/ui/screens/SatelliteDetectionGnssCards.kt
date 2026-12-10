@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.*
import com.flockyou.monitoring.SatelliteDetectionHeuristics
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

@Composable
internal fun GnssMainStatusCard(
    gnssStatus: GnssEnvironmentStatus?,
    isScanning: Boolean
) {
    val hasFix = gnssStatus?.hasFix == true
    val spoofingRisk = gnssStatus?.spoofingRiskLevel ?: SpoofingRiskLevel.UNKNOWN

    val riskColor = when (spoofingRisk) {
        SpoofingRiskLevel.NONE -> FlockTheme.colors.statusActive
        SpoofingRiskLevel.LOW -> Color(0xFF8BC34A)
        SpoofingRiskLevel.MEDIUM -> FlockTheme.colors.statusWarning
        SpoofingRiskLevel.HIGH -> FlockTheme.colors.statusError
        SpoofingRiskLevel.CRITICAL -> FlockTheme.colors.statusError
        SpoofingRiskLevel.UNKNOWN -> FlockTheme.colors.statusInactive
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (hasFix) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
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
                            imageVector = Icons.Default.GpsFixed,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = if (hasFix) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        hasFix -> FlockTheme.colors.statusActive
                                        isScanning -> FlockTheme.colors.statusDisabled
                                        else -> FlockTheme.colors.statusInactive
                                    }
                                )
                        )
                    }

                    Column {
                        Text(
                            text = if (hasFix) "GNSS Fix Active" else "No GNSS Fix",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                hasFix -> "${gnssStatus?.satellitesUsedInFix ?: 0} satellites in fix"
                                isScanning -> "Acquiring satellites..."
                                else -> "GNSS monitoring inactive"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Spoofing risk indicator
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = riskColor.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = spoofingRisk.displayName,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = riskColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (gnssStatus?.jammingDetected == true) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = FlockTheme.colors.statusError.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "JAMMING",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = FlockTheme.colors.statusError,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (gnssStatus != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Divider()
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    GnssMetric(
                        label = "Satellites",
                        value = "${gnssStatus.totalSatellites}"
                    )
                    GnssMetric(
                        label = "In Fix",
                        value = "${gnssStatus.satellitesUsedInFix}"
                    )
                    GnssMetric(
                        label = "Avg C/N0",
                        value = "${String.format("%.1f", gnssStatus.averageCn0DbHz)} dB"
                    )
                    GnssMetric(
                        label = "Raw Data",
                        value = if (gnssStatus.hasRawMeasurements) "Yes" else "No"
                    )
                }
            }
        }
    }
}

@Composable
private fun GnssMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GnssConstellationCard(gnssStatus: GnssEnvironmentStatus) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Satellite,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Constellations",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                gnssStatus.constellationCounts.forEach { (constellation, count) ->
                    AssistChip(
                        onClick = { },
                        label = { Text("${constellation.displayName}: $count") },
                        leadingIcon = {
                            Text(
                                text = constellation.code,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    )
                }
            }

            // DOP values if available
            if (gnssStatus.hdop != null || gnssStatus.vdop != null || gnssStatus.pdop != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    gnssStatus.hdop?.let {
                        GnssMetric(label = "HDOP", value = String.format("%.1f", it))
                    }
                    gnssStatus.vdop?.let {
                        GnssMetric(label = "VDOP", value = String.format("%.1f", it))
                    }
                    gnssStatus.pdop?.let {
                        GnssMetric(label = "PDOP", value = String.format("%.1f", it))
                    }
                    gnssStatus.fixAccuracyMeters?.let {
                        GnssMetric(label = "Accuracy", value = "${String.format("%.1f", it)}m")
                    }
                }
            }
        }
    }
}

@Composable
internal fun GnssSatelliteCard(satellite: SatelliteInfo) {
    val signalColor = when {
        satellite.cn0DbHz >= 40 -> FlockTheme.colors.statusActive
        satellite.cn0DbHz >= 25 -> FlockTheme.colors.statusDisabled
        else -> FlockTheme.colors.statusError
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (satellite.usedInFix) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Constellation indicator
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = satellite.constellation.code,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${satellite.constellation.displayName} ${satellite.svid}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (satellite.usedInFix) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = FlockTheme.colors.statusActive.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "IN FIX",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = FlockTheme.colors.statusActive
                            )
                        }
                    }
                }

                Text(
                    text = "El: ${String.format("%.0f", satellite.elevationDegrees)}° Az: ${String.format("%.0f", satellite.azimuthDegrees)}°",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (satellite.hasEphemeris) {
                        Text(
                            text = "EPH",
                            style = MaterialTheme.typography.labelSmall,
                            color = FlockTheme.colors.statusActive
                        )
                    }
                    if (satellite.hasAlmanac) {
                        Text(
                            text = "ALM",
                            style = MaterialTheme.typography.labelSmall,
                            color = FlockTheme.colors.threatInfo.accent
                        )
                    }
                    satellite.carrierFrequencyHz?.let {
                        Text(
                            text = "${String.format("%.0f", it / 1_000_000)} MHz",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Signal strength
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${String.format("%.1f", satellite.cn0DbHz)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = signalColor
                )
                Text(
                    text = "dB-Hz",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GnssAnomalyCard(
    anomaly: GnssAnomaly,
    dateFormat: SimpleDateFormat
) {
    val severityColor = com.flockyou.ui.theme.FlockTheme.colors.threat(anomaly.severity).accent

    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = severityColor.copy(alpha = 0.1f)
        ),
        onClick = { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = anomaly.type.emoji,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Column {
                        Text(
                            text = anomaly.type.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = dateFormat.format(Date(anomaly.timestamp)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = severityColor.copy(alpha = 0.2f)
                ) {
                    Text(
                        text = anomaly.confidence.displayName,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = severityColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = anomaly.description,
                style = MaterialTheme.typography.bodyMedium
            )

            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Technical Details:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = anomaly.technicalDetails,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace
                    )

                    if (anomaly.contributingFactors.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Contributing Factors:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        anomaly.contributingFactors.forEach { factor ->
                            Text(
                                text = "• $factor",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (anomaly.affectedConstellations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Affected: ${anomaly.affectedConstellations.joinToString { it.displayName }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun GnssMeasurementsCard(measurements: GnssMeasurementData) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DataUsage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Raw GNSS Measurements",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                GnssMetric(label = "Measurements", value = "${measurements.measurementCount}")
                GnssMetric(
                    label = "Pseudorange",
                    value = if (measurements.hasPseudorange) "✓" else "✗"
                )
                GnssMetric(
                    label = "Carrier Phase",
                    value = if (measurements.hasCarrierPhase) "✓" else "✗"
                )
                GnssMetric(
                    label = "Doppler",
                    value = if (measurements.hasDoppler) "✓" else "✗"
                )
            }

            if (measurements.clockBiasNs != null || measurements.clockDriftNsPerSec != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                measurements.clockBiasNs?.let {
                    Text(
                        text = "Clock Bias: ${String.format("%.2f", it / 1_000_000)} ms",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
                measurements.clockDriftNsPerSec?.let {
                    Text(
                        text = "Clock Drift: ${String.format("%.2f", it)} ns/s",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
                measurements.clockDiscontinuityCount?.let {
                    Text(
                        text = "Discontinuities: $it",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            // Multipath indicator
            val multipathCount = measurements.multipathIndicators.count { it == 1 }
            if (multipathCount > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = FlockTheme.colors.statusWarning.copy(alpha = 0.1f)
                ) {
                    Text(
                        text = "⚠️ Multipath detected on $multipathCount satellites",
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = FlockTheme.colors.statusWarning
                    )
                }
            }
        }
    }
}

@Composable
internal fun GnssEventCard(
    event: GnssEvent,
    dateFormat: SimpleDateFormat
) {
    val eventColor = if (event.isAnomaly) {
        FlockTheme.colors.threat(event.threatLevel).accent
    } else {
        MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(8.dp)
                .clip(CircleShape)
                .background(eventColor)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = event.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (event.isAnomaly) FontWeight.Bold else FontWeight.Normal,
                color = if (event.isAnomaly) eventColor else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = event.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = dateFormat.format(Date(event.timestamp)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
