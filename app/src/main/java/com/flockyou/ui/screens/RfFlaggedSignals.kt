package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.accessibleClickable
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.components.severityStripe
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme

/*
 * "Flagged signals" rows of the RF sensor screen (Rf.dc.html): severity stripe, title, one supporting line and a
 * severity badge. Tapping a row opens its details in place: confidence, description, and a "Technical details"
 * section with every field the old anomaly / drone cards showed. Rows and their technical details start collapsed in
 * both modes; advanced mode adds the raw fields of the source object.
 */

/** Short confidence word of an anomaly ("High" from "High - ..."). */
internal fun rfConfidenceShort(confidence: RfSignalAnalyzer.AnomalyConfidence): String =
    confidence.displayName.substringBefore(" -")

/** One RF anomaly as a flagged-signal row. */
@Composable
internal fun RfFlaggedAnomalyRow(anomaly: RfSignalAnalyzer.RfAnomaly) {
    val timeText = remember(anomaly.timestamp) { sensorRelativeTime(anomaly.timestamp, System.currentTimeMillis()) }
    val confidence = rfConfidenceShort(anomaly.confidence)
    val details = remember(anomaly) {
        flattenRawFields(
            linkedMapOf<String, Any?>(
                "Anomaly id" to anomaly.id,
                "Type" to anomaly.type.displayName,
                "Confidence" to anomaly.confidence.displayName,
                "Severity" to anomaly.severity.name,
                "Time" to UiTimeFormat.format(anomaly.timestamp, RF_DATE_TIME_PATTERN),
                "Location" to rfLocationText(anomaly.latitude, anomaly.longitude),
                "Hidden in simple mode" to if (anomaly.isAdvancedOnly) "Yes" else "No"
            )
        )
    }
    RfFlaggedRow(
        level = anomaly.severity,
        icon = anomaly.type.icon(),
        title = anomaly.displayName,
        subtitle = "$confidence confidence · $timeText",
        advancedLine = if (anomaly.isAdvancedOnly) "Advanced only · ${anomaly.type.displayName}" else null
    ) {
        Text(
            text = "Confidence: $confidence",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = anomaly.description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        TechnicalDetailsSection { advanced ->
            if (anomaly.contributingFactors.isNotEmpty()) {
                FlagSubheading("Contributing factors")
                anomaly.contributingFactors.forEach { factor ->
                    Text(
                        text = "• $factor",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (anomaly.technicalDetails.isNotBlank()) {
                FlagSubheading("Details")
                Text(
                    text = anomaly.technicalDetails,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            details.forEach { row -> KeyValueRow(label = row.key, value = row.value) }
            if (advanced) RawFieldsSection(obj = anomaly)
        }
    }
}

/** One detected drone as a flagged-signal row (INFO). */
@Composable
internal fun RfFlaggedDroneRow(drone: RfSignalAnalyzer.DroneInfo) {
    RfFlaggedRow(
        level = ThreatLevel.INFO,
        icon = Icons.Filled.FlightTakeoff,
        title = "Drone · ${drone.manufacturer}",
        subtitle = "${drone.ssid} · ${drone.estimatedDistance} · ${drone.rssi} dBm",
        advancedLine = "BSSID ${drone.bssid} · seen ${drone.seenCount}×"
    ) {
        TechnicalDetailsSection { advanced ->
            KeyValueRow(label = "Manufacturer", value = drone.manufacturer, mono = false)
            KeyValueRow(label = "SSID", value = drone.ssid)
            KeyValueRow(label = "Estimated distance", value = drone.estimatedDistance, mono = false)
            KeyValueRow(label = "BSSID", value = drone.bssid)
            KeyValueRow(label = "First seen", value = UiTimeFormat.format(drone.firstSeen, RF_TIME_PATTERN))
            KeyValueRow(label = "Last seen", value = UiTimeFormat.format(drone.lastSeen, RF_TIME_PATTERN))
            KeyValueRow(label = "Times seen", value = drone.seenCount.toString())
            KeyValueRow(label = "Signal strength", value = "${drone.rssi} dBm")
            KeyValueRow(label = "Location", value = rfLocationText(drone.latitude, drone.longitude))
            if (advanced) RawFieldsSection(obj = drone)
        }
    }
}

/**
 * The row frame: stripe in the level's colour, type icon, title, supporting line, [ThreatBadge]. In advanced mode
 * [advancedLine] (identifiers) is shown under the supporting line. The row starts collapsed in both modes.
 */
@Composable
private fun RfFlaggedRow(
    level: ThreatLevel,
    icon: ImageVector,
    title: String,
    subtitle: String,
    advancedLine: String?,
    details: @Composable () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        // The whole card toggles (inside the Surface, so the ripple is clipped to its shape). TalkBack reads the
        // title, supporting line and level as one button with "Expanded" / "Collapsed" and a "show details" action.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .accessibleClickable(onClickLabel = if (expanded) "hide details" else "show details") {
                    expanded = !expanded
                }
                .expandableSemantics(expanded)
                .severityStripe(level.toColor(), FlockTheme.sizes.severityStripe)
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = FlockTheme.sizes.rowMinHeight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = level.toColor(),
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (advanced && advancedLine != null) {
                        Text(
                            text = advancedLine,
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                ThreatBadge(threatLevel = level)
            }
            if (expanded) {
                // Its own node, so the opened details are not folded into the row's button label.
                Column(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) { details() }
            }
        }
    }
}

@Composable
private fun FlagSubheading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = FlockTheme.spacing.xs)
    )
}
