package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import org.junit.Assert.assertEquals
import org.junit.Test

class SuspiciousNetworkScoreTest {
    private val critical = DetectionConstants.Cellular.IMSI_CRITICAL_THRESHOLD

    @Test
    fun `a quiet cell on a test network is still rated critical`() {
        assertEquals(critical, suspiciousNetworkScore(0))
        assertEquals(critical, suspiciousNetworkScore(DetectionConstants.Cellular.IMSI_LOW_THRESHOLD - 1))
    }

    @Test
    fun `a higher heuristic score is kept`() {
        assertEquals(97, suspiciousNetworkScore(97))
        assertEquals(100, suspiciousNetworkScore(140))
    }
}
