package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.sensor.SensorAlertBanner
import com.flockyou.ui.components.sensor.SensorExplainerCard
import com.flockyou.ui.components.sensor.SensorHeroCard
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import java.util.Locale

/*
 * Building blocks of the RF sensor screen (Rf.dc.html): radio-environment hero, alert banners, event rows and the
 * explainer. Flagged-signal rows are in RfFlaggedSignals.kt, the sub-GHz bars in RfSubGhzActivity.kt. Each card
 * carries its own "Technical details" section, collapsed by default in both modes.
 * The screen-level technical details live in RfSensorTechnical.kt.
 */

internal const val RF_TIME_PATTERN = "HH:mm:ss"
internal const val RF_DATE_TIME_PATTERN = "MMM d, HH:mm:ss"
private const val DAY_MS = 24 * 60 * 60 * 1000L

/**
 * The derived lists of the RF analysis tab, computed once per new [RfUiState] (outside the lazy list items).
 *
 * @param anomalies simple mode: the mode- and FP-filtered list; advanced mode: every anomaly including
 *   `isAdvancedOnly` and FP-matched ones. Unique by id, newest first.
 * @param events simple mode: events of the last 24 hours; advanced mode: the whole retained timeline. Newest first.
 * @param drones unique by BSSID, most recently seen first.
 */
@Immutable
internal data class RfAnalysisLists(
    val anomalies: List<RfSignalAnalyzer.RfAnomaly>,
    val events: List<RfSignalAnalyzer.RfEvent>,
    val drones: List<RfSignalAnalyzer.DroneInfo>,
    /** Anomalies hidden from simple mode (advanced-only or FP-matched); 0 in simple mode. */
    val advancedOnlyCount: Int,
    /** Simple mode: low-confidence signals (`isAdvancedOnly`) left out of [anomalies]; 0 in advanced mode. */
    val hiddenLowConfidence: Int = 0,
    /** One of [hiddenLowConfidence] is a possible jammer, so the screen must not call the environment normal. */
    val hiddenPossibleJammer: Boolean = false
)

/** Text of the row that says what simple mode leaves out, or null when it leaves nothing out. */
internal fun rfHiddenSignalsText(lists: RfAnalysisLists): String? {
    val n = lists.hiddenLowConfidence
    if (n == 0) return null
    val what = if (n == 1) "1 low-confidence signal is hidden" else "$n low-confidence signals are hidden"
    val jammer = if (!lists.hiddenPossibleJammer) "" else if (n == 1) ", a possible jammer" else ", including a possible jammer"
    return "$what$jammer. Turn on Advanced mode in Settings > Developer to see ${if (n == 1) "it" else "them"}."
}

/** Body of the empty "Flagged signals" list: "appears normal" only when scanning and nothing was left out. */
internal fun rfNothingFlaggedText(lists: RfAnalysisLists, isScanning: Boolean): String = when {
    !isScanning -> "Start scanning to check for jammers, drones and unusual RF activity."
    lists.hiddenLowConfidence > 0 -> "No confirmed jammers, drones or unusual RF activity."
    else -> "No jammers, drones or unusual RF activity. Your RF environment appears normal."
}

/** Pure, for tests. */
internal fun rfAnalysisLists(state: RfUiState, advanced: Boolean, now: Long): RfAnalysisLists {
    val source = if (advanced) state.allAnomalies else state.anomalies
    val anomalies = source.distinctBy { it.id }.sortedByDescending { it.timestamp }
    val shownInSimple = state.anomalies.mapTo(HashSet()) { it.id }
    val events = (if (advanced) state.events else state.events.filter { now - it.timestamp <= DAY_MS })
        .distinctBy { it.id }
        .sortedByDescending { it.timestamp }
    val drones = state.detectedDrones.distinctBy { it.bssid }.sortedByDescending { it.lastSeen }
    val hidden = if (advanced) emptyList() else {
        state.allAnomalies.filter { it.isAdvancedOnly && it.id !in shownInSimple }.distinctBy { it.id }
    }
    return RfAnalysisLists(
        anomalies = anomalies,
        events = events,
        drones = drones,
        advancedOnlyCount = if (advanced) anomalies.count { it.id !in shownInSimple } else 0,
        hiddenLowConfidence = hidden.size,
        hiddenPossibleJammer = hidden.any { it.type == RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER }
    )
}

internal fun RfSignalAnalyzer.EnvironmentRisk.tone(): StatusTone = when (this) {
    RfSignalAnalyzer.EnvironmentRisk.LOW -> StatusTone.ACTIVE
    RfSignalAnalyzer.EnvironmentRisk.MODERATE -> StatusTone.INFO
    RfSignalAnalyzer.EnvironmentRisk.ELEVATED -> StatusTone.WARNING
    RfSignalAnalyzer.EnvironmentRisk.HIGH -> StatusTone.ERROR
}

internal fun RfSignalAnalyzer.ChannelCongestion.tone(): StatusTone = when (this) {
    RfSignalAnalyzer.ChannelCongestion.CLEAR, RfSignalAnalyzer.ChannelCongestion.LIGHT -> StatusTone.ACTIVE
    RfSignalAnalyzer.ChannelCongestion.MODERATE -> StatusTone.INFO
    RfSignalAnalyzer.ChannelCongestion.HEAVY -> StatusTone.WARNING
    RfSignalAnalyzer.ChannelCongestion.SEVERE -> StatusTone.ERROR
}

internal fun RfSignalAnalyzer.NoiseLevel.tone(): StatusTone = when (this) {
    RfSignalAnalyzer.NoiseLevel.LOW -> StatusTone.ACTIVE
    RfSignalAnalyzer.NoiseLevel.MODERATE -> StatusTone.INFO
    RfSignalAnalyzer.NoiseLevel.HIGH -> StatusTone.WARNING
    RfSignalAnalyzer.NoiseLevel.EXTREME -> StatusTone.ERROR
}

internal fun rfLocationText(lat: Double?, lon: Double?): String? =
    if (lat != null && lon != null) String.format(Locale.US, "%.5f, %.5f", lat, lon) else null

/** Environment risk hero: risk badge and icon, networks / avg signal / drones / cameras, last scan. */
@Composable
internal fun RfHeroCard(
    rfStatus: RfSignalAnalyzer.RfEnvironmentStatus?,
    isScanning: Boolean,
    signalsHidden: Boolean = false
) {
    if (rfStatus == null) {
        SensorHeroCard(
            title = "RF environment",
            badge = null,
            badgeTone = null,
            headline = if (isScanning) "Waiting for the first scan" else "Not scanning",
            supporting = "RF analysis uses Wi-Fi scans to judge the radio environment.",
            fields = emptyList()
        )
        return
    }
    val risk = rfStatus.environmentRisk
    val tone = risk.tone()
    SensorHeroCard(
        title = "RF environment",
        badge = risk.name,
        badgeTone = tone,
        headline = risk.displayName,
        supporting = "Last scan ${UiTimeFormat.format(rfStatus.lastScanTime, RF_TIME_PATTERN)}" +
            if (isScanning) "" else " · not scanning",
        fields = listOf(
            "Networks" to rfStatus.totalNetworks.toString(),
            "Avg signal" to "${rfStatus.averageSignalStrength} dBm",
            "Drones" to rfStatus.dronesDetected.toString(),
            "Cameras" to rfStatus.surveillanceCameras.toString()
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(
                imageVector = risk.icon(),
                contentDescription = null,
                tint = tone.color(),
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Text(
                text = when (risk) {
                    RfSignalAnalyzer.EnvironmentRisk.LOW ->
                        if (signalsHidden) "No strong signs of jamming or surveillance." else "Nothing unusual in the radio environment."
                    RfSignalAnalyzer.EnvironmentRisk.MODERATE -> "Some activity worth keeping an eye on."
                    RfSignalAnalyzer.EnvironmentRisk.ELEVATED -> "Several signs of surveillance or interference."
                    RfSignalAnalyzer.EnvironmentRisk.HIGH -> "Strong signs of jamming or surveillance nearby."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun RfJammerBanner() {
    // One node, announced assertively once when the banner appears (its text never changes per tick).
    Box(
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }
    ) {
        SensorAlertBanner(
            level = ThreatLevel.HIGH,
            title = "Possible jammer detected",
            body = "RF signal disruption detected in your area.",
            actionLabel = null,
            onAction = null
        )
    }
}

/** App state, not a finding: drawn as a neutral status banner (no threat colours or severity glyph). */
@Composable
internal fun RfNotScanningBanner() {
    RfStatusBanner(
        tone = StatusTone.INACTIVE,
        icon = Icons.Outlined.Info,
        title = "Not scanning",
        body = "Start scanning to analyze the RF environment."
    )
}

/**
 * Neutral status banner keyed on [StatusTone], for app-state messages (not scanning, permissions). Real findings use
 * [SensorAlertBanner] with a [ThreatLevel]. Tinted surface with on-surface text so it never reads as a severity.
 */
@Composable
private fun RfStatusBanner(tone: StatusTone, icon: ImageVector, title: String, body: String) {
    val accent = tone.color()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = FlockTheme.shapes.lg,
        color = accent.tintedContainer(),
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** One RF timeline event; anomalies carry a compact severity badge (word + glyph, not colour alone). Technical details hold id, type, anomaly flag, threat level, location and time. */
@Composable
internal fun RfEventRow(event: RfSignalAnalyzer.RfEvent) {
    val timeText = remember(event.timestamp) { sensorRelativeTime(event.timestamp, System.currentTimeMillis()) }
    val tint = if (event.isAnomaly) event.threatLevel.let { FlockTheme.colors.threat(it).accent }
    else MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            // Title, level, time and description read as one node; Technical details stays its own expander.
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    Icon(
                        imageVector = event.type.icon(),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Text(
                        text = event.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (event.isAnomaly) {
                        ThreatBadge(threatLevel = event.threatLevel, compact = true)
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (event.description.isNotBlank()) {
                    Text(
                        text = event.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            TechnicalDetailsSection { advanced ->
                KeyValueRow(label = "Type", value = event.type.displayName)
                KeyValueRow(label = "Time", value = UiTimeFormat.format(event.timestamp, RF_DATE_TIME_PATTERN))
                KeyValueRow(label = "Anomaly", value = if (event.isAnomaly) "Yes" else "No")
                KeyValueRow(label = "Threat level", value = event.threatLevel.name)
                KeyValueRow(label = "Location", value = rfLocationText(event.latitude, event.longitude))
                KeyValueRow(label = "Event id", value = event.id)
                if (advanced) RawFieldsSection(obj = event)
            }
        }
    }
}

/**
 * "What this sensor watches" (Rf.dc.html): what RF covers in plain words, plus the old "About RF analysis" and drone
 * notes (Wi-Fi scans as a proxy, drone families, distance from signal strength).
 */
@Composable
internal fun RfExplainer(flipperEnabled: Boolean) {
    val advanced = LocalAdvancedMode.current
    SensorExplainerCard(
        body = buildString {
            append("Jamming indicators, drone Wi-Fi, and remotes, sensors and repeated codes on the sub-GHz bands.")
            if (flipperEnabled) append(" Sub-GHz scanning needs a Flipper Zero connected by USB or Bluetooth.")
            append(
                " Without one, RF analysis (beta) uses Wi-Fi scans as a proxy for the radio environment. Drones " +
                    "are found by their Wi-Fi signatures (DJI Phantom, Mavic and Mini; Parrot Anafi and Bebop; " +
                    "Skydio, Autel, Yuneec and others), and distance is estimated from signal strength."
            )
        },
        bullets = buildList<Pair<ImageVector, String>> {
            add(Icons.Filled.SignalCellularOff to "RF jammers: devices that block Wi-Fi or cellular signals")
            add(Icons.Filled.FlightTakeoff to "Drones: nearby UAVs found by their Wi-Fi signatures")
            add(Icons.Filled.Videocam to "Surveillance areas: high camera or sensor concentrations")
            add(Icons.Filled.Insights to "Spectrum anomalies: unusual RF patterns or interference")
            add(Icons.Filled.Radio to "Signal disruption: sudden changes in the RF environment")
            if (!advanced) {
                add(
                    Icons.Filled.Insights to
                        "Low-confidence findings (interference, spectrum, unusual activity) show in advanced mode"
                )
            }
        }
    )
}
