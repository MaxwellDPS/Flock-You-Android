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
import com.flockyou.ui.components.UiTimeFormat
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SatelliteAnomaliesContent(
    anomalies: List<SatelliteAnomaly>,
    onClear: (() -> Unit)? = null
) {
    // Group anomalies by category
    val anomaliesByCategory = remember(anomalies) {
        anomalies.groupBy { getAnomalyCategory(it.type) }
    }

    // Newest first, sorted once per list change. type-timestamp alone collides (two checks can
    // fire the same type in the same millisecond), so the description hash is part of the key;
    // exact repeats keep every occurrence with a suffix (see uniqueSatelliteScreenKeys).
    val keyedAnomalies = remember(anomalies) {
        uniqueSatelliteScreenKeys(anomalies.sortedByDescending { it.timestamp }) {
            "${it.type}-${it.timestamp}-${it.description.hashCode()}"
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (anomalies.isEmpty()) {
            item(key = "sat-anomalies-empty", contentType = "sat-anomalies-empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = FlockTheme.colors.statusActive
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No Satellite Anomalies",
                            style = MaterialTheme.typography.titleMedium,
                            color = FlockTheme.colors.statusActive
                        )
                        Text(
                            text = "Comprehensive NTN monitoring active",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Monitoring 70+ anomaly types across 12 categories",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Show detection capabilities even when no anomalies
            item(key = "sat-capabilities", contentType = "sat-capabilities") {
                DetectionCapabilitiesCard()
            }
        } else {
            // Header with count
            item(key = "sat-anomalies-header", contentType = "sat-anomalies-header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Satellite Anomalies (${anomalies.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    onClear?.let { clearAction ->
                        TextButton(onClick = clearAction) {
                            Text("Clear All")
                        }
                    }
                }
            }

            // Category summary card
            item(key = "sat-category-summary", contentType = "sat-category-summary") {
                AnomalyCategorySummaryCard(anomaliesByCategory = anomaliesByCategory)
            }

            // Individual anomaly cards
            items(
                items = keyedAnomalies,
                key = { "sat-anomaly-" + it.first },
                contentType = { "sat-anomaly" }
            ) { (_, anomaly) ->
                SatelliteAnomalyFullCard(anomaly = anomaly)
            }
        }

        item(key = "sat-anomalies-bottom-spacer", contentType = "sat-anomalies-bottom-spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/**
 * Card showing detection capabilities when no anomalies are present
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetectionCapabilitiesCard() {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Detection Categories",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AnomalyCategory.entries.forEach { category ->
                    AssistChip(
                        onClick = { },
                        label = { Text(category.displayName, style = MaterialTheme.typography.labelSmall) },
                        leadingIcon = {
                            Icon(
                                imageVector = category.icon,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = category.color
                            )
                        },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = category.color.copy(alpha = 0.1f)
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Detection includes: Doppler shift analysis, TLE orbital tracking, signal strength analysis, protocol validation, encryption monitoring, location correlation, behavioral patterns, and more.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Summary card showing anomaly counts by category
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnomalyCategorySummaryCard(
    anomaliesByCategory: Map<AnomalyCategory, List<SatelliteAnomaly>>
) {
    val sortedCategories = remember(anomaliesByCategory) {
        anomaliesByCategory.entries.sortedByDescending { it.value.size }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Analytics,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Anomalies by Category",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sortedCategories.forEach { (category, categoryAnomalies) ->
                        val highSeverityCount = categoryAnomalies.count {
                            it.severity == AnomalySeverity.CRITICAL || it.severity == AnomalySeverity.HIGH
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = category.color.copy(alpha = 0.15f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = category.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = category.color
                                )
                                Column {
                                    Text(
                                        text = category.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = category.color
                                    )
                                    Text(
                                        text = "${categoryAnomalies.size} detected" +
                                            if (highSeverityCount > 0) " ($highSeverityCount critical)" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SatelliteAnomalyFullCard(
    anomaly: SatelliteAnomaly
) {
    val severityColor = when (anomaly.severity) {
        AnomalySeverity.CRITICAL -> FlockTheme.colors.statusError
        AnomalySeverity.HIGH -> FlockTheme.colors.statusError
        AnomalySeverity.MEDIUM -> FlockTheme.colors.statusWarning
        AnomalySeverity.LOW -> FlockTheme.colors.statusDisabled
        AnomalySeverity.INFO -> FlockTheme.colors.threatInfo.accent
    }

    val category = getAnomalyCategory(anomaly.type)
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = severityColor.copy(alpha = 0.1f)
        ),
        onClick = { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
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
                    // Category icon with severity indicator
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = category.icon,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = category.color
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(severityColor)
                        )
                    }

                    Column {
                        Text(
                            text = formatAnomalyType(anomaly.type),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = category.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = category.color
                            )
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = UiTimeFormat.format(anomaly.timestamp, "HH:mm:ss"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = severityColor.copy(alpha = 0.2f)
                ) {
                    Text(
                        text = anomaly.severity.name,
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

                    if (anomaly.technicalDetails.isNotEmpty()) {
                        Text(
                            text = "Technical Details:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        anomaly.technicalDetails.forEach { (key, value) ->
                            Text(
                                text = "• $key: $value",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (anomaly.recommendations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Recommendations:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        anomaly.recommendations.forEach { rec ->
                            Text(
                                text = "• $rec",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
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

/**
 * Anomaly detection categories for grouping and display
 */
enum class AnomalyCategory(
    val displayName: String,
    val icon: ImageVector,
    val color: Color
) {
    TIMING(
        "Timing & Latency",
        Icons.Default.Speed,
        Color(0xFF2196F3)
    ),
    ORBITAL(
        "Orbital & Ephemeris",
        Icons.Default.Public,
        Color(0xFF9C27B0)
    ),
    SIGNAL(
        "Signal & RF",
        Icons.Default.SignalCellular4Bar,
        Color(0xFF4CAF50)
    ),
    PROTOCOL(
        "Protocol & Network",
        Icons.Default.Router,
        Color(0xFF00BCD4)
    ),
    SECURITY(
        "Security",
        Icons.Default.Security,
        Color(0xFFF44336)
    ),
    COVERAGE(
        "Coverage & Location",
        Icons.Default.Map,
        Color(0xFFFF9800)
    ),
    CORRELATION(
        "Cross-System",
        Icons.Default.CompareArrows,
        Color(0xFF795548)
    ),
    BEHAVIORAL(
        "Behavioral",
        Icons.Default.Psychology,
        Color(0xFFE91E63)
    ),
    HARDWARE(
        "Hardware/Modem",
        Icons.Default.Memory,
        Color(0xFF607D8B)
    ),
    PROVIDER(
        "Provider-Specific",
        Icons.Outlined.Satellite,
        Color(0xFF3F51B5)
    ),
    MESSAGE(
        "Message/Data",
        Icons.Default.Sms,
        Color(0xFF009688)
    ),
    EMERGENCY(
        "Emergency Services",
        Icons.Default.Emergency,
        Color(0xFFD32F2F)
    ),
    CORE(
        "Core Detection",
        Icons.Default.Warning,
        Color(0xFFFF5722)
    )
}

private fun getAnomalyCategory(type: SatelliteAnomalyType): AnomalyCategory {
    return when (type) {
        // Informational
        SatelliteAnomalyType.SATELLITE_SWITCHOVER -> AnomalyCategory.CORE

        // Timing & Latency
        SatelliteAnomalyType.RTT_ORBIT_MISMATCH,
        SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH,
        SatelliteAnomalyType.PROPAGATION_DELAY_VARIANCE_WRONG,
        SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL,
        SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG,
        SatelliteAnomalyType.HANDOVER_TIMING_IMPOSSIBLE,
        SatelliteAnomalyType.MESSAGE_LATENCY_WRONG,
        SatelliteAnomalyType.ACK_TIMING_TERRESTRIAL,
        SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY -> AnomalyCategory.TIMING

        // Orbital & Ephemeris
        SatelliteAnomalyType.EPHEMERIS_MISMATCH,
        SatelliteAnomalyType.SATELLITE_BELOW_HORIZON,
        SatelliteAnomalyType.WRONG_ORBITAL_PLANE,
        SatelliteAnomalyType.PASS_DURATION_EXCEEDED,
        SatelliteAnomalyType.ELEVATION_ANGLE_IMPOSSIBLE,
        SatelliteAnomalyType.TLE_POSITION_MISMATCH,
        SatelliteAnomalyType.CARRIER_FREQUENCY_DRIFT_WRONG,
        SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT,
        SatelliteAnomalyType.TIME_OF_DAY_VISIBILITY_ANOMALY -> AnomalyCategory.ORBITAL

        // Signal & RF
        SatelliteAnomalyType.SIGNAL_TOO_STRONG,
        SatelliteAnomalyType.WRONG_POLARIZATION,
        SatelliteAnomalyType.BANDWIDTH_MISMATCH,
        SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY,
        SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG,
        SatelliteAnomalyType.NTN_BAND_MISMATCH,
        SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> AnomalyCategory.SIGNAL

        // Protocol & Network
        SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS,
        SatelliteAnomalyType.MIB_SIB_INCONSISTENT,
        SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED,
        SatelliteAnomalyType.CELL_ID_FORMAT_WRONG,
        SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL,
        SatelliteAnomalyType.DRX_TOO_SHORT,
        SatelliteAnomalyType.RACH_PROCEDURE_WRONG,
        SatelliteAnomalyType.MEASUREMENT_GAP_MISSING,
        SatelliteAnomalyType.GNSS_ASSISTANCE_REJECTED -> AnomalyCategory.PROTOCOL

        // Security
        SatelliteAnomalyType.ENCRYPTION_DOWNGRADE,
        SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD,
        SatelliteAnomalyType.REPLAY_ATTACK_DETECTED,
        SatelliteAnomalyType.CERTIFICATE_MISMATCH,
        SatelliteAnomalyType.NULL_CIPHER_OFFERED,
        SatelliteAnomalyType.AUTH_REJECT_LOOP,
        SatelliteAnomalyType.SUPI_CONCEALMENT_DISABLED -> AnomalyCategory.SECURITY

        // Coverage & Location
        SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA,
        SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE,
        SatelliteAnomalyType.COVERAGE_HOLE_IMPOSSIBLE,
        SatelliteAnomalyType.GEOFENCE_VIOLATION,
        SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION,
        SatelliteAnomalyType.ALTITUDE_INCOMPATIBLE,
        SatelliteAnomalyType.URBAN_CANYON_SATELLITE,
        SatelliteAnomalyType.GNSS_POSITION_COVERAGE_MISMATCH -> AnomalyCategory.COVERAGE

        // Cross-System Correlation
        SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING,
        SatelliteAnomalyType.CELLULAR_NTN_GEOMETRY_IMPOSSIBLE,
        SatelliteAnomalyType.WIFI_SATELLITE_CONFLICT -> AnomalyCategory.CORRELATION

        // Behavioral
        SatelliteAnomalyType.NTN_CAMPING_PERSISTENT,
        SatelliteAnomalyType.FORCED_NTN_AFTER_CALL,
        SatelliteAnomalyType.HANDOVER_BACK_BLOCKED,
        SatelliteAnomalyType.NTN_TRACKING_PATTERN,
        SatelliteAnomalyType.SELECTIVE_NTN_ROUTING,
        SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE,
        SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> AnomalyCategory.BEHAVIORAL

        // Hardware/Modem
        SatelliteAnomalyType.UNEXPECTED_MODEM_STATE,
        SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE,
        SatelliteAnomalyType.CAPABILITY_ANNOUNCEMENT_WRONG,
        SatelliteAnomalyType.BASEBAND_FIRMWARE_TAMPERED,
        SatelliteAnomalyType.ANTENNA_CONFIGURATION_WRONG,
        SatelliteAnomalyType.POWER_CLASS_MISMATCH,
        SatelliteAnomalyType.SIMULTANEOUS_BAND_CONFLICT,
        SatelliteAnomalyType.CAPABILITY_MISMATCH -> AnomalyCategory.HARDWARE

        // Provider-Specific
        SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
        SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG,
        SatelliteAnomalyType.SKYLO_MODEM_MISSING,
        SatelliteAnomalyType.IRIDIUM_CONSTELLATION_MISMATCH,
        SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG,
        SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE,
        SatelliteAnomalyType.PROVIDER_CAPABILITY_MISMATCH -> AnomalyCategory.PROVIDER

        // Message/Data
        SatelliteAnomalyType.SMS_ROUTING_SUSPICIOUS,
        SatelliteAnomalyType.DATAGRAM_SIZE_EXCEEDED,
        SatelliteAnomalyType.STORE_FORWARD_MISSING,
        SatelliteAnomalyType.SATELLITE_ID_REUSE -> AnomalyCategory.MESSAGE

        // Emergency Services
        SatelliteAnomalyType.SOS_REDIRECT_SUSPICIOUS,
        SatelliteAnomalyType.E911_LOCATION_INJECTION,
        SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED,
        SatelliteAnomalyType.FAKE_EMERGENCY_ALERT -> AnomalyCategory.EMERGENCY

        // Core Detection
        SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
        SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF,
        SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> AnomalyCategory.CORE
    }
}

private fun formatAnomalyType(type: SatelliteAnomalyType): String {
    return when (type) {
        // Informational
        SatelliteAnomalyType.SATELLITE_SWITCHOVER -> "Satellite Switchover"

        // Core anomaly types
        SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> "Unexpected Satellite"
        SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF -> "Forced Handoff"
        SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS -> "Suspicious Parameters"
        SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> "Unknown Network"
        SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> "Satellite in Coverage"
        SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> "Rapid Switching"
        SatelliteAnomalyType.NTN_BAND_MISMATCH -> "Band Mismatch"
        SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY -> "Timing Anomaly"
        SatelliteAnomalyType.EPHEMERIS_MISMATCH -> "Ephemeris Mismatch"
        SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> "Network Downgrade"
        SatelliteAnomalyType.RTT_ORBIT_MISMATCH -> "RTT/Orbit Mismatch"
        SatelliteAnomalyType.UNEXPECTED_MODEM_STATE -> "Modem State Anomaly"
        SatelliteAnomalyType.CAPABILITY_MISMATCH -> "Capability Mismatch"
        SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> "Invalid NTN Band"

        // Timing & Latency anomalies
        SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH -> "Doppler Mismatch"
        SatelliteAnomalyType.PROPAGATION_DELAY_VARIANCE_WRONG -> "Propagation Delay"
        SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL -> "TA Too Small"
        SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG -> "HARQ Timing"
        SatelliteAnomalyType.HANDOVER_TIMING_IMPOSSIBLE -> "Handover Timing"
        SatelliteAnomalyType.MESSAGE_LATENCY_WRONG -> "Message Latency"
        SatelliteAnomalyType.ACK_TIMING_TERRESTRIAL -> "ACK Timing"

        // Orbital & Ephemeris anomalies
        SatelliteAnomalyType.SATELLITE_BELOW_HORIZON -> "Below Horizon"
        SatelliteAnomalyType.WRONG_ORBITAL_PLANE -> "Orbital Plane"
        SatelliteAnomalyType.PASS_DURATION_EXCEEDED -> "Pass Duration"
        SatelliteAnomalyType.ELEVATION_ANGLE_IMPOSSIBLE -> "Elevation Angle"
        SatelliteAnomalyType.TLE_POSITION_MISMATCH -> "TLE Position"
        SatelliteAnomalyType.CARRIER_FREQUENCY_DRIFT_WRONG -> "Frequency Drift"
        SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT -> "Time Conflict"
        SatelliteAnomalyType.TIME_OF_DAY_VISIBILITY_ANOMALY -> "Visibility"

        // Signal & RF anomalies
        SatelliteAnomalyType.SIGNAL_TOO_STRONG -> "Signal Too Strong"
        SatelliteAnomalyType.WRONG_POLARIZATION -> "Polarization"
        SatelliteAnomalyType.BANDWIDTH_MISMATCH -> "Bandwidth"
        SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY -> "Multipath"
        SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG -> "Subcarrier Spacing"

        // Protocol & Network anomalies
        SatelliteAnomalyType.MIB_SIB_INCONSISTENT -> "MIB/SIB"
        SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED -> "PLMN Invalid"
        SatelliteAnomalyType.CELL_ID_FORMAT_WRONG -> "Cell ID Format"
        SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL -> "Paging Cycle"
        SatelliteAnomalyType.DRX_TOO_SHORT -> "DRX Too Short"
        SatelliteAnomalyType.RACH_PROCEDURE_WRONG -> "RACH Procedure"
        SatelliteAnomalyType.MEASUREMENT_GAP_MISSING -> "Measurement Gap"
        SatelliteAnomalyType.GNSS_ASSISTANCE_REJECTED -> "GNSS Rejected"

        // Security anomalies
        SatelliteAnomalyType.ENCRYPTION_DOWNGRADE -> "Encryption Downgrade"
        SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD -> "Identity Flood"
        SatelliteAnomalyType.REPLAY_ATTACK_DETECTED -> "Replay Attack"
        SatelliteAnomalyType.CERTIFICATE_MISMATCH -> "Certificate"
        SatelliteAnomalyType.NULL_CIPHER_OFFERED -> "Null Cipher"
        SatelliteAnomalyType.AUTH_REJECT_LOOP -> "Auth Reject Loop"
        SatelliteAnomalyType.SUPI_CONCEALMENT_DISABLED -> "SUPI Exposed"

        // Coverage & Location anomalies
        SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE -> "NTN in Coverage"
        SatelliteAnomalyType.COVERAGE_HOLE_IMPOSSIBLE -> "Coverage Hole"
        SatelliteAnomalyType.GEOFENCE_VIOLATION -> "Geofence"
        SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION -> "Indoor Connection"
        SatelliteAnomalyType.ALTITUDE_INCOMPATIBLE -> "Altitude"
        SatelliteAnomalyType.URBAN_CANYON_SATELLITE -> "Urban Canyon"
        SatelliteAnomalyType.GNSS_POSITION_COVERAGE_MISMATCH -> "Position Mismatch"

        // Cross-system anomalies
        SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING -> "GNSS Jamming"
        SatelliteAnomalyType.CELLULAR_NTN_GEOMETRY_IMPOSSIBLE -> "Cell Geometry"
        SatelliteAnomalyType.WIFI_SATELLITE_CONFLICT -> "WiFi Conflict"

        // Behavioral anomalies
        SatelliteAnomalyType.NTN_CAMPING_PERSISTENT -> "Persistent Camping"
        SatelliteAnomalyType.FORCED_NTN_AFTER_CALL -> "Forced After Call"
        SatelliteAnomalyType.HANDOVER_BACK_BLOCKED -> "Handover Blocked"
        SatelliteAnomalyType.NTN_TRACKING_PATTERN -> "Tracking Pattern"
        SatelliteAnomalyType.SELECTIVE_NTN_ROUTING -> "Selective Routing"
        SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE -> "Peer Divergence"

        // Hardware/Modem anomalies
        SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE -> "Modem Transition"
        SatelliteAnomalyType.CAPABILITY_ANNOUNCEMENT_WRONG -> "Capability Wrong"
        SatelliteAnomalyType.BASEBAND_FIRMWARE_TAMPERED -> "Firmware Tampered"
        SatelliteAnomalyType.ANTENNA_CONFIGURATION_WRONG -> "Antenna Config"
        SatelliteAnomalyType.POWER_CLASS_MISMATCH -> "Power Class"
        SatelliteAnomalyType.SIMULTANEOUS_BAND_CONFLICT -> "Band Conflict"

        // Provider-specific anomalies
        SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG -> "Starlink Params"
        SatelliteAnomalyType.SKYLO_MODEM_MISSING -> "Skylo Missing"
        SatelliteAnomalyType.IRIDIUM_CONSTELLATION_MISMATCH -> "Iridium Mismatch"
        SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG -> "Globalstar Band"
        SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE -> "AST Premature"
        SatelliteAnomalyType.PROVIDER_CAPABILITY_MISMATCH -> "Provider Capability"

        // Message/Data anomalies
        SatelliteAnomalyType.SMS_ROUTING_SUSPICIOUS -> "SMS Routing"
        SatelliteAnomalyType.DATAGRAM_SIZE_EXCEEDED -> "Datagram Size"
        SatelliteAnomalyType.STORE_FORWARD_MISSING -> "Store/Forward"
        SatelliteAnomalyType.SATELLITE_ID_REUSE -> "Satellite ID Reuse"

        // Emergency anomalies
        SatelliteAnomalyType.SOS_REDIRECT_SUSPICIOUS -> "SOS Redirect"
        SatelliteAnomalyType.E911_LOCATION_INJECTION -> "E911 Injection"
        SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED -> "Emergency Blocked"
        SatelliteAnomalyType.FAKE_EMERGENCY_ALERT -> "Fake Alert"
    }
}
