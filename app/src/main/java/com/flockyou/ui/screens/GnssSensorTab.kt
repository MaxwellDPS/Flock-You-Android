package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEvent
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.SensorAnomalyCard
import com.flockyou.ui.components.sensor.SensorHeroCard
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/** Events shown before "Show all" in simple mode. Advanced mode lists every event. */
private const val GNSS_SIMPLE_EVENT_LIMIT = 10

/**
 * The GNSS part of the Satellite + GNSS sensor screen, as lazy list items (keys prefixed "gnss-").
 *
 * 1. Hero: fix, satellites, spoofing / jamming chips, constellation counts, GNSS monitor status and the
 *    "off by default" note when the subsystem is disabled.
 * 2. Last 24 hours strip.
 * 3. Anomalies ([SensorAnomalyCard], technical details inside each card).
 * 4. Recent events (first [GNSS_SIMPLE_EVENT_LIMIT] + "Show all" in simple mode; all, with location, in advanced).
 * 5. Technical details sections ([gnssTechnicalItems], GnssSensorTechnical.kt), including the detector state
 *    section fed by [GnssUiState.detectorAnalyses] (the GNSS monitor's latest per-cycle analyses).
 *
 * No flow is collected here: [state] is the GNSS slice, already filtered and in stable satellite order.
 */
internal fun LazyListScope.gnssSensorItems(state: GnssUiState, advanced: Boolean) {
    sensorSection(key = "gnss-hero", contentType = "gnss-hero") {
        GnssHero(state)
    }

    if (state.history24h.isNotEmpty()) {
        sensorSection(key = "gnss-history", contentType = "gnss-history") {
            GnssHistoryStrip(state)
        }
    }

    if (state.anomalies.isNotEmpty()) {
        sensorSectionHeader(key = "gnss-anomalies-header", title = "GNSS anomalies (${state.anomalies.size})")
        items(
            items = state.anomalies,
            key = { "gnss-anomaly-${it.id}" },
            contentType = { "gnss-anomaly" }
        ) { anomaly ->
            GnssAnomalyItem(anomaly = anomaly, advanced = advanced)
        }
    }

    if (state.events.isNotEmpty()) {
        sensorSectionHeader(key = "gnss-events-header", title = "Recent GNSS events (${state.events.size})")
        val events = state.events
        val head = if (advanced || events.size <= GNSS_SIMPLE_EVENT_LIMIT) {
            events
        } else {
            events.subList(0, GNSS_SIMPLE_EVENT_LIMIT)
        }
        items(
            items = head,
            key = { "gnss-event-${it.id}" },
            contentType = { "gnss-event" }
        ) { event ->
            GnssEventRow(event = event, advanced = advanced)
        }
        if (head.size < events.size) {
            val rest = events.subList(head.size, events.size)
            sensorSection(key = "gnss-events-more", contentType = "gnss-events-more") {
                GnssMoreEvents(rest = rest)
            }
        }
    }

    gnssTechnicalItems(state = state, advanced = advanced, detectorAnalyses = state.detectorAnalyses)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GnssHero(state: GnssUiState) {
    val status = state.gnssStatus
    val hasFix = status?.hasFix == true
    val stats = remember(status, state.satellites) { gnssConstellationStats(status, state.satellites) }
    val verdict = remember(status, state.anomalies.size) { gnssVerdict(status, state.anomalies.size) }
    val fields = remember(status, stats) {
        buildList<Pair<String, String?>> {
            add("Satellites" to status?.totalSatellites?.toString())
            add("In fix" to status?.satellitesUsedInFix?.toString())
            add(
                "Accuracy" to status?.fixAccuracyMeters?.let { String.format(Locale.US, "±%.0f m", it) }
            )
            add("Systems" to (if (status == null) null else stats.size.toString()))
            stats.forEach { stat -> add(stat.constellation.displayName to stat.summary()) }
        }
    }
    val badgeTone = when {
        hasFix -> StatusTone.ACTIVE
        state.isScanning -> StatusTone.INACTIVE
        else -> StatusTone.DISABLED
    }
    val supporting = when {
        status == null && state.isScanning -> "Acquiring satellites..."
        status == null -> "GNSS monitoring inactive"
        hasFix -> "${status.satellitesUsedInFix} satellites in fix · ${status.totalSatellites} visible · " +
            "${stats.size} systems"
        state.isScanning -> "Acquiring satellites... ${status.totalSatellites} visible"
        else -> "${status.totalSatellites} satellites visible"
    }
    val monitor = state.monitorStatus.presentation()

    SensorHeroCard(
        title = "Position (GNSS)",
        badge = if (hasFix) "Fix" else "No fix",
        badgeTone = badgeTone,
        headline = if (hasFix) "GNSS fix active" else "No GNSS fix",
        supporting = supporting,
        fields = fields
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            val risk = status?.spoofingRiskLevel
            if (risk != null) {
                StatusChip(label = "Spoofing: ${risk.displayName}", tone = risk.tone())
            }
            if (status?.jammingDetected == true) {
                StatusChip(label = "JAMMING", tone = StatusTone.ERROR)
            }
            StatusChip(label = "Monitor: ${monitor.label}", tone = monitor.tone)
        }
        if (!monitor.detail.isNullOrBlank()) {
            Text(
                text = monitor.detail,
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = verdict,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (state.monitorStatus is SubsystemStatus.Disabled) {
            GnssDisabledNote()
        }
    }
}

@Composable
private fun GnssDisabledNote() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = Icons.Filled.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = "GNSS detection is off by default because busy streets and buildings cause false alarms. " +
                "Turn it on in Detection settings, or choose the Paranoid preset.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun GnssHistoryStrip(state: GnssUiState) {
    val colors = FlockTheme.colors
    val summary = remember(state.history24h) {
        val total = state.history24h.sumOf { it.count.coerceAtLeast(0) }
        val flagged = state.history24h.count { it.severity != null }
        buildString {
            append("$total ${if (total == 1) "event" else "events"}")
            if (flagged > 0) append(" · anomalies in $flagged ${if (flagged == 1) "hour" else "hours"}")
        }
    }
    SensorHistoryStrip(
        buckets = state.history24h,
        legend = listOf(
            "Events" to colors.protocolGnss,
            "Anomaly (by severity)" to colors.threatHigh.accent
        ),
        summary = summary,
        colorFor = { bucket ->
            val severity = bucket.severity
            if (severity == null) colors.protocolGnss else colors.threat(threatLevelForSeverity(severity)).accent
        },
        onSeeAll = null
    )
}

@Composable
private fun GnssAnomalyItem(anomaly: GnssAnomaly, advanced: Boolean) {
    val details = remember(anomaly, advanced) {
        linkedMapOf<String, Any?>().apply {
            put(
                "Affected constellations",
                if (anomaly.affectedConstellations.isEmpty()) null
                else anomaly.affectedConstellations.joinToString { it.displayName }
            )
            put("Base score", anomaly.type.baseScore)
            if (advanced) {
                put("Anomaly id", anomaly.id)
                put("Type", anomaly.type.name)
                put("Latitude", anomaly.latitude)
                put("Longitude", anomaly.longitude)
                put("Analysis", if (anomaly.analysis != null) "see All fields > analysis" else null)
            }
        }
    }
    SensorAnomalyCard(
        icon = anomaly.type.icon(),
        title = anomaly.type.displayName,
        severity = anomaly.severity,
        confidence = anomaly.confidence.displayName,
        timestamp = anomaly.timestamp,
        description = anomaly.description,
        subtitle = anomaly.affectedConstellations.takeIf { it.isNotEmpty() }
            ?.joinToString { it.displayName },
        contributingFactors = anomaly.contributingFactors,
        technicalDetails = details,
        technicalText = anomaly.technicalDetails,
        rawObject = anomaly
    )
}

@Composable
private fun GnssMoreEvents(rest: List<GnssEvent>) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    Column {
        if (showAll) {
            rest.forEach { event ->
                key(event.id) {
                    GnssEventRow(event = event, advanced = false)
                }
            }
        }
        TextButton(
            onClick = { showAll = !showAll },
            // Expander: TalkBack reads "Expanded" / "Collapsed" after the label.
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .expandableSemantics(showAll)
        ) {
            Text(if (showAll) "Show fewer" else "Show all (${rest.size} more)")
        }
    }
}
