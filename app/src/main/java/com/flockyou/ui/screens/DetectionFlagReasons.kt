package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.matchedPatternsDisplay
import com.flockyou.ui.components.measuredDbm
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One line of the "Why it was flagged" section.
 *
 * @property label plain-language reason
 * @property share bar width 0..1, or null for a reason without a bar. Only the score factors
 *   (likelihood, impact, confidence) carry a share: they are the only parts with a magnitude.
 * @property points score points this reason contributed. The scorer ([ThreatScoring]) does not
 *   produce per-reason points, so this is null for every reason built today; it is never invented.
 */
@Immutable
data class FlagReason(
    val label: String,
    val share: Float?,
    val points: Int?
)

/** Highest impact factor in [ThreatScoring]; the impact bar is drawn relative to it. */
private const val MAX_IMPACT_FACTOR = 2.0

/**
 * The confidence estimate of the score breakdown (see `ThreatScoreBreakdown`): the stored score is
 * not split into components, so confidence is estimated from persistence and measured signal.
 * Shared by the header's confidence word and the confidence bar so both say the same thing.
 */
internal fun estimatedScoreConfidence(detection: Detection): Double {
    val dbm = detection.measuredDbm()
    return when {
        detection.seenCount >= 10 -> 0.9
        detection.seenCount >= 5 -> 0.8
        detection.seenCount >= 2 -> 0.7
        dbm != null && dbm > -50 -> 0.75
        dbm != null && dbm > -70 -> 0.6
        else -> 0.5
    }
}

/** Likelihood back-calculated from the stored score, as in `ThreatScoreBreakdown` (0..100). */
internal fun estimatedScoreLikelihood(detection: Detection): Int {
    val impact = ThreatScoring.getImpactFactor(detection.deviceType)
    val confidence = estimatedScoreConfidence(detection)
    return if (impact * confidence > 0) {
        (detection.threatScore / (impact * confidence)).toInt().coerceIn(0, 100)
    } else {
        detection.threatScore.coerceIn(0, 100)
    }
}

/** Plain description of an impact factor; same bands as `ThreatScoreBreakdown`. */
internal fun impactFactorDescription(impactFactor: Double): String = when {
    impactFactor >= 2.0 -> "can intercept communications"
    impactFactor >= 1.5 -> "stalking or tracking risk"
    impactFactor >= 1.0 -> "known surveillance equipment"
    impactFactor >= 0.7 -> "consumer device"
    else -> "infrastructure"
}

/**
 * The reasons [detection] was flagged, most specific first:
 * 1. what the detector measured (enriched indicators, when [enriched] is present),
 * 2. the readable matched patterns,
 * 3. how it was detected (the detection method),
 * 4. the three score factors, which carry bar shares.
 *
 * Pure, so it can run off the main thread and be unit tested. Duplicate labels are dropped
 * (case-insensitive); nothing else is filtered.
 */
internal fun detectionFlagReasons(detection: Detection, enriched: EnrichedDetectorData?): List<FlagReason> {
    val labels = LinkedHashMap<String, String>() // lower-case key -> label, keeps first-seen order
    fun add(text: String?) {
        val label = text?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return
        labels.putIfAbsent(label.lowercase(Locale.ROOT), label)
    }

    enrichedReasonLabels(enriched).forEach(::add)
    matchedPatternsDisplay(detection.matchedPatterns).findings.forEach { add(it.display) }
    add(detection.detectionMethod.description)

    val textReasons = labels.values.map { FlagReason(label = it, share = null, points = null) }
    return textReasons + scoreFactorReasons(detection)
}

/** Likelihood, impact and confidence of the score breakdown, with their bar shares. */
private fun scoreFactorReasons(detection: Detection): List<FlagReason> {
    val impact = ThreatScoring.getImpactFactor(detection.deviceType)
    val confidence = estimatedScoreConfidence(detection)
    val likelihood = estimatedScoreLikelihood(detection)
    return listOf(
        FlagReason(
            label = "Matches a surveillance device type (likelihood about $likelihood%)",
            share = (likelihood / 100f).coerceIn(0f, 1f),
            points = null
        ),
        FlagReason(
            label = "Impact ${String.format(Locale.US, "%.1f", impact)}x: ${impactFactorDescription(impact)}",
            share = (impact / MAX_IMPACT_FACTOR).toFloat().coerceIn(0f, 1f),
            points = null
        ),
        FlagReason(
            label = "Confidence ${(confidence * 100).toInt()}%: ${confidenceBasis(detection)}",
            share = confidence.toFloat().coerceIn(0f, 1f),
            points = null
        )
    )
}

/** What the confidence estimate rests on, in words. */
private fun confidenceBasis(detection: Detection): String {
    val dbm = detection.measuredDbm()
    return when {
        detection.seenCount >= 2 -> "seen ${detection.seenCount} times"
        dbm != null && dbm > -50 -> "strong signal, seen once"
        dbm != null && dbm > -70 -> "moderate signal, seen once"
        dbm == null -> "seen once, no signal measurement"
        else -> "weak signal, seen once"
    }
}

/** Plain-language indicators from the detector's enriched analysis. */
private fun enrichedReasonLabels(enriched: EnrichedDetectorData?): List<String> = when (enriched) {
    null -> emptyList()
    is EnrichedDetectorData.Cellular -> cellularReasonLabels(enriched.analysis)
    is EnrichedDetectorData.Ble -> buildList {
        val a = enriched.analysis
        if (a.isFollowingUser) add("Seen at ${a.distinctLocationCount} places you visited")
        if (a.isBleSpam) add("Bluetooth advert flood${a.spamType?.let { " ($it)" } ?: ""}")
        addAll(a.suspicionReasons)
    }
    is EnrichedDetectorData.Gnss -> enriched.analysis.spoofingIndicators + enriched.analysis.jammingIndicators
    is EnrichedDetectorData.Ultrasonic -> enriched.analysis.riskIndicators
    is EnrichedDetectorData.WifiFollowing -> buildList {
        val a = enriched.analysis
        if (a.distinctLocations > 1) add("Seen at ${a.distinctLocations} places you visited")
        addAll(a.riskIndicators)
    }
    is EnrichedDetectorData.Satellite -> enriched.riskIndicators
    is EnrichedDetectorData.RfEnvironment -> enriched.contributingFactors + enriched.suspiciousPatterns
    is EnrichedDetectorData.TpmsFollowing -> enriched.analysis.reasons
    is EnrichedDetectorData.Shannon -> listOf(enriched.anomaly.type.displayName, enriched.anomaly.description)
    is EnrichedDetectorData.WifiSsidMatch -> listOf(enriched.matchedPatternDescription)
}

private fun cellularReasonLabels(a: CellularMonitor.CellularAnomalyAnalysis): List<String> = buildList {
    val stationary = a.movementKnown && a.movementType == CellularMonitor.MovementType.STATIONARY
    if (a.encryptionDowngradeChain.size > 1) {
        val chain = "${a.encryptionDowngradeChain.first()} to ${a.encryptionDowngradeChain.last()}"
        add("Moved from $chain" + if (stationary) " while you were not moving" else "")
    } else {
        a.networkGenerationChange?.takeIf { a.encryptionDowngraded }?.let { add("Network changed: $it") }
    }
    if (a.encryptionDowngraded && a.previousEncryption != null) {
        add("Encryption weakened from ${a.previousEncryption.displayName} to ${a.currentEncryption.displayName}")
    }
    if (a.downgradeWithNewTower) add("Tower your phone had not seen before")
    if (a.signalSpikeDetected || a.downgradeWithSignalSpike) {
        add(if (a.signalDeltaDbm != 0) "Signal jumped ${kotlin.math.abs(a.signalDeltaDbm)} dB" else "Sudden signal jump")
    }
    if (a.lacTacChanged) add("Location area code changed")
    if (a.operatorChanged) add("Network operator changed")
    if (a.impossibleSpeed) add("Tower change implies an impossible travel speed")
}

/**
 * Spoken form of a flag reason row: the label, then the points and the bar length when the row
 * shows them. "Confidence 70%: seen 3 times, bar at 70 percent".
 */
internal fun flagReasonSpokenText(reason: FlagReason): String = buildString {
    append(reason.label)
    reason.points?.let { append(", plus ").append(it).append(if (it == 1) " point" else " points") }
    reason.share?.let { share ->
        append(", bar at ").append((share.coerceIn(0f, 1f) * 100).roundToInt()).append(" percent")
    }
}

// ==================== UI ====================

/**
 * "Why it was flagged": one row per [FlagReason], label plus an optional bar
 * (track `surfaceVariant`, fill the threat accent of [threatLevel]). Shows a points value only
 * when the reason carries one. Draws nothing when [reasons] is empty.
 */
@Composable
internal fun DetectionFlagReasonsSection(
    reasons: List<FlagReason>,
    modifier: Modifier = Modifier,
    threatLevel: ThreatLevel = ThreatLevel.MEDIUM
) {
    if (reasons.isEmpty()) return
    val accent = threatLevel.toColor()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Text(
                text = "Why it was flagged",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            reasons.forEach { reason -> FlagReasonRow(reason, accent) }
        }
    }
}

@Composable
private fun FlagReasonRow(reason: FlagReason, accent: androidx.compose.ui.graphics.Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // One node; the bar's length is spoken as text, not left to colour and length
            .clearAndSetSemantics { contentDescription = flagReasonSpokenText(reason) },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = reason.label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            reason.points?.let { points ->
                Text(
                    text = "+$points",
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        reason.share?.let { share ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FlockTheme.spacing.xs)
                    .clip(FlockTheme.shapes.full)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(share.coerceIn(0f, 1f))
                        .height(FlockTheme.spacing.xs)
                        .clip(FlockTheme.shapes.full)
                        .background(accent)
                )
            }
        }
    }
}

// ==================== PREVIEWS ====================

private fun previewFlagDetection() = Detection(
    protocol = DetectionProtocol.CELLULAR,
    detectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
    deviceType = DeviceType.STINGRAY_IMSI,
    rssi = -61,
    signalStrength = SignalStrength.GOOD,
    threatLevel = ThreatLevel.HIGH,
    threatScore = 78,
    seenCount = 3,
    matchedPatterns = "Encryption downgrade to 2G, New tower in area"
)

@Composable
private fun FlagReasonsPreviewContent() {
    val detection = previewFlagDetection()
    Box(
        Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        DetectionFlagReasonsSection(
            reasons = detectionFlagReasons(detection, null),
            threatLevel = detection.threatLevel
        )
    }
}

@Preview(name = "Flag reasons - dark", widthDp = 390)
@Composable
private fun DetectionFlagReasonsDarkPreview() {
    FlockYouTheme { FlagReasonsPreviewContent() }
}

@Preview(name = "Flag reasons - light", widthDp = 390)
@Composable
private fun DetectionFlagReasonsLightPreview() {
    FlockYouTheme(darkTheme = false) { FlagReasonsPreviewContent() }
}
