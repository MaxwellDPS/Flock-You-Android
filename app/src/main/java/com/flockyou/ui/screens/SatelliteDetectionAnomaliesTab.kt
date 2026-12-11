package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.sensor.SensorAnomalyCard
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer

/** One satellite anomaly, with its category and wording computed once per list change. */
@Immutable
internal data class SatelliteAnomalyRow(
    val key: String,
    val anomaly: SatelliteAnomaly,
    val category: SatelliteAnomalyCategory,
    val title: String,
    val subtitle: String,
    val level: ThreatLevel
)

/** Anomalies of one category: [count] in total, [highCount] of them HIGH or CRITICAL. */
@Immutable
internal data class SatelliteCategoryCount(val category: SatelliteAnomalyCategory, val count: Int, val highCount: Int)

/**
 * Rows newest first. type + timestamp alone collides (two checks can fire the same type in the same
 * millisecond), so the description hash is part of the key; exact repeats keep every occurrence.
 */
internal fun satelliteAnomalyRows(anomalies: List<SatelliteAnomaly>): List<SatelliteAnomalyRow> {
    if (anomalies.isEmpty()) return emptyList()
    val sorted = anomalies.sortedByDescending { it.timestamp }
    return uniqueSatelliteScreenKeys(sorted) { "${it.type}-${it.timestamp}-${it.description.hashCode()}" }
        .map { (key, anomaly) ->
            val category = satelliteAnomalyCategory(anomaly.type)
            SatelliteAnomalyRow(
                key = key,
                anomaly = anomaly,
                category = category,
                title = satelliteAnomalyTypeLabel(anomaly.type),
                subtitle = "${category.displayName} · ${UiTimeFormat.format(anomaly.timestamp, "HH:mm:ss")}",
                level = satThreatLevel(anomaly.severity)
            )
        }
}

/** Per-category counts, largest first. */
internal fun satelliteCategorySummary(anomalies: List<SatelliteAnomaly>): List<SatelliteCategoryCount> =
    anomalies.groupBy { satelliteAnomalyCategory(it.type) }
        .map { (category, list) ->
            SatelliteCategoryCount(
                category = category,
                count = list.size,
                highCount = list.count {
                    it.severity == AnomalySeverity.CRITICAL || it.severity == AnomalySeverity.HIGH
                }
            )
        }
        .sortedByDescending { it.count }

internal fun satThreatLevel(severity: AnomalySeverity): ThreatLevel = when (severity) {
    AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL
    AnomalySeverity.HIGH -> ThreatLevel.HIGH
    AnomalySeverity.MEDIUM -> ThreatLevel.MEDIUM
    AnomalySeverity.LOW -> ThreatLevel.LOW
    AnomalySeverity.INFO -> ThreatLevel.INFO
}

/** Items of the Anomalies tab. */
internal fun LazyListScope.satelliteAnomalyItems(
    rows: List<SatelliteAnomalyRow>,
    summary: List<SatelliteCategoryCount>,
    onClearAll: () -> Unit
) {
    if (rows.isEmpty()) {
        sensorSection(key = "sat-anomalies-empty", contentType = "sat-anomalies-empty") {
            SensorEmptyState(
                icon = Icons.Filled.VerifiedUser,
                title = "No satellite anomalies",
                body = "Monitoring 70+ anomaly types across ${SatelliteAnomalyCategory.entries.size} categories."
            )
        }
        sensorSection(key = "sat-anomaly-categories", contentType = "sat-card") { DetectionCategoriesCard() }
        return
    }

    sensorSectionHeader(
        key = "sat-anomalies-header",
        title = "Satellite anomalies (${rows.size})",
        action = "Clear all" to onClearAll
    )
    sensorSection(key = "sat-category-summary", contentType = "sat-card") { CategorySummaryCard(summary) }
    items(
        items = rows,
        key = { "sat-anomaly-" + it.key },
        contentType = { "sat-anomaly" }
    ) { row ->
        val anomaly = row.anomaly
        SensorAnomalyCard(
            icon = anomaly.type.icon(),
            title = row.title,
            subtitle = row.subtitle,
            severity = row.level,
            confidence = null,
            timestamp = anomaly.timestamp,
            description = anomaly.description,
            recommendations = anomaly.recommendations,
            technicalDetails = anomaly.technicalDetails,
            rawObject = anomaly
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetectionCategoriesCard() {
    SatelliteCard(title = "Detection categories") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            SatelliteAnomalyCategory.entries.forEach { category ->
                StatusChip(label = category.displayName, tone = StatusTone.INFO, icon = category.icon)
            }
        }
        Text(
            text = "Detection includes Doppler shift analysis, orbital (TLE) tracking, signal strength analysis, " +
                "protocol validation, encryption monitoring, location correlation, behavioural patterns, and more.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = FlockTheme.spacing.sm)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategorySummaryCard(summary: List<SatelliteCategoryCount>) {
    SatelliteCard(title = "Anomalies by category") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            summary.forEach { entry ->
                val accent = if (entry.highCount > 0) FlockTheme.colors.statusError else FlockTheme.colors.protocolSatellite
                // One node per category: "Signal & RF, 3 detected (1 high or critical)".
                Surface(
                    shape = FlockTheme.shapes.sm,
                    color = accent.tintedContainer(),
                    modifier = Modifier.semantics(mergeDescendants = true) {}
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                    ) {
                        Icon(
                            imageVector = entry.category.icon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                        Column {
                            Text(
                                text = entry.category.displayName,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${entry.count} detected" +
                                    if (entry.highCount > 0) " (${entry.highCount} high or critical)" else "",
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

/** Satellite anomaly categories, for grouping and the empty state. Icons only; colour comes from severity. */
internal enum class SatelliteAnomalyCategory(val displayName: String, val icon: ImageVector) {
    TIMING("Timing & latency", Icons.Filled.Speed),
    ORBITAL("Orbital & ephemeris", Icons.Filled.Public),
    SIGNAL("Signal & RF", Icons.Filled.SignalCellular4Bar),
    PROTOCOL("Protocol & network", Icons.Filled.Router),
    SECURITY("Security", Icons.Filled.Security),
    COVERAGE("Coverage & location", Icons.Filled.Map),
    CORRELATION("Cross-system", Icons.Filled.SyncAlt),
    BEHAVIORAL("Behavioural", Icons.Filled.Psychology),
    HARDWARE("Hardware / modem", Icons.Filled.Memory),
    PROVIDER("Provider-specific", Icons.Filled.SatelliteAlt),
    MESSAGE("Message / data", Icons.Filled.Sms),
    EMERGENCY("Emergency services", Icons.Filled.Emergency),
    CORE("Core detection", Icons.Filled.Warning)
}

internal fun satelliteAnomalyCategory(type: SatelliteAnomalyType): SatelliteAnomalyCategory = when (type) {
    SatelliteAnomalyType.SATELLITE_SWITCHOVER -> SatelliteAnomalyCategory.CORE

    SatelliteAnomalyType.RTT_ORBIT_MISMATCH,
    SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH,
    SatelliteAnomalyType.PROPAGATION_DELAY_VARIANCE_WRONG,
    SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL,
    SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG,
    SatelliteAnomalyType.HANDOVER_TIMING_IMPOSSIBLE,
    SatelliteAnomalyType.MESSAGE_LATENCY_WRONG,
    SatelliteAnomalyType.ACK_TIMING_TERRESTRIAL,
    SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY -> SatelliteAnomalyCategory.TIMING

    SatelliteAnomalyType.EPHEMERIS_MISMATCH,
    SatelliteAnomalyType.SATELLITE_BELOW_HORIZON,
    SatelliteAnomalyType.WRONG_ORBITAL_PLANE,
    SatelliteAnomalyType.PASS_DURATION_EXCEEDED,
    SatelliteAnomalyType.ELEVATION_ANGLE_IMPOSSIBLE,
    SatelliteAnomalyType.TLE_POSITION_MISMATCH,
    SatelliteAnomalyType.CARRIER_FREQUENCY_DRIFT_WRONG,
    SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT,
    SatelliteAnomalyType.TIME_OF_DAY_VISIBILITY_ANOMALY -> SatelliteAnomalyCategory.ORBITAL

    SatelliteAnomalyType.SIGNAL_TOO_STRONG,
    SatelliteAnomalyType.WRONG_POLARIZATION,
    SatelliteAnomalyType.BANDWIDTH_MISMATCH,
    SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY,
    SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG,
    SatelliteAnomalyType.NTN_BAND_MISMATCH,
    SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> SatelliteAnomalyCategory.SIGNAL

    SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS,
    SatelliteAnomalyType.MIB_SIB_INCONSISTENT,
    SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED,
    SatelliteAnomalyType.CELL_ID_FORMAT_WRONG,
    SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL,
    SatelliteAnomalyType.DRX_TOO_SHORT,
    SatelliteAnomalyType.RACH_PROCEDURE_WRONG,
    SatelliteAnomalyType.MEASUREMENT_GAP_MISSING,
    SatelliteAnomalyType.GNSS_ASSISTANCE_REJECTED -> SatelliteAnomalyCategory.PROTOCOL

    SatelliteAnomalyType.ENCRYPTION_DOWNGRADE,
    SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD,
    SatelliteAnomalyType.REPLAY_ATTACK_DETECTED,
    SatelliteAnomalyType.CERTIFICATE_MISMATCH,
    SatelliteAnomalyType.NULL_CIPHER_OFFERED,
    SatelliteAnomalyType.AUTH_REJECT_LOOP,
    SatelliteAnomalyType.SUPI_CONCEALMENT_DISABLED -> SatelliteAnomalyCategory.SECURITY

    SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA,
    SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE,
    SatelliteAnomalyType.COVERAGE_HOLE_IMPOSSIBLE,
    SatelliteAnomalyType.GEOFENCE_VIOLATION,
    SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION,
    SatelliteAnomalyType.ALTITUDE_INCOMPATIBLE,
    SatelliteAnomalyType.URBAN_CANYON_SATELLITE,
    SatelliteAnomalyType.GNSS_POSITION_COVERAGE_MISMATCH -> SatelliteAnomalyCategory.COVERAGE

    SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING,
    SatelliteAnomalyType.CELLULAR_NTN_GEOMETRY_IMPOSSIBLE,
    SatelliteAnomalyType.WIFI_SATELLITE_CONFLICT -> SatelliteAnomalyCategory.CORRELATION

    SatelliteAnomalyType.NTN_CAMPING_PERSISTENT,
    SatelliteAnomalyType.FORCED_NTN_AFTER_CALL,
    SatelliteAnomalyType.HANDOVER_BACK_BLOCKED,
    SatelliteAnomalyType.NTN_TRACKING_PATTERN,
    SatelliteAnomalyType.SELECTIVE_NTN_ROUTING,
    SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE,
    SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> SatelliteAnomalyCategory.BEHAVIORAL

    SatelliteAnomalyType.UNEXPECTED_MODEM_STATE,
    SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE,
    SatelliteAnomalyType.CAPABILITY_ANNOUNCEMENT_WRONG,
    SatelliteAnomalyType.BASEBAND_FIRMWARE_TAMPERED,
    SatelliteAnomalyType.ANTENNA_CONFIGURATION_WRONG,
    SatelliteAnomalyType.POWER_CLASS_MISMATCH,
    SatelliteAnomalyType.SIMULTANEOUS_BAND_CONFLICT,
    SatelliteAnomalyType.CAPABILITY_MISMATCH -> SatelliteAnomalyCategory.HARDWARE

    SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
    SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG,
    SatelliteAnomalyType.SKYLO_MODEM_MISSING,
    SatelliteAnomalyType.IRIDIUM_CONSTELLATION_MISMATCH,
    SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG,
    SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE,
    SatelliteAnomalyType.PROVIDER_CAPABILITY_MISMATCH -> SatelliteAnomalyCategory.PROVIDER

    SatelliteAnomalyType.SMS_ROUTING_SUSPICIOUS,
    SatelliteAnomalyType.DATAGRAM_SIZE_EXCEEDED,
    SatelliteAnomalyType.STORE_FORWARD_MISSING,
    SatelliteAnomalyType.SATELLITE_ID_REUSE -> SatelliteAnomalyCategory.MESSAGE

    SatelliteAnomalyType.SOS_REDIRECT_SUSPICIOUS,
    SatelliteAnomalyType.E911_LOCATION_INJECTION,
    SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED,
    SatelliteAnomalyType.FAKE_EMERGENCY_ALERT -> SatelliteAnomalyCategory.EMERGENCY

    SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
    SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF,
    SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> SatelliteAnomalyCategory.CORE
}

internal fun satelliteAnomalyTypeLabel(type: SatelliteAnomalyType): String = when (type) {
    SatelliteAnomalyType.SATELLITE_SWITCHOVER -> "Satellite switchover"
    SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> "Unexpected satellite"
    SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF -> "Forced handoff"
    SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS -> "Suspicious parameters"
    SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> "Unknown network"
    SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> "Satellite in coverage"
    SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> "Rapid switching"
    SatelliteAnomalyType.NTN_BAND_MISMATCH -> "Band mismatch"
    SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY -> "Timing anomaly"
    SatelliteAnomalyType.EPHEMERIS_MISMATCH -> "Ephemeris mismatch"
    SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> "Network downgrade"
    SatelliteAnomalyType.RTT_ORBIT_MISMATCH -> "RTT / orbit mismatch"
    SatelliteAnomalyType.UNEXPECTED_MODEM_STATE -> "Modem state anomaly"
    SatelliteAnomalyType.CAPABILITY_MISMATCH -> "Capability mismatch"
    SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> "Invalid NTN band"
    SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH -> "Doppler mismatch"
    SatelliteAnomalyType.PROPAGATION_DELAY_VARIANCE_WRONG -> "Propagation delay"
    SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL -> "Timing advance too small"
    SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG -> "HARQ timing"
    SatelliteAnomalyType.HANDOVER_TIMING_IMPOSSIBLE -> "Handover timing"
    SatelliteAnomalyType.MESSAGE_LATENCY_WRONG -> "Message latency"
    SatelliteAnomalyType.ACK_TIMING_TERRESTRIAL -> "ACK timing"
    SatelliteAnomalyType.SATELLITE_BELOW_HORIZON -> "Below horizon"
    SatelliteAnomalyType.WRONG_ORBITAL_PLANE -> "Orbital plane"
    SatelliteAnomalyType.PASS_DURATION_EXCEEDED -> "Pass duration"
    SatelliteAnomalyType.ELEVATION_ANGLE_IMPOSSIBLE -> "Elevation angle"
    SatelliteAnomalyType.TLE_POSITION_MISMATCH -> "TLE position"
    SatelliteAnomalyType.CARRIER_FREQUENCY_DRIFT_WRONG -> "Frequency drift"
    SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT -> "Time conflict"
    SatelliteAnomalyType.TIME_OF_DAY_VISIBILITY_ANOMALY -> "Visibility"
    SatelliteAnomalyType.SIGNAL_TOO_STRONG -> "Signal too strong"
    SatelliteAnomalyType.WRONG_POLARIZATION -> "Polarization"
    SatelliteAnomalyType.BANDWIDTH_MISMATCH -> "Bandwidth"
    SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY -> "Multipath"
    SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG -> "Subcarrier spacing"
    SatelliteAnomalyType.MIB_SIB_INCONSISTENT -> "MIB / SIB"
    SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED -> "PLMN invalid"
    SatelliteAnomalyType.CELL_ID_FORMAT_WRONG -> "Cell ID format"
    SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL -> "Paging cycle"
    SatelliteAnomalyType.DRX_TOO_SHORT -> "DRX too short"
    SatelliteAnomalyType.RACH_PROCEDURE_WRONG -> "RACH procedure"
    SatelliteAnomalyType.MEASUREMENT_GAP_MISSING -> "Measurement gap"
    SatelliteAnomalyType.GNSS_ASSISTANCE_REJECTED -> "GNSS rejected"
    SatelliteAnomalyType.ENCRYPTION_DOWNGRADE -> "Encryption downgrade"
    SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD -> "Identity flood"
    SatelliteAnomalyType.REPLAY_ATTACK_DETECTED -> "Replay attack"
    SatelliteAnomalyType.CERTIFICATE_MISMATCH -> "Certificate"
    SatelliteAnomalyType.NULL_CIPHER_OFFERED -> "Null cipher"
    SatelliteAnomalyType.AUTH_REJECT_LOOP -> "Auth reject loop"
    SatelliteAnomalyType.SUPI_CONCEALMENT_DISABLED -> "SUPI exposed"
    SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE -> "NTN in coverage"
    SatelliteAnomalyType.COVERAGE_HOLE_IMPOSSIBLE -> "Coverage hole"
    SatelliteAnomalyType.GEOFENCE_VIOLATION -> "Geofence"
    SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION -> "Indoor connection"
    SatelliteAnomalyType.ALTITUDE_INCOMPATIBLE -> "Altitude"
    SatelliteAnomalyType.URBAN_CANYON_SATELLITE -> "Urban canyon"
    SatelliteAnomalyType.GNSS_POSITION_COVERAGE_MISMATCH -> "Position mismatch"
    SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING -> "GNSS jamming"
    SatelliteAnomalyType.CELLULAR_NTN_GEOMETRY_IMPOSSIBLE -> "Cell geometry"
    SatelliteAnomalyType.WIFI_SATELLITE_CONFLICT -> "Wi-Fi conflict"
    SatelliteAnomalyType.NTN_CAMPING_PERSISTENT -> "Persistent camping"
    SatelliteAnomalyType.FORCED_NTN_AFTER_CALL -> "Forced after call"
    SatelliteAnomalyType.HANDOVER_BACK_BLOCKED -> "Handover blocked"
    SatelliteAnomalyType.NTN_TRACKING_PATTERN -> "Tracking pattern"
    SatelliteAnomalyType.SELECTIVE_NTN_ROUTING -> "Selective routing"
    SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE -> "Peer divergence"
    SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE -> "Modem transition"
    SatelliteAnomalyType.CAPABILITY_ANNOUNCEMENT_WRONG -> "Capability wrong"
    SatelliteAnomalyType.BASEBAND_FIRMWARE_TAMPERED -> "Firmware tampered"
    SatelliteAnomalyType.ANTENNA_CONFIGURATION_WRONG -> "Antenna config"
    SatelliteAnomalyType.POWER_CLASS_MISMATCH -> "Power class"
    SatelliteAnomalyType.SIMULTANEOUS_BAND_CONFLICT -> "Band conflict"
    SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG -> "Starlink parameters"
    SatelliteAnomalyType.SKYLO_MODEM_MISSING -> "Skylo modem missing"
    SatelliteAnomalyType.IRIDIUM_CONSTELLATION_MISMATCH -> "Iridium mismatch"
    SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG -> "Globalstar band"
    SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE -> "AST premature"
    SatelliteAnomalyType.PROVIDER_CAPABILITY_MISMATCH -> "Provider capability"
    SatelliteAnomalyType.SMS_ROUTING_SUSPICIOUS -> "SMS routing"
    SatelliteAnomalyType.DATAGRAM_SIZE_EXCEEDED -> "Datagram size"
    SatelliteAnomalyType.STORE_FORWARD_MISSING -> "Store and forward"
    SatelliteAnomalyType.SATELLITE_ID_REUSE -> "Satellite ID reuse"
    SatelliteAnomalyType.SOS_REDIRECT_SUSPICIOUS -> "SOS redirect"
    SatelliteAnomalyType.E911_LOCATION_INJECTION -> "E911 injection"
    SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED -> "Emergency blocked"
    SatelliteAnomalyType.FAKE_EMERGENCY_ALERT -> "Fake alert"
}
