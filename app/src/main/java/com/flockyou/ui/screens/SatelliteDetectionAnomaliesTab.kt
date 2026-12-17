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
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VerifiedUser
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
                body = "Checked on every connection to satellite: ${SatelliteAnomalyType.entries.size - 1} checks in " +
                    "${SatelliteAnomalyCategory.entries.size} categories."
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
            text = "Checks use what Android reports: the network name, the registration's satellite flag, the " +
                "terrestrial signal before the switch and the frequency of the registered 5G cell. The satellite " +
                "link itself (timing, orbit, encryption) cannot be measured by an app.",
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
    CONNECTION("Connection", Icons.Filled.SyncAlt),
    COVERAGE("Coverage", Icons.Filled.Map),
    NETWORK("Network identity", Icons.Filled.Router)
}

internal fun satelliteAnomalyCategory(type: SatelliteAnomalyType): SatelliteAnomalyCategory = when (type) {
    SatelliteAnomalyType.SATELLITE_SWITCHOVER,
    SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> SatelliteAnomalyCategory.CONNECTION

    SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
    SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA,
    SatelliteAnomalyType.FORCED_TO_SATELLITE -> SatelliteAnomalyCategory.COVERAGE

    SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
    SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> SatelliteAnomalyCategory.NETWORK
}

internal fun satelliteAnomalyTypeLabel(type: SatelliteAnomalyType): String = when (type) {
    SatelliteAnomalyType.SATELLITE_SWITCHOVER -> "Satellite switchover"
    SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> "Unexpected satellite"
    SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> "Unknown network"
    SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> "Satellite despite strong coverage"
    SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> "Rapid switching"
    SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> "Satellite name on terrestrial band"
    SatelliteAnomalyType.FORCED_TO_SATELLITE -> "Forced to satellite"
}
