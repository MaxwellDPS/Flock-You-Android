package com.flockyou.ai

import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Feedback Learning": the user's verdicts move the shown confidence and nothing else. */
class AnalysisFeedbackTrackerTest {

    private val repository = mockk<DetectionRepository>()
    private val tracker = AnalysisFeedbackTracker(mockk(relaxed = true), repository)

    private val analysis = AiAnalysisResult(
        success = true, analysis = "text", threatAssessment = "assessment", confidence = 0.8f
    )

    private fun row(id: Int): Detection = wifi(id = "d$id", bssid = null, ssid = "net-$id")
    private fun safe(id: Int) = row(id).copy(fpCategory = FalsePositiveAnalyzer.USER_MARKED_FP_CATEGORY)
    private fun concerning(id: Int) = row(id).copy(confirmedThreat = true)

    private fun apply(rows: List<Detection>): AiAnalysisResult {
        val type = row(0).deviceType
        return AnalysisFeedbackRules.apply(analysis, AnalysisFeedbackRules.statsOf(rows, type), type)
    }

    @Test
    fun `only confidence and technical details change`() {
        val result = apply(List(6) { safe(it) })

        assertTrue(result.confidence < analysis.confidence)
        assertEquals(
            analysis,
            result.copy(confidence = analysis.confidence, technicalDetails = analysis.technicalDetails)
        )
    }

    @Test
    fun `concerning verdicts raise the confidence`() {
        assertTrue(apply(List(6) { concerning(it) }).confidence > analysis.confidence)
    }

    @Test
    fun `fewer than five verdicts change nothing`() {
        assertSame(analysis, apply(List(4) { safe(it) }))
    }

    @Test
    fun `an undone or merely reviewed row and a test row are no verdict`() {
        val rows = List(4) { safe(it) } +
            safe(4).copy(fpCategory = null) +
            row(5).copy(fpCategory = "USER_REVIEWED") +
            safe(6).copy(matchedPatterns = "[\"[TEST_MODE]\"]")

        assertEquals(UserVerdictStats(safe = 4), AnalysisFeedbackRules.statsOf(rows, row(0).deviceType))
        assertSame(analysis, apply(rows))
    }

    @Test
    fun `ephemeral history is used without reading the database`() = runTest {
        val result = tracker.adjust(analysis, row(0), history = List(6) { safe(it) })

        assertTrue(result.confidence < analysis.confidence)
        verify(exactly = 0) { repository.getDetectionsByDeviceType(any()) }
    }

    @Test
    fun `without a history the stored rows are read`() = runTest {
        every { repository.getDetectionsByDeviceType(any()) } returns flowOf(List(6) { safe(it) })

        assertTrue(tracker.adjust(analysis, row(0), history = null).confidence < analysis.confidence)
    }
}
