@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

// GNSS and Sat content of the Nearby screen, moved here unchanged from
// NearbyDevicesScreen.kt (the Audio content is in NearbyDevicesDeviceCards.kt). Phase 3 of
// docs/ui-rework-plan.md moves this data to the sensor screens; until then Nearby shows it in
// advanced mode only (extra segments).

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.*
import com.flockyou.service.CellularMonitor
import java.util.*

@Composable
internal fun GnssStatusContent(
    gnssStatus: GnssEnvironmentStatus?,
    gnssSatellites: List<SatelliteInfo>,
    gnssAnomalies: List<GnssAnomaly>,
    /** Pre-keyed off the main thread by [toNearbyRows]. */
    satelliteRows: List<KeyedRow<SatelliteInfo>>,
    gnssAnomalyRows: List<KeyedRow<GnssAnomaly>>,
    isScanning: Boolean
) {
    val hasFix = gnssStatus?.hasFix == true
    val spoofingRisk = gnssStatus?.spoofingRiskLevel ?: SpoofingRiskLevel.UNKNOWN

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        // Main GNSS status card
        item {
            val riskColor = when (spoofingRisk) {
                SpoofingRiskLevel.NONE -> FlockTheme.colors.statusActive
                SpoofingRiskLevel.LOW -> FlockTheme.colors.signalGood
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
                Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.GpsFixed,
                                    contentDescription = null,
                                    modifier = Modifier.size(FlockTheme.sizes.avatar),
                                    tint = if (hasFix) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(FlockTheme.sizes.statusDot)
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
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = when {
                                        hasFix -> "${gnssStatus?.satellitesUsedInFix ?: 0} satellites in fix"
                                        isScanning -> "Acquiring satellites..."
                                        else -> "GNSS monitoring inactive"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Spoofing risk indicator
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Surface(
                                shape = FlockTheme.shapes.sm,
                                color = riskColor.copy(alpha = FlockTheme.opacity.tint)
                            ) {
                                Text(
                                    text = spoofingRisk.displayName,
                                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = riskColor,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (gnssStatus?.jammingDetected == true) {
                                Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                                Surface(
                                    shape = FlockTheme.shapes.sm,
                                    color = FlockTheme.colors.statusError.copy(alpha = FlockTheme.opacity.tint)
                                ) {
                                    Text(
                                        text = "JAMMING",
                                        modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = FlockTheme.colors.statusError,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    if (gnssStatus != null) {
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                        Divider()
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            GnssMetricItem(label = "Satellites", value = "${gnssStatus.totalSatellites}")
                            GnssMetricItem(label = "In Fix", value = "${gnssStatus.satellitesUsedInFix}")
                            GnssMetricItem(label = "Avg C/N0", value = "${String.format("%.1f", gnssStatus.averageCn0DbHz)} dB")
                            GnssMetricItem(label = "Raw Data", value = if (gnssStatus.hasRawMeasurements) "Yes" else "No")
                        }
                    }
                }
            }
        }

        // Constellation breakdown
        if (gnssStatus != null && gnssStatus.constellationCounts.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
                        Text(
                            text = "Constellations",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                        ) {
                            gnssStatus.constellationCounts.forEach { (constellation, count) ->
                                Surface(
                                    shape = FlockTheme.shapes.sm,
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.xs),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = constellation.code,
                                            style = FlockTheme.typography.dataSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                                        Text(
                                            text = "$count",
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Visible satellites
        if (gnssSatellites.isNotEmpty()) {
            item {
                Text(
                    text = "VISIBLE SATELLITES (${gnssSatellites.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = FlockTheme.spacing.sm)
                )
            }

            items(
                items = satelliteRows,
                key = { it.key },
                contentType = { "gnss_satellite" }
            ) { row ->
                GnssSatelliteListCard(satellite = row.item)
            }
        }

        // GNSS anomalies
        if (gnssAnomalies.isNotEmpty()) {
            item {
                Text(
                    text = "GNSS ANOMALIES (${gnssAnomalies.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = FlockTheme.colors.statusWarning,
                    modifier = Modifier.padding(top = FlockTheme.spacing.sm)
                )
            }

            items(
                items = gnssAnomalyRows,
                key = { it.key },
                contentType = { "gnss_anomaly" }
            ) { row ->
                GnssAnomalyListCard(anomaly = row.item)
            }
        }

        // Empty state
        if (!isScanning && gnssSatellites.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(FlockTheme.spacing.xxl),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.GpsFixed,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconXl),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.disabled)
                        )
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
                        Text(
                            text = "No GNSS data",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Start scanning to monitor GNSS satellites",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.muted)
                        )
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        }
    }
}

@Composable
internal fun SatelliteStatusContent(
    satelliteState: com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState?,
    satelliteStatus: com.flockyou.service.SubsystemStatus,
    satelliteAnomalies: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>,
    /** First 20 anomalies, keyed off the main thread by [toNearbyRows]. */
    satelliteAnomalyRows: List<KeyedRow<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>>,
    isScanning: Boolean,
    onClearSatelliteHistory: () -> Unit
) {
    val expandedAnomalies = remember { mutableStateMapOf<String, Boolean>() }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        // Status card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when {
                        satelliteState?.isConnected == true -> MaterialTheme.colorScheme.primaryContainer
                        satelliteStatus is com.flockyou.service.SubsystemStatus.Active -> MaterialTheme.colorScheme.surfaceVariant
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = FlockTheme.opacity.muted)
                    }
                )
            ) {
                Column(
                    modifier = Modifier.padding(FlockTheme.spacing.lg)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.SatelliteAlt,
                                contentDescription = null,
                                tint = when {
                                    satelliteState?.isConnected == true -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
                            Column {
                                Text(
                                    text = "Satellite Monitor",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (satelliteState?.isConnected == true) {
                                        Icon(
                                            imageVector = Icons.Default.SatelliteAlt,
                                            contentDescription = null,
                                            modifier = Modifier.size(FlockTheme.sizes.iconXs),
                                            tint = FlockTheme.colors.statusActive
                                        )
                                        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                                    }
                                    Text(
                                        text = when {
                                            satelliteState?.isConnected == true -> "Connected to ${satelliteState.connectionType.name.replace("_", " ")}"
                                            isScanning -> "Monitoring for satellite connections"
                                            else -> "Not monitoring"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        
                        // Connection indicator
                        Box(
                            modifier = Modifier
                                .size(FlockTheme.sizes.statusDot)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        satelliteState?.isConnected == true -> FlockTheme.colors.statusActive
                                        isScanning -> FlockTheme.colors.statusDisabled
                                        else -> FlockTheme.colors.statusInactive
                                    }
                                )
                        )
                    }
                    
                    // Connection details when connected
                    if (satelliteState?.isConnected == true) {
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                        Divider()
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                        
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            SatelliteInfoItem(
                                label = "Provider",
                                value = satelliteState.provider.name
                            )
                            SatelliteInfoItem(
                                label = "Network",
                                value = satelliteState.networkName ?: "Unknown"
                            )
                            SatelliteInfoItem(
                                label = "Signal",
                                value = satelliteState.signalStrength?.toString() ?: "N/A"
                            )
                        }
                        
                        if (satelliteState.frequency != null) {
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                SatelliteInfoItem(
                                    label = "Frequency",
                                    value = "${satelliteState.frequency} MHz"
                                )
                                NtnBandInfoItem(isNtnBand = satelliteState.isNTNBand)
                                SatelliteInfoItem(
                                    label = "Radio Tech",
                                    value = when (satelliteState.radioTechnology) {
                                        1 -> "NB-IoT NTN"
                                        2 -> "NR-NTN"
                                        3 -> "eMTC NTN"
                                        4 -> "Proprietary"
                                        else -> "Unknown"
                                    }
                                )
                            }
                        }
                        
                        // Capabilities
                        val caps = satelliteState.capabilities
                        if (caps.supportsSMS || caps.supportsVoice || caps.supportsData || caps.supportsEmergency) {
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                            ) {
                                if (caps.supportsSMS) CapabilityChip("SMS")
                                if (caps.supportsVoice) CapabilityChip("Voice")
                                if (caps.supportsData) CapabilityChip("Data")
                                if (caps.supportsEmergency) CapabilityChip("SOS")
                                if (caps.supportsLocationSharing) CapabilityChip("Location")
                            }
                        }
                    }
                }
            }
        }
        
        // Anomalies section
        if (satelliteAnomalies.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = FlockTheme.colors.statusWarning,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                        Text(
                            text = "Satellite Anomalies (${satelliteAnomalies.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = FlockTheme.colors.statusWarning
                        )
                    }
                    TextButton(onClick = onClearSatelliteHistory) {
                        Text("Clear")
                    }
                }
            }
            
            items(
                items = satelliteAnomalyRows,
                key = { it.key },
                contentType = { "satellite_anomaly" }
            ) { row ->
                SatelliteAnomalyListCard(
                    anomaly = row.item,
                    expanded = expandedAnomalies[row.key] == true,
                    onToggleExpanded = {
                        expandedAnomalies[row.key] = expandedAnomalies[row.key] != true
                    }
                )
            }
        }
        
        // Info card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = FlockTheme.opacity.tintStrong)
                )
            ) {
                Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.SatelliteAlt,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                        Text(
                            text = "About Satellite Monitoring",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    Text(
                        text = "Monitors for satellite connectivity anomalies:\n" +
                            "• T-Mobile Starlink Direct to Cell (3GPP NTN)\n" +
                            "• Skylo NTN (Pixel 9/10 Satellite SOS)\n" +
                            "• Unexpected satellite connections in covered areas\n" +
                            "• Forced handoffs from terrestrial to satellite\n" +
                            "• Suspicious NTN parameters suggesting spoofing",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        
        // Empty state when no activity
        if (!isScanning && satelliteState?.isConnected != true && satelliteAnomalies.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(FlockTheme.spacing.xxl),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.SatelliteAlt,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconXl),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.disabled)
                        )
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
                        Text(
                            text = "No satellite activity",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Start scanning to monitor for satellite connections",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.muted)
                        )
                    }
                }
            }
        }
        
        item {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        }
    }
}

@Composable
private fun CapabilityChip(label: String) {
    Surface(
        shape = FlockTheme.shapes.xs,
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

/** NTN band validity with a status glyph next to plain text (no emoji in copy). */
@Composable
private fun NtnBandInfoItem(isNtnBand: Boolean) {
    val tint = if (isNtnBand) FlockTheme.colors.statusActive else FlockTheme.colors.statusWarning
    Column {
        Text(
            text = "NTN Band",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (isNtnBand) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconXs),
                tint = tint
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
            Text(
                text = if (isNtnBand) "Valid" else "Unknown",
                style = FlockTheme.typography.dataMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
