package com.flockyou.data

import com.flockyou.detection.config.ThresholdMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * For every threshold a protection preset scales: PARANOID must never be less sensitive than
 * BALANCED, and ESSENTIAL never more sensitive, judged by how the consumer compares the value.
 *
 * "LOWER" = the consumer alerts more when the value is lower (e.g. `count >= threshold`,
 * `rssi > threshold`, `drop > threshold`); "HIGHER" = it alerts more when the value is higher
 * (e.g. `timeSince < window`, sightings needed before a cell is trusted).
 */
class ProtectionPresetDirectionTest {

    private enum class MoreSensitiveWhen { LOWER, HIGHER }

    private class Check(
        val name: String,
        val direction: MoreSensitiveWhen,
        val value: (ProtectionPreset) -> Double
    )

    private val checks = listOf(
        // ---- Cellular (CellularThresholds) ----
        Check("cell.signalSpikeThreshold (spike > threshold)", MoreSensitiveWhen.LOWER) { it.getCellularThresholds().signalSpikeThreshold.toDouble() },
        Check("cell.rapidSwitchCountStationary (switches > max)", MoreSensitiveWhen.LOWER) { it.getCellularThresholds().rapidSwitchCountStationary.toDouble() },
        Check("cell.rapidSwitchCountMoving (switches > max)", MoreSensitiveWhen.LOWER) { it.getCellularThresholds().rapidSwitchCountMoving.toDouble() },
        Check("cell.trustedCellThreshold (sightings before trusted)", MoreSensitiveWhen.HIGHER) { it.getCellularThresholds().trustedCellThreshold.toDouble() },
        Check("cell.minAnomalyIntervalMs (cooldown between repeats)", MoreSensitiveWhen.LOWER) { it.getCellularThresholds().minAnomalyIntervalMs.toDouble() },
        Check("cell effective signalSpikeDbm", MoreSensitiveWhen.LOWER) { ThresholdMapping.cellular(it.getCellularThresholds()).signalSpikeDbm.toDouble() },
        Check("cell effective rapidSwitchCountStationary", MoreSensitiveWhen.LOWER) { ThresholdMapping.cellular(it.getCellularThresholds()).rapidSwitchCountStationary.toDouble() },
        Check("cell effective rapidSwitchCountMoving", MoreSensitiveWhen.LOWER) { ThresholdMapping.cellular(it.getCellularThresholds()).rapidSwitchCountMoving.toDouble() },
        Check("cell effective trustedCellVisits", MoreSensitiveWhen.HIGHER) { ThresholdMapping.cellular(it.getCellularThresholds()).trustedCellVisits.toDouble() },

        // ---- Satellite (SatelliteThresholds, read by SatelliteDetectionHandler.meetsThresholds) ----
        Check("sat.unexpectedSatelliteThresholdMs (timeSince < window)", MoreSensitiveWhen.HIGHER) { it.getSatelliteThresholds().unexpectedSatelliteThresholdMs.toDouble() },
        Check("sat.rapidHandoffThresholdMs (timeSince < window)", MoreSensitiveWhen.HIGHER) { it.getSatelliteThresholds().rapidHandoffThresholdMs.toDouble() },
        Check("sat.rapidSwitchingWindowMs (events counted within window)", MoreSensitiveWhen.HIGHER) { it.getSatelliteThresholds().rapidSwitchingWindowMs.toDouble() },
        Check("sat.rapidSwitchingCount (count >= threshold)", MoreSensitiveWhen.LOWER) { it.getSatelliteThresholds().rapidSwitchingCount.toDouble() },
        Check("sat.minSignalForTerrestrial (signal > min)", MoreSensitiveWhen.LOWER) { it.getSatelliteThresholds().minSignalForTerrestrial.toDouble() },

        // ---- BLE: raw sliders and the effective values the handler compares ----
        Check("ble.minRssiForAlert (rssi >= min)", MoreSensitiveWhen.LOWER) { it.getBleThresholds().minRssiForAlert.toDouble() },
        Check("ble.proximityAlertRssi (rssi > level)", MoreSensitiveWhen.LOWER) { it.getBleThresholds().proximityAlertRssi.toDouble() },
        Check("ble.trackingDurationMs (duration >= threshold)", MoreSensitiveWhen.LOWER) { it.getBleThresholds().trackingDurationMs.toDouble() },
        Check("ble.minSeenCountForTracking (count >= threshold)", MoreSensitiveWhen.LOWER) { it.getBleThresholds().minSeenCountForTracking.toDouble() },
        Check("ble effective rssiThreshold", MoreSensitiveWhen.LOWER) { ThresholdMapping.ble(it.getBleThresholds()).rssiThreshold.toDouble() },
        Check("ble effective strongSignalRssi", MoreSensitiveWhen.LOWER) { ThresholdMapping.ble(it.getBleThresholds()).strongSignalRssi.toDouble() },
        Check("ble effective trackerPossessionRssi", MoreSensitiveWhen.LOWER) { ThresholdMapping.ble(it.getBleThresholds()).trackerPossessionRssi.toDouble() },
        Check("ble effective suspiciousDurationMinutes", MoreSensitiveWhen.LOWER) { ThresholdMapping.ble(it.getBleThresholds()).suspiciousDurationMinutes.toDouble() },
        Check("ble effective minLocationsForFollowing", MoreSensitiveWhen.LOWER) { ThresholdMapping.ble(it.getBleThresholds()).minLocationsForFollowing.toDouble() },

        // ---- WiFi ----
        Check("wifi.minSignalForAlert (signal >= min)", MoreSensitiveWhen.LOWER) { it.getWifiThresholds().minSignalForAlert.toDouble() },
        Check("wifi.strongSignalThreshold (signal > level)", MoreSensitiveWhen.LOWER) { it.getWifiThresholds().strongSignalThreshold.toDouble() },
        Check("wifi.trackingDurationMs (duration >= threshold)", MoreSensitiveWhen.LOWER) { it.getWifiThresholds().trackingDurationMs.toDouble() },
        Check("wifi.minSeenCountForTracking (count >= threshold)", MoreSensitiveWhen.LOWER) { it.getWifiThresholds().minSeenCountForTracking.toDouble() },
        Check("wifi.minTrackingDistanceMeters (distance >= min)", MoreSensitiveWhen.LOWER) { it.getWifiThresholds().minTrackingDistanceMeters },
        Check("wifi effective rssiThreshold", MoreSensitiveWhen.LOWER) { ThresholdMapping.wifi(it.getWifiThresholds()).rssiThreshold.toDouble() },
        Check("wifi effective suspiciouslyStrongRssi", MoreSensitiveWhen.LOWER) { ThresholdMapping.wifi(it.getWifiThresholds()).suspiciouslyStrongRssi.toDouble() },
        Check("wifi effective trackingDurationMs", MoreSensitiveWhen.LOWER) { ThresholdMapping.wifi(it.getWifiThresholds()).trackingDurationMs.toDouble() },
        Check("wifi effective minSightingsForTracking", MoreSensitiveWhen.LOWER) { ThresholdMapping.wifi(it.getWifiThresholds()).minSightingsForTracking.toDouble() },

        // ---- GNSS ----
        Check("gnss.cn0DeviationThreshold (drop > threshold)", MoreSensitiveWhen.LOWER) { it.getGnssThresholds().cn0DeviationThreshold },
        Check("gnss.clockDriftThreshold (drift > threshold)", MoreSensitiveWhen.LOWER) { it.getGnssThresholds().clockDriftThreshold },
        Check("gnss.positionJumpThreshold (jump > threshold)", MoreSensitiveWhen.LOWER) { it.getGnssThresholds().positionJumpThreshold },
        Check("gnss.minSatellites (unchanged)", MoreSensitiveWhen.LOWER) { it.getGnssThresholds().minSatellites.toDouble() },
        Check("gnss effective jammingMinSignalDropDb", MoreSensitiveWhen.LOWER) { ThresholdMapping.gnss(it.getGnssThresholds()).jammingMinSignalDropDb },
        Check("gnss effective maxClockDriftNs", MoreSensitiveWhen.LOWER) { ThresholdMapping.gnss(it.getGnssThresholds()).maxClockDriftNs.toDouble() },
        Check("gnss effective driftJumpThresholdNs", MoreSensitiveWhen.LOWER) { ThresholdMapping.gnss(it.getGnssThresholds()).driftJumpThresholdNs.toDouble() },

        // ---- RF ----
        Check("rf.hiddenNetworkThreshold (count >= threshold)", MoreSensitiveWhen.LOWER) { it.getRfThresholds().hiddenNetworkThreshold.toDouble() },
        Check("rf.jammerDetectionThreshold (drop > threshold)", MoreSensitiveWhen.LOWER) { it.getRfThresholds().jammerDetectionThreshold.toDouble() },
        Check("rf effective jammerSignalDropDb", MoreSensitiveWhen.LOWER) { ThresholdMapping.rf(it.getRfThresholds()).jammerSignalDropDb.toDouble() },
        Check("rf effective hiddenNetworkMinCount", MoreSensitiveWhen.LOWER) { ThresholdMapping.rf(it.getRfThresholds()).hiddenNetworkMinCount.toDouble() },
        Check("rf effective hiddenNetworkBurstCount", MoreSensitiveWhen.LOWER) { ThresholdMapping.rf(it.getRfThresholds()).hiddenNetworkBurstCount.toDouble() },

        // ---- Ultrasonic ----
        Check("ultrasonic.minAmplitude (amplitude >= floor)", MoreSensitiveWhen.LOWER) { it.getUltrasonicThresholds().minAmplitude },
        Check("ultrasonic effective detectionThresholdDb", MoreSensitiveWhen.LOWER) { ThresholdMapping.ultrasonic(it.getUltrasonicThresholds(), 24_000).detectionThresholdDb }
    )

    /** True when [a] is at least as sensitive as [b] for this check. */
    private fun Check.atLeastAsSensitive(a: ProtectionPreset, b: ProtectionPreset): Boolean = when (direction) {
        MoreSensitiveWhen.LOWER -> value(a) <= value(b)
        MoreSensitiveWhen.HIGHER -> value(a) >= value(b)
    }

    @Test
    fun `PARANOID is never less sensitive than BALANCED`() {
        val failures = checks.filterNot { it.atLeastAsSensitive(ProtectionPreset.PARANOID, ProtectionPreset.BALANCED) }
            .map { "${it.name}: PARANOID=${it.value(ProtectionPreset.PARANOID)} BALANCED=${it.value(ProtectionPreset.BALANCED)}" }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `ESSENTIAL is never more sensitive than BALANCED`() {
        val failures = checks.filterNot { it.atLeastAsSensitive(ProtectionPreset.BALANCED, ProtectionPreset.ESSENTIAL) }
            .map { "${it.name}: ESSENTIAL=${it.value(ProtectionPreset.ESSENTIAL)} BALANCED=${it.value(ProtectionPreset.BALANCED)}" }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `satellite windows actually widen under PARANOID`() {
        val paranoid = ProtectionPreset.PARANOID.getSatelliteThresholds()
        val balanced = ProtectionPreset.BALANCED.getSatelliteThresholds()
        assertTrue(paranoid.unexpectedSatelliteThresholdMs > balanced.unexpectedSatelliteThresholdMs)
        assertTrue(paranoid.rapidHandoffThresholdMs > balanced.rapidHandoffThresholdMs)
        assertTrue(paranoid.rapidSwitchingWindowMs > balanced.rapidSwitchingWindowMs)
        assertTrue(
            ProtectionPreset.PARANOID.getCellularThresholds().trustedCellThreshold >
                ProtectionPreset.BALANCED.getCellularThresholds().trustedCellThreshold
        )
    }

    @Test
    fun `no preset trusts a cell sooner than the default`() {
        val default = CellularThresholds().trustedCellThreshold
        for (preset in ProtectionPreset.values()) {
            val value = preset.getCellularThresholds().trustedCellThreshold
            assertTrue("$preset trusts after $value sightings, default is $default", value >= default)
        }
        // The floor is the default itself, and PARANOID keeps its higher value (5 / 0.7 = 7)
        assertEquals(default, ProtectionPreset.ESSENTIAL.getCellularThresholds().trustedCellThreshold)
        assertEquals(default, ProtectionPreset.BALANCED.getCellularThresholds().trustedCellThreshold)
        assertEquals(7, ProtectionPreset.PARANOID.getCellularThresholds().trustedCellThreshold)
        assertEquals(
            ThresholdMapping.cellular(CellularThresholds()).trustedCellVisits,
            ThresholdMapping.cellular(ProtectionPreset.ESSENTIAL.getCellularThresholds()).trustedCellVisits
        )
    }
}
