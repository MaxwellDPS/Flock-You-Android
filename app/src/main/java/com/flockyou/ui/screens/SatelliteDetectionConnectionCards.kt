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
internal fun SatelliteMainConnectionCard(
    state: SatelliteConnectionState?,
    status: com.flockyou.service.SubsystemStatus,
    isScanning: Boolean
) {
    val isConnected = state?.isConnected == true

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isConnected) {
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
                    Box(
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Satellite,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = if (isConnected) {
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
                                        isConnected -> FlockTheme.colors.statusActive
                                        isScanning -> FlockTheme.colors.statusDisabled
                                        else -> FlockTheme.colors.statusInactive
                                    }
                                )
                        )
                    }

                    Column {
                        Text(
                            text = if (isConnected) "Satellite Connected" else "Terrestrial Network",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                isConnected -> state?.networkName ?: "Direct-to-Cell"
                                isScanning -> "Monitoring for satellite connections..."
                                else -> "Using cellular/WiFi"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Signal indicator when connected
                if (isConnected && state?.signalStrength != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = when {
                                state.signalStrength >= 3 -> Icons.Default.SignalCellular4Bar
                                state.signalStrength >= 2 -> Icons.Default.SignalCellularAlt
                                else -> Icons.Default.SignalCellularAlt
                            },
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                            tint = when {
                                state.signalStrength >= 3 -> FlockTheme.colors.statusActive
                                state.signalStrength >= 2 -> FlockTheme.colors.statusDisabled
                                else -> FlockTheme.colors.statusError
                            }
                        )
                        Text(
                            text = "Level ${state.signalStrength}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            // Connection details when connected
            if (isConnected && state != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Divider()
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    SatelliteConnectionDetail(
                        label = "Type",
                        value = formatConnectionType(state.connectionType)
                    )
                    SatelliteConnectionDetail(
                        label = "Provider",
                        value = formatProvider(state.provider)
                    )
                    SatelliteConnectionDetail(
                        label = "Technology",
                        value = formatRadioTech(state.radioTechnology)
                    )
                }
            }

            // Status indicator for monitoring
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = when (status) {
                    is com.flockyou.service.SubsystemStatus.Active ->
                        FlockTheme.colors.statusActive.copy(alpha = 0.1f)
                    is com.flockyou.service.SubsystemStatus.PermissionDenied ->
                        FlockTheme.colors.statusError.copy(alpha = 0.1f)
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = when (status) {
                            is com.flockyou.service.SubsystemStatus.Active ->
                                Icons.Default.CheckCircle
                            is com.flockyou.service.SubsystemStatus.PermissionDenied ->
                                Icons.Default.Error
                            else -> Icons.Default.Pause
                        },
                        contentDescription = null,
                        tint = when (status) {
                            is com.flockyou.service.SubsystemStatus.Active ->
                                FlockTheme.colors.statusActive
                            is com.flockyou.service.SubsystemStatus.PermissionDenied ->
                                FlockTheme.colors.statusError
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when (status) {
                            is com.flockyou.service.SubsystemStatus.Active ->
                                "Satellite monitoring active"
                            is com.flockyou.service.SubsystemStatus.PermissionDenied ->
                                "Permission required for monitoring"
                            else -> "Satellite monitoring paused"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun SatelliteConnectionDetail(
    label: String,
    value: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SatelliteFullTechnicalCard(state: SatelliteConnectionState) {
    var expanded by remember { mutableStateOf(true) }

    // Get orbit color based on estimation
    val orbitColor = when (state.estimatedOrbit) {
        SatelliteMonitor.OrbitType.LEO -> FlockTheme.colors.statusActive
        SatelliteMonitor.OrbitType.MEO -> FlockTheme.colors.threatInfo.accent
        SatelliteMonitor.OrbitType.GEO -> FlockTheme.colors.statusWarning
        SatelliteMonitor.OrbitType.SPOOFED -> FlockTheme.colors.statusError
        SatelliteMonitor.OrbitType.UNKNOWN -> FlockTheme.colors.statusInactive
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = { expanded = !expanded }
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Technical Details",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Key metrics always visible - now showing real-time measurements
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                // Android exposes no radio RTT for NTN links (the old network probe was removed),
                // so these are only shown if a measurement ever exists; "Measuring..." and the
                // per-provider typical values used to sit here forever looking like live data.
                state.measuredRttMs?.let { rttMs ->
                    SatelliteTechMetric(
                        icon = Icons.Default.Speed,
                        label = "RTT",
                        value = "${rttMs}ms"
                    )
                }
                if (state.estimatedOrbit != SatelliteMonitor.OrbitType.UNKNOWN) {
                    SatelliteTechMetric(
                        icon = Icons.Default.Public,
                        label = "Orbit Est.",
                        value = state.estimatedOrbit.displayName,
                        valueColor = orbitColor
                    )
                }
                SatelliteTechMetric(
                    icon = Icons.Default.Router,
                    label = "Standard",
                    value = "3GPP R17"
                )
            }

            // RTT/Orbit validation status
            if (state.measuredRttMs != null) {
                Spacer(modifier = Modifier.height(8.dp))
                RttOrbitValidationStatus(
                    measuredRttMs = state.measuredRttMs,
                    estimatedOrbit = state.estimatedOrbit,
                    provider = state.provider
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(modifier = Modifier.height(16.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Connection Parameters",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    SatelliteTechRow("Network Name", state.networkName ?: "Unknown")
                    SatelliteTechRow("Operator", state.operatorName ?: "Unknown")
                    SatelliteTechRow("Radio Technology", formatRadioTech(state.radioTechnology))
                    SatelliteTechRow("NTN Band", if (state.isNTNBand) "Valid (L/S-band)" else "Checking...")
                    state.frequency?.let { freq ->
                        SatelliteTechRow("Frequency", "${freq} MHz")
                    }

                    // NRARFCN information
                    state.nrarfcn?.let { nrarfcn ->
                        SatelliteTechRow(
                            "NR ARFCN",
                            nrarfcn.toString(),
                            valueColor = if (SatelliteMonitor.Companion.NTNBands.isValidNtnArfcn(nrarfcn)) {
                                FlockTheme.colors.statusActive
                            } else {
                                FlockTheme.colors.statusWarning
                            }
                        )
                        SatelliteMonitor.Companion.NTNBands.getNtnBandFromArfcn(nrarfcn)?.let { band ->
                            SatelliteTechRow("NTN Band", band)
                        }
                    }

                    // Modem state
                    if (state.modemState != SatelliteMonitor.SatelliteModemState.UNKNOWN) {
                        SatelliteTechRow("Modem State", formatModemState(state.modemState))
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Provider Information",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    when (state.provider) {
                        SatelliteProvider.STARLINK -> {
                            SatelliteTechRow("Constellation", "~6,000+ satellites")
                            SatelliteTechRow("D2D Satellites", "~650 (Jan 2026)")
                            SatelliteTechRow("Orbital Speed", "17,000 mph")
                            SatelliteTechRow("Pass Duration", "~10-15 min")
                        }
                        SatelliteProvider.SKYLO -> {
                            SatelliteTechRow("Technology", "NB-IoT NTN")
                            SatelliteTechRow("Modem", "Exynos 5400 / MT T900")
                            SatelliteTechRow("Partner", "Garmin Response")
                            SatelliteTechRow("Free Period", "2 years included")
                        }
                        SatelliteProvider.GLOBALSTAR -> {
                            SatelliteTechRow("Constellation", "24 satellites")
                            SatelliteTechRow("Coverage", "Emergency SOS")
                            SatelliteTechRow("Partner", "Apple iPhone")
                        }
                        else -> {
                            SatelliteTechRow("Status", "Monitoring...")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RttOrbitValidationStatus(
    measuredRttMs: Long,
    estimatedOrbit: SatelliteMonitor.OrbitType,
    provider: SatelliteProvider
) {
    val expectedOrbit = when (provider) {
        SatelliteProvider.STARLINK, SatelliteProvider.SKYLO,
        SatelliteProvider.GLOBALSTAR, SatelliteProvider.AST_SPACEMOBILE,
        SatelliteProvider.LYNK, SatelliteProvider.IRIDIUM -> SatelliteMonitor.OrbitType.LEO
        SatelliteProvider.INMARSAT -> SatelliteMonitor.OrbitType.GEO
        SatelliteProvider.UNKNOWN -> SatelliteMonitor.OrbitType.UNKNOWN
    }

    val isValid = when {
        estimatedOrbit == SatelliteMonitor.OrbitType.SPOOFED -> false
        expectedOrbit == SatelliteMonitor.OrbitType.UNKNOWN -> true
        expectedOrbit == estimatedOrbit -> true
        expectedOrbit == SatelliteMonitor.OrbitType.LEO &&
            estimatedOrbit == SatelliteMonitor.OrbitType.GEO -> false
        else -> true
    }

    val (bgColor, textColor, message) = when {
        estimatedOrbit == SatelliteMonitor.OrbitType.SPOOFED -> Triple(
            FlockTheme.colors.statusError.copy(alpha = 0.1f),
            FlockTheme.colors.statusError,
            "RTT too fast for satellite - possible spoofing"
        )
        !isValid -> Triple(
            FlockTheme.colors.statusWarning.copy(alpha = 0.1f),
            FlockTheme.colors.statusWarning,
            "RTT mismatch: Expected ${expectedOrbit.displayName}, measured ${estimatedOrbit.displayName}"
        )
        else -> Triple(
            FlockTheme.colors.statusActive.copy(alpha = 0.1f),
            FlockTheme.colors.statusActive,
            "RTT validates ${estimatedOrbit.displayName} (${measuredRttMs}ms)"
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = bgColor
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isValid) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = textColor
            )
        }
    }
}

@Composable
private fun SatelliteTechMetric(
    icon: ImageVector,
    label: String,
    value: String,
    valueColor: Color? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
            color = valueColor ?: MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun SatelliteTechRow(
    label: String,
    value: String,
    valueColor: Color? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            color = valueColor ?: MaterialTheme.colorScheme.onSurface
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SatelliteCapabilitiesCard(capabilities: SatelliteCapabilities) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Capabilities",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (capabilities.supportsSMS) {
                    SatelliteCapabilityChip(icon = Icons.Default.Sms, label = "SMS", enabled = true)
                }
                if (capabilities.supportsMMS) {
                    SatelliteCapabilityChip(icon = Icons.Default.Image, label = "MMS", enabled = true)
                }
                if (capabilities.supportsVoice) {
                    SatelliteCapabilityChip(icon = Icons.Default.Call, label = "Voice", enabled = true)
                }
                if (capabilities.supportsData) {
                    SatelliteCapabilityChip(icon = Icons.Default.CloudDownload, label = "Data", enabled = true)
                }
                if (capabilities.supportsEmergency) {
                    SatelliteCapabilityChip(icon = Icons.Default.Emergency, label = "911/SOS", enabled = true)
                }
                if (capabilities.supportsLocationSharing) {
                    SatelliteCapabilityChip(icon = Icons.Default.LocationOn, label = "Location", enabled = true)
                }
            }

            capabilities.maxMessageLength?.let { len ->
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Max message length: $len characters",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SatelliteCapabilityChip(
    icon: ImageVector,
    label: String,
    enabled: Boolean
) {
    AssistChip(
        onClick = { },
        label = { Text(label) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (enabled) {
                FlockTheme.colors.statusActive.copy(alpha = 0.1f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            leadingIconContentColor = if (enabled) {
                FlockTheme.colors.statusActive
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    )
}

/**
 * Card showing all raw API data from satellite connection
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SatelliteApiDataCard(state: SatelliteConnectionState) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DataObject,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Raw API Data",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Always visible summary
            Text(
                text = "Connection State & NTN Parameters",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(12.dp))

                    // Connection State Section
                    Text(
                        text = "CONNECTION STATE",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))

                    ApiDataRow("isConnected", state.isConnected.toString())
                    ApiDataRow("connectionType", state.connectionType.name)
                    ApiDataRow("networkName", state.networkName ?: "null")
                    ApiDataRow("operatorName", state.operatorName ?: "null")
                    ApiDataRow("radioTechnology", formatRadioTech(state.radioTechnology))
                    ApiDataRow("signalStrength", state.signalStrength?.toString() ?: "null")
                    ApiDataRow("frequency", state.frequency?.let { "${it} MHz" } ?: "null")
                    ApiDataRow("isNTNBand", state.isNTNBand.toString())
                    ApiDataRow("lastUpdate", SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
                        .format(Date(state.lastUpdate)))
                    ApiDataRow("provider", state.provider.name)

                    Spacer(modifier = Modifier.height(12.dp))

                    // NTN Enhanced Data Section
                    Text(
                        text = "NTN ENHANCED DATA",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))

                    ApiDataRow("modemState", state.modemState.name)
                    ApiDataRow("nrarfcn", state.nrarfcn?.toString() ?: "null")
                    // RTT / estimated orbit are never populated (no platform RTT source): shown
                    // only when present.
                    state.measuredRttMs?.let { ApiDataRow("measuredRttMs", "$it ms") }
                    if (state.estimatedOrbit != SatelliteMonitor.OrbitType.UNKNOWN) {
                        ApiDataRow("estimatedOrbit", state.estimatedOrbit.name)
                    }
                    ApiDataRow("satelliteManagerSupported", state.satelliteManagerSupported.toString())

                    // NTN Signal Strength
                    state.ntnSignalStrength?.let { signal ->
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "NTN SIGNAL STRENGTH",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        ApiDataRow("level", "${signal.level}/4")
                        ApiDataRow("dbm", signal.dbm?.let { "${it} dBm" } ?: "null")
                    }

                    // NRARFCN Band Info
                    state.nrarfcn?.let { nrarfcn ->
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "NR ARFCN ANALYSIS",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        ApiDataRow("nrarfcn", nrarfcn.toString())
                        ApiDataRow("isValidNtnArfcn",
                            SatelliteMonitor.Companion.NTNBands.isValidNtnArfcn(nrarfcn).toString())
                        SatelliteMonitor.Companion.NTNBands.getNtnBandFromArfcn(nrarfcn)?.let { band ->
                            ApiDataRow("ntnBand", band)
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Capabilities Section
                    Text(
                        text = "CAPABILITIES",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))

                    ApiDataRow("supportsSMS", state.capabilities.supportsSMS.toString())
                    ApiDataRow("supportsMMS", state.capabilities.supportsMMS.toString())
                    ApiDataRow("supportsVoice", state.capabilities.supportsVoice.toString())
                    ApiDataRow("supportsData", state.capabilities.supportsData.toString())
                    ApiDataRow("supportsEmergency", state.capabilities.supportsEmergency.toString())
                    ApiDataRow("supportsLocationSharing", state.capabilities.supportsLocationSharing.toString())
                    ApiDataRow("maxMessageLength", state.capabilities.maxMessageLength?.toString() ?: "null")
                }
            }
        }
    }
}

@Composable
private fun ApiDataRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            color = when {
                value == "null" -> FlockTheme.colors.statusInactive
                value == "true" -> FlockTheme.colors.statusActive
                value == "false" -> FlockTheme.colors.statusError
                else -> MaterialTheme.colorScheme.onSurface
            }
        )
    }
}

// Helper functions
private fun formatConnectionType(type: SatelliteConnectionType): String {
    return when (type) {
        SatelliteConnectionType.T_MOBILE_STARLINK -> "T-Mobile Starlink"
        SatelliteConnectionType.SKYLO_NTN -> "Skylo NTN"
        SatelliteConnectionType.GENERIC_NTN -> "Generic NTN"
        SatelliteConnectionType.PROPRIETARY -> "Proprietary"
        SatelliteConnectionType.UNKNOWN_SATELLITE -> "Unknown"
        SatelliteConnectionType.NONE -> "None"
    }
}

private fun formatProvider(provider: SatelliteProvider): String {
    return when (provider) {
        SatelliteProvider.STARLINK -> "SpaceX"
        SatelliteProvider.SKYLO -> "Skylo"
        SatelliteProvider.GLOBALSTAR -> "Globalstar"
        SatelliteProvider.AST_SPACEMOBILE -> "AST"
        SatelliteProvider.LYNK -> "Lynk"
        SatelliteProvider.IRIDIUM -> "Iridium"
        SatelliteProvider.INMARSAT -> "Inmarsat"
        SatelliteProvider.UNKNOWN -> "Unknown"
    }
}

private fun formatRadioTech(tech: Int): String {
    return when (tech) {
        SatelliteMonitor.Companion.NTRadioTechnology.NB_IOT_NTN -> "NB-IoT"
        SatelliteMonitor.Companion.NTRadioTechnology.NR_NTN -> "5G NR"
        SatelliteMonitor.Companion.NTRadioTechnology.EMTC_NTN -> "eMTC"
        SatelliteMonitor.Companion.NTRadioTechnology.PROPRIETARY -> "Proprietary"
        else -> "Unknown"
    }
}

private fun formatModemState(state: SatelliteMonitor.SatelliteModemState): String {
    return when (state) {
        SatelliteMonitor.SatelliteModemState.UNKNOWN -> "Unknown"
        SatelliteMonitor.SatelliteModemState.IDLE -> "Idle"
        SatelliteMonitor.SatelliteModemState.LISTENING -> "Listening"
        SatelliteMonitor.SatelliteModemState.NOT_CONNECTED -> "Not Connected"
        SatelliteMonitor.SatelliteModemState.CONNECTED -> "Connected"
        SatelliteMonitor.SatelliteModemState.DATAGRAM_TRANSFERRING -> "Transferring"
        SatelliteMonitor.SatelliteModemState.DATAGRAM_RETRYING -> "Retrying"
        SatelliteMonitor.SatelliteModemState.DISABLED -> "Disabled"
    }
}
