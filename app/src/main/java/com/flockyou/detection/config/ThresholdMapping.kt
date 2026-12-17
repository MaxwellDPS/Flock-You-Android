package com.flockyou.detection.config

import com.flockyou.data.BleThresholds
import com.flockyou.data.CellularThresholds
import com.flockyou.data.GnssThresholds
import com.flockyou.data.RfThresholds
import com.flockyou.data.SatelliteThresholds
import com.flockyou.data.UltrasonicThresholds
import com.flockyou.data.WifiThresholds
import com.flockyou.service.CellularMonitor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Translates the user-facing threshold sliders (`data/DetectionSettings.kt`) into the values
 * the detectors actually compare against.
 *
 * The sliders were saved but never read. Their defaults do not all equal the detectors'
 * built-in constants (e.g. BLE "min RSSI" defaults to -80 while the handler has always
 * accepted down to -90), so the slider value is applied **relative to its own default**:
 *
 *  - additive quantities (dBm, dB, Hz): `effective = builtIn + (setting - settingDefault)`
 *  - multiplicative quantities (durations, counts, ratios): `effective = builtIn * setting / settingDefault`
 *
 * A slider left at its default therefore reproduces the previous behaviour exactly, and
 * moving it (or picking a preset) shifts the detector in the same direction by the same
 * amount. Every result is clamped to a sane range.
 */
object ThresholdMapping {

    fun shifted(builtIn: Int, setting: Int, settingDefault: Int, min: Int, max: Int): Int =
        (builtIn + (setting - settingDefault)).coerceIn(min, max)

    fun shifted(builtIn: Double, setting: Double, settingDefault: Double, min: Double, max: Double): Double =
        (builtIn + (setting - settingDefault)).coerceIn(min, max)

    fun scaled(builtIn: Double, setting: Double, settingDefault: Double, min: Double, max: Double): Double {
        if (settingDefault == 0.0 || setting.isNaN()) return builtIn
        return (builtIn * (setting / settingDefault)).coerceIn(min, max)
    }

    fun scaled(builtIn: Long, setting: Long, settingDefault: Long, min: Long, max: Long): Long =
        scaled(builtIn.toDouble(), setting.toDouble(), settingDefault.toDouble(), min.toDouble(), max.toDouble())
            .roundToLong()

    fun scaled(builtIn: Int, setting: Int, settingDefault: Int, min: Int, max: Int): Int =
        scaled(builtIn.toDouble(), setting.toDouble(), settingDefault.toDouble(), min.toDouble(), max.toDouble())
            .roundToInt()

    // ==================== BLE ====================

    data class BleEffective(
        /** Advertisements weaker than this are ignored. */
        val rssiThreshold: Int,
        /** Average RSSI above which a tracker is considered to be on the user's person. */
        val trackerPossessionRssi: Int,
        /** Minutes of continuous presence before a tracker is "long duration". */
        val suspiciousDurationMinutes: Int,
        /** Distinct locations before a tracker is "following". */
        val minLocationsForFollowing: Int
    )

    const val BLE_BUILTIN_TRACKER_POSSESSION_RSSI = -55
    const val BLE_BUILTIN_SUSPICIOUS_DURATION_MINUTES = 30
    const val BLE_BUILTIN_MIN_LOCATIONS_FOR_FOLLOWING = 3

    fun ble(t: BleThresholds): BleEffective {
        val d = BleThresholds()
        return BleEffective(
            rssiThreshold = shifted(
                DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD, t.minRssiForAlert, d.minRssiForAlert, -110, -30
            ),
            trackerPossessionRssi = shifted(
                BLE_BUILTIN_TRACKER_POSSESSION_RSSI, t.proximityAlertRssi, d.proximityAlertRssi, -95, -25
            ),
            suspiciousDurationMinutes = scaled(
                BLE_BUILTIN_SUSPICIOUS_DURATION_MINUTES.toLong(), t.trackingDurationMs, d.trackingDurationMs, 1L, 24L * 60L
            ).toInt(),
            minLocationsForFollowing = scaled(
                BLE_BUILTIN_MIN_LOCATIONS_FOR_FOLLOWING, t.minSeenCountForTracking, d.minSeenCountForTracking, 2, 20
            )
        )
    }

    // ==================== WiFi ====================

    data class WifiEffective(
        /** Networks weaker than this are ignored by the pattern matcher. */
        val rssiThreshold: Int,
        /** Handler "strong signal" level used for the confidence bonus. */
        val strongSignalRssi: Int,
        /** Rogue monitor: a brand-new AP stronger than this is suspiciously close. */
        val suspiciouslyStrongRssi: Int,
        /** Following network: tracking duration that counts as a risk indicator. */
        val trackingDurationMs: Long,
        /** Following network: sightings needed before a network is analysed at all. */
        val minSightingsForTracking: Int
    )

    const val WIFI_BUILTIN_SUSPICIOUSLY_STRONG_RSSI = -40
    const val WIFI_BUILTIN_TRACKING_DURATION_MS = 300_000L
    const val WIFI_BUILTIN_MIN_SIGHTINGS = 3

    fun wifi(t: WifiThresholds): WifiEffective {
        val d = WifiThresholds()
        return WifiEffective(
            rssiThreshold = shifted(
                DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD, t.minSignalForAlert, d.minSignalForAlert, -110, -30
            ),
            strongSignalRssi = shifted(
                DetectionConstants.Common.STRONG_SIGNAL_RSSI, t.strongSignalThreshold, d.strongSignalThreshold, -90, -20
            ),
            suspiciouslyStrongRssi = shifted(
                WIFI_BUILTIN_SUSPICIOUSLY_STRONG_RSSI, t.strongSignalThreshold, d.strongSignalThreshold, -80, -10
            ),
            trackingDurationMs = scaled(
                WIFI_BUILTIN_TRACKING_DURATION_MS, t.trackingDurationMs, d.trackingDurationMs, 30_000L, 6L * 60L * 60_000L
            ),
            minSightingsForTracking = scaled(
                WIFI_BUILTIN_MIN_SIGHTINGS, t.minSeenCountForTracking, d.minSeenCountForTracking, 2, 50
            )
        )
    }

    // ==================== Cellular ====================

    data class CellularEffective(
        /** Rise in serving-cell signal (dBm, within the spike time window) that counts as a spike. */
        val signalSpikeDbm: Int,
        /** Cell changes per minute above which switching is "rapid" while stationary or movement unknown. */
        val rapidSwitchCountStationary: Int,
        /** The same while moving. */
        val rapidSwitchCountMoving: Int,
        /** Visits before a cell counts as trusted. */
        val trustedCellVisits: Int
    )

    /**
     * The monitor's switching limits (5 and 12 per minute) are higher than the slider defaults
     * (3 and 8), so those two are proportional. "Anomaly Cooldown" is not mapped here: it is
     * read directly by CellularDetectionHandler's report rate limiter.
     */
    fun cellular(t: CellularThresholds): CellularEffective {
        val d = CellularThresholds()
        return CellularEffective(
            signalSpikeDbm = shifted(
                CellularMonitor.SIGNAL_SPIKE_THRESHOLD, t.signalSpikeThreshold, d.signalSpikeThreshold, 5, 60
            ),
            rapidSwitchCountStationary = scaled(
                CellularMonitor.RAPID_SWITCH_COUNT_WALKING, t.rapidSwitchCountStationary, d.rapidSwitchCountStationary, 1, 60
            ),
            rapidSwitchCountMoving = scaled(
                CellularMonitor.RAPID_SWITCH_COUNT_DRIVING, t.rapidSwitchCountMoving, d.rapidSwitchCountMoving, 2, 120
            ),
            trustedCellVisits = scaled(
                CellularMonitor.TRUSTED_CELL_THRESHOLD, t.trustedCellThreshold, d.trustedCellThreshold, 1, 100
            )
        )
    }

    // ==================== GNSS ====================

    data class GnssEffective(
        /** Sudden drop (dB) of the strongest signals that counts as a loss or collapse. */
        val jammingMinSignalDropDb: Double,
        /** Receiver clock step (ns) that is reported on its own. */
        val maxClockDriftNs: Long,
        /** Smallest receiver clock step (ns) that is counted at all. */
        val driftJumpThresholdNs: Long,
        /** Satellites needed for a fix. */
        val minSatellitesForFix: Int,
        /** Distance (m) beyond the physically possible that counts as a position jump. */
        val positionJumpThresholdM: Double = GNSS_BUILTIN_POSITION_JUMP_M
    )

    const val GNSS_BUILTIN_MIN_SIGNAL_DROP_DB = 10.0
    const val GNSS_BUILTIN_MAX_CLOCK_DRIFT_NS = 1_000_000L
    const val GNSS_BUILTIN_DRIFT_JUMP_NS = 100_000L
    const val GNSS_BUILTIN_MIN_SATELLITES = 4
    const val GNSS_BUILTIN_POSITION_JUMP_M = 100.0

    fun gnss(t: GnssThresholds): GnssEffective {
        val d = GnssThresholds()
        return GnssEffective(
            jammingMinSignalDropDb = scaled(
                GNSS_BUILTIN_MIN_SIGNAL_DROP_DB, t.cn0DeviationThreshold, d.cn0DeviationThreshold, 3.0, 40.0
            ),
            maxClockDriftNs = scaled(
                GNSS_BUILTIN_MAX_CLOCK_DRIFT_NS.toDouble(), t.clockDriftThreshold, d.clockDriftThreshold,
                50_000.0, 100_000_000.0
            ).roundToLong(),
            driftJumpThresholdNs = scaled(
                GNSS_BUILTIN_DRIFT_JUMP_NS.toDouble(), t.clockDriftThreshold, d.clockDriftThreshold,
                5_000.0, 10_000_000.0
            ).roundToLong(),
            minSatellitesForFix = scaled(
                GNSS_BUILTIN_MIN_SATELLITES, t.minSatellites, d.minSatellites, 3, 12
            ),
            positionJumpThresholdM = scaled(
                GNSS_BUILTIN_POSITION_JUMP_M, t.positionJumpThreshold, d.positionJumpThreshold, 25.0, 5_000.0
            )
        )
    }

    // ==================== RF ====================

    data class RfEffective(
        /** Average signal drop (dB) below baseline that counts towards a jammer reading. */
        val jammerSignalDropDb: Int,
        /** Hidden networks needed (with a high hidden ratio) for the hidden-network anomaly. */
        val hiddenNetworkMinCount: Int,
        /** Hidden networks appearing at once that count as a simultaneous appearance. */
        val hiddenNetworkBurstCount: Int,
        /** Sub-GHz frequencies (MHz) the user wants monitored. */
        val subGhzFrequenciesMhz: List<Int>
    )

    const val RF_BUILTIN_JAMMER_SIGNAL_DROP_DB = 25
    const val RF_BUILTIN_HIDDEN_MIN_COUNT = 15
    const val RF_BUILTIN_HIDDEN_BURST_COUNT = 5

    fun rf(t: RfThresholds): RfEffective {
        val d = RfThresholds()
        return RfEffective(
            jammerSignalDropDb = shifted(
                RF_BUILTIN_JAMMER_SIGNAL_DROP_DB, t.jammerDetectionThreshold, d.jammerDetectionThreshold, 5, 60
            ),
            hiddenNetworkMinCount = scaled(
                RF_BUILTIN_HIDDEN_MIN_COUNT, t.hiddenNetworkThreshold, d.hiddenNetworkThreshold, 3, 100
            ),
            hiddenNetworkBurstCount = scaled(
                RF_BUILTIN_HIDDEN_BURST_COUNT, t.hiddenNetworkThreshold, d.hiddenNetworkThreshold, 2, 50
            ),
            subGhzFrequenciesMhz = parseSubGhzFrequencies(t.subGhzFrequencies)
                .ifEmpty { parseSubGhzFrequencies(d.subGhzFrequencies) }
        )
    }

    /**
     * Parse "315,433,868,915" into whole-MHz band values ("433.92" is the 433 band); junk and
     * out-of-band entries are dropped.
     */
    fun parseSubGhzFrequencies(csv: String): List<Int> =
        csv.split(',', ';', ' ')
            .mapNotNull { it.trim().toDoubleOrNull()?.takeIf { v -> v.isFinite() }?.toInt() }
            .filter { it in 1..999 }
            .distinct()

    // ==================== Satellite ====================

    data class SatelliteEffective(
        /** How old the last usable terrestrial sample may be for a switch to count as unexpected. */
        val unexpectedWindowMs: Long,
        /** A terrestrial sample must be stronger than this (dBm) to count as usable. */
        val minTerrestrialDbm: Int,
        val rapidSwitchWindowMs: Long,
        /** Satellite connections inside the window that count as rapid switching. */
        val rapidSwitchCount: Int
    )

    const val SATELLITE_BUILTIN_UNEXPECTED_WINDOW_MS = 5_000L
    const val SATELLITE_BUILTIN_MIN_TERRESTRIAL_DBM = -100
    const val SATELLITE_BUILTIN_RAPID_SWITCH_WINDOW_MS = 60_000L
    const val SATELLITE_BUILTIN_RAPID_SWITCH_COUNT = 3

    /** Applied by SatelliteMonitor.applyThresholds; the monitor is the only reader. */
    fun satellite(t: SatelliteThresholds): SatelliteEffective {
        val d = SatelliteThresholds()
        return SatelliteEffective(
            unexpectedWindowMs = scaled(
                SATELLITE_BUILTIN_UNEXPECTED_WINDOW_MS, t.unexpectedSatelliteThresholdMs,
                d.unexpectedSatelliteThresholdMs, 500L, 120_000L
            ),
            minTerrestrialDbm = shifted(
                SATELLITE_BUILTIN_MIN_TERRESTRIAL_DBM, t.minSignalForTerrestrial, d.minSignalForTerrestrial, -130, -50
            ),
            rapidSwitchWindowMs = scaled(
                SATELLITE_BUILTIN_RAPID_SWITCH_WINDOW_MS, t.rapidSwitchingWindowMs,
                d.rapidSwitchingWindowMs, 5_000L, 900_000L
            ),
            rapidSwitchCount = scaled(
                SATELLITE_BUILTIN_RAPID_SWITCH_COUNT, t.rapidSwitchingCount, d.rapidSwitchingCount, 2, 20
            )
        )
    }

    // ==================== Ultrasonic ====================

    data class UltrasonicEffective(
        /** dB a peak must stand above the noise floor. */
        val detectionThresholdDb: Double,
        val lowHz: Int,
        val highHz: Int
    )

    const val ULTRASONIC_BUILTIN_THRESHOLD_DB = 20.0
    const val ULTRASONIC_BUILTIN_LOW_HZ = 17_500
    const val ULTRASONIC_BUILTIN_HIGH_HZ = 22_000
    /** Narrowest band that is still analysed. */
    const val ULTRASONIC_MIN_BAND_HZ = 500

    /**
     * @param nyquistHz half the capture sample rate; the upper edge can never exceed it
     */
    fun ultrasonic(t: UltrasonicThresholds, nyquistHz: Int): UltrasonicEffective {
        val d = UltrasonicThresholds()
        val threshold = shifted(
            ULTRASONIC_BUILTIN_THRESHOLD_DB, t.minAmplitude, d.minAmplitude, 6.0, 60.0
        )
        val high = shifted(
            ULTRASONIC_BUILTIN_HIGH_HZ, t.frequencyRangeEnd, d.frequencyRangeEnd, 1_000, nyquistHz
        ).coerceAtMost(nyquistHz)
        val low = shifted(
            ULTRASONIC_BUILTIN_LOW_HZ, t.frequencyRangeStart, d.frequencyRangeStart, 500, nyquistHz
        ).coerceAtMost(high - ULTRASONIC_MIN_BAND_HZ).coerceAtLeast(0)
        return UltrasonicEffective(detectionThresholdDb = threshold, lowHz = low, highHz = high)
    }
}
