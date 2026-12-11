package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatus
import com.flockyou.service.ScanningServiceIpc
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.DetectionRowModel

// State of the Home screen (designs/Main.dc.html, advanced-data-manifest sections 1 and 15c).
// Built by the pure buildHomeUiState (HomeFeatureFlows.kt) on Dispatchers.Default, at most
// once per second. Every field has a default so HomeUiState() is a valid initial value.

/** One row of the "Needs attention" list: the row model to draw and the detection to open. */
@Immutable
data class HomeAttentionItem(
    val model: DetectionRowModel,
    val detection: Detection
)

/** Detections per severity level. */
@Immutable
data class SeverityCounts(
    val critical: Int = 0,
    val high: Int = 0,
    val medium: Int = 0,
    val low: Int = 0,
    val info: Int = 0
) {
    val total: Int get() = critical + high + medium + low + info
}

/** The worst severity of a protocol's needs-attention detections, and how many there are. */
@Immutable
data class ProtocolAttention(
    val level: ThreatLevel,
    val count: Int
)

@Immutable
data class HomeUiState(
    // ---- Status hero ----
    val isScanning: Boolean = false,
    val scanStatus: ScanStatus = ScanStatus.Idle,
    /** SubsystemStatus values pass through unchanged (Paused, Error payloads included). */
    val bleStatus: SubsystemStatus = SubsystemStatus.Idle,
    val wifiStatus: SubsystemStatus = SubsystemStatus.Idle,
    val locationStatus: SubsystemStatus = SubsystemStatus.Idle,
    val cellularStatus: SubsystemStatus = SubsystemStatus.Idle,
    val satelliteStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** Shannon modem diag session (OEM only; Idle elsewhere), = serviceFlags.shannonDiagStatus. */
    val shannonDiagStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** Sensors that are Active or Paused. */
    val sensorsOn: Int = 0,
    /** Sensors that exist in this build (see [homeSensorCounts]). */
    val sensorsTotal: Int = 0,
    /** Latest successful BLE or Wi-Fi scan pass. */
    val lastPassAt: Long? = null,

    // ---- Needs attention ----
    /** At most [HOME_ATTENTION_CAP] items, severity desc then last seen desc. */
    val needsAttention: List<HomeAttentionItem> = emptyList(),
    /** Size of the full needs-attention set (also the Detections nav badge). */
    val needsAttentionTotal: Int = 0,
    /** Detections last seen since local midnight, by severity. */
    val countsToday: SeverityCounts = SeverityCounts(),
    /** Worst level and count per protocol over the full needs-attention set. */
    val worstByProtocol: Map<DetectionProtocol, ProtocolAttention> = emptyMap(),
    val totalCount: Int = 0,
    val highThreatCount: Int = 0,
    val lastDetection: Detection? = null,
    /** Full objects (subsystem, code, message, recoverable, timestamp) for advanced mode. */
    val recentErrors: List<ScanError> = emptyList(),

    // ---- Sensor tiles ----
    val cellularAnomalyCount: Int = 0,
    val rogueWifiAnomalyCount: Int = 0,
    /** Mode-aware, as [HomeModuleCounts.rfAnomalyCount]. */
    val rfAnomalyCount: Int = 0,
    val ultrasonicBeaconCount: Int = 0,
    val satelliteAnomalyCount: Int = 0,
    val satelliteConnected: Boolean = false,
    val satelliteProvider: String? = null,
    val gnssAnomalyCount: Int = 0,
    val bleDeviceCount: Int = 0,
    val wifiNetworkCount: Int = 0,
    val flipperConnectionState: FlipperConnectionState = FlipperConnectionState.DISCONNECTED,
    /** Entries of detectorHealth that are not healthy. */
    val detectorIssueCount: Int = 0,

    // ---- Service ----
    /** Battery-adaptive scanning state (null until the service reports it). */
    val batteryState: ScanningServiceIpc.BatteryState? = null,
    /** Mic foreground refused, database available, high-activity devices, Shannon status. */
    val serviceFlags: ServiceFlags = ServiceFlags(),
    /** The mode the state was built for (FP hiding default depends on it). */
    val advancedMode: Boolean = false
)

/** Most needs-attention items carried in [HomeUiState.needsAttention]. */
const val HOME_ATTENTION_CAP = 5

/** Needs-attention window: detections last seen longer ago than this are left out. */
const val HOME_ATTENTION_WINDOW_MS = 24L * 60 * 60 * 1000

/**
 * Which optional sensors this build has. Defaults read [com.flockyou.config.OemFeatureFlags];
 * tests pass explicit values.
 */
@Immutable
data class HomeSensorFeatures(
    val ultrasonicEnabled: Boolean,
    val flipperEnabled: Boolean
) {
    companion object {
        fun fromBuild(): HomeSensorFeatures = try {
            HomeSensorFeatures(
                ultrasonicEnabled = com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED,
                flipperEnabled = com.flockyou.config.OemFeatureFlags.FLIPPER_ZERO_ENABLED
            )
        } catch (e: Throwable) {
            // BuildConfig missing (plain JVM tests): every optional sensor is part of the build
            HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true)
        }
    }
}
