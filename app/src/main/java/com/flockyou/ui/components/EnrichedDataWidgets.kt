package com.flockyou.ui.components

import com.flockyou.util.CopyText
import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.theme.FlockFonts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.ai.EnrichedDetectorData

/**
 * Renders protocol-specific enriched analysis data as visual widgets.
 * Dispatches to the appropriate widget based on EnrichedDetectorData subtype.
 *
 * Collapsed by default in both modes. Simple mode: the curated widgets. Advanced mode ([LocalAdvancedMode]): the
 * curated widgets are followed by a "Technical details" block with every field of the subtype plus a raw fallback
 * over the whole object ([EnrichedDataTechnicalDetails]).
 */
@Composable
fun EnrichedDataSection(
    enrichedData: EnrichedDetectorData,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    var expanded by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        // Section header
        Surface(
            // A heading button: "Enriched Analysis, BLE, Collapsed, heading. Double-tap to show analysis"
            modifier = Modifier
                .fillMaxWidth()
                .accessibleClickable(onClickLabel = if (expanded) "Hide analysis" else "Show analysis") {
                    expanded = !expanded
                }
                .expandableSemantics(expanded)
                .headingSemantics(),
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Analytics,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Enriched Analysis",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = enrichedData.protocolLabel(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null, // the header's click label and state say this
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    when (enrichedData) {
                        is EnrichedDetectorData.Cellular -> CellularWidget(enrichedData)
                        is EnrichedDetectorData.Gnss -> GnssWidget(enrichedData)
                        is EnrichedDetectorData.Ble -> BleWidget(enrichedData)
                        is EnrichedDetectorData.Ultrasonic -> UltrasonicWidget(enrichedData)
                        is EnrichedDetectorData.WifiFollowing -> WifiFollowingWidget(enrichedData)
                        is EnrichedDetectorData.Satellite -> SatelliteWidget(enrichedData)
                        is EnrichedDetectorData.RfEnvironment -> RfEnvironmentWidget(enrichedData)
                        is EnrichedDetectorData.WifiSsidMatch -> WifiSsidWidget(enrichedData)
                        is EnrichedDetectorData.Shannon -> ShannonWidget(enrichedData)
                        is EnrichedDetectorData.TpmsFollowing -> TpmsFollowingWidget(enrichedData)
                    }
                    if (advanced) {
                        Spacer(modifier = Modifier.height(8.dp))
                        EnrichedDataTechnicalDetails(enrichedData)
                    }
                }
            }
        }
    }
}

// ========== Protocol-Specific Widgets ==========

@Composable
private fun CellularWidget(data: EnrichedDetectorData.Cellular) {
    val analysis = data.analysis
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // IMSI Catcher Score gauge
        MetricRow(
            icon = Icons.Default.Security,
            label = "IMSI Catcher Score",
            value = "${analysis.imsiCatcherScore}/100",
            color = when {
                analysis.imsiCatcherScore >= 70 -> FlockTheme.colors.statusError
                analysis.imsiCatcherScore >= 40 -> FlockTheme.colors.statusWarning
                else -> FlockTheme.colors.statusActive
            }
        )

        // Radio generation chain
        if (analysis.encryptionDowngradeChain.isNotEmpty()) {
            MetricRow(
                icon = Icons.Default.Lock,
                label = "Generation Chain",
                value = analysis.encryptionDowngradeChain.joinToString(" -> "),
                color = if (analysis.encryptionDowngraded) FlockTheme.colors.statusError else FlockTheme.colors.statusActive
            )
        }

        // Cell trust
        MetricRow(
            icon = Icons.Default.VerifiedUser,
            label = "Cell Trust",
            value = "${analysis.cellTrustScore}/100 (seen ${analysis.cellSeenCount}x)",
            color = when {
                analysis.cellTrustScore >= 70 -> FlockTheme.colors.statusActive
                analysis.cellTrustScore >= 40 -> FlockTheme.colors.statusWarning
                else -> FlockTheme.colors.statusError
            }
        )

        // Signal
        MetricRow(
            icon = Icons.Default.SignalCellularAlt,
            label = "Signal",
            value = "${analysis.currentSignalDbm} dBm (${analysis.signalQuality})",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // FP likelihood
        if (analysis.falsePositiveLikelihood > 30f) {
            FpIndicatorRow(
                likelihood = analysis.falsePositiveLikelihood,
                indicators = analysis.fpIndicators
            )
        }
    }
}

@Composable
private fun GnssWidget(data: EnrichedDetectorData.Gnss) {
    val analysis = data.analysis
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Spoofing / Jamming likelihood
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThreatGauge(
                label = "Spoofing",
                value = analysis.spoofingLikelihood,
                modifier = Modifier.weight(1f)
            )
            ThreatGauge(
                label = "Jamming",
                value = analysis.jammingLikelihood,
                modifier = Modifier.weight(1f)
            )
        }

        // C/N0 analysis
        MetricRow(
            icon = Icons.Default.BarChart,
            label = "C/N0",
            value = "%.1f dB-Hz (var: %.2f)".format(analysis.currentCn0Mean, analysis.cn0Variance),
            color = if (analysis.cn0TooUniform) FlockTheme.colors.statusError else MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Constellation health
        MetricRow(
            icon = Icons.Default.SatelliteAlt,
            label = "Constellations",
            value = "${analysis.observedConstellations.size} observed, " +
                    "${analysis.totalSatellitesVisible} sats (${analysis.satellitesUsedInFix} in fix)",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Environment
        MetricRow(
            icon = Icons.Default.Terrain,
            label = "Environment",
            value = "${analysis.environmentType} (${(analysis.environmentConfidence * 100).toInt()}%)",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Spoofing indicators
        if (analysis.spoofingIndicators.isNotEmpty()) {
            IndicatorList(label = "Spoofing Indicators", items = analysis.spoofingIndicators)
        }

        // FP likelihood
        if (analysis.falsePositiveLikelihood > 30f) {
            FpIndicatorRow(
                likelihood = analysis.falsePositiveLikelihood,
                indicators = analysis.fpIndicators
            )
        }
    }
}

@Composable
private fun BleWidget(data: EnrichedDetectorData.Ble) {
    val analysis = data.analysis
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Tracker suspicion score
        if (analysis.isTrackerDevice) {
            MetricRow(
                icon = Icons.Default.TrackChanges,
                label = "Tracker Suspicion",
                value = "${analysis.suspicionScore}/100",
                color = when {
                    analysis.suspicionScore >= 70 -> FlockTheme.colors.statusError
                    analysis.suspicionScore >= 40 -> FlockTheme.colors.statusWarning
                    else -> FlockTheme.colors.statusActive
                }
            )

            // Sighting data
            MetricRow(
                icon = Icons.Default.LocationOn,
                label = "Sightings",
                value = "${CopyText.count(analysis.trackerSightingCount, "sighting")} across ${CopyText.count(analysis.distinctLocationCount, "location")}",
                color = if (analysis.isFollowingUser) FlockTheme.colors.statusError else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Signal info
        MetricRow(
            icon = Icons.Default.Bluetooth,
            label = "Signal",
            value = "${analysis.rssi} dBm | ${analysis.advertisingRate} pkt/s" +
                    (analysis.estimatedDistanceMeters?.let { " | ~${"%.1f".format(it)}m" } ?: ""),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // BLE Spam
        if (analysis.isBleSpam) {
            MetricRow(
                icon = Icons.Default.Warning,
                label = "BLE Spam",
                value = "${analysis.spamType ?: "Unknown"} (${analysis.spamEventsPerSecond}/s)",
                color = FlockTheme.colors.statusWarning
            )
        }

        // Suspicion reasons
        if (analysis.suspicionReasons.isNotEmpty()) {
            IndicatorList(label = "Suspicion Factors", items = analysis.suspicionReasons)
        }
    }
}

@Composable
private fun UltrasonicWidget(data: EnrichedDetectorData.Ultrasonic) {
    val analysis = data.analysis
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // What was measured (the source is not identified)
        MetricRow(
            icon = Icons.Default.GraphicEq,
            label = "Measured",
            value = analysis.probableSourceDescription,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Tracking likelihood
        ThreatGauge(
            label = "Beacon Likelihood",
            value = analysis.trackingLikelihood,
            modifier = Modifier.fillMaxWidth()
        )

        // Beacon details
        MetricRow(
            icon = Icons.Default.Hearing,
            label = "Frequency",
            value = "${analysis.frequencyHz} Hz | ${analysis.peakAmplitudeDb.toInt()} dBFS peak | ${analysis.snrDb.toInt()} dB above noise",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Persistence
        MetricRow(
            icon = Icons.Default.Schedule,
            label = "Persistence",
            value = "Heard in ${CopyText.count(analysis.totalDetectionCount, "scan")} at ${CopyText.count(analysis.locationsDetected, "place")}",
            color = if (analysis.followingUser) FlockTheme.colors.statusError else MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Risk indicators
        if (analysis.riskIndicators.isNotEmpty()) {
            IndicatorList(label = "Risk Factors", items = analysis.riskIndicators)
        }

        // Plain-language explanation and advice (manifest 15a: shown in simple mode too)
        if (analysis.whatItDoes.isNotBlank()) {
            MetricRow(
                icon = Icons.Default.Info,
                label = "What it can mean",
                value = analysis.whatItDoes,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (analysis.recommendedAction.isNotBlank()) {
            MetricRow(
                icon = Icons.Default.Lightbulb,
                label = "What you can do",
                value = analysis.recommendedAction,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun WifiFollowingWidget(data: EnrichedDetectorData.WifiFollowing) {
    val analysis = data.analysis
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Following confidence
        ThreatGauge(
            label = "Following Confidence",
            value = analysis.followingConfidence,
            modifier = Modifier.fillMaxWidth()
        )

        // Sighting data
        MetricRow(
            icon = Icons.Default.Wifi,
            label = "Sightings",
            value = "${CopyText.count(analysis.sightingCount, "sighting")} across ${CopyText.count(analysis.distinctLocations, "location")}",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Movement analysis
        val movement = when {
            analysis.vehicleMounted -> "Vehicle-mounted"
            analysis.possibleFootSurveillance -> "On foot"
            analysis.likelyMobile -> "Mobile"
            else -> "Stationary"
        }
        MetricRow(
            icon = Icons.Default.DirectionsWalk,
            label = "Movement",
            value = "$movement | Path correlation: ${(analysis.pathCorrelation * 100).toInt()}%",
            color = if (analysis.possibleFootSurveillance) FlockTheme.colors.statusError else MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Signal
        MetricRow(
            icon = Icons.Default.SignalWifi4Bar,
            label = "Signal",
            value = "${analysis.avgSignalStrength} dBm avg | Consistency: ${(analysis.signalConsistency * 100).toInt()}%",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SatelliteWidget(data: EnrichedDetectorData.Satellite) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricRow(
            icon = Icons.Default.SatelliteAlt,
            label = "Type",
            value = data.detectorType,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Key metadata
        data.metadata.forEach { (key, value) ->
            if (key in setOf("provider", "networkName", "identifiedBy", "anomalyType", "anomalySeverity")) {
                MetricRow(
                    icon = Icons.Default.Info,
                    label = key.replaceFirstChar { it.uppercase() },
                    value = value,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Risk indicators
        if (data.riskIndicators.isNotEmpty()) {
            IndicatorList(label = "Risk Indicators", items = data.riskIndicators)
        }
    }
}

@Composable
private fun RfEnvironmentWidget(data: EnrichedDetectorData.RfEnvironment) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricRow(
            icon = Icons.Default.Radio,
            label = "RF Threat Score",
            value = "${data.rfThreatScore}/100",
            color = when {
                data.rfThreatScore >= 70 -> FlockTheme.colors.statusError
                data.rfThreatScore >= 40 -> FlockTheme.colors.statusWarning
                else -> FlockTheme.colors.statusActive
            }
        )

        MetricRow(
            icon = Icons.Default.WifiFind,
            label = "Networks",
            value = "${data.totalNetworks} total, ${data.hiddenNetworkCount} hidden",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        MetricRow(
            icon = Icons.Default.SignalCellularAlt,
            label = "Signal Environment",
            value = "${data.avgSignalStrength} dBm avg (variance: ${"%.1f".format(data.signalVariance)})",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (data.suspiciousPatterns.isNotEmpty()) {
            IndicatorList(label = "Suspicious Patterns", items = data.suspiciousPatterns)
        }
    }
}

@Composable
private fun WifiSsidWidget(data: EnrichedDetectorData.WifiSsidMatch) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricRow(
            icon = Icons.Default.Wifi,
            label = "SSID",
            value = if (data.isHidden) "(Hidden Network)" else data.ssid,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        MetricRow(
            icon = Icons.Default.Router,
            label = "Details",
            value = "Ch ${data.channel} | ${data.frequencyBand} | ${data.rssiDbm} dBm",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        data.ouiVendor?.let {
            MetricRow(
                icon = Icons.Default.Business,
                label = "Vendor",
                value = it,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        MetricRow(
            icon = Icons.Default.Pattern,
            label = "Matched Pattern",
            value = data.matchedPatternDescription,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun ShannonWidget(data: EnrichedDetectorData.Shannon) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Type and description in both modes; id, time, severity, confidence and details are in the
        // advanced "Technical details" block.
        shannonSimpleRows(data).forEachIndexed { index, row ->
            MetricRow(
                icon = if (index == 0) Icons.Default.Memory else Icons.Default.Info,
                label = row.key,
                value = row.value,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TpmsFollowingWidget(data: EnrichedDetectorData.TpmsFollowing) {
    val a = data.analysis
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricRow(
            icon = Icons.Default.DirectionsCar,
            label = "Following Score",
            value = "${a.score}/100",
            color = when {
                a.score >= 70 -> FlockTheme.colors.statusError
                a.score >= 50 -> FlockTheme.colors.statusWarning
                else -> FlockTheme.colors.statusActive
            }
        )
        MetricRow(
            icon = Icons.Default.Place,
            label = "Seen",
            value = "${CopyText.count(a.sightings, "time")} at ${CopyText.count(a.distinctLocations, "place")}, " +
                "${CopyText.count(a.episodes, "encounter")} on ${CopyText.count(a.days, "day")}",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        MetricRow(
            icon = Icons.Default.Sensors,
            label = "Sensor",
            value = "ID ${a.sensorId} (${a.protocol})",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (a.ownVehicleCandidate) {
            MetricRow(
                icon = Icons.Default.Info,
                label = "Possibly your own vehicle",
                value = "Heard when you set off. Mark it as mine in the Flipper tab if it is.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (a.reasons.isNotEmpty()) {
            IndicatorList(label = "Evidence", items = a.reasons)
        }
    }
}

// ========== Shared Helper Composables ==========

@Composable
private fun MetricRow(
    icon: ImageVector,
    label: String,
    value: String,
    color: Color
) {
    // One TalkBack node per metric ("IMSI Catcher Score, 72/100"); the tinted icon is decorative.
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier
                .size(16.dp)
                .padding(top = 2.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FlockFonts.Mono,
                color = color
            )
        }
    }
}

@Composable
private fun ThreatGauge(
    label: String,
    value: Float,
    modifier: Modifier = Modifier
) {
    val gaugeColor = when {
        value >= 70f -> FlockTheme.colors.statusError
        value >= 40f -> FlockTheme.colors.statusWarning
        else -> FlockTheme.colors.statusActive
    }

    // The bar is read as text: "Spoofing, 42 percent" (the colour only repeats the value).
    Column(modifier = modifier.clearAndSetSemantics { contentDescription = "$label, ${value.toInt()} percent" }) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "${value.toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                fontFamily = FlockFonts.Mono,
                color = gaugeColor
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction = (value / 100f).coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(gaugeColor)
            )
        }
    }
}

@Composable
private fun IndicatorList(
    label: String,
    items: List<String>
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.headingSemantics()
        )
        Spacer(modifier = Modifier.height(4.dp))
        items.take(5).forEach { indicator ->
            Row(
                modifier = Modifier.padding(vertical = 1.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = "\u2022 ",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics { } // bullet: decoration
                )
                Text(
                    text = indicator,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
            }
        }
        if (items.size > 5) {
            Text(
                text = "...and ${items.size - 5} more",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
    }
}

@Composable
private fun FpIndicatorRow(
    likelihood: Float,
    indicators: List<String>
) {
    Surface(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        shape = RoundedCornerShape(6.dp),
        color = FlockTheme.colors.statusActive.copy(alpha = 0.1f)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = FlockTheme.colors.statusActive,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "FP Likelihood: ${likelihood.toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = FlockTheme.colors.statusActive
                )
            }
            if (indicators.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = indicators.joinToString(", "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }
    }
}

/**
 * Human-readable protocol label for enriched data type.
 */
private fun EnrichedDetectorData.protocolLabel(): String = when (this) {
    is EnrichedDetectorData.Cellular -> "Cellular"
    is EnrichedDetectorData.Gnss -> "GNSS"
    is EnrichedDetectorData.Ble -> "BLE"
    is EnrichedDetectorData.Ultrasonic -> "Ultrasonic"
    is EnrichedDetectorData.WifiFollowing -> "WiFi Following"
    is EnrichedDetectorData.Satellite -> "Satellite"
    is EnrichedDetectorData.RfEnvironment -> "RF Environment"
    is EnrichedDetectorData.WifiSsidMatch -> "WiFi SSID"
    is EnrichedDetectorData.Shannon -> "Shannon SDM"
    is EnrichedDetectorData.TpmsFollowing -> "Tyre Sensor Following"
}
