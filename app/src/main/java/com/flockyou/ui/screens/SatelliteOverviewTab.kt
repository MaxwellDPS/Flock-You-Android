package com.flockyou.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/*
 * Overview tab of the Satellite + GNSS sensor screen, laid out as docs/ui-rework/designs/Satellite.dc.html:
 *
 * 1. Satellite link: two-column grid (Connection, Network, Satellite-capable, Unexpected handoffs; plus signal,
 *    type, the live values of SatelliteLinkExplained.kt and monitoring state when they carry information), each
 *    with one line saying what the value means. Severity badge when a satellite anomaly of MEDIUM or higher was
 *    seen in the last 24 hours.
 * 2. Position (GNSS): fix headline, "N satellites · ±m · N systems", one C/N0 bar per constellation, the
 *    plain-language verdict. Severity badge for spoofing / jamming.
 * 3. What this sensor watches (paragraph).
 * 4. Technical details: collapsed by default in both modes (NTN state, satellite API,
 *    NR-ARFCN, C/N0 spread, clock, raw measurements, with links to the tabs holding every raw field).
 *
 * Every full list (connection history, raw API state, per-satellite table, raw measurements, anomalies) stays on
 * the Satellite link, GNSS and Anomalies tabs.
 */

private const val DAY_MS = 24L * 60 * 60 * 1000

/** C/N0 that fills a constellation bar (dB-Hz). Strong open-sky signals sit around 45-50. */
private const val CN0_FULL_SCALE_DBHZ = 50.0

/** At or above this font scale the link grid uses one column. */
private const val NARROW_GRID_FONT_SCALE = 1.3f

/** Values derived from both slices once per data change (call under `remember`). */
@Immutable
internal data class SatelliteOverviewModel(
    val linkFields: List<SatLinkField>,
    val linkSeverity: ThreatLevel?,
    val fixHeadline: String,
    val fixSupporting: String,
    val constellations: List<GnssConstellationStat>,
    val verdict: String,
    val gnssSeverity: ThreatLevel?,
    val gnssDisabled: Boolean,
    val cn0Variance: Double?,
    val unexpected24h: Int
)

/** Unexpected (wasExpected = false) satellite connection events in the last 24 hours. Pure, for tests. */
internal fun satUnexpectedHandoffs24h(history: List<SatelliteConnectionEvent>, nowMs: Long): Int =
    history.count { !it.wasExpected && nowMs - it.timestamp < DAY_MS }

/** Population variance of the per-satellite C/N0, as the monitor computes it; null under two samples. */
internal fun gnssCn0Variance(satellites: List<SatelliteInfo>): Double? {
    if (satellites.size < 2) return null
    val values = satellites.map { it.cn0DbHz.toDouble() }
    val mean = values.average()
    return values.map { (it - mean) * (it - mean) }.average()
}

/** Builds the overview model. Pure apart from no I/O; [nowMs] is passed in for tests. */
internal fun satelliteOverviewModel(
    sat: SatelliteUiState,
    gnss: GnssUiState,
    advanced: Boolean,
    nowMs: Long
): SatelliteOverviewModel {
    val state = sat.satelliteState
    val connected = state?.isConnected == true
    val unexpected = satUnexpectedHandoffs24h(sat.history, nowMs)

    val linkFields = buildList {
        add(
            SatLinkField(
                label = "Connection",
                value = if (connected) "Connected" else "Not connected",
                note = if (connected) {
                    "Your phone is linked to a satellite instead of a ground tower."
                } else {
                    "No satellite link right now."
                }
            )
        )
        val groundName = state?.terrestrial?.networkName
        add(
            when {
                connected && state != null -> SatLinkField(
                    label = "Network",
                    value = state.networkName ?: satConnectionTypeLabel(state.connectionType),
                    note = "The name the satellite network gives itself."
                )
                // No operator name or PLMN could be read (no service, or no phone permission): unknown, not terrestrial
                state?.observation?.let { it.evaluated && !it.operatorInfoReadable } == true -> SatLinkField(
                    label = "Network",
                    value = "Not readable",
                    note = "No network name could be read: no service, or the phone permission is missing."
                )
                groundName != null -> SatLinkField("Network", groundName, "Ground towers (terrestrial).")
                else -> SatLinkField("Network", "Terrestrial", "Ground towers, the normal mobile network.")
            }
        )
        val providerSuffix = state?.provider
            ?.takeIf { connected && it != SatelliteMonitor.SatelliteProvider.UNKNOWN }
            ?.let { " · ${satProviderLabel(it)}" }
            .orEmpty()
        add(
            SatLinkField(
                label = "Satellite-capable",
                value = if (sat.deviceSupported) "Yes$providerSuffix" else "Not detected",
                note = if (sat.deviceSupported) {
                    "This phone says it can use satellite service."
                } else {
                    "This phone does not report satellite support."
                }
            )
        )
        add(
            SatLinkField(
                label = "Unexpected handoffs",
                value = when (unexpected) {
                    0 -> "None in 24 h"
                    1 -> "1 in 24 h"
                    else -> "$unexpected in 24 h"
                },
                note = "Switches to satellite right after a usable tower signal."
            )
        )
        if (connected && state != null) {
            add(SatLinkField("Type", satConnectionTypeLabel(state.connectionType), "Which satellite service this looks like."))
            add(
                SatLinkField(
                    label = "Signal",
                    value = state.signalStrength?.let { "Level $it of 4" } ?: "Not reported",
                    note = "0 is no signal, 4 is strongest."
                )
            )
            // Only when it is: the user's own declared service on a confirmed or home-carrier link
            if (state.expectedService) add(SatLinkField("Expected", "Yes, your satellite service"))
        }
        addAll(satLiveLinkFields(state, sat.history))
        if (advanced || sat.satelliteStatus !is SubsystemStatus.Active) {
            add(SatLinkField("Monitoring", sat.satelliteStatus.presentation().oneLine()))
        }
    }

    val linkSeverity = sat.anomalies
        .filter { nowMs - it.timestamp < DAY_MS }
        .maxOfOrNull { satThreatLevel(it.severity).severity }
        ?.takeIf { it >= ThreatLevel.MEDIUM.severity }
        ?.let { threatLevelForSeverity(it) }

    val status = gnss.gnssStatus
    val stats = gnssConstellationStats(status, gnss.satellites)
    val fixHeadline = when {
        status == null -> if (gnss.isScanning) "Acquiring" else "No data"
        status.hasFix && status.satellitesUsedInFix >= GnssSatelliteMonitor.MIN_SATELLITES_FOR_FIX -> "3D fix"
        status.hasFix -> "Fix"
        else -> "No fix"
    }
    val fixSupporting = if (status == null) {
        if (gnss.isScanning) "Waiting for satellites" else "GNSS monitoring inactive"
    } else {
        buildList {
            add("${status.totalSatellites} ${if (status.totalSatellites == 1) "satellite" else "satellites"}")
            status.fixAccuracyMeters?.let { add(String.format(Locale.US, "±%.0f m", it)) }
            add("${stats.size} ${if (stats.size == 1) "system" else "systems"}")
        }.joinToString(" · ")
    }

    val riskSeverity: Int? = when {
        status == null -> null
        status.spoofingRiskLevel == SpoofingRiskLevel.CRITICAL -> ThreatLevel.CRITICAL.severity
        status.jammingDetected || status.spoofingRiskLevel == SpoofingRiskLevel.HIGH -> ThreatLevel.HIGH.severity
        status.spoofingRiskLevel == SpoofingRiskLevel.MEDIUM -> ThreatLevel.MEDIUM.severity
        else -> null
    }
    val recentGnssSeverity = gnss.anomalies
        .filter { nowMs - it.timestamp < DAY_MS }
        .maxOfOrNull { it.severity.severity }
        ?.takeIf { it >= ThreatLevel.MEDIUM.severity }
    val gnssSeverity = listOfNotNull(riskSeverity, recentGnssSeverity).maxOrNull()?.let { threatLevelForSeverity(it) }

    return SatelliteOverviewModel(
        linkFields = linkFields,
        linkSeverity = linkSeverity,
        fixHeadline = fixHeadline,
        fixSupporting = fixSupporting,
        constellations = stats,
        verdict = gnssVerdict(status, gnss.anomalies.size),
        gnssSeverity = gnssSeverity,
        gnssDisabled = gnss.monitorStatus is SubsystemStatus.Disabled,
        cn0Variance = gnssCn0Variance(gnss.satellites),
        unexpected24h = unexpected
    )
}

/** Items of the Overview tab (keys prefixed "sat-ov-"). [onOpenTab] switches to another tab of the screen. */
internal fun LazyListScope.satelliteOverviewItems(
    sat: SatelliteUiState,
    gnss: GnssUiState,
    model: SatelliteOverviewModel,
    onOpenTab: (String) -> Unit
) {
    if (!sat.isScanning && !gnss.isScanning) {
        sensorSection(key = "sat-ov-not-scanning", contentType = "sat-note") {
            SatelliteNote("Start scanning to monitor satellite connections and your GNSS position.")
        }
    }
    satObservationLimit(sat.satelliteState)?.let { limit ->
        sensorSection(key = "sat-ov-limit", contentType = "sat-note") { SatelliteNote(limit) }
    }
    sensorSection(key = "sat-ov-link", contentType = "sat-ov-link") {
        OverviewSection(title = "Satellite link", severity = model.linkSeverity) {
            LinkFieldGrid(model.linkFields)
        }
    }
    sensorSection(key = "sat-ov-gnss", contentType = "sat-ov-gnss") {
        OverviewSection(title = "Position (GNSS)", severity = model.gnssSeverity) {
            PositionCardContent(model)
        }
    }
    sensorSection(key = "sat-ov-watches", contentType = "sat-ov-watches") {
        WatchesSection()
    }
    sensorSection(key = "sat-ov-technical", contentType = "sat-ov-technical") {
        OverviewTechnicalDetails(sat = sat, gnss = gnss, model = model, onOpenTab = onOpenTab)
    }
}

/** Section title outside the card (design `h2`), optional severity badge on the right, then the card. */
@Composable
private fun OverviewSection(
    title: String,
    severity: ThreatLevel?,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() }
            )
            if (severity != null) ThreatBadge(threatLevel = severity, compact = true)
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                content = content
            )
        }
    }
}

@Composable
private fun LinkFieldGrid(fields: List<SatLinkField>) {
    val columns = if (LocalDensity.current.fontScale >= NARROW_GRID_FONT_SCALE) 1 else 2
    val rows = remember(fields, columns) { fields.chunked(columns) }
    rows.forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
            row.forEach { field ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                ) {
                    Text(
                        text = field.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = satLinkFieldValue(field),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    field.note?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            repeat(columns - row.size) { Box(modifier = Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun PositionCardContent(model: SatelliteOverviewModel) {
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        modifier = Modifier.semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = model.fixHeadline,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = model.fixSupporting,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(bottom = FlockTheme.spacing.xs)
        )
    }
    if (model.constellations.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            model.constellations.forEach { stat -> ConstellationBar(stat) }
        }
    }
    Text(
        text = model.verdict,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (model.gnssDisabled) {
        Text(
            text = "GNSS detection is off by default because busy streets and buildings cause false alarms. " +
                "Turn it on in Detection settings, or choose the Paranoid preset.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** "GPS ▬▬▬▬▬░░ 11 · 38 dB": bar length is mean C/N0 against [CN0_FULL_SCALE_DBHZ]. */
@Composable
private fun ConstellationBar(stat: GnssConstellationStat) {
    val fraction = ((stat.avgCn0DbHz ?: 0.0) / CN0_FULL_SCALE_DBHZ).coerceIn(0.0, 1.0).toFloat()
    val summary = stat.summary()
    val spoken = if (stat.avgCn0DbHz == null) {
        "${stat.constellation.displayName}: ${stat.count} satellites"
    } else {
        "${stat.constellation.displayName}: ${stat.count} satellites, average signal " +
            String.format(Locale.US, "%.0f", stat.avgCn0DbHz) + " dB-Hz"
    }
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = FlockTheme.colors.protocolGnss
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // One node with one description; the visible label, bar and "11 · 38 dB" are not read separately.
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Text(
            text = stat.constellation.displayName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.width(FlockTheme.sizes.touchTarget + FlockTheme.spacing.lg)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(FlockTheme.spacing.xs + FlockTheme.spacing.xxs)
                .background(track, FlockTheme.shapes.full)
        ) {
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(FlockTheme.spacing.xs + FlockTheme.spacing.xxs)
                        .background(fill, FlockTheme.shapes.full)
                )
            }
        }
        Text(
            text = summary,
            style = FlockTheme.typography.dataSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun WatchesSection() {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Text(
            text = "What this sensor watches",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "Unexpected switches to satellite networks, which can mean your mobile signal is being blocked, " +
                "and GPS spoofing or jamming that fakes or hides your position.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * The design's Technical details block: the kind of fields advanced mode adds. Collapsed by default in both modes: simple
 * mode with the hint "Advanced mode shows all", advanced mode with the ADVANCED badge. Every raw field lives on the
 * Satellite link and GNSS tabs, linked at the bottom.
 */
@Composable
private fun OverviewTechnicalDetails(
    sat: SatelliteUiState,
    gnss: GnssUiState,
    model: SatelliteOverviewModel,
    onOpenTab: (String) -> Unit
) {
    val measurements = gnss.measurements
    val advancedMode = LocalAdvancedMode.current
    TechnicalDetailsSection(
        subtitle = if (advancedMode) null else "Advanced mode shows all",
        badge = if (advancedMode) "ADVANCED" else null,
        visibleInSimpleMode = true
    ) { advanced ->
        if (advanced) {
            val groups = remember(sat, gnss, model) { satOverviewTechGroups(sat, gnss, model, Build.VERSION.SDK_INT) }
            TechGroups(groups)
        } else {
            val rows = remember(sat, gnss, model) {
                satOverviewTechRows(sat, gnss, model, Build.VERSION.SDK_INT, advanced = false)
            }
            rows.forEach { (label, value) -> KeyValueRow(label = label, value = value) }
        }
        KeyValueRow(label = "Raw measurements") {
            TextButton(
                onClick = { onOpenTab(SATELLITE_TAB_GNSS) },
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                val rowsText = measurements?.let { "${it.measurementCount} rows" } ?: "None"
                Text(
                    text = "$rowsText ▸",
                    style = FlockTheme.typography.dataSmall,
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = "$rowsText. Open the GNSS tab"
                    }
                )
            }
        }
        KeyValueRow(label = "Raw satellite API") {
            TextButton(
                onClick = { onOpenTab(SATELLITE_TAB_LINK) },
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text(
                    text = "All fields ▸",
                    style = FlockTheme.typography.dataSmall,
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = "All fields. Open the Satellite link tab"
                    }
                )
            }
        }
    }
}
