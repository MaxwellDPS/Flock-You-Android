package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEventType
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/*
 * Shared GNSS pieces of the Satellite + GNSS sensor screen: pure helpers (constellation stats, plain-language
 * verdict, tones) and the event row. The list items live in GnssSensorTab.kt, the technical sections in
 * GnssSensorTechnical.kt. The old card composables (status, constellation, satellite, anomaly, measurements and
 * event cards, with emoji glyphs) were replaced by those files.
 */

/** One constellation in the GNSS hero: satellites seen, satellites in the fix and mean C/N0 (null: no samples). */
@Immutable
internal data class GnssConstellationStat(
    val constellation: ConstellationType,
    val count: Int,
    val inFix: Int,
    val avgCn0DbHz: Double?
)

/**
 * Per-constellation stats in [ConstellationType] order. The count comes from [GnssEnvironmentStatus.constellationCounts]
 * when present (it is what the monitor reports), otherwise from [satellites]; constellations that only appear in
 * one of the two sources are kept. Pure, for tests; call it under `remember`.
 */
internal fun gnssConstellationStats(
    status: GnssEnvironmentStatus?,
    satellites: List<SatelliteInfo>
): List<GnssConstellationStat> {
    val byConstellation = satellites.groupBy { it.constellation }
    val reported = status?.constellationCounts.orEmpty()
    val all = (reported.keys + byConstellation.keys).toSortedSet(compareBy<ConstellationType> { it.ordinal })
    return all.map { constellation ->
        val sats = byConstellation[constellation].orEmpty()
        GnssConstellationStat(
            constellation = constellation,
            count = reported[constellation] ?: sats.size,
            inFix = sats.count { it.usedInFix },
            avgCn0DbHz = if (sats.isEmpty()) null else sats.map { it.cn0DbHz.toDouble() }.average()
        )
    }
}

/** "11 · 38 dB" (count and mean C/N0), or just the count when no satellite of the constellation has a C/N0. */
internal fun GnssConstellationStat.summary(): String =
    if (avgCn0DbHz == null) "$count" else "$count · ${String.format(Locale.US, "%.0f", avgCn0DbHz)} dB"

/** One plain-language sentence for the hero, from the worst signal down. Pure, for tests. */
internal fun gnssVerdict(status: GnssEnvironmentStatus?, anomalyCount: Int): String = when {
    status == null -> "Waiting for satellite data."
    status.jammingDetected -> "Possible GPS jamming: satellite signals are being drowned out."
    status.spoofingRiskLevel == SpoofingRiskLevel.CRITICAL ||
        status.spoofingRiskLevel == SpoofingRiskLevel.HIGH -> "Signs of GPS spoofing: your position may be faked."
    status.spoofingRiskLevel == SpoofingRiskLevel.MEDIUM -> "Some signs of GPS interference. Keep an eye on it."
    anomalyCount > 0 -> "No spoofing or jamming right now. $anomalyCount earlier ${if (anomalyCount == 1) "anomaly" else "anomalies"} below."
    !status.hasFix -> "No position fix yet. Satellites are hard to hear indoors."
    else -> "No signs of spoofing or jamming. Signal strengths vary normally between satellites."
}

/** Chip tone of a spoofing risk level; the label carries the meaning. */
internal fun SpoofingRiskLevel.tone(): StatusTone = when (this) {
    SpoofingRiskLevel.NONE -> StatusTone.ACTIVE
    SpoofingRiskLevel.LOW -> StatusTone.INFO
    SpoofingRiskLevel.MEDIUM -> StatusTone.WARNING
    SpoofingRiskLevel.HIGH, SpoofingRiskLevel.CRITICAL -> StatusTone.ERROR
    SpoofingRiskLevel.UNKNOWN -> StatusTone.INACTIVE
}

/** [ThreatLevel] for a [ThreatLevel.severity] value (0 INFO .. 4 CRITICAL). */
internal fun threatLevelForSeverity(severity: Int): ThreatLevel =
    ThreatLevel.entries.firstOrNull { it.severity == severity } ?: ThreatLevel.INFO

/** The anomaly with the most recent full heuristics analysis, if any. Pure; call it under `remember`. */
internal fun latestAnalyzedGnssAnomaly(anomalies: List<GnssAnomaly>): GnssAnomaly? =
    anomalies.filter { it.analysis != null }.maxByOrNull { it.timestamp }

/** Material icon for a GNSS timeline event (replaces the old coloured dot). */
internal fun GnssEventType.icon(): ImageVector = when (this) {
    GnssEventType.MONITORING_STARTED -> Icons.Filled.PlayArrow
    GnssEventType.MONITORING_STOPPED -> Icons.Filled.Stop
    GnssEventType.FIX_ACQUIRED -> Icons.Filled.GpsFixed
    GnssEventType.FIX_LOST -> Icons.Filled.GpsOff
    GnssEventType.SATELLITES_CHANGED -> Icons.Filled.SatelliteAlt
    GnssEventType.ANOMALY_DETECTED -> Icons.Filled.Warning
    GnssEventType.CONSTELLATION_AVAILABLE -> Icons.Filled.AddCircleOutline
    GnssEventType.CONSTELLATION_LOST -> Icons.Filled.RemoveCircleOutline
    GnssEventType.MEASUREMENTS_AVAILABLE -> Icons.Filled.DataUsage
}

/**
 * One GNSS timeline event: type icon, title, description and time. Anomaly events are tinted by their
 * [GnssEvent.threatLevel] (icon accent, title text colour), bold, and carry a compact [ThreatBadge] with the level
 * word, so the level never relies on colour alone.
 * [advanced] adds the event type, threat level and location as a mono line.
 */
@Composable
internal fun GnssEventRow(event: GnssEvent, advanced: Boolean, modifier: Modifier = Modifier) {
    val threat = FlockTheme.colors.threat(event.threatLevel)
    val iconTint: Color = if (event.isAnomaly) threat.accent else MaterialTheme.colorScheme.onSurfaceVariant
    val titleColor: Color = if (event.isAnomaly) threat.text else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = FlockTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = event.type.icon(),
            contentDescription = if (event.isAnomaly) "Anomaly" else null,
            tint = iconTint,
            modifier = Modifier
                .padding(top = FlockTheme.spacing.xxs)
                .size(FlockTheme.sizes.iconSm)
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = event.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (event.isAnomaly) FontWeight.Bold else FontWeight.Normal,
                    color = titleColor,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // The level as a word, so simple mode never conveys severity by colour alone.
                if (event.isAnomaly) ThreatBadge(threatLevel = event.threatLevel, compact = true)
            }
            Text(
                text = event.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (advanced) {
                val location = if (event.latitude != null && event.longitude != null) {
                    String.format(Locale.US, "%.5f, %.5f", event.latitude, event.longitude)
                } else {
                    "no location"
                }
                Text(
                    text = "${event.type.name} · ${event.threatLevel.name} · $location",
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = UiTimeFormat.format(event.timestamp, if (advanced) "MMM d HH:mm:ss" else "HH:mm:ss"),
            style = FlockTheme.typography.dataSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
