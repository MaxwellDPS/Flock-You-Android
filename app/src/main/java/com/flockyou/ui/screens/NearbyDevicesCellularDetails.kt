package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/*
 * "Technical details" sections of the Nearby > Cell segment (split from NearbyDevicesCellularTab.kt).
 * Advanced mode shows visual groups (trust and signal gauges, before -> now chains, sighting span, identifiers),
 * then a folded RawFieldsSection over the whole object without the keys shown above it, so a field without a
 * bespoke row (e.g. CellularAnomaly.analysis) is still rendered. The groups are pure (NearbyCellularGroupsTest).
 */

/** The Cellular sensor screen (every anomaly, serving cell with all fields, tower list). */
internal val NearbyCellularSensorRoute: Route = Route.ProtectionSensor(ProtectionSensors.CELLULAR)

/** Keys of [CellularMonitor.CellStatus] that have a row on the current-cell card or in its technical details. */
private val CURRENT_CELL_SHOWN_KEYS = setOf(
    "cellId", "lac", "tac", "mcc", "mnc", "operator", "networkType", "networkGeneration",
    "signalStrength", "signalBars", "isTrustedCell", "trustScore", "isRoaming", "latitude", "longitude",
    "pci", "arfcn", "arfcnKind", "bands", "bandwidthKhz", "rsrp", "rsrq", "sinr", "timingAdvance",
    "asu", "encryption", "simSlot"
)

/** Keys of [CellularMonitor.CellularAnomaly] that have a row on the anomaly card or in its technical details. */
private val ANOMALY_SHOWN_KEYS = setOf(
    "id", "timestamp", "type", "severity", "confidence", "description", "technicalDetails",
    "cellId", "previousCellId", "signalStrength", "previousSignalStrength", "networkType",
    "previousNetworkType", "mccMnc", "latitude", "longitude", "contributingFactors"
)

/** Keys of [CellularMonitor.SeenCellTower] that have a row on the tower card or in its technical details. */
private val TOWER_SHOWN_KEYS = setOf(
    "cellId", "lac", "tac", "mcc", "mnc", "operator", "networkType", "networkGeneration",
    "firstSeen", "lastSeen", "seenCount", "minSignal", "maxSignal", "lastSignal", "latitude", "longitude",
    "isTrusted", "pci", "psc", "arfcn", "arfcnKind", "bands", "bandwidthKhz", "simSlot", "subscriptionId",
    "lastRsrp", "lastRsrq", "lastSinr", "lastTimingAdvance", "encryption", "rat"
)

private fun cellLatLon6(lat: Double?, lon: Double?): String? =
    if (lat != null && lon != null) String.format(Locale.US, "%.6f, %.6f", lat, lon) else null

private fun cellArfcnText(arfcn: Int?, kind: String?): String? =
    arfcn?.let { if (kind.isNullOrBlank()) it.toString() else "$it ($kind)" }

private fun cellDbm(value: Int?): String? = value?.let { "$it dBm" }
private fun cellDb(value: Int?): String? = value?.let { "$it dB" }
private fun cellKhz(value: Int?): String? = value?.let { "$it kHz" }

@Composable
private fun CellNavLinkButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            modifier = Modifier.size(FlockTheme.sizes.iconXs)
        )
        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
        Text(text = label)
    }
}

/**
 * Technical details of the serving cell: trust score (TD in simple mode), location and the radio fields, then
 * every other [CellularMonitor.CellStatus] key. [onNavigate] (when wired) adds a link to the Cellular sensor.
 */
@Composable
internal fun NearbyCurrentCellTechnicalDetails(
    cellStatus: CellularMonitor.CellStatus,
    onNavigate: ((Route) -> Unit)?
) {
    TechnicalDetailsSection(title = "Technical details") { advanced ->
        if (advanced) {
            val groups = remember(cellStatus) { nearbyCurrentCellGroups(cellStatus) }
            TechGroups(groups)
            RawFieldsSection(
                obj = cellStatus,
                title = "Other fields",
                excludeKeys = CURRENT_CELL_SHOWN_KEYS,
                initiallyExpanded = false
            )
        } else {
            KeyValueRow("Cell ID", cellStatus.cellId)
            KeyValueRow("Trust score", "${cellStatus.trustScore} / 100")
            KeyValueRow("Trust", if (cellStatus.isTrustedCell) "Trusted" else "Learning")
        }
        if (onNavigate != null) {
            CellNavLinkButton("Open Cellular sensor") { onNavigate(NearbyCellularSensorRoute) }
        }
    }
}

/** Technical details of one cellular anomaly (advanced mode only; simple mode keeps the card as drawn). */
@Composable
internal fun NearbyAnomalyTechnicalDetails(anomaly: CellularMonitor.CellularAnomaly) {
    TechnicalDetailsSection(visibleInSimpleMode = false) { _ ->
        val groups = remember(anomaly) { nearbyAnomalyGroups(anomaly) }
        TechGroups(groups)
        // The fallback renders `analysis` (every key of CellularAnomalyAnalysis) and anything added later.
        RawFieldsSection(obj = anomaly, title = "Other fields", excludeKeys = ANOMALY_SHOWN_KEYS, initiallyExpanded = false)
    }
}

/**
 * Technical details of a seen tower, shown inside the expanded tower card in advanced mode, plus an
 * "Open tower" link to [Route.CellTower] (both modes) when [onNavigate] is wired and the id is valid.
 */
@Composable
internal fun NearbyTowerTechnicalDetails(
    tower: CellularMonitor.SeenCellTower,
    onNavigate: ((Route) -> Unit)?
) {
    TechnicalDetailsSection(visibleInSimpleMode = false) { _ ->
        val groups = remember(tower) { nearbyTowerGroups(tower) }
        TechGroups(groups)
        RawFieldsSection(obj = tower, title = "Other fields", excludeKeys = TOWER_SHOWN_KEYS, initiallyExpanded = false)
    }
    if (onNavigate != null && Route.isValidCellId(tower.cellId)) {
        CellNavLinkButton("Open tower") { onNavigate(Route.CellTower(tower.cellId)) }
    }
}

// region Groups (pure)

private fun cellRadioReadings(rsrp: Int?, rsrq: Int?, sinr: Int?): List<RadioTechReading> = listOf(
    RadioTechReading("RSRP", rsrp, cellDbm(rsrp)),
    RadioTechReading("RSRQ", rsrq, cellDb(rsrq), radioTechRsrqBands),
    RadioTechReading("SINR", sinr, cellDb(sinr), radioTechSinrBands)
)

/** Advanced Technical details of the serving cell: trust, identity, radio and signal quality. */
internal fun nearbyCurrentCellGroups(cell: CellularMonitor.CellStatus): List<TechGroup> = listOf(
    TechGroup(
        "Can you trust this cell?",
        listOf(
            radioTechTrustGauge("Trust score", cell.trustScore, "${cell.trustScore} / 100"),
            TechBlock.Stats(
                listOf(
                    TechStat(
                        "Trust",
                        if (cell.isTrustedCell) "Trusted" else "Learning",
                        if (cell.isTrustedCell) TechTone.GOOD else TechTone.MEDIUM
                    ),
                    TechStat("Encryption", radioTechValue(cell.encryption))
                )
            )
        )
    ),
    TechGroup(
        "Which cell is it?",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat("Bands", radioTechValue(cell.bands)),
                    TechStat("Bandwidth", radioTechValue(cellKhz(cell.bandwidthKhz)))
                )
            ),
            TechBlock.Fields(
                listOf(
                    "Cell ID" to cell.cellId,
                    "PCI" to cell.pci?.toString(),
                    "ARFCN" to cellArfcnText(cell.arfcn, cell.arfcnKind),
                    "SIM slot" to cell.simSlot?.toString(),
                    "Location" to cellLatLon6(cell.latitude, cell.longitude)
                )
            )
        )
    ),
    TechGroup(
        "Signal quality",
        radioTechSignalBlocks(cellRadioReadings(cell.rsrp, cell.rsrq, cell.sinr)) + TechBlock.Stats(
            listOf(
                TechStat("Timing advance", radioTechValue(cell.timingAdvance?.toString())),
                TechStat("ASU", radioTechValue(cell.asu?.toString()))
            )
        )
    )
)

/**
 * Technical details of a cellular anomaly: how sure it is and why, what changed (cell, network type, signal as
 * before -> now chains), and where and when. The "Cell ID" and "Network type" chains carry the previous value
 * first; with no previous value they hold just the current one.
 */
internal fun nearbyAnomalyGroups(anomaly: CellularMonitor.CellularAnomaly): List<TechGroup> = listOf(
    TechGroup(
        "Why it was flagged",
        listOf(
            TechBlock.Stats(listOf(TechStat("Confidence", anomaly.confidence.displayName, anomaly.severity.techTone()))),
            TechBlock.Bullets("Contributing factors", anomaly.contributingFactors, anomaly.severity.techTone()),
            TechBlock.Note("Technical details", anomaly.technicalDetails.takeIf { it.isNotBlank() })
        )
    ),
    TechGroup(
        "What changed?",
        buildList {
            add(
                TechBlock.Chain(
                    "Cell ID",
                    listOfNotNull(anomaly.previousCellId?.toString(), radioTechValue(anomaly.cellId?.toString())),
                    if (anomaly.previousCellId != null) anomaly.severity.techTone() else TechTone.NEUTRAL
                )
            )
            add(
                TechBlock.Chain(
                    "Network type",
                    listOfNotNull(anomaly.previousNetworkType?.takeIf { it.isNotBlank() }, radioTechValue(anomaly.networkType)),
                    if (anomaly.previousNetworkType != null) anomaly.severity.techTone() else TechTone.NEUTRAL
                )
            )
            addAll(
                radioTechSignalBlocks(
                    listOf(
                        RadioTechReading("Signal", anomaly.signalStrength, cellDbm(anomaly.signalStrength)),
                        RadioTechReading("Previous signal", anomaly.previousSignalStrength, cellDbm(anomaly.previousSignalStrength))
                    )
                )
            )
        }
    ),
    TechGroup(
        "Where and when",
        listOf(
            TechBlock.Fields(
                listOf(
                    "MCC-MNC" to anomaly.mccMnc,
                    "Location" to cellLatLon6(anomaly.latitude, anomaly.longitude),
                    "Time" to nearbyDateTime(anomaly.timestamp),
                    "Anomaly ID" to anomaly.id
                )
            )
        )
    )
)

/** Technical details of a seen tower: trust and sightings, signal (last, range, quality), identity. */
internal fun nearbyTowerGroups(tower: CellularMonitor.SeenCellTower): List<TechGroup> = listOf(
    TechGroup(
        "Have you seen it before?",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat("Trust", if (tower.isTrusted) "Trusted" else "Learning", if (tower.isTrusted) TechTone.GOOD else TechTone.MEDIUM),
                    TechStat("Seen", "${tower.seenCount}x")
                )
            ),
            TechBlock.Span(
                "First seen",
                nearbyDateTime(tower.firstSeen),
                "Last seen",
                nearbyDateTime(tower.lastSeen),
                sightingSpanText(tower.firstSeen, tower.lastSeen)
            )
        )
    ),
    TechGroup(
        "Signal",
        radioTechSignalBlocks(
            listOf(RadioTechReading("Last signal", tower.lastSignal, cellDbm(tower.lastSignal))) +
                cellRadioReadings(tower.lastRsrp, tower.lastRsrq, tower.lastSinr)
        ) + TechBlock.Stats(
            listOf(
                TechStat("Signal range", "${tower.minSignal} to ${tower.maxSignal} dBm"),
                TechStat("Timing advance", radioTechValue(tower.lastTimingAdvance?.toString()))
            )
        )
    ),
    TechGroup(
        "Which tower is it?",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat("Network type", radioTechValue(tower.networkType)),
                    TechStat("RAT", radioTechValue(tower.rat)),
                    TechStat("Bands", radioTechValue(tower.bands)),
                    TechStat("Bandwidth", radioTechValue(cellKhz(tower.bandwidthKhz))),
                    TechStat("Encryption", radioTechValue(tower.encryption))
                )
            ),
            TechBlock.Fields(
                listOf(
                    "Cell ID" to tower.cellId,
                    "PCI" to tower.pci?.toString(),
                    "PSC" to tower.psc?.toString(),
                    "ARFCN" to cellArfcnText(tower.arfcn, tower.arfcnKind),
                    "SIM slot" to tower.simSlot?.toString(),
                    "Subscription ID" to tower.subscriptionId?.toString(),
                    "Location" to cellLatLon6(tower.latitude, tower.longitude)
                )
            )
        )
    )
)

// endregion
