package com.flockyou.ui.screens.settings

import androidx.compose.runtime.Immutable
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.BlePattern
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.GnssPattern
import com.flockyou.data.RfPattern
import com.flockyou.data.SatellitePattern
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.WifiPattern
import com.flockyou.ui.navigation.ProtectionSensors

/**
 * One row of the Protection page: whether the sensor is on and how many of its patterns are.
 * [id] is one of [ProtectionSensors.all].
 */
@Immutable
data class SensorSummary(
    val id: String,
    val enabled: Boolean,
    val patternsOn: Int,
    val patternsTotal: Int
)

/**
 * The per-sensor summaries of [settings] in [ProtectionSensors.all] order. Ultrasonic is left
 * out when the build compiles it out ([OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED]).
 */
fun protectionSensorSummaries(settings: DetectionSettings): List<SensorSummary> =
    ProtectionSensors.all
        .filter { it != ProtectionSensors.ULTRASONIC || OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED }
        .map { id -> sensorSummary(id, settings) }

private fun sensorSummary(id: String, s: DetectionSettings): SensorSummary = when (id) {
    ProtectionSensors.BLE -> SensorSummary(
        id, s.enableBleDetection, s.enabledBlePatterns.size, BlePattern.entries.size
    )
    ProtectionSensors.WIFI -> SensorSummary(
        id, s.enableWifiDetection, s.enabledWifiPatterns.size, WifiPattern.entries.size
    )
    ProtectionSensors.CELLULAR -> SensorSummary(
        id, s.enableCellularDetection, s.enabledCellularPatterns.size,
        CellularPattern.entries.size
    )
    ProtectionSensors.SATELLITE -> SensorSummary(
        id, s.enableSatelliteDetection, s.enabledSatellitePatterns.size,
        SatellitePattern.entries.size
    )
    ProtectionSensors.ULTRASONIC -> SensorSummary(
        id, s.enableUltrasonicDetection, s.enabledUltrasonicPatterns.size,
        UltrasonicPattern.entries.size
    )
    ProtectionSensors.GNSS -> SensorSummary(
        id, s.enableGnssDetection, s.enabledGnssPatterns.size, GnssPattern.entries.size
    )
    ProtectionSensors.RF -> SensorSummary(
        id, s.enableRfDetection, s.enabledRfPatterns.size, RfPattern.entries.size
    )
    else -> SensorSummary(id, enabled = false, patternsOn = 0, patternsTotal = 0)
}

/** "6 of 7 sensors on". */
fun sensorsOnLabel(summaries: List<SensorSummary>): String =
    "${summaries.count { it.enabled }} of ${summaries.size} sensors on"

/** "24 of 31". */
fun patternsLabel(summary: SensorSummary): String =
    "${summary.patternsOn} of ${summary.patternsTotal}"

/** Display name of a sensor id; an unknown id is returned as is. */
fun sensorDisplayName(id: String): String = when (id) {
    ProtectionSensors.BLE -> "Bluetooth LE"
    ProtectionSensors.WIFI -> "Wi-Fi"
    ProtectionSensors.CELLULAR -> "Cellular"
    ProtectionSensors.SATELLITE -> "Satellite"
    ProtectionSensors.ULTRASONIC -> "Ultrasonic"
    ProtectionSensors.GNSS -> "GNSS"
    ProtectionSensors.RF -> "RF"
    else -> id
}

/** One-line description of what a sensor detects (Protection.dc.html). */
fun sensorBlurb(id: String): String = when (id) {
    ProtectionSensors.BLE -> "Trackers, body cams, hacking tools"
    ProtectionSensors.WIFI -> "Cameras, fake hotspots, forensic kits"
    ProtectionSensors.CELLULAR -> "Fake cell towers, 2G downgrades"
    ProtectionSensors.SATELLITE -> "Unexpected satellite handoffs"
    ProtectionSensors.ULTRASONIC -> "Inaudible ad beacons · uses microphone"
    ProtectionSensors.GNSS -> "GPS spoofing and jamming · keeps GPS on (battery) · noisy in cities"
    ProtectionSensors.RF -> "Jamming and drone WiFi inferred from WiFi scans · sub-GHz needs a Flipper Zero"
    else -> ""
}
