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
        patterns: String? = null,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        fpCategory: String? = null
    ) = Detection(
        timestamp = firstSeen,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        rssi = -80,
        signalStrength = SignalStrength.UNKNOWN,
        threatLevel = level,
        matchedPatterns = patterns,
        lastSeenTimestamp = lastSeen,
        fpCategory = fpCategory
    )

    private val downgrade =
        detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI)
    private val gnssJam = detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_JAMMING, DeviceType.GNSS_JAMMER)
    private val rfJam = detection(DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER)

    @Test
    fun `cellular detections and jamming reports are picked out, everything else is not evidence`() {
        val others = listOf(
            detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_SPOOFING, DeviceType.GNSS_SPOOFER),
            detection(DetectionProtocol.GNSS, DetectionMethod.GNSS_SIGNAL_LOSS, DeviceType.GNSS_ANOMALY),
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
    fun `signal loss and multipath are jamming only at HIGH or above`() {
        for (method in listOf(DetectionMethod.GNSS_SIGNAL_LOSS, DetectionMethod.GNSS_MULTIPATH)) {
            for (type in listOf(DeviceType.GNSS_ANOMALY, DeviceType.GNSS_JAMMER)) {
                fun counts(level: ThreatLevel) =
                    ForcedSatelliteEvidenceSource.isJamming(detection(DetectionProtocol.GNSS, method, type, level = level))
                assertFalse("a tunnel", counts(ThreatLevel.LOW))
                assertFalse(counts(ThreatLevel.MEDIUM))
                assertTrue(counts(ThreatLevel.HIGH))
                assertTrue(counts(ThreatLevel.CRITICAL))
            }
        }
        assertTrue(
            "real jamming counts at any level",
            ForcedSatelliteEvidenceSource.isJamming(gnssJam.copy(threatLevel = ThreatLevel.LOW))
        )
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
        fun terrestrial(operator: String?, lastSeen: Long = attach - 60_000) =
            ForcedSatelliteEvidenceSource.isTerrestrialTrustRecord(operator, lastSeen, attach)
        assertTrue(terrestrial("T-Mobile"))
        assertTrue(terrestrial("INDOSAT"))
        assertTrue("no operator recorded", terrestrial(null))
        assertFalse("a direct-to-cell cell trusted on earlier visits", terrestrial("T-Mobile SpaceX"))
        assertFalse(terrestrial("Rogers Satellite"))
        assertFalse("the cell in use during the satellite session", terrestrial("T-Mobile", lastSeen = attach + 1_000))
        assertFalse(terrestrial("T-Mobile", lastSeen = attach))
        // "Been here before" is not "working here just now"
        assertFalse(terrestrial("T-Mobile", lastSeen = attach - ForcedSatelliteCorrelation.LOOKBACK_MS - 1))
        assertTrue(terrestrial("T-Mobile", lastSeen = attach - ForcedSatelliteCorrelation.LOOKBACK_MS))
    }

    @Test
    fun `rows the user marked false positive are not evidence`() {
        val marked = downgrade.copy(fpCategory = com.flockyou.ui.screens.USER_MARKED_FP_CATEGORY)
        val markedJam = gnssJam.copy(fpCategory = com.flockyou.ui.screens.USER_MARKED_FP_CATEGORY)
        val evidence = ForcedSatelliteEvidenceSource.fromDetections(listOf(marked, markedJam))
        assertTrue(evidence.cellularAnomalies.isEmpty())
        assertTrue(evidence.jamming.isEmpty())
        // Merely reviewed is not "false positive"
        val reviewed = downgrade.copy(fpCategory = "USER_REVIEWED")
        assertEquals(1, ForcedSatelliteEvidenceSource.fromDetections(listOf(reviewed)).cellularAnomalies.size)
    }

    @Test
    fun `only interference-type cellular findings count, informational rows do not`() {
        fun counts(method: DetectionMethod, level: ThreatLevel) = ForcedSatelliteEvidenceSource.isCellularAnomaly(
            detection(DetectionProtocol.CELLULAR, method, DeviceType.STINGRAY_IMSI, level = level)
        )
        assertTrue(counts(DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, ThreatLevel.MEDIUM))
        assertTrue(counts(DetectionMethod.CELL_NEIGHBOUR_COLLAPSE, ThreatLevel.LOW))
        assertTrue(counts(DetectionMethod.CELL_REGISTRATION_REJECT, ThreatLevel.MEDIUM))
        assertTrue("a high catcher score, whatever the method", counts(DetectionMethod.CELL_TOWER_CHANGE, ThreatLevel.HIGH))
        assertFalse("a low-level cell change is what driving looks like", counts(DetectionMethod.CELL_TOWER_CHANGE, ThreatLevel.LOW))
        assertFalse(counts(DetectionMethod.CELL_SIGNAL_ANOMALY, ThreatLevel.MEDIUM))
        assertFalse(counts(DetectionMethod.CELL_LAC_TAC_ANOMALY, ThreatLevel.LOW))
        assertFalse("informational", counts(DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, ThreatLevel.INFO))
    }

    @Test
    fun `an ordinary drive out of coverage is one sign at most`() {
        // What the drive leaves behind: cell changes and signal steps at LOW, a cell the phone
        // used at the edge a minute ago, and a fade (no abrupt loss)
        val drive = listOf(
            detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_TOWER_CHANGE, DeviceType.STINGRAY_IMSI, level = ThreatLevel.LOW),
            detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_SIGNAL_ANOMALY, DeviceType.STINGRAY_IMSI, level = ThreatLevel.MEDIUM),
            detection(DetectionProtocol.CELLULAR, DetectionMethod.CELL_LAC_TAC_ANOMALY, DeviceType.STINGRAY_IMSI, level = ThreatLevel.LOW)
        )
        val trustedRecently = if (ForcedSatelliteEvidenceSource.isTerrestrialTrustRecord("T-Mobile", attach - 60_000, attach)) 1 else 0
        val evidence = ForcedSatelliteEvidenceSource.fromDetections(drive).copy(trustedCellsNearby = trustedRecently)
        val finding = ForcedSatelliteCorrelation.assess(attach, evidence)!!
        assertEquals(1, finding.agreeing)
        assertEquals(com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.LOW, finding.severity)
    }
}
