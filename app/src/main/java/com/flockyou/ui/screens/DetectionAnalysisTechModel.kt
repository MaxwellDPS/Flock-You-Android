package com.flockyou.ui.screens

import com.flockyou.ai.EnrichmentStatus
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModelStatus
import com.flockyou.data.model.Detection
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Advanced technical details of a detection's analysis (manifest 3c, 15a) and of its drone Remote ID snapshot
 * (manifest 3b, 15a) as visual groups. Pure, so the "every value the rows showed is still shown" contract is unit
 * tested (DetectionAnalysisTechModelTest).
 */

/** Activity of the analysis for this detection: analysing now, queued for the worker, or nothing running. */
internal fun analysisActivityText(isAnalyzing: Boolean, isEnrichmentQueued: Boolean): String = when {
    isAnalyzing -> "Analyzing…"
    isEnrichmentQueued -> "Queued"
    else -> "Idle"
}

private fun modelStatusTone(status: AiModelStatus?): TechTone = when (status) {
    AiModelStatus.Ready -> TechTone.GOOD
    is AiModelStatus.Error -> TechTone.HIGH
    is AiModelStatus.Downloading, AiModelStatus.Initializing -> TechTone.INFO
    else -> TechTone.NEUTRAL
}

/** A 0..1 score as a gauge on 0-100, with the exact stored value as its text. */
private fun unitGauge(label: String, value: Float, bands: List<com.flockyou.ui.components.viz.TechBand>, caption: String? = null) =
    TechBlock.Gauge(
        label = label,
        value = (value.coerceIn(0f, 1f) * 100f),
        min = 0f,
        max = 100f,
        valueText = value.toString(),
        bands = bands,
        caption = caption
    )

/**
 * Groups of the "Analysis technical details": how far enrichment got, the false-positive likelihood on its bands,
 * the AI model state, then (when there is an [aiResult]) the run itself, its false-positive verdict and the model's
 * text. The raw fields of [aiResult] follow the groups, folded.
 */
internal fun analysisTechGroups(
    detection: Detection,
    isAnalyzing: Boolean,
    isEnrichmentQueued: Boolean,
    userVerdict: Boolean,
    aiResult: AiAnalysisResult?,
    aiModelStatus: AiModelStatus?
): List<TechGroup> = buildList {
    val state = EnrichmentStatus.stateOf(detection.analyzedAt, detection.llmAnalyzed)
    val fp = detection.fpScore

    add(
        TechGroup(
            "How far did the analysis get?",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Enrichment", EnrichmentStatus.label(state), if (detection.llmAnalyzed) TechTone.GOOD else TechTone.NEUTRAL),
                        TechStat("Activity", analysisActivityText(isAnalyzing, isEnrichmentQueued), if (isAnalyzing || isEnrichmentQueued) TechTone.INFO else TechTone.NEUTRAL),
                        TechStat("AI model status", aiModelStatus?.let { aiModelStatusText(it) } ?: "not reported", modelStatusTone(aiModelStatus)),
                        TechStat("Analyzed at", detection.analyzedAt?.let { UiTimeFormat.format(it, SHARE_TIME_PATTERN) } ?: "—")
                    )
                ),
                TechBlock.Flags(
                    listOf(
                        TechFlag("llmAnalyzed", detection.llmAnalyzed, TechTone.INFO),
                        TechFlag("User verdict", userVerdict, TechTone.INFO)
                    )
                ),
                TechBlock.Fields(listOf("Analyzed at (Unix)" to (detection.analyzedAt?.toString() ?: "null")))
            )
        )
    )

    add(
        TechGroup(
            "Is it a false positive?",
            listOf(
                if (fp != null) {
                    TechBlock.Gauge(
                        label = "FP %",
                        value = fp.coerceIn(0f, 1f) * 100f,
                        min = 0f,
                        max = 100f,
                        valueText = "${(fp.coerceIn(0f, 1f) * 100).toInt()}%",
                        bands = TechBands.falsePositive,
                        caption = "Likelihood that this detection is harmless, not confidence in a verdict."
                    )
                } else {
                    TechBlock.Stats(listOf(TechStat("FP %", "not analysed")))
                },
                TechBlock.Note("fpReason", detection.fpReason ?: "null"),
                TechBlock.Fields(
                    listOf(
                        "fpScore" to (fp?.toString() ?: "null"),
                        "fpCategory" to (detection.fpCategory ?: "null")
                    )
                )
            )
        )
    )

    if (aiResult == null) return@buildList
    val r = aiResult

    add(
        TechGroup(
            "AI run",
            listOf(
                TechBlock.Flags(
                    listOf(
                        TechFlag("success", r.success, TechTone.GOOD),
                        TechFlag("wasOnDevice", r.wasOnDevice, TechTone.GOOD),
                        TechFlag("wasCancelled", r.wasCancelled, TechTone.MEDIUM)
                    )
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("modelUsed", r.modelUsed),
                        TechStat("processingTimeMs", "${r.processingTimeMs} ms")
                    )
                ),
                unitGauge("confidence", r.confidence, TechBands.trust),
                TechBlock.Note("error", r.error ?: "null", if (r.error.isNullOrBlank()) TechTone.NEUTRAL else TechTone.HIGH)
            )
        )
    )

    add(
        TechGroup(
            "AI false-positive verdict",
            listOf(
                TechBlock.Flags(
                    listOf(
                        TechFlag("isFalsePositive", r.isFalsePositive, TechTone.GOOD),
                        TechFlag("isFalsePositiveLikely", r.isFalsePositiveLikely, TechTone.GOOD)
                    )
                ),
                TechBlock.Gauge(
                    label = "falsePositiveLikelihoodPercent",
                    value = r.falsePositiveLikelihoodPercent.toFloat(),
                    min = 0f,
                    max = 100f,
                    valueText = "${r.falsePositiveLikelihoodPercent}%",
                    bands = TechBands.falsePositive
                ),
                unitGauge("falsePositiveConfidence", r.falsePositiveConfidence, TechBands.trust),
                TechBlock.Note("falsePositiveBanner", r.falsePositiveBanner ?: "null", if (r.falsePositiveBanner != null) TechTone.GOOD else TechTone.NEUTRAL),
                TechBlock.Bullets("falsePositiveReasons", r.falsePositiveReasons, TechTone.GOOD)
            )
        )
    )

    add(
        TechGroup(
            "AI text",
            listOf(
                TechBlock.Note("simpleExplanation", r.simpleExplanation ?: "null"),
                TechBlock.Note("threatAssessment", r.threatAssessment ?: "null"),
                TechBlock.Bullets("recommendations", r.recommendations),
                TechBlock.Fields(listOf("technicalDetails" to (r.technicalDetails ?: "null")))
            )
        )
    )
}

/** Track rows of the Remote ID technical details: time, lat, lon, alt, height, speed, dir ("-" when missing). */
internal fun remoteIdTrackLines(snapshot: RemoteIdSnapshot): List<String> =
    snapshot.trackPoints().map { p ->
        listOf(p.timeMs, p.latitude, p.longitude, p.altitudeM, p.heightM, p.speedMps, p.directionDeg)
            .joinToString(", ") { it?.toString() ?: "-" }
    }

/** Remote ID technical groups: broadcast identity (addresses, protocol), flight state, the sighting span and the track. */
internal fun remoteIdTechGroups(snapshot: RemoteIdSnapshot): List<TechGroup> {
    val track = remoteIdTrackLines(snapshot)
    return listOf(
        TechGroup(
            "Flight",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "Flight status",
                            snapshot.flightStatus?.let { name ->
                                snapshot.flightStatusEnum?.let { "$name (${it.displayText})" } ?: name
                            } ?: "—"
                        ),
                        TechStat(
                            "Flight pattern",
                            snapshot.flightPattern?.let { name ->
                                snapshot.flightPatternEnum?.let { "$name (${it.headline})" } ?: name
                            } ?: "—"
                        )
                    )
                ),
                TechBlock.Note("Flight detail", snapshot.flightDetail)
            )
        ),
        TechGroup(
            "Broadcast",
            listOf(
                TechBlock.Span(
                    startLabel = "First seen (Unix)",
                    start = snapshot.firstSeenAt.toString(),
                    endLabel = "Updated (Unix)",
                    end = snapshot.updatedAt.toString(),
                    middle = sightingSpanText(snapshot.firstSeenAt, snapshot.updatedAt)
                ),
                TechBlock.Stats(listOf(TechStat("Protocol version", snapshot.protocolVersion?.toString() ?: "—"))),
                TechBlock.Chips(
                    label = "Addresses",
                    items = snapshot.addresses.map { TechChip(it) },
                    mono = true,
                    entryText = snapshot.addresses.joinToString("\n").ifEmpty { "[]" }
                )
            )
        ),
        TechGroup(
            "Track",
            buildList {
                add(TechBlock.Stats(listOf(TechStat("Track points", track.size.toString()))))
                if (track.isNotEmpty()) add(TechBlock.Bullets("Track (time, lat, lon, alt, height, speed, dir)", track))
                add(TechBlock.Fields(listOf("Track (encoded)" to snapshot.track)))
            }
        )
    )
}
