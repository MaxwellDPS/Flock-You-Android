package com.flockyou.service

import com.flockyou.data.AutoAnalyzeLevel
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

    @Test
    fun `the default setting is medium and above`() {
        assertEquals(AutoAnalyzeLevel.MEDIUM, AutoAnalyzeLevel.DEFAULT)
        assertEquals(AutoAnalyzeLevel.DEFAULT, AutoAnalyzeLevel.fromId(null))
        assertEquals(AutoAnalyzeLevel.DEFAULT, AutoAnalyzeLevel.fromId("no-such-level"))
    }

    @Test
    fun `each setting analyses its own level and everything more severe`() {
        val analysed = mapOf(
            AutoAnalyzeLevel.OFF to emptySet(),
            AutoAnalyzeLevel.CRITICAL to setOf(ThreatLevel.CRITICAL),
            AutoAnalyzeLevel.HIGH to setOf(ThreatLevel.CRITICAL, ThreatLevel.HIGH),
            AutoAnalyzeLevel.MEDIUM to setOf(ThreatLevel.CRITICAL, ThreatLevel.HIGH, ThreatLevel.MEDIUM),
            AutoAnalyzeLevel.LOW to setOf(ThreatLevel.CRITICAL, ThreatLevel.HIGH, ThreatLevel.MEDIUM, ThreatLevel.LOW),
            AutoAnalyzeLevel.ALL to ThreatLevel.values().toSet()
        )
        assertEquals(AutoAnalyzeLevel.entries.toSet(), analysed.keys)
        for ((setting, levels) in analysed) {
            for (level in ThreatLevel.values()) {
                assertEquals(
                    "${setting.name} / ${level.name}",
                    level in levels,
                    ImmediateAnalysisPolicy.wantsImmediateAnalysis(detection(level), setting)
                )
            }
        }
    }

    @Test
    fun `off analyses nothing at once, not even a confirmed threat`() {
        assertEquals(
            false,
            ImmediateAnalysisPolicy.wantsImmediateAnalysis(detection(ThreatLevel.CRITICAL, confirmed = true), AutoAnalyzeLevel.OFF)
        )
    }

    @Test
    fun `a confirmed detection below the setting is still analysed at once`() {
        assertEquals(
            true,
            ImmediateAnalysisPolicy.wantsImmediateAnalysis(detection(ThreatLevel.INFO, confirmed = true), AutoAnalyzeLevel.CRITICAL)
        )
    }

    @Test
    fun `setting ids are unique and round-trip`() {
        assertEquals(AutoAnalyzeLevel.entries.size, AutoAnalyzeLevel.entries.map { it.id }.toSet().size)
        for (level in AutoAnalyzeLevel.entries) assertEquals(level, AutoAnalyzeLevel.fromId(level.id))
    }
}
