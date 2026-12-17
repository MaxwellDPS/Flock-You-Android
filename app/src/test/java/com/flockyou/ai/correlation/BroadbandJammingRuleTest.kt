package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.SubGhzFloorJamming
import com.flockyou.scanner.flipper.RaisedFloor
import com.flockyou.scanner.flipper.SubGhzFloorVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jamming fusion across unrelated receivers ([BroadbandJammingRule]). */
class BroadbandJammingRuleTest {

    private val minute = 60_000L
    private val t0 = 10_000_000L

    /** The Flipper's noise-floor jamming row, as the production code builds it. */
    private fun flipperFloor(at: Long, step: SubGhzFloorVerdict.Step = SubGhzFloorVerdict.Step.SUSPECTED) =
        SubGhzFloorJamming.toDetection(
            SubGhzFloorVerdict(
                step,
                listOf(RaisedFloor(315_000_000L, -60, -97), RaisedFloor(433_920_000L, -58, -98), RaisedFloor(868_350_000L, -61, -99)),
                observedFrequencies = 10, sustainedMs = 25_000L
            ),
            at
        )

    private fun row(
        id: String,
        protocol: DetectionProtocol,
        method: DetectionMethod,
        type: DeviceType,
        at: Long,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        source: DetectionSource = DetectionSource.UNKNOWN,
        mac: String? = null
    ) = Detection(
        id = id, timestamp = at, lastSeenTimestamp = at, protocol = protocol, detectionMethod = method,
        deviceType = type, rssi = -60, signalStrength = SignalStrength.GOOD, threatLevel = level,
        detectionSource = source, macAddress = mac
    )

    private fun gnssJam(at: Long, level: ThreatLevel = ThreatLevel.MEDIUM) =
        row("gnss", DetectionProtocol.GNSS, DetectionMethod.GNSS_JAMMING, DeviceType.GNSS_JAMMER, at, level)

    private fun wifiJam(at: Long) =
        row("wifi", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, at)

    private fun boardSubGhz(at: Long) =
        row("board", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, at,
            mac = DetectionAddress.BOARD_RF_ROW_PREFIX + "433920000")

    private fun boardSweep(at: Long) =
        row("sweep", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, at,
            mac = DetectionAddress.BOARD_RF_ROW_PREFIX + "2400")

    @Test
    fun `bands are told apart by receiver`() {
        assertEquals(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.bandOf(flipperFloor(t0)))
        assertEquals(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.bandOf(boardSubGhz(t0)))
        assertEquals(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.bandOf(boardSweep(t0)))
        assertEquals(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.bandOf(wifiJam(t0)))
        assertEquals(BroadbandJammingRule.Band.GNSS, BroadbandJammingRule.bandOf(gnssJam(t0)))
        val loss = row("loss", DetectionProtocol.GNSS, DetectionMethod.GNSS_SIGNAL_LOSS, DeviceType.UNKNOWN_SURVEILLANCE, t0)
        assertNull(BroadbandJammingRule.bandOf(loss))
        assertTrue(BroadbandJammingRule.isSupporting(loss))
    }

    @Test
    fun `one band alone is not a finding`() {
        assertNull(BroadbandJammingRule.evaluate(listOf(flipperFloor(t0))))
        // Two sub-GHz receivers are still one band
        assertNull(BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), boardSubGhz(t0))))
        assertTrue(BroadbandJammingRule.correlate(listOf(gnssJam(t0))).isEmpty())
    }

    @Test
    fun `sub-GHz and GNSS jamming together are one HIGH finding`() {
        val finding = BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), gnssJam(t0 + 2 * minute)))
        assertNotNull(finding)
        finding!!
        assertEquals(listOf(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.Band.GNSS), finding.bands)
        assertEquals(ThreatLevel.HIGH, finding.level)
        assertEquals(0.7f, finding.score, 0.001f)

        val threat = BroadbandJammingRule.correlate(listOf(flipperFloor(t0), gnssJam(t0 + 2 * minute))).single()
        assertEquals(CorrelationType.BROADBAND_JAMMING, threat.correlationType)
        assertEquals(ThreatLevel.HIGH, threat.combinedThreatLevel)
        assertTrue(threat.analysis.contains("sub-GHz"))
        assertTrue(threat.analysis.contains("satellite navigation"))
        assertTrue(threat.analysis.contains("cannot locate the source"))
    }

    @Test
    fun `all three bands are CRITICAL and supporting evidence raises the score`() {
        val downgrade = row("cell", DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
            DeviceType.STINGRAY_IMSI, t0 + minute)
        val finding = BroadbandJammingRule.evaluate(
            listOf(flipperFloor(t0), wifiJam(t0 + minute), gnssJam(t0 + 3 * minute), downgrade)
        )!!
        assertEquals(3, finding.bands.size)
        assertEquals(ThreatLevel.CRITICAL, finding.level)
        assertEquals(listOf(downgrade), finding.supporting)
        assertEquals(0.95f, finding.score, 0.001f)
    }

    @Test
    fun `evidence too far apart in time is not combined`() {
        assertNull(BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), gnssJam(t0 + 30 * minute))))
        // The outlier band is dropped, the two that fit remain
        val finding = BroadbandJammingRule.evaluate(
            listOf(flipperFloor(t0 - 60 * minute), wifiJam(t0), gnssJam(t0 + minute))
        )!!
        assertEquals(listOf(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.Band.GNSS), finding.bands)
    }

    @Test
    fun `the finding is never rated below its strongest member and keeps its id`() {
        val confirmed = flipperFloor(t0, SubGhzFloorVerdict.Step.CONFIRMED)
        val finding = BroadbandJammingRule.evaluate(listOf(confirmed, gnssJam(t0, ThreatLevel.CRITICAL)))!!
        assertEquals(ThreatLevel.CRITICAL, finding.level)

        val a = BroadbandJammingRule.correlate(listOf(flipperFloor(t0), gnssJam(t0))).single()
        val b = BroadbandJammingRule.correlate(listOf(flipperFloor(t0 + minute), gnssJam(t0 + minute))).single()
        assertEquals(a.id, b.id)
    }
}
