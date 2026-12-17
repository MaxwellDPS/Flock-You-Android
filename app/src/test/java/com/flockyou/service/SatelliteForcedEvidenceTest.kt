package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.monitoring.ForcedSatelliteCorrelation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which stored detections and trust records the forced-to-satellite correlation is given. */
class SatelliteForcedEvidenceTest {

    private val attach = 1_700_000_000_000L

    private fun detection(
        protocol: DetectionProtocol,
        method: DetectionMethod,
        type: DeviceType,
        firstSeen: Long = attach - 60_000,
        lastSeen: Long = firstSeen,
        patterns: String? = null
    ) = Detection(
        timestamp = firstSeen,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        rssi = -80,
        signalStrength = SignalStrength.UNKNOWN,
        threatLevel = ThreatLevel.MEDIUM,
        matchedPatterns = patterns,
        lastSeenTimestamp = lastSeen
    )

    private val downgrade =
        detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI)
    private val gnssJam = detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_JAMMING, DeviceType.GNSS_JAMMER)
    private val rfJam = detection(DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER)

    @Test
    fun `cellular detections and jamming reports are picked out, everything else is not evidence`() {
        val others = listOf(
            detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_SPOOFING, DeviceType.GNSS_SPOOFER),
            detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_SIGNAL_LOSS, DeviceType.GNSS_SPOOFER),
            detection(DetectionProtocol.SATELLITE, DetectionMethod.SAT_UNEXPECTED_CONNECTION, DeviceType.SATELLITE_NTN),
            detection(DetectionProtocol.WIFI, DetectionMethod.WIFI_EVIL_TWIN, DeviceType.ROGUE_AP)
        )
        val evidence = ForcedSatelliteEvidenceSource.fromDetections(others + downgrade + gnssJam + rfJam)
        assertEquals(listOf(DetectionMethod.CELL_ENCRYPTION_DOWNGRADE.displayName), evidence.cellularAnomalies.map { it.label })
        assertEquals(
            listOf(DetectionMethod.GNSS_JAMMING.displayName, DetectionMethod.RF_JAMMER.displayName),
            evidence.jamming.map { it.label }
        )
        assertEquals("the place is added by the service", null, evidence.trustedCellsNearby)
        assertTrue(ForcedSatelliteEvidenceSource.fromDetections(others).let { it.cellularAnomalies.isEmpty() && it.jamming.isEmpty() })
    }

    @Test
    fun `first and last seen carry over and replayed test data is left out`() {
        val row = downgrade.copy(timestamp = attach - 3_600_000, lastSeenTimestamp = attach - 5_000)
        val event = ForcedSatelliteEvidenceSource.fromDetections(listOf(row)).cellularAnomalies.single()
        assertEquals(attach - 3_600_000, event.firstSeenMs)
        assertEquals(attach - 5_000, event.lastSeenMs)

        val replayed = gnssJam.copy(matchedPatterns = DetectionUpsertPolicy.TEST_MODE_MARKER + "] replay")
        assertTrue(ForcedSatelliteEvidenceSource.fromDetections(listOf(replayed)).jamming.isEmpty())
    }

    @Test
    fun `stored detections end to end give the finding its level`() {
        val evidence = ForcedSatelliteEvidenceSource.fromDetections(listOf(downgrade, gnssJam)).copy(trustedCellsNearby = 2)
        val finding = ForcedSatelliteCorrelation.assess(attach, evidence)!!
        assertEquals(3, finding.agreeing)
    }

    @Test
    fun `a trust record counts as terrestrial only if it is not the satellite cell`() {
        fun terrestrial(operator: String?, lastSeen: Long = attach - 600_000) =
            ForcedSatelliteEvidenceSource.isTerrestrialTrustRecord(operator, lastSeen, attach)
        assertTrue(terrestrial("T-Mobile"))
        assertTrue(terrestrial("INDOSAT"))
        assertTrue("no operator recorded", terrestrial(null))
        assertFalse("a direct-to-cell cell trusted on earlier visits", terrestrial("T-Mobile SpaceX"))
        assertFalse(terrestrial("Rogers Satellite"))
        assertFalse("the cell in use during the satellite session", terrestrial("T-Mobile", lastSeen = attach + 1_000))
        assertFalse(terrestrial("T-Mobile", lastSeen = attach))
    }
}
