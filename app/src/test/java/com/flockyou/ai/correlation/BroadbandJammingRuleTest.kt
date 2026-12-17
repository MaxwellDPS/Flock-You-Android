package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.RaisedFloor
import com.flockyou.scanner.flipper.SubGhzFloorJamming
import com.flockyou.scanner.flipper.SubGhzFloorVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jamming on several radios ([BroadbandJammingRule]): the single rule behind
 * [CorrelationType.BROADBAND_JAMMING], covering what the RF and the GNSS corroboration rules
 * each found before they were merged.
 */
class BroadbandJammingRuleTest {

    private val minute = 60_000L
    private val t0 = 1_700_000_000_000L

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
        lastSeen: Long = at,
        source: DetectionSource = DetectionSource.UNKNOWN,
        mac: String? = null
    ) = Detection(
        id = id, timestamp = at, lastSeenTimestamp = lastSeen, protocol = protocol, detectionMethod = method,
        deviceType = type, rssi = -60, signalStrength = SignalStrength.GOOD, threatLevel = level,
        threatScore = 50, detectionSource = source, macAddress = mac
    )

    private fun gnssJam(at: Long, level: ThreatLevel = ThreatLevel.MEDIUM, lastSeen: Long = at) =
        row("gnss", DetectionProtocol.GNSS, DetectionMethod.GNSS_JAMMING, DeviceType.GNSS_JAMMER, at, level, lastSeen)

    // As GnssSatelliteMonitor stores an ungraded loss: device type GNSS_JAMMER, method SIGNAL_LOSS
    private fun gnssLoss(at: Long, lastSeen: Long = at) =
        row("loss", DetectionProtocol.GNSS, DetectionMethod.GNSS_SIGNAL_LOSS, DeviceType.GNSS_JAMMER, at, lastSeen = lastSeen)

    private fun wifiJam(at: Long) =
        row("wifi", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, at)

    private fun downgrade(at: Long) =
        row("cell", DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI, at)

    private fun flood(at: Long, level: ThreatLevel) =
        row("flood-$level", DetectionProtocol.WIFI, DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD, DeviceType.RF_JAMMER, at, level)

    private fun boardSubGhz(at: Long) =
        row("board", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, at,
            mac = DetectionAddress.BOARD_RF_ROW_PREFIX + "433920000")

    private fun boardSweep(at: Long) =
        row("sweep", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, at,
            mac = DetectionAddress.BOARD_RF_ROW_PREFIX + "2400")

    @Test
    fun `bands and supporting evidence are told apart`() {
        assertEquals(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.bandOf(flipperFloor(t0)))
        assertEquals(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.bandOf(boardSubGhz(t0)))
        assertEquals(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.bandOf(boardSweep(t0)))
        assertEquals(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.bandOf(wifiJam(t0)))
        assertEquals(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.bandOf(flood(t0, ThreatLevel.HIGH)))
        assertEquals(BroadbandJammingRule.Band.GNSS, BroadbandJammingRule.bandOf(gnssJam(t0)))

        // A loss without interference evidence is supporting only, despite its GNSS_JAMMER type
        assertNull(BroadbandJammingRule.bandOf(gnssLoss(t0)))
        assertEquals(BroadbandJammingRule.Support.GNSS_LOSS, BroadbandJammingRule.supportOf(gnssLoss(t0)))
        assertEquals(BroadbandJammingRule.Support.CELLULAR, BroadbandJammingRule.supportOf(downgrade(t0)))
        assertNull(BroadbandJammingRule.bandOf(flood(t0, ThreatLevel.MEDIUM)))
        assertEquals(BroadbandJammingRule.Support.WIFI_RESERVATIONS, BroadbandJammingRule.supportOf(flood(t0, ThreatLevel.MEDIUM)))
        assertNull(BroadbandJammingRule.supportOf(flood(t0, ThreatLevel.HIGH)))

        val tracker = row("b", DetectionProtocol.BLUETOOTH_LE, DetectionMethod.AIRTAG_DETECTED, DeviceType.AIRTAG, t0)
        assertNull(BroadbandJammingRule.bandOf(tracker))
        assertNull(BroadbandJammingRule.supportOf(tracker))
    }

    @Test
    fun `one band alone, or supporting evidence alone, is not a finding`() {
        assertNull(BroadbandJammingRule.evaluate(listOf(flipperFloor(t0))))
        assertNull(BroadbandJammingRule.evaluate(listOf(gnssJam(t0))))
        // Two sub-GHz receivers are still one band
        assertNull(BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), boardSubGhz(t0))))
        assertNull(BroadbandJammingRule.evaluate(listOf(gnssLoss(t0), downgrade(t0))))
        assertTrue(BroadbandJammingRule.correlate(emptyList()).isEmpty())
    }

    @Test
    fun `two bands are HIGH`() {
        val finding = BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), gnssJam(t0 + 2 * minute)))!!
        assertEquals(listOf(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.Band.GNSS), finding.bands)
        assertEquals(ThreatLevel.HIGH, finding.level)
        assertEquals(0.7f, finding.score, 0.001f)

        val threat = BroadbandJammingRule.correlate(listOf(flipperFloor(t0), gnssJam(t0 + 2 * minute))).single()
        assertEquals(CorrelationType.BROADBAND_JAMMING, threat.correlationType)
        assertEquals(ThreatLevel.HIGH, threat.combinedThreatLevel)
        assertTrue(threat.analysis.contains("sub-GHz"))
        assertTrue(threat.analysis.contains("satellite navigation"))
        assertTrue(threat.analysis.contains("cannot locate the source"))
        assertEquals(0.5f, threat.metadata!!.gnssJammingScore!!, 0.001f)
    }

    @Test
    fun `one band with supporting evidence is MEDIUM, or HIGH for graded GNSS or two kinds of support`() {
        // Ungraded GNSS loss next to a jamming report (the GNSS rule's MEDIUM case)
        val lossAndRf = BroadbandJammingRule.evaluate(listOf(gnssLoss(t0), wifiJam(t0 + minute)))!!
        assertEquals(listOf(BroadbandJammingRule.Band.WIFI), lossAndRf.bands)
        assertEquals(listOf(BroadbandJammingRule.Support.GNSS_LOSS), lossAndRf.supports)
        assertEquals(ThreatLevel.MEDIUM, lossAndRf.level)

        // GNSS graded as jamming by its monitor, phone pushed to 2G: HIGH
        assertEquals(ThreatLevel.HIGH, BroadbandJammingRule.evaluate(listOf(gnssJam(t0), downgrade(t0)))!!.level)

        // One band and two kinds of support: HIGH
        assertEquals(
            ThreatLevel.HIGH,
            BroadbandJammingRule.evaluate(listOf(gnssLoss(t0), wifiJam(t0), downgrade(t0)))!!.level
        )
    }

    @Test
    fun `three bands are HIGH, never raised to CRITICAL by the rule, and score highest`() {
        val finding = BroadbandJammingRule.evaluate(
            listOf(flipperFloor(t0), wifiJam(t0 + minute), gnssJam(t0 + 3 * minute), downgrade(t0 + minute))
        )!!
        assertEquals(3, finding.bands.size)
        assertEquals(ThreatLevel.HIGH, finding.level)
        assertEquals(listOf(BroadbandJammingRule.Support.CELLULAR), finding.supports)
        assertEquals(0.95f, finding.score, 0.001f)
    }

    @Test
    fun `the finding is never rated below its strongest member`() {
        val finding = BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), gnssJam(t0, ThreatLevel.CRITICAL)))!!
        assertEquals(ThreatLevel.CRITICAL, finding.level)
    }

    @Test
    fun `evidence too far apart in time is not combined, a lasting GNSS episode is`() {
        assertNull(BroadbandJammingRule.evaluate(listOf(flipperFloor(t0), gnssJam(t0 + 30 * minute))))
        assertNull(BroadbandJammingRule.evaluate(listOf(gnssLoss(t0), wifiJam(t0 + 20 * minute))))
        // The outlier band is dropped, the two that fit remain
        val finding = BroadbandJammingRule.evaluate(
            listOf(flipperFloor(t0 - 60 * minute), wifiJam(t0), gnssJam(t0 + minute))
        )!!
        assertEquals(listOf(BroadbandJammingRule.Band.WIFI, BroadbandJammingRule.Band.GNSS), finding.bands)

        // The GNSS row of an ongoing episode is kept current by the scanning service
        val later = t0 + 20 * minute
        val ongoing = gnssJam(t0, lastSeen = later - 30_000L)
        assertNotNull(BroadbandJammingRule.evaluate(listOf(ongoing, wifiJam(later))))
    }

    @Test
    fun `rows both earlier rules matched give exactly one finding`() {
        // GNSS jamming + an RF jamming report + a 2G fallback: the RF rule saw two bands, the
        // GNSS rule a GNSS row corroborated by two other radios. One card, one alert now.
        val rows = listOf(gnssJam(t0), wifiJam(t0 + minute), flipperFloor(t0 + minute), downgrade(t0 + 2 * minute))
        val threats = BroadbandJammingRule.correlate(rows)
        assertEquals(1, threats.size)
        assertEquals(rows.map { it.id }.toSet(), threats.single().detections.map { it.id }.toSet())

        // Two GNSS rows (an ungraded loss and a graded jam) used to give two GNSS-rule findings
        val twoGnss = BroadbandJammingRule.correlate(listOf(gnssLoss(t0), gnssJam(t0), wifiJam(t0)))
        assertEquals(1, twoGnss.size)
        assertEquals(CorrelationType.BROADBAND_JAMMING, CorrelationType.entries.last())
        assertEquals(1, CorrelationType.entries.count { it.name.contains("JAMMING") })
    }

    @Test
    fun `the finding keeps its id while its rows are re-sighted`() {
        val a = BroadbandJammingRule.correlate(listOf(flipperFloor(t0), gnssJam(t0))).single()
        val b = BroadbandJammingRule.correlate(listOf(flipperFloor(t0 + minute), gnssJam(t0 + minute))).single()
        assertEquals(a.id, b.id)
    }

    /** A held-carrier row as the Flipper adapter builds it, for an episode with [reports] on [frequencies]. */
    private fun heldCarrier(at: Long, reports: Int, frequencies: Set<Long>, spanMs: Long): Detection {
        val episode = com.flockyou.scanner.flipper.HeldCarrierEpisode(at - spanMs, reports, frequencies, spanMs)
        val record = com.flockyou.scanner.flipper.FlipperSubGhzDetection(
            frequencies.first(), -40, com.flockyou.scanner.flipper.SubGhzModulation.UNKNOWN, 1100, 0L, 0, "JAMMING",
            com.flockyou.scanner.flipper.SubGhzSignalType.JAMMING
        )
        return com.flockyou.scanner.flipper.FlipperDetectionAdapter().subGhzDetectionToDetection(record, at, null, null, episode)
    }

    @Test
    fun `one held carrier on one frequency is not a jammed band until it is HIGH`() {
        val single = heldCarrier(t0, reports = 1, frequencies = setOf(433_920_000L), spanMs = 0L)
        assertEquals(ThreatLevel.MEDIUM, single.threatLevel)
        assertNull(BroadbandJammingRule.bandOf(single))
        assertNull(BroadbandJammingRule.evaluate(listOf(single, gnssJam(t0))))

        val spread = heldCarrier(t0, reports = 3, frequencies = setOf(315_000_000L, 433_920_000L, 868_350_000L), spanMs = 5_000L)
        assertEquals(ThreatLevel.HIGH, spread.threatLevel)
        assertEquals(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.bandOf(spread))
        assertEquals(2, BroadbandJammingRule.evaluate(listOf(spread, gnssJam(t0)))!!.bands.size)

        // The start-up floor report (LOW, no baseline) is not band evidence; the rise-based one is
        assertNull(BroadbandJammingRule.bandOf(flipperFloor(t0, SubGhzFloorVerdict.Step.UNLEARNT)))
        assertEquals(BroadbandJammingRule.Band.SUB_GHZ, BroadbandJammingRule.bandOf(flipperFloor(t0)))
    }
}
