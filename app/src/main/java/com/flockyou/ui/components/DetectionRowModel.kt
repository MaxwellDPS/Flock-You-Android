package com.flockyou.ui.components

import androidx.compose.runtime.Immutable
import com.flockyou.ai.EnrichmentStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.fpReasonText
import com.flockyou.util.CopyText

/** `contentType` for [DetectionRow] items in lazy lists. */
const val DETECTION_ROW_CONTENT_TYPE = "detection_row"

/** A re-sighting counts as "seen again" once it is this much later than the first sighting. */
internal const val SEEN_AGAIN_THRESHOLD_MS = 60_000L

/** fpScore at or above which a detection reads "Likely safe" (same cut as the history card). */
internal const val LIKELY_SAFE_FP_SCORE = 0.7f

/** fpCategory values that record the user's own verdict. */
internal const val FP_CATEGORY_USER_REVIEWED = "USER_REVIEWED"
internal const val FP_CATEGORY_USER_MARKED_FP = "USER_MARKED_FP"

/**
 * Everything a [DetectionRow] draws, computed once off the main thread by [buildDetectionRowModel].
 *
 * The model carries every field in both modes. Which ones are drawn (simple vs advanced) is
 * decided at render time from [LocalAdvancedMode], so toggling the switch never needs a rebuild.
 *
 * @property title friendly name: the device type's display name, or the advertised device name
 *   when the type itself is an "unknown" bucket and the name says something
 * @property rawTypeName the raw `DeviceType` enum name (advanced mode)
 * @property subtitle plain-language status line (both modes)
 * @property metaLine "<protocol> · <short context>"
 * @property timeLabel last-seen label, see [lastSeenRowLabel]
 * @property identifierLine MAC / SSID / cell id line, see [detectionIdentifierLine] (advanced mode)
 * @property signalShortLabel the measured value ("-61 dBm") or "Unknown" (advanced mode)
 * @property relatedCount number of related detections, supplied by the caller
 * @property seenAgain true when the device was seen again after it was first detected
 * @property enrichmentLabel analysis state ("Pending analysis", "Rule-based analysis", "AI analyzed")
 * @property isAnalyzing an on-demand analysis of this detection is running right now
 *   (`MainUiState.analyzingDetectionId == id`; advanced mode, manifest 2b)
 * @property isQueued the user asked to prioritize this detection's enrichment and it has not
 *   finished yet (`MainViewModel.prioritizedEnrichmentIds` contains id; advanced mode, manifest 2b)
 * @property canPrioritize the Prioritize / "AI analysis" action makes sense for this row
 *   ([EnrichmentStatus.canPrioritize]: pending, or rule-based with an active LLM engine, and no
 *   user verdict; advanced mode, manifest 2b)
 */
@Immutable
data class DetectionRowModel(
    val id: String,
    val threatLevel: ThreatLevel,
    val protocol: DetectionProtocol,
    val title: String,
    val rawTypeName: String,
    val subtitle: String,
    val metaLine: String,
    val timeLabel: String,
    val identifierLine: String,
    val signal: SignalReading,
    val signalShortLabel: String,
    val confirmedThreat: Boolean,
    val userNote: String?,
    val seenCount: Int,
    val relatedCount: Int,
    val seenAgain: Boolean,
    val fpScore: Float?,
    val llmAnalyzed: Boolean,
    val fpCategory: String?,
    // Extra fields kept so nothing the history row could show is lost.
    val deviceName: String?,
    val fpReason: String?,
    val isActive: Boolean,
    val threatScore: Int,
    val detectionMethodName: String,
    val enrichmentLabel: String,
    val firstSeen: Long,
    val lastSeen: Long,
    // Live analysis activity (manifest 2b). Defaults keep callers that do not track it compiling;
    // overlay the live values with [withAnalysisActivity].
    val isAnalyzing: Boolean = false,
    val isQueued: Boolean = false,
    val canPrioritize: Boolean = false,
    // Row layout (DetectionRowFacts.kt). Defaults keep hand-built models compiling.
    val name: String? = null,
    val kindLine: String = "",
    val identityFacts: List<DetectionRowFact> = emptyList()
) {
    /** What the row leads with: the SSID / advertised name / network when there is one, else [title]. */
    val headline: String get() = name ?: title

    /** Line under the headline; [metaLine] for models built without one. */
    val kindLineOrMeta: String get() = kindLine.ifBlank { metaLine }

    /** True when [fpCategory] records the user's own verdict (reviewed / marked false positive / ...). */
    val hasUserVerdict: Boolean get() = EnrichmentStatus.hasUserVerdict(fpCategory)

    /** "FP 42%" when the detection has a false-positive score, else null. */
    val fpScoreLabel: String?
        get() = fpScore?.let { "FP ${(it.coerceIn(0f, 1f) * 100).toInt()}%" }

    /** "Analyzing..." while a run is active, "Queued" while prioritized, else null (advanced mode). */
    val analysisActivityLabel: String?
        get() = when {
            isAnalyzing -> ANALYZING_LABEL
            isQueued -> QUEUED_LABEL
            else -> null
        }

    /** True when the row should offer the Prioritize / "AI analysis" action (advanced mode). */
    val showPrioritizeAction: Boolean get() = canPrioritize && !isAnalyzing && !isQueued

    /**
     * Returns this model with the live analysis state applied: [analyzingDetectionId] from
     * `MainUiState.analyzingDetectionId`, [queuedIds] from `prioritizedEnrichmentIds`. Returns
     * `this` (same instance) when nothing changes, so stable lazy-list items are not recomposed.
     */
    fun withAnalysisActivity(analyzingDetectionId: String?, queuedIds: Set<String>): DetectionRowModel {
        val analyzing = analyzingDetectionId == id
        val queued = id in queuedIds
        return if (analyzing == isAnalyzing && queued == isQueued) this
        else copy(isAnalyzing = analyzing, isQueued = queued)
    }
}

/** Row label while an on-demand analysis of the detection is running (same text as the old card). */
const val ANALYZING_LABEL = "Analyzing..."

/** Row label while the detection's enrichment is prioritized and waiting for the worker. */
const val QUEUED_LABEL = "Queued"

/**
 * Applies the live analysis state to every row; rows whose state did not change keep their
 * instance. Pure, so it can run in the same off-main-thread `combine` that builds the rows.
 */
fun List<DetectionRowModel>.withAnalysisActivity(
    analyzingDetectionId: String?,
    queuedIds: Set<String>
): List<DetectionRowModel> = map { it.withAnalysisActivity(analyzingDetectionId, queuedIds) }

/**
 * Builds the row model of [detection]. Pure (no Android or Compose calls), so ViewModels can run it
 * on `Dispatchers.Default`. It never drops a field: simple / advanced selection happens at render time.
 *
 * @param now the clock used for [DetectionRowModel.timeLabel]
 * @param relatedCount related-detection count for the "N related" chip
 * @param analyzingDetectionId `MainUiState.analyzingDetectionId`, for [DetectionRowModel.isAnalyzing]
 * @param queuedIds `MainViewModel.prioritizedEnrichmentIds`, for [DetectionRowModel.isQueued]
 * @param llmEngineActive `EnrichmentStatus.llmEngineActive`, for [DetectionRowModel.canPrioritize]
 */
fun buildDetectionRowModel(
    detection: Detection,
    now: Long,
    relatedCount: Int = 0,
    analyzingDetectionId: String? = null,
    queuedIds: Set<String> = emptySet(),
    llmEngineActive: Boolean = false
): DetectionRowModel {
    val signal = detection.signalReading()
    val lastSeen = detection.lastSeenAt()
    val name = detectionRowName(detection)
    val title = detectionRowTitle(detection)
    val enrichmentState = EnrichmentStatus.stateOf(detection.analyzedAt, detection.llmAnalyzed)
    return DetectionRowModel(
        id = detection.id,
        threatLevel = detection.threatLevel,
        protocol = detection.protocol,
        title = title,
        rawTypeName = detection.deviceType.name,
        subtitle = detectionRowSubtitle(detection),
        metaLine = detectionRowMetaLine(detection),
        timeLabel = lastSeenRowLabel(detection, now),
        identifierLine = detectionIdentifierLine(detection),
        signal = signal,
        signalShortLabel = signal.shortLabel,
        confirmedThreat = detection.confirmedThreat,
        userNote = detection.userNote?.takeIf { it.isNotBlank() },
        seenCount = detection.seenCount,
        relatedCount = relatedCount.coerceAtLeast(0),
        seenAgain = detection.lastSeenTimestamp > detection.timestamp + SEEN_AGAIN_THRESHOLD_MS,
        fpScore = detection.fpScore,
        llmAnalyzed = detection.llmAnalyzed,
        fpCategory = detection.fpCategory,
        deviceName = detection.deviceName,
        fpReason = detection.fpReasonText(),
        isActive = detection.isActive,
        threatScore = detection.threatScore,
        detectionMethodName = detection.detectionMethod.displayName,
        enrichmentLabel = EnrichmentStatus.label(enrichmentState),
        firstSeen = minOf(detection.timestamp, lastSeen),
        lastSeen = lastSeen,
        isAnalyzing = analyzingDetectionId != null && analyzingDetectionId == detection.id,
        isQueued = detection.id in queuedIds,
        canPrioritize = EnrichmentStatus.canPrioritize(
            enrichmentState,
            llmEngineActive,
            EnrichmentStatus.hasUserVerdict(detection.fpCategory)
        ),
        name = name,
        kindLine = detectionRowKindLine(detection, name),
        identityFacts = detectionRowIdentityFacts(detection, name ?: title)
    )
}

/**
 * The friendly title. The device type's display name, except for the catch-all "unknown" types,
 * where an advertised name (when it is a real value) tells the user more.
 */
internal fun detectionRowTitle(detection: Detection): String {
    val friendly = detection.deviceType.displayName
    val isGenericType = detection.deviceType.name.contains("UNKNOWN")
    val name = detection.deviceName?.trim()?.takeUnless { CopyText.isPlaceholder(it) }
    return if (isGenericType && name != null) name else friendly
}

/**
 * The plain-language subtitle: the user's verdict first, then a confident false-positive verdict,
 * then a sentence for the severity, then activity / repeat sightings. Ported from the history card
 * (`getSimpleDescription` in SwipeableDetectionCard.kt) so both rows read the same.
 */
fun detectionRowSubtitle(detection: Detection): String {
    val severity = detection.threatLevel.severity
    return when {
        detection.fpCategory == FP_CATEGORY_USER_REVIEWED -> "Reviewed - ${detection.deviceType.displayName}"
        detection.fpCategory == FP_CATEGORY_USER_MARKED_FP -> "False positive - safe"
        (detection.fpScore ?: 0f) >= LIKELY_SAFE_FP_SCORE ->
            "Likely safe - ${detection.fpReasonText() ?: "common device"}"
        // A following row is never hidden by Quiet trackers; say why it is here
        detection.detectionMethod == DetectionMethod.TRACKER_FOLLOWING -> "Seen with you at several places"
        // Aircraft: which signal, never "confirmed" (ADS-B is unauthenticated)
        com.flockyou.adsb.detect.AircraftDetectionText.rowSubtitle(detection) != null ->
            com.flockyou.adsb.detect.AircraftDetectionText.rowSubtitle(detection)!!
        severity == ThreatLevel.CRITICAL.severity -> "Very strong signs of surveillance or tracking"
        severity == ThreatLevel.HIGH.severity -> "Strong signs of surveillance or tracking"
        severity == ThreatLevel.MEDIUM.severity -> "Possible surveillance equipment"
        detection.isActive -> "Currently active nearby"
        detection.seenCount > 3 -> "Seen ${detection.seenCount} times in this area"
        else -> detection.deviceType.displayName
    }
}

/** "<protocol> · <context>": the repeat count when seen more than once, else how it was detected. */
internal fun detectionRowMetaLine(detection: Detection): String {
    val context = if (detection.seenCount > 1) {
        "seen ${detection.seenCount} times"
    } else {
        detection.detectionMethod.displayName
    }
    val protocol = if (com.flockyou.adsb.detect.AircraftDetectionText.isAircraft(detection)) {
        com.flockyou.adsb.detect.AircraftDetectionText.META_PREFIX
    } else detection.protocol.displayName
    return "$protocol · $context"
}
