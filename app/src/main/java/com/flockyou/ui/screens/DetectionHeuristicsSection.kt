package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.model.Detection
import com.flockyou.detection.ThreatScoring
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.SCORE_BASIS_NOTE
import com.flockyou.ui.components.ThreatScoreBreakdown
import com.flockyou.ui.components.measuredDbm
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme

/** Impact factor band used to colour the factor chip. */
internal enum class HeuristicImpactBand { SEVERE, MODERATE, STANDARD }

/** Plain-language description of an impact factor (see ThreatScoring impact factors). */
internal fun heuristicImpactDescription(impactFactor: Double): String = when {
    impactFactor >= 2.0 -> "Critical - Can intercept all communications"
    impactFactor >= 1.8 -> "Severe - Can cause physical harm"
    impactFactor >= 1.5 -> "High - Stalking/tracking risk"
    impactFactor >= 1.2 -> "Moderate - Privacy violation"
    impactFactor >= 1.0 -> "Standard - Known surveillance"
    impactFactor >= 0.7 -> "Low - Consumer IoT device"
    else -> "Minimal - Infrastructure/Traffic"
}

internal fun heuristicImpactBand(impactFactor: Double): HeuristicImpactBand = when {
    impactFactor >= 1.8 -> HeuristicImpactBand.SEVERE
    impactFactor >= 1.2 -> HeuristicImpactBand.MODERATE
    else -> HeuristicImpactBand.STANDARD
}

/** Signal confidence label and adjustment for [detection]; no bonus or penalty without a dBm measurement. */
internal fun heuristicSignalConfidence(detection: Detection): Pair<String, String> = when {
    detection.measuredDbm() == null -> "Unknown" to "±0%"
    detection.rssi > -50 -> "Excellent" to "+10%"
    detection.rssi > -60 -> "Good" to "+5%"
    detection.rssi > -80 -> "Medium" to "±0%"
    detection.rssi > -90 -> "Weak" to "-10%"
    else -> "Very Weak" to "-20%"
}

/** Persistence label, adjustment and explanation for a seen count. */
internal fun heuristicPersistence(seenCount: Int): Triple<String, String, String> = when {
    seenCount >= 10 -> Triple("High Persistence", "+20%", "Seen frequently - increased confidence")
    seenCount >= 5 -> Triple("Moderate Persistence", "+10%", "Multiple sightings confirm presence")
    seenCount >= 2 -> Triple("Low Persistence", "+5%", "Seen more than once")
    else -> Triple("Single Detection", "-20%", "Only seen once - lower confidence")
}

/**
 * Heuristics and score breakdown of a detection (manifest 3e), inside a "Technical details"-style section:
 * collapsed in simple mode, expanded by default in advanced mode.
 */
@Composable
internal fun DetectionHeuristicsSection(
    detection: Detection,
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(
        modifier = modifier,
        title = "Heuristics analysis",
        subtitle = "How the threat score was calculated",
        initiallyExpanded = false
    ) {
        DetectionHeuristicsContent(detection)
    }
}

/** Body of [DetectionHeuristicsSection], for screens that place it in their own container. */
@Composable
internal fun DetectionHeuristicsContent(detection: Detection, modifier: Modifier = Modifier) {
    val onContainer = MaterialTheme.colorScheme.onSecondaryContainer
    val muted = onContainer.copy(alpha = FlockTheme.opacity.muted)
    val divider = MaterialTheme.colorScheme.outlineVariant

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        // Stored score and level (the facts) plus the device type's impact factor as context
        ThreatScoreBreakdown(detection = detection)

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = FlockTheme.shapes.sm,
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = FlockTheme.opacity.tintStrong)
        ) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                // Impact factor
                val impactFactor = remember(detection.deviceType) { ThreatScoring.getImpactFactor(detection.deviceType) }
                val impactColor = when (heuristicImpactBand(impactFactor)) {
                    HeuristicImpactBand.SEVERE -> MaterialTheme.colorScheme.error
                    HeuristicImpactBand.MODERATE -> MaterialTheme.colorScheme.tertiary
                    HeuristicImpactBand.STANDARD -> MaterialTheme.colorScheme.primary
                }
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HeuristicLabel("Impact Factor", onContainer)
                        Surface(shape = FlockTheme.shapes.xs, color = impactColor.copy(alpha = FlockTheme.opacity.tint)) {
                            Text(
                                text = "%.1fx".format(impactFactor),
                                style = FlockTheme.typography.dataMedium,
                                fontWeight = FontWeight.Bold,
                                color = impactColor,
                                modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
                            )
                        }
                    }
                    HeuristicNote(heuristicImpactDescription(impactFactor), muted)
                }

                Divider(color = divider)

                // Signal confidence
                val reading = remember(detection.protocol, detection.rssi, detection.signalStrength, detection.detectionSource) {
                    detection.signalReading()
                }
                val confidence = remember(detection.rssi, reading) { heuristicSignalConfidence(detection) }
                val confidenceColor = when {
                    detection.measuredDbm() == null -> MaterialTheme.colorScheme.onSurfaceVariant
                    detection.rssi > -60 -> MaterialTheme.colorScheme.primary
                    detection.rssi > -80 -> MaterialTheme.colorScheme.onSurfaceVariant
                    detection.rssi > -90 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.error
                }
                Column {
                    HeuristicValueRow("Signal Confidence", "${confidence.first} (${confidence.second})", onContainer, confidenceColor)
                    HeuristicNote(
                        reading.valueText?.let { "Based on signal: $it" } ?: "No signal measurement for this detection",
                        muted
                    )
                }

                Divider(color = divider)

                // Persistence
                val persistence = remember(detection.seenCount) { heuristicPersistence(detection.seenCount) }
                Column {
                    HeuristicValueRow(
                        "Persistence Factor",
                        "${persistence.first} (${persistence.second})",
                        onContainer,
                        if (detection.seenCount > 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
                    )
                    HeuristicNote("${persistence.third} (seen ${detection.seenCount}x)", muted)
                }

                Divider(color = divider)

                // Detection method
                Column {
                    HeuristicLabel("Detection Method", onContainer)
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = FlockTheme.shapes.xs,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = FlockTheme.opacity.muted)
                    ) {
                        Column(modifier = Modifier.padding(FlockTheme.spacing.sm)) {
                            Text(
                                text = detection.detectionMethod.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = detection.detectionMethod.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Divider(color = divider)

                // Score calculation
                Column {
                    HeuristicLabel("Score basis", onContainer)
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                    // Stored scores are per-protocol constants or anomaly scores clamped into their level's
                    // band; they are not likelihood × impact × confidence. The rows above are context only.
                    HeuristicNote(SCORE_BASIS_NOTE, muted)
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Final Score:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = onContainer
                        )
                        Text(
                            text = "${detection.threatScore}/100 → ${detection.threatLevel.displayName}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = detection.threatLevel.toColor()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeuristicLabel(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = color
    )
}

@Composable
private fun HeuristicNote(text: String, color: Color) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
private fun HeuristicValueRow(label: String, value: String, labelColor: Color, valueColor: Color) {
    Row(
        // Label and value read as one item
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        HeuristicLabel(label, labelColor)
        Text(text = value, style = FlockTheme.typography.dataSmall, color = valueColor)
    }
}
