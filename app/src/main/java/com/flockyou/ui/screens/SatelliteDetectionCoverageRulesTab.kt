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
import com.flockyou.monitoring.SatelliteDetectionHeuristics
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

private typealias SatelliteRule = SatelliteDetectionHeuristics.DetectionRules.SatelliteDetectionRule

/**
 * Items of the Coverage & rules tab: direct-to-device carriers, upcoming services, Skylo SOS regions and the
 * satellite detection rules. Sections start collapsed in simple mode and expanded in advanced mode, which also
 * shows each rule's id, enabled flag and check function.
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
        val rules = SatelliteDetectionHeuristics.DetectionRules.RULES
        ExpandableSection(
            title = "Detection rules",
            subtitle = "Heuristics that flag possible satellite-based surveillance",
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
    val level = ThreatLevel.entries.firstOrNull { it.name == rule.severity.uppercase() } ?: ThreatLevel.INFO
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
                text = rule.name,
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
            KeyValueRow(label = "id", value = rule.id)
            KeyValueRow(label = "severity", value = rule.severity)
            KeyValueRow(label = "enabled", value = rule.enabled.toString())
            KeyValueRow(label = "checkFunction", value = rule.checkFunction)
        }
    }
}
