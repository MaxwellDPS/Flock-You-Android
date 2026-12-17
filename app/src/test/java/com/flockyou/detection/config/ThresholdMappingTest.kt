package com.flockyou.detection.config

import com.flockyou.data.BleThresholds
import com.flockyou.data.CellularThresholds
import com.flockyou.data.ProtectionPreset
import com.flockyou.service.CellTrust
import com.flockyou.service.CellularMonitor
import com.flockyou.data.GnssThresholds
import com.flockyou.data.RfThresholds
import com.flockyou.data.UltrasonicThresholds
import com.flockyou.data.WifiThresholds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThresholdMappingTest {

    private val nyquist = 22_050

    // ---- Defaults reproduce the built-in behaviour exactly ----

    @Test
    fun `default BLE sliders equal the built-in thresholds`() {
        val e = ThresholdMapping.ble(BleThresholds())

        assertEquals(DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD, e.rssiThreshold)
        assertEquals(DetectionConstants.Common.STRONG_SIGNAL_RSSI, e.strongSignalRssi)
        assertEquals(-55, e.trackerPossessionRssi)
        assertEquals(30, e.suspiciousDurationMinutes)
        assertEquals(3, e.minLocationsForFollowing)
    }

    @Test
    fun `default WiFi sliders equal the built-in thresholds`() {
        val e = ThresholdMapping.wifi(WifiThresholds())

        assertEquals(DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD, e.rssiThreshold)
        assertEquals(DetectionConstants.Common.STRONG_SIGNAL_RSSI, e.strongSignalRssi)
        assertEquals(-40, e.suspiciouslyStrongRssi)
        assertEquals(300_000L, e.trackingDurationMs)
        assertEquals(3, e.minSightingsForTracking)
    }

    @Test
    fun `default GNSS sliders equal the built-in thresholds`() {
        val e = ThresholdMapping.gnss(GnssThresholds())

        assertEquals(10.0, e.jammingMinSignalDropDb, 0.0)
        assertEquals(1_000_000L, e.maxClockDriftNs)
        assertEquals(100_000L, e.driftJumpThresholdNs)
        assertEquals(4, e.minSatellitesForFix)
        assertEquals(100.0, e.positionJumpThresholdM, 0.0)
    }

    @Test
    fun `default RF sliders equal the built-in thresholds`() {
        val e = ThresholdMapping.rf(RfThresholds())

        assertEquals(25, e.jammerSignalDropDb)
        assertEquals(15, e.hiddenNetworkMinCount)
        assertEquals(5, e.hiddenNetworkBurstCount)
        assertEquals(listOf(315, 433, 868, 915), e.subGhzFrequenciesMhz)
    }

    @Test
    fun `default ultrasonic sliders equal the built-in band and threshold`() {
        val e = ThresholdMapping.ultrasonic(UltrasonicThresholds(), nyquist)

        assertEquals(20.0, e.detectionThresholdDb, 0.0)
        assertEquals(17_500, e.lowHz)
        assertEquals(22_000, e.highHz)
    }

    // ---- Moving a slider moves the detector the same way ----

    @Test
    fun `BLE min RSSI shifts by the slider delta`() {
        val d = BleThresholds()
        assertEquals(-100, ThresholdMapping.ble(d.copy(minRssiForAlert = d.minRssiForAlert - 10)).rssiThreshold)
        assertEquals(-80, ThresholdMapping.ble(d.copy(minRssiForAlert = d.minRssiForAlert + 10)).rssiThreshold)
    }

    @Test
    fun `BLE proximity and duration follow their sliders`() {
        val d = BleThresholds()
        val e = ThresholdMapping.ble(
            d.copy(proximityAlertRssi = d.proximityAlertRssi - 10, trackingDurationMs = d.trackingDurationMs * 2)
        )

        assertEquals(-65, e.trackerPossessionRssi)
        assertEquals(-60, e.strongSignalRssi)
        assertEquals(60, e.suspiciousDurationMinutes)
    }

    @Test
    fun `WiFi sliders shift and scale`() {
        val d = WifiThresholds()
        val e = ThresholdMapping.wifi(
            d.copy(
                minSignalForAlert = d.minSignalForAlert + 10,
                strongSignalThreshold = d.strongSignalThreshold - 5,
                trackingDurationMs = d.trackingDurationMs / 2,
                minSeenCountForTracking = d.minSeenCountForTracking * 2
            )
        )

        assertEquals(-80, e.rssiThreshold)
        assertEquals(-45, e.suspiciouslyStrongRssi)
        assertEquals(150_000L, e.trackingDurationMs)
        assertEquals(6, e.minSightingsForTracking)
    }

    @Test
    fun `GNSS sliders scale proportionally`() {
        val d = GnssThresholds()
        val e = ThresholdMapping.gnss(
            d.copy(
                cn0DeviationThreshold = d.cn0DeviationThreshold * 0.7,
                clockDriftThreshold = d.clockDriftThreshold * 1.5,
                minSatellites = 6
            )
        )

        assertEquals(7.0, e.jammingMinSignalDropDb, 1e-9)
        assertEquals(1_500_000L, e.maxClockDriftNs)
        assertEquals(150_000L, e.driftJumpThresholdNs)
        assertEquals(6, e.minSatellitesForFix)
    }

    @Test
    fun `RF jammer threshold shifts and hidden network count scales`() {
        val d = RfThresholds()
        val e = ThresholdMapping.rf(
            d.copy(jammerDetectionThreshold = d.jammerDetectionThreshold - 9, hiddenNetworkThreshold = 10)
        )

        assertEquals(16, e.jammerSignalDropDb)
        assertEquals(30, e.hiddenNetworkMinCount)
        assertEquals(10, e.hiddenNetworkBurstCount)
    }

    @Test
    fun `sub-GHz list is parsed and junk is dropped`() {
        assertEquals(listOf(315, 433, 868), ThresholdMapping.parseSubGhzFrequencies(" 315, 433.92 ;868,abc,,0,315"))
        // An unusable list falls back to the defaults instead of monitoring nothing
        assertEquals(
            listOf(315, 433, 868, 915),
            ThresholdMapping.rf(RfThresholds(subGhzFrequencies = "nope")).subGhzFrequenciesMhz
        )
    }

    @Test
    fun `ultrasonic amplitude slider shifts the detection threshold`() {
        val d = UltrasonicThresholds()
        assertEquals(
            25.0, ThresholdMapping.ultrasonic(d.copy(minAmplitude = d.minAmplitude + 5.0), nyquist).detectionThresholdDb, 0.0
        )
        assertEquals(
            15.0, ThresholdMapping.ultrasonic(d.copy(minAmplitude = d.minAmplitude - 5.0), nyquist).detectionThresholdDb, 0.0
        )
    }

    @Test
    fun `ultrasonic upper edge is clamped to Nyquist`() {
        val e = ThresholdMapping.ultrasonic(UltrasonicThresholds(frequencyRangeEnd = 24_000), nyquist)

        assertEquals(nyquist, e.highHz)
        assertTrue(e.lowHz < e.highHz)
    }

    @Test
    fun `ultrasonic band never collapses or inverts`() {
        val e = ThresholdMapping.ultrasonic(
            UltrasonicThresholds(frequencyRangeStart = 23_000, frequencyRangeEnd = 19_000), nyquist
        )

        assertTrue(e.highHz - e.lowHz >= ThresholdMapping.ULTRASONIC_MIN_BAND_HZ)
        assertTrue(e.highHz <= nyquist)
        assertTrue(e.lowHz >= 0)
    }

    @Test
    fun `extreme slider values are clamped`() {
        assertEquals(-110, ThresholdMapping.ble(BleThresholds(minRssiForAlert = -500)).rssiThreshold)
        assertEquals(-30, ThresholdMapping.ble(BleThresholds(minRssiForAlert = 500)).rssiThreshold)
        assertEquals(3, ThresholdMapping.gnss(GnssThresholds(minSatellites = 0)).minSatellitesForFix)
        assertEquals(5, ThresholdMapping.rf(RfThresholds(jammerDetectionThreshold = -100)).jammerSignalDropDb)
    }

    // ---- Cellular ----

    @Test
    fun `default cellular sliders equal the monitor's built-in thresholds`() {
        val e = ThresholdMapping.cellular(CellularThresholds())

        assertEquals(CellularMonitor.SIGNAL_SPIKE_THRESHOLD, e.signalSpikeDbm)
        assertEquals(CellularMonitor.RAPID_SWITCH_COUNT_WALKING, e.rapidSwitchCountStationary)
        assertEquals(CellularMonitor.RAPID_SWITCH_COUNT_DRIVING, e.rapidSwitchCountMoving)
        assertEquals(CellularMonitor.TRUSTED_CELL_THRESHOLD, e.trustedCellVisits)
        // BALANCED is the defaults
        assertEquals(e, ThresholdMapping.cellular(ProtectionPreset.BALANCED.getCellularThresholds()))
    }

    @Test
    fun `cellular sliders move the monitor thresholds in the same direction`() {
        val lower = ThresholdMapping.cellular(CellularThresholds(
            signalSpikeThreshold = 15, rapidSwitchCountStationary = 1, rapidSwitchCountMoving = 4, trustedCellThreshold = 2))
        val higher = ThresholdMapping.cellular(CellularThresholds(
            signalSpikeThreshold = 40, rapidSwitchCountStationary = 6, rapidSwitchCountMoving = 16, trustedCellThreshold = 12))

        assertEquals(15, lower.signalSpikeDbm)            // additive, same built-in and default
        assertEquals(40, higher.signalSpikeDbm)
        assertEquals(2, lower.rapidSwitchCountStationary)  // 5 * 1/3, rounded
        assertEquals(10, higher.rapidSwitchCountStationary) // 5 * 6/3
        assertEquals(6, lower.rapidSwitchCountMoving)      // 12 * 4/8
        assertEquals(24, higher.rapidSwitchCountMoving)    // 12 * 16/8
        assertEquals(2, lower.trustedCellVisits)
        assertEquals(12, higher.trustedCellVisits)
    }

    @Test
    fun `cellular slider extremes stay in a sane range`() {
        val e = ThresholdMapping.cellular(CellularThresholds(
            signalSpikeThreshold = -500, rapidSwitchCountStationary = 0, rapidSwitchCountMoving = 0, trustedCellThreshold = 0))
        assertEquals(5, e.signalSpikeDbm)
        assertEquals(1, e.rapidSwitchCountStationary)
        assertEquals(2, e.rapidSwitchCountMoving)
        assertEquals(1, e.trustedCellVisits)
    }

    @Test
    fun `trust ladder follows the trusted-cell threshold`() {
        // Default threshold: unchanged ladder
        assertEquals(listOf(0, 10, 30, 30, 60, 80, 100),
            listOf(null, 1, 2, 4, 5, 10, 20).map { CellTrust.score(it, 5) })
        assertEquals(listOf(null, 1, 2, 4, 5, 10, 20).map { CellTrust.score(it) },
            listOf(null, 1, 2, 4, 5, 10, 20).map { CellTrust.score(it, 5) })

        // Raised threshold: ten visits are not enough any more, twelve are
        assertTrue(CellTrust.score(10, 12) < CellTrust.TRUSTED_SCORE)
        assertTrue(CellTrust.isTrusted(12, 12))
        assertEquals(100, CellTrust.score(20, 12))

        // Lowered threshold: trusted from the third visit, never before
        assertTrue(CellTrust.isTrusted(3, 3))
        assertTrue(CellTrust.score(2, 3) < CellTrust.TRUSTED_SCORE)
    }
}
