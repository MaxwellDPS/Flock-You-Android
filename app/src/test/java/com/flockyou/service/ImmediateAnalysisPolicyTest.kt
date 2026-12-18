package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class ImmediateAnalysisPolicyTest {

    private fun detection(level: ThreatLevel, confirmed: Boolean = false) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.AIRTAG_DETECTED,
        deviceType = DeviceType.AIRTAG,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        confirmedThreat = confirmed
    )

    @Test
    fun `medium and above are analysed at once, low and info wait for the periodic run`() {
        val expected = mapOf(
            ThreatLevel.CRITICAL to true, ThreatLevel.HIGH to true, ThreatLevel.MEDIUM to true,
            ThreatLevel.LOW to false, ThreatLevel.INFO to false
        )
        for (level in ThreatLevel.values()) {
            assertEquals(level.name, expected[level], ImmediateAnalysisPolicy.wantsImmediateAnalysis(detection(level)))
        }
    }

    @Test
    fun `a detection the user confirmed is analysed at once whatever its level`() {
        assertEquals(true, ImmediateAnalysisPolicy.wantsImmediateAnalysis(detection(ThreatLevel.LOW, confirmed = true)))
    }
}
