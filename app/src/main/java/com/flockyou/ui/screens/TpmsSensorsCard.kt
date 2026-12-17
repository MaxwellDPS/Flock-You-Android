package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.tpms.TpmsOwnership
import com.flockyou.detection.tpms.TpmsSensorRecord
import com.flockyou.detection.tpms.TpmsSensorView
import com.flockyou.detection.tpms.TpmsUiState
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.sensor.diagnosticsTime
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.ui.theme.FlockTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

// Tyre pressure sensors (TPMS) heard by the Flipper's Sub-GHz scanner, as lazy items of the Flipper section:
// a summary item, one item per sensor (with "Mine" / "Not mine"), and a footer (show all, forget all).

/**
 * TPMS items (keys "flipper-tpms-*").
 *
 * @param rows the sensors to show, in the monitor's order (already collapsed or not by the caller)
 * @param advanced advanced mode: every sensor is listed and each row shows its technical details expanded
 */
internal fun LazyListScope.tpmsSensorItems(
    tpms: TpmsUiState,
    rows: List<TpmsSensorView>,
    advanced: Boolean,
    showAll: Boolean,
    collapsedRows: Int,
    onToggleShowAll: () -> Unit,
    onMarkMine: (String) -> Unit,
    onMarkNotMine: (String) -> Unit,
    onRequestClear: () -> Unit
) {
    item(key = "flipper-tpms-summary", contentType = "flipper-tpms-summary") {
        TpmsSummaryCard(tpms)
    }
    items(rows, key = { "flipper-tpms-${it.record.sensorId}" }, contentType = { "flipper-tpms-row" }) { sensor ->
        TpmsSensorRow(sensor, onMarkMine, onMarkNotMine)
    }
    if (tpms.sensors.isNotEmpty()) {
        item(key = "flipper-tpms-footer", contentType = "flipper-tpms-footer") {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!advanced && tpms.sensors.size > collapsedRows) {
                    TextButton(onClick = onToggleShowAll, modifier = Modifier.expandableSemantics(showAll)) {
                        Text(if (showAll) "Show fewer" else "Show all ${tpms.sensors.size}")
                    }
                }
                Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onRequestClear) { Text("Forget all") }
                }
            }
        }
    }
}

/** What the list means, sensor and own-sensor counts, and (Technical details) trips, frames and location. */
@Composable
private fun TpmsSummaryCard(state: TpmsUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            SectionHeader(title = "Tyre sensors (TPMS)", icon = Icons.Filled.DirectionsCar)
            Text(
                text = when {
                    !state.enabled ->
                        "Vehicle following detection is off. Turn on " +
                            "\"Vehicle Following (TPMS)\" in Detection Settings > RF (the RF master " +
                            "switch is not needed for Flipper findings)."
                    state.sensors.isEmpty() ->
                        "No tyre sensors received yet. Sensors transmit every 30-90 s while a " +
                            "vehicle moves and reach about 10-40 m; the Flipper only hears them while " +
                            "it is listening on their band (315 / 433 MHz), and only on firmware " +
                            "that decodes TPMS."
                    else ->
                        "${state.sensors.size} sensors seen, ${state.ownSensorCount} marked as your " +
                            "vehicle. The same foreign sensor at several places along your route is " +
                            "reported as a possible tail."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.enabled && state.framesReceived > 0 && !state.hasLocation) {
                Text(
                    text = "No current position: sensors are counted, but following cannot be judged " +
                        "without location.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (state.sensors.isNotEmpty()) {
                KeyValueRow(label = "Sensors seen", value = state.sensors.size.toString())
                KeyValueRow(label = "Marked as yours", value = state.ownSensorCount.toString())
                Text(
                    text = "Mark your own vehicle's sensors as \"Mine\" so they are never reported as a tail.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TechnicalDetailsSection { advanced ->
                if (advanced) {
                    val groups = remember(state) { tpmsSummaryGroups(state) }
                    TechGroups(groups)
                    RawFieldsSection(
                        obj = state,
                        title = "All TPMS fields",
                        excludeKeys = setOf("sensors"),
                        initiallyExpanded = false
                    )
                } else {
                    KeyValueRow(label = "Trips observed", value = state.tripsObserved.toString())
                    KeyValueRow(label = "Frames received", value = state.framesReceived.toString())
                    KeyValueRow(label = "Has location", value = if (state.hasLocation) "Yes" else "No")
                }
            }
        }
    }
}

@Composable
private fun TpmsSensorRow(
    sensor: TpmsSensorView,
    onMarkMine: (String) -> Unit,
    onMarkNotMine: (String) -> Unit
) {
    val record = sensor.record
    val assessment = sensor.assessment
    val isOwn = sensor.ownership == TpmsOwnership.OWN_MANUAL || sensor.ownership == TpmsOwnership.OWN_LEARNED

    // A sensor reported as following (and not likely the user's own) carries a severity: the threat badge (glyph +
    // word) and the level's text colour.
    val followingLevel: ThreatLevel? =
        if (!isOwn && assessment.isFollowing && !assessment.ownVehicleCandidate) assessment.threatLevel else null
    val (status, statusColor) = when {
        sensor.ownership == TpmsOwnership.OWN_MANUAL -> "Mine" to MaterialTheme.colorScheme.primary
        sensor.ownership == TpmsOwnership.OWN_LEARNED -> "Mine (learned)" to MaterialTheme.colorScheme.primary
        assessment.isFollowing && assessment.ownVehicleCandidate ->
            "Travelling with you - yours?" to FlockTheme.colors.statusWarning
        assessment.isFollowing -> "Following (${assessment.score}/100)" to assessment.threatLevel.toTextColor()
        sensor.ownership == TpmsOwnership.CANDIDATE ->
            "Heard when you set off" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "Passing" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    // Built once per record change, not on every recomposition.
    val sightingsText = remember(record) {
        "Seen ${record.sightingCount}x at ${record.places.size} " +
            (if (record.places.size == 1) "place" else "places") +
            ", last ${formatTpmsTime(record.lastSeen)}"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, FlockTheme.shapes.md)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            // One node per sensor: id, level, status and sightings; the Mine / Not mine button stays its own node.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = record.sensorId,
                    style = FlockTheme.typography.dataMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    if (followingLevel != null) ThreatBadge(threatLevel = followingLevel, compact = true)
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Text(
                    text = sightingsText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isOwn) {
                TextButton(onClick = { onMarkNotMine(record.sensorId) }) {
                    Text(
                        "Not mine",
                        modifier = Modifier.clearAndSetSemantics {
                            contentDescription = "Mark sensor ${record.sensorId} as not mine"
                        }
                    )
                }
            } else {
                OutlinedButton(onClick = { onMarkMine(record.sensorId) }) {
                    Text(
                        "Mine",
                        modifier = Modifier.clearAndSetSemantics {
                            contentDescription = "Mark sensor ${record.sensorId} as mine"
                        }
                    )
                }
            }
        }

        TechnicalDetailsSection { advanced ->
            if (advanced) {
                val groups = remember(sensor) { tpmsSensorGroups(sensor) }
                TechGroups(groups)
                RawFieldsSection(obj = sensor, title = "All sensor fields", initiallyExpanded = false)
            } else {
                tpmsSensorRows(record).forEach { (label, value) -> KeyValueRow(label = label, value = value) }
            }
        }
    }
}

/** Frequency and last readings of a sensor: the simple-mode rows (and part of the advanced groups' contract). */
internal fun tpmsSensorRows(record: TpmsSensorRecord): List<Pair<String, String?>> = listOf(
    "Protocol" to record.protocol,
    "Frequency" to "%.2f MHz".format(Locale.US, record.frequencyHz / 1_000_000.0),
    "Last pressure" to record.lastPressureKpa?.let { "%.0f kPa".format(Locale.US, it) },
    "Last temperature" to record.lastTemperatureC?.let { "%.0f °C".format(Locale.US, it) }
)

/** Advanced summary: what the TPMS monitor has heard, and whether it can judge following. */
internal fun tpmsSummaryGroups(state: TpmsUiState): List<TechGroup> = listOf(
    TechGroup(
        "What the monitor has heard",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat("Trips observed", state.tripsObserved.toString()),
                    TechStat("Frames received", state.framesReceived.toString())
                )
            ),
            TechBlock.Flags(
                listOf(
                    TechFlag("Has location", state.hasLocation, TechTone.GOOD),
                    TechFlag("Detection enabled", state.enabled, TechTone.GOOD)
                )
            )
        )
    )
)

/**
 * Advanced Technical details of one sensor: its readings and signal, when it was heard, and whether it is
 * following you (score on the risk bands, threat level, encounters, days, reasons). Holds every row the former
 * key/value list showed (TpmsTechGroupsTest).
 */
internal fun tpmsSensorGroups(sensor: TpmsSensorView): List<TechGroup> {
    val record = sensor.record
    val assessment = sensor.assessment
    val tone = assessment.threatLevel.techTone()
    return listOf(
        TechGroup(
            "Sensor",
            listOf(
                TechBlock.Stats(tpmsSensorRows(record).map { (label, value) -> TechStat(label, radioTechValue(value)) }),
                TechBlock.Gauge(
                    "Last RSSI",
                    record.lastRssi.toFloat(),
                    TechBands.rssi.first().from,
                    TechBands.rssi.last().to,
                    "${record.lastRssi} dBm",
                    TechBands.rssi
                ),
                TechBlock.Span(
                    "First seen",
                    radioTechValue(diagnosticsTime(record.firstSeen)),
                    "Last seen",
                    radioTechValue(diagnosticsTime(record.lastSeen)),
                    sightingSpanText(record.firstSeen, record.lastSeen)
                )
            )
        ),
        TechGroup(
            "Is it following you?",
            listOf(
                TechBlock.Gauge("Score", assessment.score.toFloat(), 0f, 100f, "${assessment.score}/100", TechBands.risk),
                TechBlock.Stats(
                    listOf(
                        TechStat("Threat level", assessment.threatLevel.name, tone),
                        TechStat("Ownership", sensor.ownership.name),
                        TechStat("Encounters", assessment.episodes.toString()),
                        TechStat("Days heard", assessment.days.toString())
                    )
                ),
                TechBlock.Bullets("Reasons", assessment.reasons, if (assessment.isFollowing) tone else TechTone.NEUTRAL)
            )
        )
    )
}

/** Locale short date + time; immutable and thread-safe. */
private val SHORT_DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

private fun formatTpmsTime(timestamp: Long): String =
    SHORT_DATE_TIME.withLocale(Locale.getDefault())
        .format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))
