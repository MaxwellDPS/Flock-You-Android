package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.SatelliteDetectionHandler
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.theme.FlockTheme

/** One check SatelliteMonitor really runs (SatelliteAnomalyRules), with the level it reports at. */
@Immutable
private data class SatelliteRule(
    val type: SatelliteAnomalyType,
    val description: String,
    val level: ThreatLevel,
    val needs: String
)

private val SATELLITE_RULES = listOf(
    SatelliteRule(
        SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
        "The phone switched to satellite shortly after a usable terrestrial signal was seen. Reported low when the link is your expected service.",
        ThreatLevel.MEDIUM,
        "Terrestrial signal strength (Android 10+)"
    ),
    SatelliteRule(
        SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA,
        "The phone switched to satellite although terrestrial coverage had been steady and strong for the last two minutes.",
        ThreatLevel.MEDIUM,
        "Terrestrial signal strength (Android 10+)"
    ),
    SatelliteRule(
        SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
        "The network name claims satellite service, no known provider matches and Android did not confirm a satellite registration. Reported lower when the name is on your own carrier.",
        ThreatLevel.HIGH,
        "Operator name"
    ),
    SatelliteRule(
        SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID,
        "The network is named as a satellite service that uses dedicated satellite spectrum, but its 5G cell is on a terrestrial frequency. Direct-to-cell services in carrier spectrum are not reported.",
        ThreatLevel.MEDIUM,
        "Registered 5G cell (location permission)"
    ),
    SatelliteRule(
        SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING,
        "Several switches to satellite inside the rapid-switching window.",
        ThreatLevel.MEDIUM,
        "Operator name or registration flag"
    ),
    SatelliteRule(
        SatelliteAnomalyType.FORCED_TO_SATELLITE,
        "The switch to satellite coincides with signs that mobile service was disrupted rather than absent: a " +
            "cellular anomaly in the five minutes before, jamming reported by the GNSS or RF detector, or mobile " +
            "cells this phone has used repeatedly within 500 m. One sign is reported low (medium for jamming), " +
            "two high, three critical.",
        ThreatLevel.HIGH,
        "Other detectors' stored results; location for the known cells"
    )
)

private const val COVERAGE_NOTE = "The app keeps no list of satellite carriers, regions or supported phones: such lists " +
    "change and nothing on the device can verify them. What it knows about a satellite link is what Android " +
    "reports while the phone is on it. Direct-to-cell services use a carrier's ordinary mobile spectrum; emergency " +
    "messaging services use dedicated satellite spectrum."

private const val EXPECTED_NOTE = "If your carrier or phone has satellite service, say so under Detection settings > " +
    "Satellite. A connection that Android confirms, or that is on your own carrier, is then marked expected: a " +
    "switch right after a usable mobile signal is reported at a low level, and your carrier's satellite name is " +
    "not reported as unconfirmed. Every other check stays as listed here."

/**
 * Items of the Coverage & rules tab: what the app can and cannot know about satellite coverage, how expected
 * service is handled, and the checks the satellite monitor runs. Sections start collapsed in simple mode and
 * expanded in advanced mode, which also shows each check's anomaly type and the data it needs.
 */
internal fun LazyListScope.satelliteCoverageRulesItems(advanced: Boolean) {
    sensorSection(key = "coverage-note", contentType = "sat-expandable") {
        ExpandableSection(
            title = "Satellite coverage",
            initiallyExpanded = advanced,
            icon = Icons.Filled.Map
        ) {
            Text(
                text = COVERAGE_NOTE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    sensorSection(key = "coverage-expected", contentType = "sat-expandable") {
        ExpandableSection(
            title = "Expected service",
            initiallyExpanded = advanced,
            icon = Icons.Filled.Emergency
        ) {
            Text(
                text = EXPECTED_NOTE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    sensorSection(key = "coverage-rules", contentType = "sat-expandable") {
        val rules = SATELLITE_RULES
        ExpandableSection(
            title = "Detection rules",
            subtitle = "What is checked when the phone connects to satellite",
            initiallyExpanded = advanced,
            icon = Icons.Filled.Checklist,
            badge = rules.size.toString()
        ) {
            rules.forEach { rule -> RuleRow(rule, advanced) }
        }
    }
}

@Composable
private fun RuleRow(rule: SatelliteRule, advanced: Boolean) {
    val level = rule.level
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        // Rule name and severity badge read as one node.
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = SatelliteDetectionHandler.titleFor(rule.type),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            ThreatBadge(threatLevel = level, compact = true)
        }
        Text(
            text = rule.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (advanced) {
            KeyValueRow(label = "Anomaly type", value = rule.type.name)
            KeyValueRow(label = "Needs", value = rule.needs)
        }
    }
}
