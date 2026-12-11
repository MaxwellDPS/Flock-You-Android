package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellTrust
import com.flockyou.service.CellularMonitor
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.signalContentDescription
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.components.sensor.SensorAnomalyCard
import com.flockyou.ui.components.sensor.SensorHeroCard
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import java.util.Locale

// Cards of the Cellular sensor screen (CellularSensorScreen.kt), per Sensor.dc.html. Pure text helpers sit at the
// bottom of the file so they can be unit tested.

private const val CELL_TIME_PATTERN = "MMM d, HH:mm:ss"

// ==================== Connected now ====================

/**
 * The "Connected now" hero: generation badge, network type and operator, the last generation change ("Was 5G 4 min
 * ago"), signal, tower id with new / known / trusted, MCC-MNC, encryption, roaming and LAC / TAC. The untrusted-cell
 * note ([CellTrust.untrustedNote]) sits under the grid. Unknown values read "Unknown". Tapping opens Cell info.
 */
@Composable
internal fun CellularHeroCard(
    cellStatus: CellularMonitor.CellStatus?,
    previousGenerationNote: String?,
    onClick: () -> Unit
) {
    if (cellStatus == null) {
        SensorHeroCard(
            modifier = Modifier.summaryButtonSemantics(
                description = CELL_HERO_NO_CELL_SPOKEN,
                clickLabel = "Open cell info",
                onClick = onClick
            ),
            badge = null,
            badgeTone = null,
            headline = "No serving cell reported",
            supporting = "Waiting for the modem to report the cell your phone is on.",
            fields = listOf(
                "Signal" to CELL_UNKNOWN,
                "Tower" to CELL_UNKNOWN,
                "MCC-MNC" to CELL_UNKNOWN,
                "Encryption" to CELL_UNKNOWN
            ),
            onClick = onClick
        )
        return
    }
    val fields = remember(cellStatus) { cellHeroFields(cellStatus) }
    val untrustedNote = if (cellStatus.isTrustedCell) null else CellTrust.untrustedNote(cellStatus.trustScore)
    // The whole card is spoken as one summary (generation, operator, signal, tower trust, notes) and opens Cell info.
    val spoken = remember(cellStatus, previousGenerationNote, untrustedNote) {
        cellHeroSpokenSummary(cellStatus, previousGenerationNote, untrustedNote)
    }
    SensorHeroCard(
        modifier = Modifier.summaryButtonSemantics(description = spoken, clickLabel = "Open cell info", onClick = onClick),
        badge = cellStatus.networkGeneration.ifBlank { "?" },
        badgeTone = cellGenerationTone(cellStatus.networkGeneration),
        headline = listOf(cellStatus.networkType.cellOrUnknown(), cellStatus.operator.cellOrUnknown()).joinToString(" · "),
        supporting = previousGenerationNote,
        fields = fields,
        onClick = onClick
    ) {
        if (untrustedNote != null) {
            CellNote(icon = Icons.Default.NewReleases, text = untrustedNote, tone = StatusTone.WARNING)
        }
        if (cellStatus.isRoaming) {
            CellNote(icon = Icons.Default.Warning, text = "Roaming on another operator's network", tone = StatusTone.ERROR)
        }
    }
}

@Composable
private fun CellNote(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, tone: StatusTone) {
    val color = tone.color()
    Surface(
        shape = FlockTheme.shapes.sm,
        color = color.tintedContainer(),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FlockTheme.spacing.sm)
            .semantics(mergeDescendants = true) {}
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = color, modifier = Modifier.size(FlockTheme.sizes.iconXs))
            Text(text = text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

// ==================== Status / permission ====================

/**
 * Shown when the sensor cannot work as drawn: missing permission (with a button to the app's settings), an error,
 * a pause by the system, or scanning stopped (with a Start button, the former tab's Start / Stop).
 */
@Composable
internal fun CellularSensorStatusCard(status: SubsystemStatus, isScanning: Boolean, onStartScanning: () -> Unit) {
    val presentation = remember(status) { status.presentation() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            StatusChip(label = presentation.label, tone = presentation.tone)
            val message = when (status) {
                is SubsystemStatus.PermissionDenied ->
                    "Phone state permission (READ_PHONE_STATE) is needed to detect fake cell towers. Missing: ${status.permission}"
                is SubsystemStatus.Error -> "Cellular monitoring stopped with an error: ${presentation.detail}"
                is SubsystemStatus.Paused -> "Paused by the system: ${status.reason}"
                else -> if (!isScanning) "Scanning is stopped, so the cell your phone is on is not being checked." else null
            }
            if (message != null) {
                Text(text = message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            if (status is SubsystemStatus.PermissionDenied) {
                PermissionRecoveryButton()
            } else if (!isScanning) {
                Button(onClick = onStartScanning) { Text("Start scanning") }
            }
        }
    }
}

/** True when [CellularSensorStatusCard] has something to say. Pure. */
internal fun cellularStatusNeedsCard(status: SubsystemStatus, isScanning: Boolean): Boolean =
    status is SubsystemStatus.PermissionDenied || status is SubsystemStatus.Error ||
        status is SubsystemStatus.Paused || !isScanning

/** Opens this app's system settings page, where a denied permission can be granted. */
@Composable
fun PermissionRecoveryButton(
    modifier: Modifier = Modifier,
    text: String = "Grant Permission"
) {
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        },
        modifier = modifier,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary)
    ) {
        Icon(imageVector = Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(text)
    }
}

// ==================== Anomalies ====================

/**
 * One cellular anomaly. Simple: type icon and name, severity, confidence, description, time, signal and network.
 * Technical details always hold the contributing factors and the technical details text; advanced mode adds the
 * anomaly's cell / previous cell / previous signal / previous network / MCC-MNC / location / analysis rows and
 * every other field (manifest 15e).
 */
@Composable
internal fun CellularAnomalyRow(anomaly: CellularMonitor.CellularAnomaly) {
    val advanced = LocalAdvancedMode.current
    val advancedRows: Map<String, Any?> = remember(anomaly, advanced) {
        if (advanced) cellAnomalyAdvancedRows(anomaly) else emptyMap()
    }
    SensorAnomalyCard(
        icon = anomaly.type.icon(),
        title = anomaly.type.displayName,
        severity = anomaly.severity,
        confidence = anomaly.confidence.displayName,
        timestamp = anomaly.timestamp,
        description = anomaly.description,
        subtitle = "${anomaly.signalStrength} dBm · ${anomaly.networkType}",
        contributingFactors = anomaly.contributingFactors,
        technicalDetails = advancedRows,
        technicalText = anomaly.technicalDetails.ifBlank { "No technical details recorded" },
        rawObject = if (advanced) anomaly else null
    )
}

/** Advanced rows of an anomaly that no simple-mode line shows (manifest 15e). Nulls kept. Pure. */
internal fun cellAnomalyAdvancedRows(anomaly: CellularMonitor.CellularAnomaly): Map<String, Any?> = linkedMapOf(
    "Anomaly ID" to anomaly.id,
    "Time" to UiTimeFormat.format(anomaly.timestamp, CELL_TIME_PATTERN),
    "Severity" to anomaly.severity.name,
    "Confidence" to anomaly.confidence.name,
    "Cell ID" to anomaly.cellId?.toString(),
    "Previous cell ID" to anomaly.previousCellId?.toString(),
    "Signal" to "${anomaly.signalStrength} dBm",
    "Previous signal" to anomaly.previousSignalStrength?.let { "$it dBm" },
    "Network" to anomaly.networkType,
    "Previous network" to anomaly.previousNetworkType,
    "MCC-MNC" to anomaly.mccMnc,
    "Location" to cellLocationText(anomaly.latitude, anomaly.longitude),
    "Analysis" to anomaly.analysis
)

// ==================== Recent towers ====================

/**
 * One seen tower: generation, operator, cell id, network type, last signal, seen count and the trusted badge. Tap
 * opens the tower. Technical details (collapsed in simple mode) show MCC / MNC / LAC / TAC, first / last seen, the
 * signal range and location; advanced mode adds every field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CellTowerRow(tower: CellularMonitor.SeenCellTower, onClick: () -> Unit) {
    val spoken = remember(tower) { cellTowerSpokenSummary(tower) }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .clickActionLabel(label = "Open tower detail", onClick = onClick),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            // Header (generation, operator, cell, signal, seen count, trust) read as one sentence; the Technical
            // details expander below stays its own node.
            Column(modifier = Modifier.clearAndSetSemantics { contentDescription = spoken }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CellGenerationPill(tower.networkGeneration)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tower.operator.cellOrUnknown(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Cell ${tower.cellId} · ${tower.networkType.cellOrUnknown()}",
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(text = "${tower.lastSignal} dBm", style = FlockTheme.typography.dataSmall, fontWeight = FontWeight.Bold)
                        Text(
                            text = "Seen ${tower.seenCount}x",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(FlockTheme.spacing.xs))
                if (tower.isTrusted) {
                    StatusChip(label = "Trusted", tone = StatusTone.ACTIVE)
                } else {
                    StatusChip(label = "Learning", tone = StatusTone.INACTIVE)
                }
            }
            TechnicalDetailsSection { advanced ->
                KeyValueRow(label = "MCC", value = tower.mcc.cellOrUnknown())
                KeyValueRow(label = "MNC", value = tower.mnc.cellOrUnknown())
                KeyValueRow(label = "MCC-MNC", value = mccMncText(tower.mcc, tower.mnc))
                KeyValueRow(label = "LAC", value = tower.lac?.toString() ?: CELL_UNKNOWN)
                KeyValueRow(label = "TAC", value = tower.tac?.toString() ?: CELL_UNKNOWN)
                KeyValueRow(label = "First seen", value = UiTimeFormat.format(tower.firstSeen, CELL_TIME_PATTERN))
                KeyValueRow(label = "Last seen", value = UiTimeFormat.format(tower.lastSeen, CELL_TIME_PATTERN))
                KeyValueRow(label = "Signal range", value = "${tower.minSignal} to ${tower.maxSignal} dBm")
                KeyValueRow(label = "Location", value = cellLocationText(tower.latitude, tower.longitude) ?: CELL_UNKNOWN)
                if (advanced) RawFieldsSection(obj = tower, title = "Tower · all fields")
            }
        }
    }
}

// ==================== Generation colours ====================

/** Network generation colour token ("5G" .. "2G"), inactive for anything else. */
@Composable
internal fun cellGenerationColor(generation: String?): Color = when (generation) {
    "5G" -> FlockTheme.colors.network5G
    "4G" -> FlockTheme.colors.network4G
    "3G" -> FlockTheme.colors.network3G
    "2G" -> FlockTheme.colors.network2G
    else -> FlockTheme.colors.statusInactive
}

/** Generation pill ("5G", "2G"): the generation colour on its tinted container. */
@Composable
internal fun CellGenerationPill(generation: String) {
    val color = cellGenerationColor(generation)
    Surface(shape = FlockTheme.shapes.sm, color = color.tintedContainer()) {
        Text(
            text = generation.ifBlank { "?" },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs)
        )
    }
}

// ==================== Pure helpers ====================

internal fun String?.cellOrUnknown(): String = if (this.isNullOrBlank()) CELL_UNKNOWN else this

/** Tone of the hero's generation badge: 2G is weak (error), 3G a warning, 4G / 5G fine. Pure. */
internal fun cellGenerationTone(generation: String?): StatusTone = when (generation) {
    "2G" -> StatusTone.ERROR
    "3G" -> StatusTone.WARNING
    "4G", "5G" -> StatusTone.ACTIVE
    else -> StatusTone.INACTIVE
}

/** "new" (first visit), "known" (seen, not yet trusted) or "trusted", from the trust score. Pure. */
internal fun towerTrustWord(isTrusted: Boolean, trustScore: Int): String = when {
    isTrusted || trustScore >= CellTrust.TRUSTED_SCORE -> "trusted"
    trustScore <= 10 -> "new"
    else -> "known"
}

/** "310-260", or "Unknown" when either half is missing. Pure. */
internal fun mccMncText(mcc: String?, mnc: String?): String =
    if (mcc.isNullOrBlank() || mnc.isNullOrBlank()) CELL_UNKNOWN else "$mcc-$mnc"

/**
 * Encryption of the serving cell: the modem's report when it gives one, otherwise inferred from the generation
 * (2G ciphers are breakable). Pure.
 */
internal fun cellEncryptionText(encryption: String?, generation: String?): String = when {
    !encryption.isNullOrBlank() -> "$encryption (modem)"
    generation == "2G" -> "Weak (2G, inferred)"
    generation == "3G" -> "Standard (3G, inferred)"
    generation == "4G" || generation == "5G" -> "Strong ($generation, inferred)"
    else -> CELL_UNKNOWN
}

/** "47.606200, -122.332100", or null without a fix. Pure. */
internal fun cellLocationText(latitude: Double?, longitude: Double?): String? =
    if (latitude == null || longitude == null) null
    else String.format(Locale.US, "%.6f, %.6f", latitude, longitude)

/** The hero's field grid. Pure. */
internal fun cellHeroFields(cell: CellularMonitor.CellStatus): List<Pair<String, String?>> = listOf(
    "Signal" to "${cell.signalStrength} dBm · ${cell.signalBars}/4 bars",
    "Tower" to "${cell.cellId.cellOrUnknown()} · ${towerTrustWord(cell.isTrustedCell, cell.trustScore)}",
    "MCC-MNC" to mccMncText(cell.mcc, cell.mnc),
    "Encryption" to cellEncryptionText(cell.encryption, cell.networkGeneration),
    "Roaming" to if (cell.isRoaming) "Yes" else "No",
    "LAC / TAC" to "${cell.lac?.toString() ?: CELL_UNKNOWN} / ${cell.tac?.toString() ?: CELL_UNKNOWN}"
)

/**
 * "Was 5G 4 min ago": the newest event that moved the phone onto its current generation from another one, or null.
 * [events] newest first, as the monitor keeps them. Pure.
 */
internal fun previousGenerationNote(
    events: List<CellularMonitor.CellularEvent>,
    currentGeneration: String?,
    now: Long
): String? {
    if (currentGeneration.isNullOrBlank()) return null
    val change = events.firstOrNull { event ->
        val previous = event.previousNetworkGeneration
        !previous.isNullOrBlank() && previous != currentGeneration &&
            (event.networkGeneration == null || event.networkGeneration == currentGeneration)
    } ?: return null
    val ago = sensorRelativeTime(change.timestamp, now).let { if (it == "Just now") "just now" else it }
    return "Was ${change.previousNetworkGeneration} $ago"
}

/** Towers seen in the last 24 hours and how many of them were first seen then. Pure. */
internal fun towers24hCounts(towers: List<CellularMonitor.SeenCellTower>, now: Long): Pair<Int, Int> {
    val since = now - 24 * 60 * 60 * 1000L
    var seen = 0
    var new = 0
    for (t in towers) {
        if (t.lastSeen >= since) seen++
        if (t.firstSeen >= since) new++
    }
    return seen to new
}

/** Threat level for the alert banner: the newest anomaly's severity, at least MEDIUM. Pure. */
internal fun cellularBannerLevel(newestAnomaly: CellularMonitor.CellularAnomaly?): ThreatLevel {
    val level = newestAnomaly?.severity ?: return ThreatLevel.MEDIUM
    return if (level.severity >= ThreatLevel.MEDIUM.severity) level else ThreatLevel.MEDIUM
}

// ==================== TalkBack helpers ====================

/** Spoken when the modem has not reported a serving cell yet. */
private const val CELL_HERO_NO_CELL_SPOKEN =
    "Connected now: no serving cell reported. Waiting for the modem to report the cell your phone is on."

/**
 * Gives an existing click (Card onClick, SensorLinkRow) a spoken action, "Double-tap to [label]", without changing
 * the click itself. The outer semantics win over the inner clickable's unlabelled action.
 */
internal fun Modifier.clickActionLabel(label: String, onClick: () -> Unit): Modifier {
    val action = onClick
    return semantics { this.onClick(label = label, action = { action(); true }) }
}

/**
 * One button node spoken as [description]: the children (badge, field grid, notes) are not read separately. For
 * cards whose content is fully covered by the summary; the click keeps working for touch.
 */
internal fun Modifier.summaryButtonSemantics(description: String, clickLabel: String, onClick: () -> Unit): Modifier {
    val action = onClick
    return clearAndSetSemantics {
        contentDescription = description
        role = Role.Button
        this.onClick(label = clickLabel, action = { action(); true })
    }
}

/** Spoken signal of a cellular dBm level, with cellular thresholds ("Signal -95 dBm, Good"). Pure. */
internal fun cellSignalSpoken(dbm: Int?): String =
    if (dbm == null) "Signal unknown" else signalContentDescription(signalReading(DetectionProtocol.CELLULAR, dbm))

/**
 * The "Connected now" card as one sentence: generation, network type and operator, the last generation change,
 * signal, tower id with new / known / trusted, MCC-MNC, encryption, roaming, LAC / TAC and the notes. Pure.
 */
internal fun cellHeroSpokenSummary(
    cell: CellularMonitor.CellStatus,
    previousGenerationNote: String?,
    untrustedNote: String?
): String = buildList {
    add("Connected now: ${cell.networkGeneration.cellOrUnknown()}, ${cell.networkType.cellOrUnknown()}, ${cell.operator.cellOrUnknown()}")
    if (!previousGenerationNote.isNullOrBlank()) add(previousGenerationNote)
    add("${cellSignalSpoken(cell.signalStrength)}, ${cell.signalBars} of 4 bars")
    add("Tower ${cell.cellId.cellOrUnknown()}, ${towerTrustWord(cell.isTrustedCell, cell.trustScore)}")
    add("MCC-MNC ${mccMncText(cell.mcc, cell.mnc)}")
    add("Encryption ${cellEncryptionText(cell.encryption, cell.networkGeneration)}")
    add(if (cell.isRoaming) "Roaming on another operator's network" else "Not roaming")
    add("LAC ${cell.lac?.toString() ?: CELL_UNKNOWN}, TAC ${cell.tac?.toString() ?: CELL_UNKNOWN}")
    if (!untrustedNote.isNullOrBlank()) add(untrustedNote)
}.joinToString(". ")

/** One recent-tower row as one sentence: generation, operator, cell, network type, signal, seen count, trust. Pure. */
internal fun cellTowerSpokenSummary(tower: CellularMonitor.SeenCellTower): String = buildList {
    add("${tower.networkGeneration.ifBlank { "Unknown generation" }} tower, ${tower.operator.cellOrUnknown()}")
    add("Cell ${tower.cellId}, ${tower.networkType.cellOrUnknown()}")
    add(cellSignalSpoken(tower.lastSignal))
    add(if (tower.seenCount == 1) "Seen once" else "Seen ${tower.seenCount} times")
    add(if (tower.isTrusted) "Trusted" else "Learning, not trusted yet")
}.joinToString(". ")
