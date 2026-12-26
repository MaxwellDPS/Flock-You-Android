package com.flockyou.ai

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Writes the optional AI overview of a [PeriodSummary] with the on-device model. The figures come from
 * [PeriodSummaryBuilder] and are complete without it.
 */
@Singleton
class SurveillanceSummarizer @Inject constructor(
    private val detectionAnalyzer: DetectionAnalyzer
) {
    /** Null when AI is off, no model is loaded, or the text did not hold to the facts. */
    suspend fun overview(summary: PeriodSummary): String? {
        if (summary.isEmpty) return null
        return SummaryOverview.accept(detectionAnalyzer.generateText { _, _ -> SummaryOverview.prompt(summary) }, summary)
    }
}
