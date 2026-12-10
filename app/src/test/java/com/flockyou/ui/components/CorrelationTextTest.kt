package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CorrelationTextTest {

    @Test
    fun `score is shown with its basis`() {
        // Test drive: "1 related detections" and a bare "100% confidence"
        assertEquals(
            "Pattern score 100%, based on 1 detection at 21 locations over 41 minutes",
            correlationScoreLabel(1.0f, detectionCount = 1, locationCount = 21, durationMs = 41 * 60_000L)
        )
        assertEquals(
            "Pattern score 62%, based on 2 detections",
            correlationScoreLabel(0.62f, detectionCount = 2)
        )
        assertEquals(
            "Pattern score 70%, based on 3 detections at 1 location",
            correlationScoreLabel(0.7f, detectionCount = 3, locationCount = 1, durationMs = 0)
        )
    }

    @Test
    fun `never the word confidence, never a bare percentage`() {
        val label = correlationScoreLabel(1.0f, detectionCount = 1)
        assertFalse(label.contains("confidence", ignoreCase = true))
        assertFalse(label.endsWith("%"))
    }
}
