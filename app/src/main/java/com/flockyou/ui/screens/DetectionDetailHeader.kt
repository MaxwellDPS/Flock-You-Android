package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.LIKELY_SAFE_FP_SCORE
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.LocalPlaceBaseline
import com.flockyou.ui.components.PlaceBaselineLine
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.detectionIdentifierLine
import com.flockyou.ui.components.detectionRowTitle
import com.flockyou.ui.components.generateDetectionInsight
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.threatLevelContentDescription
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer
import java.util.Calendar

/** Confidence word of the header; see [detectionConfidenceWord]. */
internal enum class ConfidenceWord(val label: String) { LOW("Low"), MEDIUM("Medium"), HIGH("High") }

/**
 * How sure the app is that this is what it says, in one word.
 *
 * - The false-positive analysis wins when it says "likely safe" (fpScore at or above
 *   [LIKELY_SAFE_FP_SCORE]): LOW.
 * - Otherwise the confidence estimate of the score breakdown ([estimatedScoreConfidence], from
 *   persistence and measured signal): 0.8 and above HIGH, 0.6 and above MEDIUM, else LOW.
 */
internal fun detectionConfidenceWord(detection: Detection): ConfidenceWord {
    val fp = detection.fpScore
    if (fp != null && fp >= LIKELY_SAFE_FP_SCORE) return ConfidenceWord.LOW
    val estimate = estimatedScoreConfidence(detection)
    return when {
        estimate >= 0.8 -> ConfidenceWord.HIGH
        estimate >= 0.6 -> ConfidenceWord.MEDIUM
        else -> ConfidenceWord.LOW
    }
}

/**
 * Severity plus device class, e.g. "High severity - cell interception device detected".
 * Ported from the old ThreatHeader (getThreatContextText); shown under the title in both modes.
 */
internal fun detectionThreatContext(threatLevel: ThreatLevel, deviceType: DeviceType): String {
    val severityText = when (threatLevel) {
        ThreatLevel.CRITICAL -> "Critical severity"
        ThreatLevel.HIGH -> "High severity"
        ThreatLevel.MEDIUM -> "Medium severity"
        ThreatLevel.LOW -> "Low severity"
        ThreatLevel.INFO -> "Informational"
    }
    return "$severityText - ${detectionDeviceClassContext(deviceType)}"
}

/** [detectionThreatContext] of a detection. */
internal fun detectionThreatContext(detection: Detection): String =
    detectionThreatContext(detection.threatLevel, detection.deviceType)

private val CELL_INTERCEPTION_TYPES = setOf(
    DeviceType.STINGRAY_IMSI, DeviceType.CELLEBRITE_FORENSICS, DeviceType.GRAYKEY_DEVICE
)
private val SURVEILLANCE_CAMERA_TYPES = setOf(
    DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.LICENSE_PLATE_READER,
    DeviceType.PENGUIN_SURVEILLANCE, DeviceType.PIGVISION_SYSTEM
)
private val ACOUSTIC_SENSOR_TYPES = setOf(
    DeviceType.RAVEN_GUNSHOT_DETECTOR, DeviceType.SHOTSPOTTER, DeviceType.ULTRASONIC_BEACON
)
private val TRACKER_TYPES = setOf(
    DeviceType.AIRTAG, DeviceType.APPLE_FIND_MY_DEVICE, DeviceType.TILE_TRACKER, DeviceType.SAMSUNG_SMARTTAG,
    DeviceType.GENERIC_BLE_TRACKER, DeviceType.TRACKING_DEVICE
)
private val HACKING_TOOL_TYPES = setOf(
    DeviceType.FLIPPER_ZERO, DeviceType.FLIPPER_ZERO_SPAM, DeviceType.WIFI_PINEAPPLE, DeviceType.HACKRF_SDR
)
private val COVERT_TYPES = setOf(DeviceType.DRONE, DeviceType.HIDDEN_CAMERA, DeviceType.HIDDEN_TRANSMITTER)
private val SIGNAL_MANIPULATION_TYPES = setOf(DeviceType.GNSS_SPOOFER, DeviceType.GNSS_JAMMER, DeviceType.RF_JAMMER)
private val SMART_HOME_CAMERA_TYPES = setOf(
    DeviceType.RING_DOORBELL, DeviceType.NEST_CAMERA, DeviceType.WYZE_CAMERA, DeviceType.ARLO_CAMERA
)

private fun detectionDeviceClassContext(deviceType: DeviceType): String = when (deviceType) {
    in CELL_INTERCEPTION_TYPES -> "cell interception device detected"
    in SURVEILLANCE_CAMERA_TYPES -> "surveillance camera detected"
    in ACOUSTIC_SENSOR_TYPES -> "acoustic sensor detected"
    in TRACKER_TYPES -> "tracking device detected"
    in HACKING_TOOL_TYPES -> "hacking tool detected"
    in COVERT_TYPES -> "covert surveillance detected"
    in SIGNAL_MANIPULATION_TYPES -> "signal manipulation detected"
    in SMART_HOME_CAMERA_TYPES -> "smart home camera nearby"
    DeviceType.ROGUE_AP -> "rogue access point detected"
    // Observations, not a detected device (ObservationDeviceTypes)
    DeviceType.CELLULAR_ANOMALY -> "unusual cell network behaviour, not proof of a fake tower"
    DeviceType.GNSS_ANOMALY -> "unusual satellite positioning readings, not proof of an attack"
    // An indication from an unauthenticated broadcast, not a detected device
    DeviceType.SURVEILLANCE_AIRCRAFT -> "aircraft flagged by your watch list or its flight path"
    DeviceType.MAN_IN_MIDDLE -> "network attack detected"
    else -> "surveillance device detected"
}

/**
 * Every field of the place baseline assessment, including the derived [BaselineAssessment.suppressible]
 * and the never-suppress reason with its wording. Shown in advanced mode under the header.
 */
internal fun placeBaselineRawFields(assessment: BaselineAssessment): List<RawField> = listOf(
    RawField("status", assessment.status.name),
    RawField("placeId", assessment.placeId ?: "null"),
    RawField("placeName", assessment.placeName ?: "null"),
    RawField("blockReason", assessment.blockReason?.name ?: "null"),
    RawField("blockReason.description", assessment.blockReason?.description ?: "null"),
    RawField("suppressible", assessment.suppressible.toString())
)

/** "HH:mm" for a time today, "d MMM HH:mm" for another day. */
internal fun headerTimeLabel(epochMillis: Long, now: Long): String {
    val day = Calendar.getInstance().apply { timeInMillis = now }
    val then = Calendar.getInstance().apply { timeInMillis = epochMillis }
    val sameDay = day.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        day.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    return UiTimeFormat.format(epochMillis, if (sameDay) "HH:mm" else "d MMM HH:mm")
}

/** The chip row under the title: first / last seen, sighting count, confidence. */
internal fun detectionHeaderChips(detection: Detection, now: Long): List<String> {
    val last = detection.lastSeenAt()
    val first = minOf(detection.timestamp, last)
    return listOf(
        "First ${headerTimeLabel(first, now)}",
        "Last ${headerTimeLabel(last, now)}",
        "Seen ${detection.seenCount}×",
        "${detectionConfidenceWord(detection).label} confidence"
    )
}

/**
 * One or two calm sentences on what was seen. Uses what the detector measured when [enriched]
 * has it (a network downgrade, places a device was seen ...), else the rule-based insight summary.
 */
internal fun detectionHeaderExplanation(detection: Detection, enriched: EnrichedDetectorData?): String {
    val fromEnriched: String? = when (enriched) {
        is EnrichedDetectorData.Cellular -> cellularExplanation(enriched.analysis)
        is EnrichedDetectorData.Ble -> enriched.analysis.takeIf { it.isFollowingUser }?.let {
            "This device was seen at ${it.distinctLocationCount} different places over ${it.durationMinutes} minutes."
        }
        is EnrichedDetectorData.WifiFollowing -> enriched.analysis.takeIf { it.distinctLocations > 1 }?.let {
            "This network appeared at ${it.distinctLocations} places you visited."
        }
        is EnrichedDetectorData.Ultrasonic -> enriched.analysis.probableSourceDescription.takeIf { it.isNotBlank() }
        is EnrichedDetectorData.TpmsFollowing -> enriched.analysis.takeIf { it.distinctLocations > 1 }?.let {
            "The same tyre pressure sensor was picked up at ${it.distinctLocations} places on your route."
        }
        is EnrichedDetectorData.Shannon -> enriched.anomaly.description.takeIf { it.isNotBlank() }
        else -> null
    }
    return fromEnriched ?: generateDetectionInsight(detection).summary
}

private fun cellularExplanation(a: CellularMonitor.CellularAnomalyAnalysis): String? {
    if (a.encryptionDowngradeChain.size < 2) return null
    val stationary = a.movementKnown && a.movementType == CellularMonitor.MovementType.STATIONARY
    val first = "Your phone was moved from ${a.encryptionDowngradeChain.first()} to " +
        "${a.encryptionDowngradeChain.last()}" + (if (stationary) " while you were not moving." else ".")
    val second = if (a.downgradeWithNewTower) " A tower your phone had not seen before appeared at the same time." else ""
    return first + second
}

/** Spoken hero title: the name, then the threat level ("Body camera. Threat level: High"). */
internal fun detectionHeroSpokenTitle(title: String, level: ThreatLevel): String =
    "$title. ${threatLevelContentDescription(level)}"

/** Spoken threat score: "Threat score 74 out of 100". */
internal fun detectionScoreSpokenText(score: Int): String = "Threat score ${score.coerceIn(0, 100)} out of 100"

/** Spoken form of a header chip: "Seen 4×" reads "Seen 4 times". */
internal fun detectionHeaderChipSpoken(chip: String): String = chip.replace("×", " times")

/** Everything the header draws, computed once per detection. */
@Immutable
internal data class DetectionHeaderModel(
    val title: String,
    val threatContext: String,
    val explanation: String,
    val chips: List<String>,
    val rawTypeName: String,
    val identifierLine: String,
    val lastSeen: String
)

internal fun buildDetectionHeaderModel(
    detection: Detection,
    enriched: EnrichedDetectorData?,
    now: Long
): DetectionHeaderModel = DetectionHeaderModel(
    title = detectionRowTitle(detection),
    threatContext = detectionThreatContext(detection),
    explanation = detectionHeaderExplanation(detection, enriched),
    chips = detectionHeaderChips(detection, now),
    rawTypeName = detection.deviceType.name,
    identifierLine = detectionIdentifierLine(detection),
    lastSeen = headerTimeLabel(detection.lastSeenAt(), now)
)

/**
 * Hero header of the detection detail screen: what it is in everyday words, how serious, when it was
 * last seen and what it means, then the place baseline line and the user's note.
 * Advanced mode adds the stored score, the row title, device class, raw device type, identifier line,
 * what the detector measured, the time / count / confidence chips, the state words (ACTIVE,
 * CONFIRMED) and every place baseline field.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetectionDetailHeader(
    detection: Detection,
    enrichedData: EnrichedDetectorData?,
    plain: PlainExplanation,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    val placeBaseline = LocalPlaceBaseline.current
    val model = remember(detection, enrichedData) {
        buildDetectionHeaderModel(detection, enrichedData, System.currentTimeMillis())
    }
    val variant = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Text(
            text = plain.title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            // The hero title is the screen's first heading and speaks the threat level with the name
            modifier = Modifier.semantics {
                heading()
                contentDescription = detectionHeroSpokenTitle(plain.title, detection.threatLevel)
            }
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            ThreatBadge(detection.threatLevel)
            Text(
                text = plain.severityWord,
                style = MaterialTheme.typography.titleSmall,
                color = detection.threatLevel.toTextColor()
            )
            Text(
                text = "Last seen ${model.lastSeen}",
                style = MaterialTheme.typography.bodyMedium,
                color = variant
            )
        }

        Text(
            text = plain.meaning,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )

        if (advanced) {
            Text(
                text = buildAnnotatedString {
                    append("Threat score ")
                    withStyle(
                        SpanStyle(
                            color = detection.threatLevel.toTextColor(),
                            fontWeight = FontWeight.Bold,
                            fontSize = MaterialTheme.typography.titleSmall.fontSize
                        )
                    ) { append(detection.threatScore.coerceIn(0, 100).toString()) }
                    append(" / 100")
                },
                style = MaterialTheme.typography.labelMedium,
                color = variant,
                modifier = Modifier.semantics { contentDescription = detectionScoreSpokenText(detection.threatScore) }
            )
            Text(
                text = model.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = model.threatContext,
                style = MaterialTheme.typography.labelLarge,
                color = detection.threatLevel.toTextColor()
            )
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                Text(text = model.rawTypeName, style = FlockTheme.typography.dataSmall, color = variant)
                Text(
                    text = model.identifierLine,
                    style = FlockTheme.typography.dataMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(text = model.explanation, style = MaterialTheme.typography.bodyMedium, color = variant)

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                model.chips.forEach { chip ->
                    Text(
                        text = chip,
                        style = MaterialTheme.typography.labelMedium,
                        color = variant,
                        modifier = Modifier.semantics { contentDescription = detectionHeaderChipSpoken(chip) }
                    )
                }
            }

            val states = buildList<Pair<String, Color>> {
                if (detection.isActive) add("ACTIVE" to MaterialTheme.colorScheme.primary)
                if (detection.confirmedThreat) add("CONFIRMED" to detection.threatLevel.toTextColor())
            }
            if (states.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                ) {
                    states.forEach { (label, color) -> HeaderStateTag(label, color) }
                }
            }
        }

        // Label plus explanation (why a baseline device still alerts, or that it is new at the place);
        // PlaceBaselineLine draws nothing when the assessment has no label.
        placeBaseline?.let { PlaceBaselineLine(it) }
        if (advanced && placeBaseline != null) {
            val baselineFields = remember(placeBaseline) { placeBaselineRawFields(placeBaseline) }
            RawFieldsSection(fields = baselineFields, title = "Place baseline fields")
        }

        detection.userNote?.takeIf { it.isNotBlank() }?.let { note ->
            Surface(
                shape = FlockTheme.shapes.sm,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .padding(FlockTheme.spacing.md)
                        .semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                ) {
                    Text(text = "Your note", style = MaterialTheme.typography.labelSmall, color = variant)
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

/** A state word on a tint of its own colour. The word carries the meaning; the colour only supports it. */
@Composable
private fun HeaderStateTag(label: String, color: Color) {
    Surface(shape = FlockTheme.shapes.sm, color = color.tintedContainer()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
        )
    }
}

// ==================== PREVIEWS ====================

private fun previewHeaderDetection() = Detection(
    protocol = DetectionProtocol.CELLULAR,
    detectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
    deviceType = DeviceType.STINGRAY_IMSI,
    rssi = -61,
    signalStrength = SignalStrength.GOOD,
    threatLevel = ThreatLevel.HIGH,
    threatScore = 78,
    manufacturer = "Cell: 48211",
    seenCount = 3,
    confirmedThreat = true,
    userNote = "Seen outside the courthouse again."
)

@Composable
private fun HeaderPreviewContent(advanced: Boolean) {
    ProvideAdvancedMode(advancedMode = advanced) {
        CompositionLocalProvider(
            LocalPlaceBaseline provides BaselineAssessment(status = BaselineStatus.NEW_AT_PLACE, placeName = "Home")
        ) {
            Column(
                Modifier
                    .background(MaterialTheme.colorScheme.background)
                    .padding(FlockTheme.spacing.lg)
            ) {
                previewHeaderDetection().let {
                    DetectionDetailHeader(
                        detection = it,
                        enrichedData = null,
                        plain = buildPlainExplanation(it, null, null, System.currentTimeMillis())
                    )
                }
            }
        }
    }
}

@Preview(name = "Detail header - dark", widthDp = 390)
@Composable
private fun DetectionDetailHeaderDarkPreview() {
    FlockYouTheme { HeaderPreviewContent(advanced = false) }
}

@Preview(name = "Detail header - light", widthDp = 390)
@Composable
private fun DetectionDetailHeaderLightPreview() {
    FlockYouTheme(darkTheme = false) { HeaderPreviewContent(advanced = false) }
}

@Preview(name = "Detail header - advanced dark", widthDp = 390)
@Composable
private fun DetectionDetailHeaderAdvancedPreview() {
    FlockYouTheme { HeaderPreviewContent(advanced = true) }
}
