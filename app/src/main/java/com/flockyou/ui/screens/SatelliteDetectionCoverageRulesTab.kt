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
import androidx.compose.material.icons.filled.Schedule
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
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.theme.FlockTheme

@Immutable
private data class D2dService(val carrier: String, val region: String, val status: String, val features: String)

private val ACTIVE_D2D_SERVICES = listOf(
    D2dService("T-Mobile + Starlink", "USA (500,000 sq mi)", "Active", "SMS, MMS, Location, 911"),
    D2dService("One NZ + Starlink", "New Zealand", "Active", "SMS, Emergency"),
    D2dService("Verizon + Skylo", "USA", "Active", "Emergency SOS"),
    D2dService("Orange + Skylo", "France", "Active", "Emergency SOS")
)

private val UPCOMING_D2D = listOf(
    "Telstra (Australia)",
    "Rogers (Canada)",
    "KDDI (Japan)",
    "Salt (Switzerland)",
    "VMO2 (UK)",
    "AT&T + AST SpaceMobile (USA)"
)

private const val SKYLO_SOS_REGIONS = "USA, Canada, UK, France, Germany, Spain, Switzerland, Australia"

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
        "The phone switched to satellite shortly after a usable terrestrial signal was seen.",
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
    )
)

/**
 * Items of the Coverage & rules tab: direct-to-device carriers, upcoming services, Skylo SOS regions and the
 * checks the satellite monitor runs. Sections start collapsed in simple mode and expanded in advanced mode, which
 * also shows each check's anomaly type and the data it needs.
 */
internal fun LazyListScope.satelliteCoverageRulesItems(advanced: Boolean) {
    sensorSection(key = "coverage-active", contentType = "sat-expandable") {
        ExpandableSection(
            title = "Active direct-to-device services (Jan 2026)",
            initiallyExpanded = advanced,
            icon = Icons.Filled.Map,
            badge = ACTIVE_D2D_SERVICES.size.toString()
        ) {
            ACTIVE_D2D_SERVICES.forEach { CarrierRow(it) }
        }
    }
    sensorSection(key = "coverage-upcoming", contentType = "sat-expandable") {
        ExpandableSection(
            title = "Coming soon",
            initiallyExpanded = advanced,
            icon = Icons.Filled.Schedule,
            badge = UPCOMING_D2D.size.toString()
        ) {
            UPCOMING_D2D.forEach { carrier ->
                Row(
                    modifier = Modifier
                        .padding(vertical = FlockTheme.spacing.xs)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    StatusChip(label = "Planned", tone = StatusTone.DISABLED)
                    Text(text = carrier, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    sensorSection(key = "coverage-skylo", contentType = "sat-expandable") {
        ExpandableSection(
            title = "Skylo Emergency SOS regions",
            initiallyExpanded = advanced,
            icon = Icons.Filled.Emergency
        ) {
            Text(
                text = SKYLO_SOS_REGIONS,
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
private fun CarrierRow(service: D2dService) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.sm)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = service.carrier,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${service.region} · ${service.features}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        StatusChip(
            label = service.status,
            tone = when (service.status) {
                "Active" -> StatusTone.ACTIVE
                "Testing" -> StatusTone.WARNING
                else -> StatusTone.INACTIVE
            }
        )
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
