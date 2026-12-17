package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssJammingCorroborationTest {

    private val t0 = 1_700_000_000_000L

    private fun detection(
        id: String,
        protocol: DetectionProtocol,
        method: DetectionMethod,
        type: DeviceType,
        firstSeen: Long = t0,
        lastSeen: Long = firstSeen
    ) = Detection(
        id = id,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        macAddress = "mac-$id",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        latitude = 40.0,
        longitude = -75.0,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50,
        timestamp = firstSeen,
        lastSeenTimestamp = lastSeen
    )

    private fun gnssLoss(method: DetectionMethod = DetectionMethod.GNSS_SIGNAL_LOSS, firstSeen: Long = t0, lastSeen: Long = firstSeen) =
        detection("gnss", DetectionProtocol.GNSS, method, DeviceType.GNSS_JAMMER, firstSeen, lastSeen)

    private fun rfJammer(firstSeen: Long = t0) =
        detection("rf", DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER, firstSeen)

    private fun downgrade(firstSeen: Long = t0) = detection(
        "cell", DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI, firstSeen
    )

    @Test
    fun `GNSS loss alone or other jamming alone is no correlation`() {
        assertTrue(GnssJammingCorroboration.find(listOf(gnssLoss())).isEmpty())
        assertTrue(GnssJammingCorroboration.find(listOf(rfJammer(), downgrade())).isEmpty())
        assertTrue(GnssJammingCorroboration.find(emptyList()).isEmpty())
    }

    @Test
    fun `an ungraded GNSS loss with an RF jamming indicator is MEDIUM`() {
        val found = GnssJammingCorroboration.find(listOf(gnssLoss(), rfJammer(t0 + 60_000L)))
        assertEquals(1, found.size)
        assertEquals(CorrelationType.MULTI_BAND_JAMMING, found[0].correlationType)
        assertEquals(ThreatLevel.MEDIUM, found[0].combinedThreatLevel)
        assertEquals(listOf("gnss", "rf"), found[0].detections.map { it.id })
        assertEquals(60_000L, found[0].timeWindow)
        assertEquals(2, found[0].metadata?.domainCount)
    }

    @Test
    fun `graded jamming, or evidence on two other radios, is HIGH and never CRITICAL`() {
        val graded = GnssJammingCorroboration.find(listOf(gnssLoss(DetectionMethod.GNSS_JAMMING), rfJammer()))
        assertEquals(ThreatLevel.HIGH, graded.single().combinedThreatLevel)

        val twoRadios = GnssJammingCorroboration.find(listOf(gnssLoss(), rfJammer(), downgrade()))
        assertEquals(ThreatLevel.HIGH, twoRadios.single().combinedThreatLevel)
        assertEquals(3, twoRadios.single().detections.size)
        assertTrue(twoRadios.single().correlationScore > graded.single().correlationScore - 0.3f)
    }

    @Test
    fun `evidence long after the GNSS loss ended does not count, during a lasting episode it does`() {
        val later = t0 + 20 * 60_000L
        assertTrue(GnssJammingCorroboration.find(listOf(gnssLoss(), rfJammer(later))).isEmpty())

        // the same loss still going on (its row kept current by the scanning service)
        val ongoing = gnssLoss(firstSeen = t0, lastSeen = later - 30_000L)
        assertEquals(1, GnssJammingCorroboration.find(listOf(ongoing, rfJammer(later))).size)
    }

    @Test
    fun `only jamming evidence on other radios counts`() {
        assertNotNull(GnssJammingCorroboration.otherBandEvidence(rfJammer()))
        assertNotNull(GnssJammingCorroboration.otherBandEvidence(downgrade()))
        assertNotNull(
            GnssJammingCorroboration.otherBandEvidence(
                detection("w", DetectionProtocol.WIFI, DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD, DeviceType.RF_JAMMER)
            )
        )
        assertNull(
            GnssJammingCorroboration.otherBandEvidence(
                detection("b", DetectionProtocol.BLUETOOTH_LE, DetectionMethod.AIRTAG_DETECTED, DeviceType.AIRTAG)
            )
        )
        // GNSS rows are never their own corroboration
        assertNull(GnssJammingCorroboration.otherBandEvidence(gnssLoss(DetectionMethod.GNSS_JAMMING)))
        assertFalse(GnssJammingCorroboration.isGnssInterference(rfJammer()))
        assertFalse(
            GnssJammingCorroboration.isGnssInterference(
                detection("s", DetectionProtocol.GNSS, DetectionMethod.GNSS_SPOOFING, DeviceType.GNSS_SPOOFER)
            )
        )
    }
}
