package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.flockyou.shannon.ShannonAnomaly
import com.flockyou.shannon.ShannonDiagStatistics
import com.flockyou.shannon.ShannonSignallingNote
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.sensor.SensorAnomalyCard
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.theme.FlockTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// Sections of the Cell info page (CellInfoScreen.kt). Every item has a stable key and a content type.

internal fun LazyListScope.cellInfoContent(model: CellInfoUiModel, advanced: Boolean) {
    sensorSection(key = "updated", contentType = "subtitle") {
        Text(
            text = model.updatedText ?: "Not updated yet",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    when {
        model.permissionMissing -> sensorSection(key = "permission", contentType = "empty") {
            SensorEmptyState(
                icon = Icons.Filled.LocationOff,
                title = "Permission needed",
                body = "Android only reports cell details to apps holding the location and phone permissions. " +
                    "Grant both in the app's permission settings to see the serving and neighbour cells."
            )
        }
        !model.hasReport -> sensorSection(key = "waiting", contentType = "empty") {
            SensorEmptyState(
                icon = Icons.Filled.CellTower,
                title = "Waiting for the first cell scan",
                body = "Cell details appear here once the cellular monitor has read the modem."
            )
        }
    }

    model.sims.forEach { sim ->
        sensorSection(key = "sim-${sim.key}", contentType = "sim-header") {
            SimHeaderCard(sim = sim, advanced = advanced)
        }
        if (sim.serving.isEmpty()) {
            sensorSection(key = "serving-none-${sim.key}", contentType = "note") {
                NoteText("No serving cell reported for this SIM.")
            }
        }
        sim.serving.forEach { cell ->
            sensorSection(key = cell.key, contentType = "cell-card") {
                CellCard(cell = cell, advanced = advanced)
            }
        }
    }

    if (model.hasReport) {
        sensorSectionHeader(key = "nb-header", title = "Neighbour cells (${model.neighbourCount})")
        if (model.neighbourCount == 0) {
            sensorSection(key = "nb-empty", contentType = "empty") {
                SensorEmptyState(
                    icon = Icons.Filled.SignalCellularOff,
                    title = "No neighbour cells",
                    body = "Your phone reports no neighbour cells. This is common on some devices and networks."
                )
            }
        }
        model.neighbourGroups.forEach { group ->
            sensorSection(key = group.key, contentType = "nb-group") {
                GroupTitle(group.title)
            }
            group.cells.forEach { cell ->
                sensorSection(key = cell.key, contentType = "nb-row") {
                    NeighbourRow(cell = cell, advanced = advanced)
                }
            }
        }
    }

    sensorSectionHeader(key = "shannon-header", title = "Modem diagnostics (Shannon)")
    sensorSection(key = "shannon-status", contentType = "shannon-status") {
        ShannonStatusCard(shannon = model.shannon, advanced = advanced)
    }
    if (advanced) {
        model.shannon.anomalies.forEachIndexed { index, anomaly ->
            sensorSection(key = "shannon-$index-${anomaly.id}", contentType = "shannon-anomaly") {
                ShannonAnomalyItem(anomaly)
            }
        }
    }

    if (advanced) {
        sensorSection(key = "technical", contentType = "technical") {
            TechnicalDetailsSection(visibleInSimpleMode = false, badge = "ADVANCED") { _ ->
                KeyValueRow(label = "Report timestamp", value = model.reportTimestampText)
                KeyValueRow(label = "Report error", value = model.error ?: "None", mono = false)
                KeyValueRow(label = "Permission missing", value = if (model.permissionMissing) "Yes" else "No", mono = false)
                KeyValueRow(label = "SIMs", value = model.sims.size.toString())
                KeyValueRow(label = "Neighbour cells", value = model.neighbourCount.toString())
                if (model.hasReport) {
                    RawFieldsSection(fields = model.reportRaw, title = "Report fields")
                } else {
                    KeyValueRow(label = "Cell info report", value = "Not reported yet", mono = false)
                }
            }
        }
    }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) { content() }
    }
}

@Composable
private fun CardTitle(text: String, icon: ImageVector) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.xs)
            .semantics { heading() }
    )
}

@Composable
private fun NoteText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun FieldRows(fields: List<CellField>) {
    fields.forEach { field -> KeyValueRow(label = field.label, value = field.value, mono = field.mono) }
}

@Composable
private fun SimHeaderCard(sim: SimSectionModel, advanced: Boolean) {
    SectionCard {
        CardTitle(text = sim.title, icon = Icons.Filled.SimCard)
        FieldRows(if (advanced) sim.headerAdvanced else sim.headerSimple)
        if (advanced && sim.otherRaw.isNotEmpty()) {
            RawFieldsSection(fields = sim.otherRaw, title = "Other SIM fields")
        }
    }
}

@Composable
private fun CellCard(cell: CellCardModel, advanced: Boolean) {
    SectionCard {
        CardTitle(text = cell.label, icon = Icons.Filled.CellTower)
        FieldRows(cell.simple)
        if (advanced) CellTechnicalDetails(cell)
    }
}

@Composable
private fun CellTechnicalDetails(cell: CellCardModel) {
    TechnicalDetailsSection(visibleInSimpleMode = false, badge = cell.extras.size.toString()) { _ ->
        FieldRows(cell.extras)
        RawFieldsSection(fields = cell.otherRaw, title = "Other fields")
    }
}

@Composable
private fun NeighbourRow(cell: CellCardModel, advanced: Boolean) {
    ExpandableSection(
        title = cell.summary,
        initiallyExpanded = false,
        icon = Icons.Filled.CellTower
    ) {
        FieldRows(cell.simple)
        if (advanced) CellTechnicalDetails(cell)
    }
}

@Composable
private fun ShannonStatusCard(shannon: ShannonSectionModel, advanced: Boolean) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardTitle(text = "Diag session", icon = Icons.Filled.Memory)
            StatusChip(label = shannon.status.label, tone = shannon.status.tone)
        }
        // The Shannon diag status row is always drawn and announced politely when the session state changes.
        KeyValueRow(
            label = "Status",
            value = shannon.status.label,
            mono = false,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        shannon.status.detail?.let { KeyValueRow(label = "Detail", value = it, mono = false) }
        KeyValueRow(label = "Anomalies", value = shannonAnomalyCountText(shannon.anomalies.size), mono = false)
        if (advanced) {
            shannon.statistics?.let { stats ->
                KeyValueRow(label = "Signalling messages", value = shannonPduCountsText(stats))
                KeyValueRow(label = "Decoded as security-relevant", value = stats.eventsParsed.toString())
                KeyValueRow(
                    label = "Last signalling message",
                    value = shannonLastNasText(stats.lastNasPduAtMs, System.currentTimeMillis()),
                    mono = false
                )
                ShannonSignallingLog(stats)
            }
            TechnicalDetailsSection(visibleInSimpleMode = false, title = "Diag statistics") { _ ->
                val stats = shannon.statistics
                if (stats != null) {
                    RawFieldsSection(obj = stats, title = "All statistics")
                } else {
                    KeyValueRow(label = "Statistics", value = "Not reported", mono = false)
                }
            }
        }
    }
}

/**
 * Advanced mode: every signalling message the decoder acted on, with the rules' verdict, so it
 * is visible why something was or was not reported. Message kinds only, no identities.
 */
@Composable
private fun ShannonSignallingLog(stats: ShannonDiagStatistics) {
    // Null when the statistics came from JSON without the field (Gson does not apply defaults)
    @Suppress("USELESS_CAST", "USELESS_ELVIS")
    val notes = (stats.recentSignalling as List<ShannonSignallingNote>?) ?: emptyList()
    TechnicalDetailsSection(visibleInSimpleMode = false, title = "Signalling log (${notes.size})") { _ ->
        if (notes.isEmpty()) {
            KeyValueRow(label = "Log", value = "No security-relevant message decoded yet", mono = false)
        } else {
            val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
            notes.forEach { note ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(
                        text = "${timeFormat.format(Date(note.timestamp))}  ${note.message}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = note.outcome,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ShannonAnomalyItem(anomaly: ShannonAnomaly) {
    val details = remember(anomaly) {
        linkedMapOf<String, Any?>("id" to anomaly.id, "type" to anomaly.type.name) + anomaly.details
    }
    SensorAnomalyCard(
        icon = Icons.Filled.Memory,
        title = anomaly.type.displayName,
        severity = anomaly.severity.toThreatLevel(),
        confidence = "${(anomaly.confidence * 100).roundToInt()}% confidence",
        timestamp = anomaly.timestamp,
        description = anomaly.description,
        subtitle = "Shannon · ${anomaly.severity.displayName}",
        technicalDetails = details,
        rawObject = anomaly
    )
}
