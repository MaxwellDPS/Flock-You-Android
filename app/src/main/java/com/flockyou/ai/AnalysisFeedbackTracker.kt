package com.flockyou.ai

import android.content.Context
import android.util.Log
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.DetectionUpsertPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The user's verdicts on detections of one device type: "It's fine" ([safe]) and
 * "Concerning" ([concerning]).
 */
data class UserVerdictStats(
    val safe: Int = 0,
    val concerning: Int = 0
) {
    val total: Int get() = safe + concerning

    /** Fewer verdicts than this say nothing about a device type. */
    val isReliable: Boolean get() = total >= MIN_VERDICTS

    companion object {
        const val MIN_VERDICTS = 5
    }
}

/**
 * "Feedback Learning": how the user judged earlier detections of a type moves the confidence
 * shown with an analysis of that type.
 *
 * Only [AiAnalysisResult.confidence] and [AiAnalysisResult.technicalDetails] change. Threat
 * level, threat score, the false-positive estimate and alerts are never touched, so a run of
 * "It's fine" marks cannot make the app detect or report less.
 */
object AnalysisFeedbackRules {
    private const val MAX_SAFE_PENALTY = 0.4f
    private const val MAX_CONCERNING_BOOST = 0.1f
    private const val MIN_CONFIDENCE = 0.1f

    /** Counts the verdicts stored on [rows]. A row the user only reviewed is no verdict. */
    fun statsOf(rows: List<Detection>, deviceType: DeviceType): UserVerdictStats {
        val judged = rows.filter { it.deviceType == deviceType && !DetectionUpsertPolicy.isTestMode(it) }
        val concerning = judged.count { it.confirmedThreat }
        val safe = judged.count {
            !it.confirmedThreat && it.fpCategory == FalsePositiveAnalyzer.USER_MARKED_FP_CATEGORY
        }
        return UserVerdictStats(safe = safe, concerning = concerning)
    }

    /** Multiplier for the analysis confidence, 1.0 without enough verdicts. */
    fun confidenceFactor(stats: UserVerdictStats): Float {
        if (!stats.isReliable) return 1f
        // +1: a handful of verdicts never reaches the full penalty
        val safeRate = stats.safe.toFloat() / (stats.total + 1)
        val concerningRate = stats.concerning.toFloat() / stats.total
        return 1f - safeRate * MAX_SAFE_PENALTY + concerningRate * MAX_CONCERNING_BOOST
    }

    fun apply(analysis: AiAnalysisResult, stats: UserVerdictStats, deviceType: DeviceType): AiAnalysisResult {
        if (!analysis.success || !stats.isReliable) return analysis
        val factor = confidenceFactor(stats)
        val note = "Your verdicts on ${deviceType.displayName}: ${stats.concerning} concerning, " +
            "${stats.safe} fine. Confidence multiplied by ${String.format(java.util.Locale.US, "%.2f", factor)}."
        return analysis.copy(
            confidence = (analysis.confidence * factor).coerceIn(MIN_CONFIDENCE, 1f),
            technicalDetails = listOfNotNull(analysis.technicalDetails?.takeIf { it.isNotBlank() }, note)
                .joinToString("\n\n")
        )
    }
}

/**
 * Applies [AnalysisFeedbackRules] with the verdicts stored on the detections themselves.
 *
 * There is no feedback store of its own: the verdict already is a field of the detection
 * (`fpCategory`, `confirmedThreat`), wherever it was given (list, detail, notification). So an
 * undone verdict, a deleted detection, a wipe and the retention period all remove the feedback
 * with it, and in ephemeral mode nothing is written anywhere.
 */
@Singleton
class AnalysisFeedbackTracker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val detectionRepository: DetectionRepository
) {
    companion object {
        private const val TAG = "AnalysisFeedbackTracker"
        private const val LEGACY_STORE = "datastore/analysis_feedback.preferences_pb"
    }

    /**
     * @param history the detections held in memory (ephemeral mode), or null to read the database
     */
    suspend fun adjust(
        analysis: AiAnalysisResult,
        detection: Detection,
        history: List<Detection>?
    ): AiAnalysisResult = try {
        val rows = history ?: detectionRepository.getDetectionsByDeviceType(detection.deviceType).first()
        AnalysisFeedbackRules.apply(
            analysis,
            AnalysisFeedbackRules.statsOf(rows, detection.deviceType),
            detection.deviceType
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not read the user's verdicts", e)
        analysis
    }

    /**
     * Deletes the separate feedback file of older versions. The verdicts themselves go with
     * the detections.
     */
    suspend fun clearAllFeedback() {
        withContext(Dispatchers.IO) { File(context.filesDir, LEGACY_STORE).delete() }
    }
}
