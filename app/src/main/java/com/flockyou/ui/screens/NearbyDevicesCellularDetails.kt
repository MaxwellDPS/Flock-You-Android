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
import androidx.compose.ui.Modifier
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/*
 * "Technical details" sections of the Nearby > Cell segment (split from NearbyDevicesCellularTab.kt).
 * Each lists the bespoke rows, then a RawFieldsSection over the whole object without the keys shown above it, so
 * a field without a bespoke row (e.g. CellularAnomaly.analysis) is still rendered in advanced mode.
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
        KeyValueRow("Cell ID", cellStatus.cellId)
        KeyValueRow("Trust score", "${cellStatus.trustScore} / 100")
        KeyValueRow("Trust", if (cellStatus.isTrustedCell) "Trusted" else "Learning")
        if (advanced) {
            KeyValueRow("Location", cellLatLon6(cellStatus.latitude, cellStatus.longitude))
            KeyValueRow("PCI", cellStatus.pci?.toString())
            KeyValueRow("ARFCN", cellArfcnText(cellStatus.arfcn, cellStatus.arfcnKind))
            KeyValueRow("Bands", cellStatus.bands)
            KeyValueRow("Bandwidth", cellKhz(cellStatus.bandwidthKhz))
            KeyValueRow("RSRP", cellDbm(cellStatus.rsrp))
            KeyValueRow("RSRQ", cellDb(cellStatus.rsrq))
            KeyValueRow("SINR", cellDb(cellStatus.sinr))
            KeyValueRow("Timing advance", cellStatus.timingAdvance?.toString())
            KeyValueRow("ASU", cellStatus.asu?.toString())
            KeyValueRow("Encryption", cellStatus.encryption)
            KeyValueRow("SIM slot", cellStatus.simSlot?.toString())
            RawFieldsSection(obj = cellStatus, title = "Other fields", excludeKeys = CURRENT_CELL_SHOWN_KEYS)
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
        KeyValueRow("Confidence", anomaly.confidence.displayName)
        KeyValueRow(
            "Contributing factors",
            anomaly.contributingFactors.takeIf { it.isNotEmpty() }?.joinToString("\n") { "• $it" },
            mono = false
        )
        KeyValueRow("Technical details", anomaly.technicalDetails, mono = false)
        KeyValueRow("Cell ID", anomaly.cellId?.toString())
        KeyValueRow("Previous cell ID", anomaly.previousCellId?.toString())
        KeyValueRow("Signal", cellDbm(anomaly.signalStrength))
        KeyValueRow("Previous signal", cellDbm(anomaly.previousSignalStrength))
        KeyValueRow("Network type", anomaly.networkType)
        KeyValueRow("Previous network type", anomaly.previousNetworkType)
        KeyValueRow("MCC-MNC", anomaly.mccMnc)
        KeyValueRow("Location", cellLatLon6(anomaly.latitude, anomaly.longitude))
        KeyValueRow("Time", nearbyDateTime(anomaly.timestamp))
        KeyValueRow("Anomaly ID", anomaly.id)
        // The fallback renders `analysis` (every key of CellularAnomalyAnalysis) and anything added later.
        RawFieldsSection(obj = anomaly, title = "Other fields", excludeKeys = ANOMALY_SHOWN_KEYS)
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
        KeyValueRow("Cell ID", tower.cellId)
        KeyValueRow("Network type", tower.networkType)
        KeyValueRow("Trust", if (tower.isTrusted) "Trusted" else "Learning")
        KeyValueRow("Signal range", "${tower.minSignal} to ${tower.maxSignal} dBm")
        KeyValueRow("Last signal", cellDbm(tower.lastSignal))
        KeyValueRow("Seen", "${tower.seenCount}x")
        KeyValueRow("First seen", nearbyDateTime(tower.firstSeen))
        KeyValueRow("Last seen", nearbyDateTime(tower.lastSeen))
        KeyValueRow("RAT", tower.rat)
        KeyValueRow("PCI", tower.pci?.toString())
        KeyValueRow("PSC", tower.psc?.toString())
        KeyValueRow("ARFCN", cellArfcnText(tower.arfcn, tower.arfcnKind))
        KeyValueRow("Bands", tower.bands)
        KeyValueRow("Bandwidth", cellKhz(tower.bandwidthKhz))
        KeyValueRow("RSRP", cellDbm(tower.lastRsrp))
        KeyValueRow("RSRQ", cellDb(tower.lastRsrq))
        KeyValueRow("SINR", cellDb(tower.lastSinr))
        KeyValueRow("Timing advance", tower.lastTimingAdvance?.toString())
        KeyValueRow("Encryption", tower.encryption)
        KeyValueRow("SIM slot", tower.simSlot?.toString())
        KeyValueRow("Subscription ID", tower.subscriptionId?.toString())
        KeyValueRow("Location", cellLatLon6(tower.latitude, tower.longitude))
        RawFieldsSection(obj = tower, title = "Other fields", excludeKeys = TOWER_SHOWN_KEYS)
    }
    if (onNavigate != null && Route.isValidCellId(tower.cellId)) {
        CellNavLinkButton("Open tower") { onNavigate(Route.CellTower(tower.cellId)) }
    }
}
