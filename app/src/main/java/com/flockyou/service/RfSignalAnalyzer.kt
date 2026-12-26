package com.flockyou.service

import android.content.Context
import android.net.wifi.ScanResult
import android.util.Log
import com.flockyou.R
import com.flockyou.data.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Analyzes RF signal environment for anomalies indicating surveillance or jamming.
 *
 * IMPORTANT: All detection in this class uses WiFi scan data as a PROXY for RF
 * environment analysis. Android provides no direct access to the RF spectrum.
 * True spectrum analysis, sub-GHz detection, and non-WiFi transmitter detection
 * require external SDR hardware (Flipper Zero, HackRF, RTL-SDR).
 *
 * What it checks (all inferred from WiFi scan results; no radio spectrum is measured):
 * 1. Jamming indicator - nearby WiFi networks lost / weakened together over several scans
 * 2. Drone WiFi - network name or maker address (OUI) of a drone maker
 * 3. Camera cluster - several networks with surveillance-camera maker addresses in one scan
 * 4. WiFi environment change - sustained shift of the average WiFi signal strength
 * 5. Hidden networks - an unusual share of hidden WiFi networks (off unless its toggle is on)
 *
 * Sub-GHz signals come from a Flipper Zero and do not pass through this class
 * (scanner/flipper/FlipperDetectionAdapter.kt, service/FlipperIngest.kt).
 */
class RfSignalAnalyzer(
    internal val context: Context,
    private val errorCallback: DetectorCallback? = null
) {
    /**
     * The hidden-network check runs only while the "Hidden WiFi Networks" pattern toggle is on
     * (ServiceSettingsCollectors.kt). Off by default: it is false-alarm prone near mesh and
     * enterprise WiFi.
     */
    @Volatile var hiddenNetworkCheckEnabled: Boolean = false

    /**
     * False when an empty scan says nothing about the air: with WiFi scanning or location
     * switched off Android returns no results at all. Replaceable in tests.
     */
    internal var scanDataAvailable: () -> Boolean = { defaultScanDataAvailable() }

    /** Thresholds derived from the user's RF sliders; defaults equal the built-in constants. */
    @Volatile
    internal var effectiveThresholds: com.flockyou.detection.config.ThresholdMapping.RfEffective =
        com.flockyou.detection.config.ThresholdMapping.rf(com.flockyou.data.RfThresholds())

    /**
     * Apply the user's RF sliders (jammer signal drop, hidden network count). Default
     * sliders leave behaviour unchanged; see
     * [com.flockyou.detection.config.ThresholdMapping].
     */
    fun applyThresholds(thresholds: com.flockyou.data.RfThresholds) {
        effectiveThresholds = com.flockyou.detection.config.ThresholdMapping.rf(thresholds)
    }

    companion object {
        private const val TAG = "RfSignalAnalyzer"

        // Thresholds - tuned to reduce false positives
        internal const val JAMMER_DETECTION_WINDOW_MS = 30_000L // 30 seconds
        internal const val NORMAL_NETWORK_FLOOR = 5 // Minimum networks for reliable baseline
        internal const val SIGNAL_HISTORY_SIZE = 120 // ~2 minutes for stable baseline
        // dB drop of the average RSSI below baseline. This is what the detector uses when the
        // "Jammer Detection Threshold" slider is at its default: the slider's default value
        // (RfThresholds.jammerDetectionThreshold = 30) maps to this 25 dB, and each dB on the
        // slider moves it by one dB (ThresholdMapping.rf). The slider value is not the drop.
        internal const val JAMMER_SIGNAL_DROP_THRESHOLD = 25
        internal const val ANOMALY_COOLDOWN_MS = 180_000L // 3 minutes between same alert type
        private const val MAX_DETECTED_ANOMALIES = 100
        private const val ANOMALY_LIST_HARD_LIMIT = 500
        internal const val MAX_TRACKED_HIDDEN_BSSIDS = 1000
        internal const val DENSE_NETWORK_THRESHOLD = 40 // High network density threshold
        private const val DRONE_DETECTION_COOLDOWN_MS = 300_000L // 5 minutes

        // Minimum observations to reduce transient false positives
        internal const val MIN_BASELINE_SAMPLES = 10 // Samples needed for reliable baseline
        private const val BASELINE_ADAPT_RATE = 0.1 // Weight of each normal reading in the rolling baseline
        private const val REBASELINE_AFTER_LOW_READINGS = 20 // Sustained "low" becomes the new normal
        private const val PENDING_DRONE_EXPIRY_MS = 10 * 60_000L // Drop unconfirmed drone candidates
        internal const val MIN_CONSECUTIVE_ANOMALOUS_READINGS = 3 // Consecutive readings before alert
        internal const val JAMMER_CONFIRM_READINGS = 5 // Consecutive readings before the jammer report is raised to HIGH
        internal const val MIN_DRONE_SIGHTINGS = 2 // See drone multiple times before alerting
        internal const val SIGNAL_INTERFERENCE_THRESHOLD_DBM = 20 // Significant signal change
        internal const val HIDDEN_NETWORK_SUSPICIOUS_RATIO = 0.4f // 40% hidden is suspicious
        internal const val MIN_SURVEILLANCE_CAMERAS = 8 // Camera count for surveillance alert
        internal const val JAMMER_NETWORK_DROP_RATIO = 0.33f // Networks must drop to 1/3 (was 1/2)
        /** Row address of a WiFi-inferred jamming episode: prefix + the time of its first report. */
        internal const val JAMMER_EPISODE_ROW_PREFIX = "rf_jammer_episode_"

        // Drone WiFi patterns - tightened to reduce false positives
        // Only match patterns that are highly specific to drones
        private val DRONE_SSID_PATTERNS = listOf(
            Regex("(?i)^dji[-_].+"),              // DJI drones (require suffix)
            Regex("(?i)^phantom[-_]?[0-9].*"),    // DJI Phantom with model number
            Regex("(?i)^mavic[-_]?(pro|air|mini|[0-9]).*"), // DJI Mavic specific models
            Regex("(?i)^inspire[-_]?[0-9].*"),    // DJI Inspire with number
            Regex("(?i)^tello[-_]?[0-9a-f]+"),    // Ryze Tello with ID
            Regex("(?i)^parrot[-_]?(anafi|bebop|disco|mambo).*"), // Parrot specific models
            Regex("(?i)^anafi[-_]?.*"),           // Parrot Anafi
            Regex("(?i)^bebop[-_]?[0-9].*"),      // Parrot Bebop with number
            Regex("(?i)^skydio[-_ ]?[a-z]{0,2}[0-9].*"), // Skydio with model (2, X2, X10, R1)
            Regex("(?i)^autel[-_]?(evo|robotics).*"), // Autel specific
            Regex("(?i)^evo[-_]?(ii|2|lite)[-_].*"), // Autel EVO (require more context)
            Regex("(?i)^yuneec[-_]?(typhoon|mantis|breeze).*"), // Yuneec specific models
            Regex("(?i)^typhoon[-_]?[hq4].*"),    // Yuneec Typhoon specific
            Regex("(?i)^hubsan[-_]?(zino|x4).*"), // Hubsan specific models
            Regex("(?i)^holy[-_]?stone[-_]?hs.*"),// Holy Stone with model prefix
            Regex("(?i)^potensic[-_]?[a-z][0-9].*"), // Potensic with model
            Regex("(?i)^snaptain[-_]?[a-z][0-9].*"), // Snaptain with model
            // Removed overly broad patterns: drone-*, fpv-*, quad-*, uav-*, mini-*, spark-*
            // These match too many non-drone devices
        )

        // Drone makers by OUI. Every prefix is in the bundled IEEE registry
        // (assets/oui.csv) under the organisation named here: "SZ DJI TECHNOLOGY CO.,LTD",
        // "PARROT SA", "Skydio Inc.". "60:C7:98" was once listed as DJI; the registry
        // assigns it to Verifone, Inc. (payment terminals), so it is not here.
        internal val DRONE_OUI_MAKERS: Map<String, String> = mapOf(
            "60:60:1F" to "DJI", "34:D2:62" to "DJI", "48:1C:B9" to "DJI", "8C:58:23" to "DJI",
            "0C:9A:E6" to "DJI", "E4:7A:2C" to "DJI", "88:29:85" to "DJI", "58:B8:58" to "DJI",
            "04:A8:5A" to "DJI", "4C:43:F6" to "DJI",
            "A0:14:3D" to "Parrot", "90:03:B7" to "Parrot", "00:12:1C" to "Parrot",
            "00:26:7E" to "Parrot", "90:3A:E6" to "Parrot",
            "38:1D:14" to "Skydio"
        )
        private val DRONE_OUIS: Set<String> = DRONE_OUI_MAKERS.keys

        /** The network name is one of the drone name patterns. */
        internal fun isDroneSsid(ssid: String): Boolean = DRONE_SSID_PATTERNS.any { it.matches(ssid) }

        /** The OUI ("AA:BB:CC", upper case) belongs to a drone maker. */
        internal fun isDroneOui(oui: String): Boolean = oui in DRONE_OUIS

        /**
         * Maker of a drone network: by its OUI when that is a drone maker's, else by the
         * name pattern that matched. The OUI lookup used to name only three of the ten DJI
         * prefixes and four of the five Parrot ones, and no Skydio prefix: the rest were
         * confirmed as drones by their OUI and then stored as "Unknown Drone".
         */
        internal fun droneManufacturer(oui: String, ssid: String): String {
            DRONE_OUI_MAKERS[oui.uppercase().take(8)]?.let { return it }
            val name = ssid.lowercase()
            return when {
                name.startsWith("dji") || name.startsWith("phantom") || name.startsWith("mavic") ||
                    name.startsWith("inspire") || name.startsWith("tello") -> "DJI"
                name.startsWith("parrot") || name.startsWith("anafi") || name.startsWith("bebop") -> "Parrot"
                name.contains("skydio") -> "Skydio"
                name.contains("autel") || name.startsWith("evo") -> "Autel"
                name.contains("yuneec") || name.startsWith("typhoon") -> "Yuneec"
                name.startsWith("hubsan") -> "Hubsan"
                name.startsWith("holy") -> "Holy Stone"
                name.startsWith("potensic") -> "Potensic"
                name.startsWith("snaptain") -> "Snaptain"
                else -> "Unknown"
            }
        }

        // Surveillance area indicators (many cameras/IoT in one place)
        // Every prefix is in the bundled IEEE registry (assets/oui.csv) under the maker named.
        internal val SURVEILLANCE_AREA_OUIS = setOf(
            // Security camera manufacturers
            "B4:A3:82", "44:19:B6", "54:C4:15", "28:57:BE", // Hikvision
            "E0:50:8B", "3C:EF:8C", "4C:11:BF", "A0:BD:1D", // Dahua
            "00:80:F0", // Panasonic
            "00:30:53", // Basler (machine-vision cameras)
            "00:40:8C", // Axis Communications
            "AC:CC:8E", // Axis Communications
            "00:04:7D", // Pelco (registered to its owner, Motorola Solutions)
            "9C:8E:CD", // Amcrest
            // "9C:28:B3" was listed as Vivotek; it is Apple in the IEEE list (assets/oui.csv)
            "00:02:D1", // Vivotek
        )
    }

    // Monitoring state
    @Volatile internal var isMonitoring = false
    /** Wall clock of the analysis; replaceable in tests. */
    internal var clock: () -> Long = { System.currentTimeMillis() }
    /** Wall-clock time of the last significant motion (RfPhoneMovement); replaceable in tests. */
    internal var lastMotionAt: () -> Long? = {
        com.flockyou.detection.framework.DeviceMotionMonitor.lastMotionAtOrNull()
    }
    @Volatile private var currentLatitude: Double? = null
    @Volatile private var currentLongitude: Double? = null
    private val locationFixTracker = LocationFixTracker(stalenessThresholdMs = 120_000L)

    /** Clock of the fix times passed to [updateLocation] (elapsedRealtime); replaceable in tests. */
    internal var elapsedClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /**
     * Speed between the last two distinct fixes while the newest fix is fresh, m/s; null when
     * unknown (no fix times, one fix only, or the fix is stale: a parked phone stops getting
     * fixes, and its last driving speed must not stay in force).
     */
    private fun currentSpeedMps(): Double? {
        if (locationFixTracker.lastFix == null) return null
        if (!locationFixTracker.isFresh(elapsedClock())) return null
        return locationFixTracker.speedMpsWithin(CellularMonitor.MAX_FIX_SPEED_SPAN_MS)
    }

    /**
     * Guards all analysis state below. Scans are analysed on the scan thread while the wipe
     * and the debug export reach clearAnomalies() / clearHistory() / exportDebugInfo() from
     * the IPC thread; the collections here are plain (non-concurrent) ones.
     */
    private val stateLock = Any()

    /** Per-network jammer evidence (strong, stable networks lost abruptly). */
    private val strongBssidTracker = StrongBssidTracker()
    private var lastJammerEvidence = StrongBssidTracker.Evidence(0, 0)

    // Signal history for trend analysis
    internal val signalHistory = mutableListOf<RfSnapshot>()
    /** Stored row of the hidden-network finding per place (HiddenNetworkRows). */
    private val hiddenNetworkRows = HiddenNetworkRows()

    /** BSSID -> RSSI of the last scans, in step with [signalHistory] (EnvironmentChangeRule). */
    private val scanRssiHistory = ArrayDeque<Map<String, Int>>()
    /** When and where each scan of [scanRssiHistory] was made. */
    private val scanPlaces = ArrayDeque<ScanPlace>()
    private class ScanPlace(val atMs: Long, val latitude: Double?, val longitude: Double?)
    /** Receiver and time of the last analysed scan (RfScanContinuity). */
    private var lastScanSource: RfScanContinuity.Source? = null
    private var lastAnalysedAt = 0L
    private var lastMonitorPlan: MonitorPlan? = null
    /** Monitor-mode batches added up to a scan. */
    private val monitorWindow = MonitorScanWindow<ScanResult>()
    /** Access points (all network names of one device count once) in the normal scans. */
    private var baselineRadioCount = 0
    /** Stored rows of the environment-change and camera-cluster findings: one per place. */
    private val environmentRows = HiddenNetworkRows(prefix = "rf_environment_")
    private val cameraClusterRows = HiddenNetworkRows(prefix = "rf_camera_cluster_")
    /** Scans in a row that met the hidden-network condition. */
    private var consecutiveHiddenReadings = 0
    internal var lastScanNetworkCount = 0
    internal var lastScanTimestamp = 0L
    internal var baselineNetworkCount: Int? = null
    internal var baselineSignalStrength: Int? = null
    internal var lastAnomalyTimes = mutableMapOf<RfAnomalyType, Long>()

    // Consecutive anomaly counters to reduce false positives
    internal var consecutiveJammerReadings = 0
    private val jammerEpisode = JammerEpisode(MIN_CONSECUTIVE_ANOMALOUS_READINGS, JAMMER_CONFIRM_READINGS)
    /** Where the phone was at the first reading of the current jamming-like run. */
    private var jammerEpisodeStartLat: Double? = null
    private var jammerEpisodeStartLon: Double? = null
    private var jammerEpisodeStartedAt = 0L
    // Total low readings in a row (not reset by alerting), to re-baseline a new normal
    private var sustainedLowReadings = 0
    // True from the scan that raised a jammer alert until the environment recovers
    private var jammerAlertActive = false
    /** Row of the current jamming condition; outlives short interruptions (JammerEpisodeRow). */
    private val jammerEpisodeRow = JammerEpisodeRow()
    internal var consecutiveInterferenceReadings = 0
    internal val pendingDroneSightings = mutableMapOf<String, Int>() // BSSID -> sighting count
    private val pendingDroneLastSeen = mutableMapOf<String, Long>() // BSSID -> last sighting time

    // Drone tracking
    internal val detectedDrones = mutableMapOf<String, DroneInfo>()

    // Hidden network tracking for temporal analysis
    internal val hiddenBssidHistory = mutableMapOf<String, MutableList<Long>>() // BSSID -> timestamps seen
    internal var lastHiddenBssidSet = setOf<String>() // BSSIDs from previous scan
    internal var hiddenNetworkFirstAppearance = mutableMapOf<String, Long>() // BSSID -> first seen timestamp

    // State flows
    private val _anomalies = MutableStateFlow<List<RfAnomaly>>(emptyList())
    val anomalies: StateFlow<List<RfAnomaly>> = _anomalies.asStateFlow()

    internal val _rfStatus = MutableStateFlow<RfEnvironmentStatus?>(null)
    val rfStatus: StateFlow<RfEnvironmentStatus?> = _rfStatus.asStateFlow()

    private val _rfEvents = MutableStateFlow<List<RfEvent>>(emptyList())
    val rfEvents: StateFlow<List<RfEvent>> = _rfEvents.asStateFlow()

    private val _detectedDrones = MutableStateFlow<List<DroneInfo>>(emptyList())
    val dronesDetected: StateFlow<List<DroneInfo>> = _detectedDrones.asStateFlow()

    internal val detectedAnomalies = mutableListOf<RfAnomaly>()
    /** Anomaly ids the service has processed; only these may be trimmed from the list. */
    private val handledAnomalyIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    internal val eventHistory = mutableListOf<RfEvent>()
    private val maxEventHistory = 200

    // Data classes
    data class RfSnapshot(
        val timestamp: Long,
        val wifiNetworkCount: Int,
        val averageSignalStrength: Int,
        val strongestSignal: Int,
        val weakestSignal: Int,
        val channelDistribution: Map<Int, Int>,
        val band24Count: Int,
        val band5Count: Int,
        val band6Count: Int,
        val openNetworkCount: Int,
        val hiddenNetworkCount: Int,
        val droneNetworkCount: Int,
        val surveillanceCameraCount: Int,
        // Enhanced hidden network analysis fields
        val hiddenNetworkAnalysis: HiddenNetworkAnalysis? = null
    )

    /**
     * Detailed analysis of hidden WiFi networks for anomaly enrichment.
     */
    data class HiddenNetworkAnalysis(
        // Signal characteristics
        val hiddenAvgSignalStrength: Int,           // Average RSSI of hidden networks
        val visibleAvgSignalStrength: Int,          // Average RSSI of visible networks
        val hiddenSignalStrongerThanVisible: Boolean, // Hidden networks have stronger signals (suspicious)
        val hiddenSignalVariance: Float,            // Low variance = same hardware
        val signalClusterCount: Int,                // Number of signal strength clusters

        // Band distribution
        val hiddenBand24Count: Int,                 // Hidden networks on 2.4GHz
        val hiddenBand5Count: Int,                  // Hidden networks on 5GHz
        val hiddenBand6Count: Int,                  // Hidden networks on 6GHz
        val predominantBand: String,                // Most common band for hidden networks

        // Channel analysis
        val hiddenChannelDistribution: Map<Int, Int>, // Channels used by hidden networks
        val channelConcentration: Boolean,          // Hidden networks clustered on few channels

        // OUI/Manufacturer analysis
        val hiddenOuiDistribution: Map<String, Int>, // OUI prefix -> count
        val sharedOuiCount: Int,                    // Count of hidden networks sharing same OUI
        val knownSurveillanceOuiCount: Int,         // Hidden networks with surveillance vendor OUIs
        val uniqueOuiCount: Int,                    // Number of unique OUI prefixes

        // Temporal analysis (requires history)
        val persistentHiddenBssids: Int,            // BSSIDs seen in multiple scans
        val newHiddenBssidsThisScan: Int,           // BSSIDs not seen before
        val simultaneousAppearance: Boolean,        // Many hidden networks appeared at once

        // Correlation with other indicators
        val hiddenNearSurveillanceCameras: Int,     // Hidden networks with similar signal to cameras
        val openAndHiddenFromSameOui: Int           // Same vendor has both open and hidden networks
    )

    data class DroneInfo(
        val bssid: String,
        val ssid: String,
        val manufacturer: String,
        val firstSeen: Long,
        val lastSeen: Long,
        val rssi: Int,
        val seenCount: Int = 1,
        val latitude: Double?,
        val longitude: Double?,
        val estimatedDistance: String
    )

    data class RfAnomaly(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: RfAnomalyType,
        val severity: ThreatLevel,
        val confidence: AnomalyConfidence,
        val description: String,
        val technicalDetails: String,
        val latitude: Double?,
        val longitude: Double?,
        val contributingFactors: List<String> = emptyList(),
        /**
         * Address of the stored row this report belongs to, or null for its own row (keyed by
         * [id]). The two reports of one jamming episode (suspected, then confirmed) share it,
         * so the second raises the first one's row instead of adding a row.
         */
        val rowKey: String? = null
    ) {
        /**
         * Returns true if this anomaly should only be shown to advanced users.
         * Low-confidence anomalies like a WiFi environment change or the hidden-network count
         * are hidden by default to reduce noise for regular users.
         */
        val isAdvancedOnly: Boolean
            get() = confidence == AnomalyConfidence.LOW ||
                type == RfAnomalyType.SIGNAL_INTERFERENCE ||
                type == RfAnomalyType.UNUSUAL_ACTIVITY

        /**
         * User-friendly display name that's more descriptive than the raw type.
         */
        val displayName: String
            get() = when (type) {
                // What was observed, not a verdict: all of these are read off WiFi scans
                RfAnomalyType.POSSIBLE_JAMMER -> "Possible Jamming (WiFi networks lost)"
                RfAnomalyType.DRONE_DETECTED -> "Drone WiFi Nearby"
                RfAnomalyType.SURVEILLANCE_AREA -> "Camera WiFi Cluster"
                RfAnomalyType.SIGNAL_INTERFERENCE -> "WiFi Environment Change"
                RfAnomalyType.UNUSUAL_ACTIVITY -> "Many Hidden WiFi Networks"
            }
    }

    enum class AnomalyConfidence(val displayName: String) {
        LOW("Low - Possibly Normal"),
        MEDIUM("Medium - Suspicious"),
        HIGH("High - Likely Threat"),
        CRITICAL("Critical - Strong Indicators")
    }

    enum class RfAnomalyType(
        val displayName: String,
        val baseScore: Int,
        val emoji: String
    ) {
        // SPECTRUM_ANOMALY and HIDDEN_TRANSMITTER were removed: nothing ever reported them
        // (the phone measures no spectrum and sweeps for no transmitter).
        POSSIBLE_JAMMER("Possible RF Jammer", 85, "📵"),
        DRONE_DETECTED("Drone WiFi Detected", 70, "🚁"),
        SURVEILLANCE_AREA("Camera WiFi Cluster", 65, "📹"),
        UNUSUAL_ACTIVITY("Many Hidden WiFi Networks", 50, "📡"),
        SIGNAL_INTERFERENCE("WiFi Environment Change", 55, "⚡")
    }

    enum class RfEventType(val displayName: String, val emoji: String) {
        SCAN_COMPLETED("RF Scan", "📡"),
        JAMMER_SUSPECTED("Jammer Suspected", "📵"),
        DRONE_DETECTED("Drone Detected", "🚁"),
        ANOMALY_DETECTED("Anomaly Detected", "⚠️"),
        MONITORING_STARTED("Monitoring Started", "▶️"),
        MONITORING_STOPPED("Monitoring Stopped", "⏹️"),
        ENVIRONMENT_CHANGE("Environment Changed", "🔄")
    }

    data class RfEvent(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: RfEventType,
        val title: String,
        val description: String,
        val isAnomaly: Boolean = false,
        val threatLevel: ThreatLevel = ThreatLevel.INFO,
        val latitude: Double? = null,
        val longitude: Double? = null
    )

    data class RfEnvironmentStatus(
        val totalNetworks: Int,
        val band24GHz: Int,
        val band5GHz: Int,
        val band6GHz: Int,
        val averageSignalStrength: Int,
        val noiseLevel: NoiseLevel,
        val jammerSuspected: Boolean,
        val dronesDetected: Int,
        val surveillanceCameras: Int,
        val channelCongestion: ChannelCongestion,
        val lastScanTime: Long,
        val environmentRisk: EnvironmentRisk
    )

    enum class NoiseLevel(val displayName: String, val emoji: String) {
        LOW("Low", "🟢"),
        MODERATE("Moderate", "🟡"),
        HIGH("High", "🟠"),
        EXTREME("Extreme", "🔴")
    }

    enum class ChannelCongestion(val displayName: String) {
        CLEAR("Clear"),
        LIGHT("Light"),
        MODERATE("Moderate"),
        HEAVY("Heavy"),
        SEVERE("Severe")
    }

    enum class EnvironmentRisk(val displayName: String, val emoji: String) {
        LOW("Low Risk", "🟢"),
        MODERATE("Moderate Risk", "🟡"),
        ELEVATED("Elevated Risk", "🟠"),
        HIGH("High Risk", "🔴")
    }

    fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true

        Log.d(TAG, "Starting RF signal analysis")

        addTimelineEvent(
            type = RfEventType.MONITORING_STARTED,
            title = "RF Analysis Started",
            description = "Monitoring for jammers, drones, and RF anomalies"
        )

        errorCallback?.onDetectorStarted(DetectorHealthStatus.DETECTOR_RF_SIGNAL)
    }

    fun stopMonitoring() {
        isMonitoring = false

        addTimelineEvent(
            type = RfEventType.MONITORING_STOPPED,
            title = "RF Analysis Stopped",
            description = "RF surveillance detection paused"
        )

        errorCallback?.onDetectorStopped(DetectorHealthStatus.DETECTOR_RF_SIGNAL)
        Log.d(TAG, "Stopped RF signal analysis")
    }

    /**
     * @param fixTimeMs when the fix was taken (e.g. elapsedRealtime). The service re-pushes
     * its cached location every few seconds; a push that is not a newer fix is ignored.
     */
    fun updateLocation(latitude: Double, longitude: Double, fixTimeMs: Long? = null) {
        if (fixTimeMs != null && !locationFixTracker.update(latitude, longitude, fixTimeMs)) return
        currentLatitude = latitude
        currentLongitude = longitude
    }

    /**
     * Analyze the results of a scan by the phone (WifiManager) for RF anomalies
     */
    fun analyzeWifiScan(results: List<ScanResult>) = analyze {
        beginScan(RfScanContinuity.Source.PLATFORM)
        analyzeWifiScanInternal(results, newlyHeard = results)
    }

    /**
     * Analyze one batch of monitor-mode capture. A batch covers only the channels visited while
     * it was filled, so the scan-level rules get the access points heard during the last
     * [MonitorPlan.windowMs] instead ([MonitorScanWindow]), and nothing until that window is full; drones
     * are looked for in every batch. An empty [batch] is an observation here (capture delivered
     * frames and none came from an access point) and must be passed on: it used to be dropped,
     * so with every network jammed the check never ran at all in monitor mode. Remaining gap: a
     * jammer so strong that not one frame, not even a damaged one, is received for the whole
     * batch looks like a receiver that stopped working and is not passed on.
     */
    internal fun analyzeMonitorBatch(batch: List<ScanResult>, plan: MonitorPlan) = analyze {
        beginScan(RfScanContinuity.Source.MONITOR)
        if (lastMonitorPlan != plan) clearScanComparison()
        lastMonitorPlan = plan
        lastAnalysedAt = clock()
        val byBssid = LinkedHashMap<String, ScanResult>()
        for (result in batch) result.BSSID?.let { byBssid[it.uppercase()] = result }
        val merged = monitorWindow.merge(byBssid, clock(), plan.windowMs)
        if (merged != null) analyzeWifiScanInternal(merged, newlyHeard = batch)
        else checkForDrones(batch.filter { isValidLevel(it.level) })
    }

    /** Forget what this scan cannot be compared with ([RfScanContinuity.startsAfresh]). */
    private fun beginScan(source: RfScanContinuity.Source) {
        val now = clock()
        if (RfScanContinuity.startsAfresh(lastScanSource, source, lastAnalysedAt, now)) {
            Log.d(TAG, "RF history started afresh: $source after $lastScanSource, ${now - lastAnalysedAt} ms")
            clearScanComparison()
        }
        lastScanSource = source
    }

    /** Everything that compares one scan with earlier ones. */
    private fun clearScanComparison() {
        strongBssidTracker.clear()
        lastJammerEvidence = StrongBssidTracker.Evidence(0, 0)
        signalHistory.clear()
        scanRssiHistory.clear()
        scanPlaces.clear()
        monitorWindow.clear()
        lastHiddenBssidSet = emptySet()
        baselineNetworkCount = null
        baselineSignalStrength = null
        baselineRadioCount = 0
        jammerEpisode.reset()
        consecutiveJammerReadings = 0
        sustainedLowReadings = 0
        jammerAlertActive = false
        consecutiveInterferenceReadings = 0
        consecutiveHiddenReadings = 0
    }

    private inline fun analyze(block: () -> Unit) {
        if (!isMonitoring) return

        try {
            synchronized(stateLock) { block() }
            errorCallback?.onScanSuccess(DetectorHealthStatus.DETECTOR_RF_SIGNAL)
        } catch (e: Exception) {
            Log.e(TAG, "Error analyzing RF environment", e)
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_RF_SIGNAL,
                "Analysis error: ${e.message}",
                recoverable = true
            )
        }
    }

    /**
     * Internal WiFi scan analysis
     *
     * @param results the access points on the air now
     * @param newlyHeard those of them heard since the last call (all of them for a scan by the
     *   phone): a sighting carried over from an earlier batch is not a second sighting
     */
    private fun analyzeWifiScanInternal(results: List<ScanResult>, newlyHeard: List<ScanResult>) {
        val now = clock()

        // Filter out invalid results (RSSI of 0 is invalid, valid range is typically -100 to -20 dBm)
        val validResults = results.filter { isValidLevel(it.level) }

        // No results because WiFi scanning or location is switched off is not an observation
        // of the air: it must not look like every network vanishing at once (the jammer
        // check), and must not enter the baseline or the per-network history either.
        // Monitor mode does not depend on either switch: it runs with WiFi off.
        if (validResults.isEmpty() && lastScanSource != RfScanContinuity.Source.MONITOR && !scanDataAvailable()) {
            Log.d(TAG, "Empty scan with WiFi scanning or location off: not analysed")
            lastScanNetworkCount = 0
            lastScanTimestamp = now
            return
        }
        // Not set by the return above: WiFi switched off for an hour is a pause
        lastAnalysedAt = now

        // Build snapshot
        val snapshot = buildSnapshot(validResults, now)
        signalHistory.add(snapshot)
        if (signalHistory.size > SIGNAL_HISTORY_SIZE) {
            signalHistory.removeAt(0)
        }

        // Set baseline after collecting enough samples for reliability
        if (baselineNetworkCount == null && signalHistory.size >= MIN_BASELINE_SAMPLES) {
            baselineNetworkCount = signalHistory.map { it.wifiNetworkCount }.average().toInt()
            baselineSignalStrength = signalHistory.map { it.averageSignalStrength }.average().toInt()
            Log.d(TAG, "Baseline established: $baselineNetworkCount networks, ${baselineSignalStrength}dBm avg")
        }

        // Per-network evidence for the jammer check
        val firstBaseline = baselineNetworkCount != null && baselineRadioCount == 0
        val scanRssi = HashMap<String, Int>(validResults.size)
        for (result in validResults) {
            val bssid = result.BSSID?.uppercase() ?: continue
            scanRssi[bssid] = result.level
        }
        lastJammerEvidence = strongBssidTracker.update(scanRssi)
        // Per-network RSSI of the recent scans, for the environment-change comparison
        scanRssiHistory.addLast(scanRssi)
        scanPlaces.addLast(ScanPlace(now, currentLatitude, currentLongitude))
        while (scanRssiHistory.size > MIN_BASELINE_SAMPLES + MIN_CONSECUTIVE_ANOMALOUS_READINGS) {
            scanRssiHistory.removeFirst()
            scanPlaces.removeFirst()
        }
        if (firstBaseline) baselineRadioCount = radiosInRecentScans()

        // Check for jammers
        checkForJammer(snapshot)

        // Check for drones
        checkForDrones(newlyHeard.filter { isValidLevel(it.level) })

        // Check for surveillance area
        checkForSurveillanceArea(validResults, snapshot)

        // Check for spectrum anomalies
        checkForSpectrumAnomalies(snapshot)

        // Update status
        updateStatus(snapshot)

        lastScanNetworkCount = validResults.size
        lastScanTimestamp = now
    }

    private fun isValidLevel(rssi: Int): Boolean = rssi != 0 && rssi in -120..-10

    /** Different access points in the recent scans; all network names of one device count once. */
    private fun radiosInRecentScans(): Int =
        scanRssiHistory.flatMapTo(HashSet()) { scan -> scan.keys.map(::hiddenRadioKey) }.size

    private fun buildSnapshot(results: List<ScanResult>, timestamp: Long): RfSnapshot {
        val signals = results.mapNotNull { it.level.takeIf { l -> l != 0 } }
        val avgSignal = if (signals.isNotEmpty()) signals.average().toInt() else -100

        val channelDist = mutableMapOf<Int, Int>()
        var band24 = 0
        var band5 = 0
        var band6 = 0
        var openCount = 0
        var hiddenCount = 0
        var droneCount = 0
        var cameraCount = 0

        // Enhanced tracking for hidden network analysis
        val hiddenNetworks = mutableListOf<HiddenNetworkData>()
        val visibleNetworks = mutableListOf<VisibleNetworkData>()
        val openNetworkOuis = mutableSetOf<String>()
        val cameraSignals = mutableListOf<Int>()

        for (result in results) {
            val freq = result.frequency
            val channel = frequencyToChannel(freq)
            channelDist[channel] = (channelDist[channel] ?: 0) + 1

            when {
                freq in 2400..2500 -> band24++
                freq in 5000..5900 -> band5++
                freq in 5925..7125 -> band6++
            }

            val capabilities = result.capabilities ?: ""
            val isOpen = !capabilities.contains("WPA") && !capabilities.contains("WEP") &&
                !capabilities.contains("RSN")
            if (isOpen) {
                openCount++
            }

            @Suppress("DEPRECATION")
            val ssid = result.SSID ?: ""
            val bssid = result.BSSID?.uppercase() ?: ""
            val oui = bssid.take(8)

            if (ssid.isEmpty()) {
                hiddenCount++
                hiddenNetworks.add(HiddenNetworkData(
                    bssid = bssid,
                    oui = oui,
                    rssi = result.level,
                    frequency = freq,
                    channel = channel
                ))
            } else {
                visibleNetworks.add(VisibleNetworkData(
                    bssid = bssid,
                    oui = oui,
                    rssi = result.level
                ))
            }

            // Track open network OUIs for correlation
            if (isOpen && oui.isNotEmpty()) {
                openNetworkOuis.add(oui)
            }

            // Check if drone
            if (isDroneOui(oui) || isDroneSsid(ssid)) {
                droneCount++
            }

            // Check if surveillance camera
            if (oui in SURVEILLANCE_AREA_OUIS) {
                cameraCount++
                cameraSignals.add(result.level)
            }
        }

        // Build enhanced hidden network analysis if we have hidden networks
        val hiddenAnalysis = if (hiddenNetworks.isNotEmpty()) {
            buildHiddenNetworkAnalysis(
                hiddenNetworks = hiddenNetworks,
                visibleNetworks = visibleNetworks,
                openNetworkOuis = openNetworkOuis,
                cameraSignals = cameraSignals,
                timestamp = timestamp
            )
        } else null

        return RfSnapshot(
            timestamp = timestamp,
            wifiNetworkCount = results.size,
            averageSignalStrength = avgSignal,
            strongestSignal = signals.maxOrNull() ?: -100,
            weakestSignal = signals.minOrNull() ?: -100,
            channelDistribution = channelDist,
            band24Count = band24,
            band5Count = band5,
            band6Count = band6,
            openNetworkCount = openCount,
            hiddenNetworkCount = hiddenCount,
            droneNetworkCount = droneCount,
            surveillanceCameraCount = cameraCount,
            hiddenNetworkAnalysis = hiddenAnalysis
        )
    }

    // Helper data classes for analysis
    internal data class HiddenNetworkData(
        val bssid: String,
        val oui: String,
        val rssi: Int,
        val frequency: Int,
        val channel: Int
    )

    internal data class VisibleNetworkData(
        val bssid: String,
        val oui: String,
        val rssi: Int
    )

    private fun checkForJammer(snapshot: RfSnapshot) {
        // Jammer detection: requires sustained significant drop in networks AND signal strength
        if (baselineNetworkCount == null || baselineSignalStrength == null) return

        val baseline = baselineNetworkCount!!
        val baselineSignal = baselineSignalStrength!!
        val current = snapshot.wifiNetworkCount

        // The drop in network count must come with evidence that networks were knocked out
        // rather than left behind (JammerRule.looksLikeJamming, RfJammerEvidence.kt).
        // "Strong networks lost abruptly" assumes a network fades before it is lost, which holds
        // only while the phone covers little ground between scans: from a car a strong access
        // point is gone by the next scan (JammerRule.abruptLossMeaningful).
        val evidence = JammerRule.evidenceAtSpeed(lastJammerEvidence, currentSpeedMps())
        val looksLikeJamming = JammerRule.looksLikeJamming(
            baselineNetworks = baseline,
            baselineSignalDbm = baselineSignal,
            currentNetworks = current,
            currentAverageSignalDbm = snapshot.averageSignalStrength,
            evidence = evidence,
            signalDropDb = effectiveThresholds.jammerSignalDropDb,
            baselineRadios = baselineRadioCount
        )

        if (looksLikeJamming) {
            sustainedLowReadings++
            // Low for a long time (rural road, underground car park): this is where the
            // user is now, not an ongoing attack. Adopt it so the alert does not repeat forever.
            if (sustainedLowReadings >= REBASELINE_AFTER_LOW_READINGS) {
                val recent = signalHistory.takeLast(MIN_BASELINE_SAMPLES)
                baselineNetworkCount = recent.map { it.wifiNetworkCount }.average().toInt()
                baselineSignalStrength = recent.map { it.averageSignalStrength }.average().toInt()
                Log.d(TAG, "Re-baselined after sustained low readings: $baselineNetworkCount networks, ${baselineSignalStrength}dBm avg")
                jammerEpisode.reset()
                consecutiveJammerReadings = 0
                sustainedLowReadings = 0
                jammerAlertActive = false
                return
            }
        } else {
            if (consecutiveJammerReadings > 0) {
                Log.d(TAG, "Jammer counter reset - environment normalized")
            }
            jammerEpisode.onReading(false)
            consecutiveJammerReadings = 0
            sustainedLowReadings = 0
            jammerAlertActive = false
            baselineRadioCount = radiosInRecentScans()

            // Rolling baseline from normal readings only, so it follows the user from town
            // to suburb instead of staying frozen at the first ten scans.
            baselineNetworkCount = Math.round(baseline + (current - baseline) * BASELINE_ADAPT_RATE).toInt()
            if (current > 0) {
                baselineSignalStrength = Math.round(
                    baselineSignal + (snapshot.averageSignalStrength - baselineSignal) * BASELINE_ADAPT_RATE
                ).toInt()
            }
            return
        }

        // One episode reports twice at most: suspected after MIN_CONSECUTIVE_ANOMALOUS_READINGS
        // readings in a row (MEDIUM) and confirmed after JAMMER_CONFIRM_READINGS (HIGH). The
        // count used to be zeroed at the first report, so it could never reach the second
        // step and a sustained jammer stayed at MEDIUM for good.
        val step = jammerEpisode.onReading(true)
        consecutiveJammerReadings = jammerEpisode.consecutive
        jammerEpisodeRow.touch(clock())
        if (jammerEpisode.consecutive == 1) {
            jammerEpisodeStartedAt = clock()
            jammerEpisodeStartLat = currentLatitude
            jammerEpisodeStartLon = currentLongitude
        }
        Log.d(TAG, "Potential jammer reading $consecutiveJammerReadings/$MIN_CONSECUTIVE_ANOMALOUS_READINGS")
        if (step == JammerEpisode.Step.NONE) return

        val recentAvgSignal = signalHistory.takeLast(MIN_CONSECUTIVE_ANOMALOUS_READINGS)
            .map { it.averageSignalStrength }
            .average()
            .toInt()
        val confirmed = step == JammerEpisode.Step.CONFIRMED
        // Networks lost while the phone went somewhere were left behind: one step lower
        // (JammerTravel, RfPhoneMovement)
        val travelled = JammerTravel.metres(jammerEpisodeStartLat, jammerEpisodeStartLon, currentLatitude, currentLongitude)
        val leftBehind = RfPhoneMovement.moved(
            travelled, locationFixTracker.isFresh(elapsedClockOrZero()), lastMotionAt(), jammerEpisodeStartedAt
        )
        val episodeRow = jammerEpisodeRow.rowKey(clock(), currentLatitude, currentLongitude)
        val reported = reportAnomaly(
            type = RfAnomalyType.POSSIBLE_JAMMER,
            description = if (confirmed) "Nearby WiFi networks stayed lost - jamming indicator persists"
            else "Nearby WiFi networks lost together - possible jamming",
            technicalDetails = "Network count dropped from $baseline to $current for " +
                "$consecutiveJammerReadings consecutive scans. Signal: ${baselineSignal}dBm → ${recentAvgSignal}dBm.",
            confidence = when {
                confirmed && !leftBehind -> AnomalyConfidence.HIGH
                confirmed || !leftBehind -> AnomalyConfidence.MEDIUM
                else -> AnomalyConfidence.LOW
            },
            contributingFactors = listOfNotNull(
                if (leftBehind) "This phone moved ${travelled?.takeIf { it >= 1.0 }?.let { "${it.toInt()} m " } ?: ""}" +
                    "while the networks were lost - they may simply be out of range (rated one level lower)" else null,
                "Network count: $baseline → $current (${((baseline - current) * 100 / baseline)}% drop)",
                "Strong, stable networks lost abruptly: ${evidence.lostStrong} of ${evidence.strongTotal}",
                "Signal strength: ${baselineSignal}dBm → ${recentAvgSignal}dBm",
                "Sustained for $consecutiveJammerReadings readings",
                "Inferred from WiFi scans; no radio spectrum was measured"
            ),
            // The confirmation is the same episode getting more serious, not a repeat: the
            // per-type cooldown (which the first report just started) must not swallow it.
            bypassCooldown = confirmed,
            rowKey = episodeRow
        )
        if (reported) {
            jammerAlertActive = true
        }
    }

    /** [elapsedClock], read only when a fix time exists to compare it with. */
    private fun elapsedClockOrZero(): Long = if (locationFixTracker.lastFix == null) 0L else elapsedClock()

    private fun checkForDrones(results: List<ScanResult>) {
        val now = clock()

        // Forget unconfirmed candidates that have not been seen again
        pendingDroneLastSeen.entries.removeIf { (bssid, lastSeen) ->
            val expired = now - lastSeen > PENDING_DRONE_EXPIRY_MS
            if (expired) pendingDroneSightings.remove(bssid)
            expired
        }

        for (result in results) {
            val bssid = result.BSSID?.uppercase() ?: continue
            @Suppress("DEPRECATION")
            val ssid = result.SSID ?: ""
            val oui = bssid.take(8)

            // Require BOTH OUI match AND SSID pattern for higher confidence,
            // OR just OUI for known drone manufacturers
            val ouiMatch = isDroneOui(oui)
            val ssidMatch = isDroneSsid(ssid)

            // High confidence: OUI matches known drone manufacturer
            // Medium confidence: SSID matches drone pattern (requires multiple sightings)
            val isDrone = ouiMatch || ssidMatch
            val isHighConfidence = ouiMatch

            if (isDrone) {
                val existing = detectedDrones[bssid]
                val manufacturer = droneManufacturer(oui, ssid)

                if (existing != null) {
                    // Already tracking this drone - create updated copy
                    val updatedDrone = existing.copy(
                        lastSeen = now,
                        rssi = result.level,
                        seenCount = existing.seenCount + 1
                    )
                    detectedDrones[bssid] = updatedDrone
                } else {
                    // New potential drone - track sightings before alerting
                    val sightings = pendingDroneSightings.getOrDefault(bssid, 0) + 1
                    pendingDroneSightings[bssid] = sightings
                    pendingDroneLastSeen[bssid] = now

                    // High confidence (OUI match) or seen multiple times -> confirm as drone
                    val shouldConfirm = isHighConfidence || sightings >= MIN_DRONE_SIGHTINGS

                    if (shouldConfirm) {
                        val drone = DroneInfo(
                            bssid = bssid,
                            ssid = ssid,
                            manufacturer = manufacturer,
                            firstSeen = now,
                            lastSeen = now,
                            rssi = result.level,
                            latitude = currentLatitude,
                            longitude = currentLongitude,
                            estimatedDistance = rssiToDistance(result.level)
                        )
                        detectedDrones[bssid] = drone
                        pendingDroneSightings.remove(bssid)
                        pendingDroneLastSeen.remove(bssid)

                        val confidence = if (isHighConfidence) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM

                        reportAnomaly(
                            type = RfAnomalyType.DRONE_DETECTED,
                            description = "Drone WiFi signal detected: $manufacturer",
                            technicalDetails = "SSID: '$ssid', Signal: ${result.level}dBm, " +
                                "Estimated distance: ${rssiToDistance(result.level)}" +
                                if (!isHighConfidence) ", Seen $sightings times" else "",
                            confidence = confidence,
                            contributingFactors = listOf(
                                "Manufacturer: $manufacturer",
                                "SSID: $ssid",
                                "Signal strength: ${result.level}dBm",
                                "Estimated distance: ${rssiToDistance(result.level)}",
                                if (ouiMatch) "MAC address matches drone OUI" else "SSID matches drone pattern"
                            )
                        )

                        addTimelineEvent(
                            type = RfEventType.DRONE_DETECTED,
                            title = "🚁 Drone Detected",
                            description = "$manufacturer drone at ${rssiToDistance(result.level)}",
                            threatLevel = ThreatLevel.MEDIUM
                        )
                    } else {
                        Log.d(TAG, "Potential drone network sighting $sightings/$MIN_DRONE_SIGHTINGS")
                    }
                }
            }
        }

        // Clean up old drone sightings and pending sightings
        detectedDrones.entries.removeIf { now - it.value.lastSeen > DRONE_DETECTION_COOLDOWN_MS }
        _detectedDrones.value = detectedDrones.values.toList()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun checkForSurveillanceArea(results: List<ScanResult>, snapshot: RfSnapshot) {
        // Count surveillance cameras - require higher threshold to reduce FPs
        val cameraCount = snapshot.surveillanceCameraCount

        if (cameraCount >= MIN_SURVEILLANCE_CAMERAS) {
            reportAnomaly(
                type = RfAnomalyType.SURVEILLANCE_AREA,
                description = "High concentration of surveillance cameras detected",
                technicalDetails = "$cameraCount surveillance camera WiFi networks detected. " +
                    "This area has significant video surveillance infrastructure.",
                confidence = if (cameraCount >= 15) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
                contributingFactors = listOf(
                    "$cameraCount camera networks detected",
                    "Manufacturers: Hikvision, Dahua, Axis, etc.",
                    "Consider: This may be a commercial/government facility"
                ),
                // One row per place (HiddenNetworkRows). Without a key every report was a new row,
                // and from 15 cameras on a new HIGH alert: one every three minutes for as long as
                // the phone stayed in the building.
                rowKey = cameraClusterRows.rowKey(currentLatitude, currentLongitude, clock())
            )
        }

        // Hidden network detection - requires BOTH high density AND high hidden ratio
        // Only while its pattern toggle is on (off by default: high false positive rate)
        val hiddenShare = if (snapshot.wifiNetworkCount == 0) 0f
        else snapshot.hiddenNetworkCount.toFloat() / snapshot.wifiNetworkCount
        // Stricter threshold: 40% hidden AND at least 15 hidden networks
        val manyHidden = snapshot.wifiNetworkCount > DENSE_NETWORK_THRESHOLD &&
            hiddenShare > HIDDEN_NETWORK_SUSPICIOUS_RATIO &&
            snapshot.hiddenNetworkCount >= effectiveThresholds.hiddenNetworkMinCount
        // Three scans in a row, and not from a vehicle: one scan while passing a building says
        // nothing about a place, and driving through a town stored a row at every block
        consecutiveHiddenReadings =
            if (manyHidden && JammerRule.abruptLossMeaningful(currentSpeedMps())) consecutiveHiddenReadings + 1 else 0
        if (hiddenNetworkCheckEnabled) {
            val hiddenRatio = hiddenShare

            if (consecutiveHiddenReadings >= MIN_CONSECUTIVE_ANOMALOUS_READINGS) {
                val analysis = snapshot.hiddenNetworkAnalysis

                // Calculate confidence based on multiple indicators
                val confidence = calculateHiddenNetworkConfidence(analysis, hiddenRatio)

                // Build enriched technical details
                val technicalDetails = buildHiddenNetworkTechnicalDetails(
                    snapshot, hiddenRatio, analysis
                )

                // Build comprehensive contributing factors
                val contributingFactors = buildHiddenNetworkContributingFactors(
                    snapshot, hiddenRatio, analysis
                )

                reportAnomaly(
                    type = RfAnomalyType.UNUSUAL_ACTIVITY,
                    description = buildHiddenNetworkDescription(analysis),
                    technicalDetails = technicalDetails,
                    confidence = confidence,
                    contributingFactors = contributingFactors,
                    // One row per place: later reports there update it (HiddenNetworkRows)
                    rowKey = hiddenNetworkRows.rowKey(currentLatitude, currentLongitude, clock())
                )
            }
        }
    }

    private fun checkForSpectrumAnomalies(snapshot: RfSnapshot) {
        if (signalHistory.size < MIN_BASELINE_SAMPLES) return // Need stable history

        // Check for sustained signal strength anomalies (not just single-scan fluctuations)
        val recentSnapshots = signalHistory.takeLast(MIN_CONSECUTIVE_ANOMALOUS_READINGS)
        val olderSnapshots = signalHistory.dropLast(MIN_CONSECUTIVE_ANOMALOUS_READINGS)
            .takeLast(MIN_BASELINE_SAMPLES)

        if (olderSnapshots.size < MIN_BASELINE_SAMPLES / 2) return

        // Only networks heard in both the older and the recent scans are compared
        // (EnvironmentChangeRule): a changed set of networks is the user moving
        val scans = scanRssiHistory.toList()
        val recentScans = scans.takeLast(MIN_CONSECUTIVE_ANOMALOUS_READINGS)
        val olderScans = scans.dropLast(MIN_CONSECUTIVE_ANOMALOUS_READINGS).takeLast(MIN_BASELINE_SAMPLES)
        val sharedDelta = EnvironmentChangeRule.sharedSignalDelta(olderScans, recentScans)
        if (sharedDelta == null) {
            consecutiveInterferenceReadings = 0
            return
        }
        val recentAvg = recentSnapshots.map { it.averageSignalStrength }.average()
        val olderAvg = olderSnapshots.map { it.averageSignalStrength }.average()
        val signalDelta = kotlin.math.abs(sharedDelta)

        // Only a loss, and only on a phone that stayed where it was (EnvironmentChangeRule)
        val from = scanPlaces.first()
        val moved = RfPhoneMovement.moved(
            JammerTravel.metres(from.latitude, from.longitude, currentLatitude, currentLongitude),
            locationFixTracker.isFresh(elapsedClockOrZero()), lastMotionAt(), from.atMs
        )
        val isSignificantChange = EnvironmentChangeRule.looksLikeInterference(sharedDelta, moved)

        if (isSignificantChange) {
            consecutiveInterferenceReadings++
        } else {
            consecutiveInterferenceReadings = 0
            return
        }

        // Only alert after sustained anomalous readings
        if (consecutiveInterferenceReadings >= MIN_CONSECUTIVE_ANOMALOUS_READINGS) {
            reportAnomaly(
                type = RfAnomalyType.SIGNAL_INTERFERENCE,
                description = "Sustained change in RF environment detected",
                technicalDetails = "Signal strength of the networks heard throughout changed by ${signalDelta.toInt()}dB " +
                    "on average, sustained over $consecutiveInterferenceReadings scans. May indicate interference.",
                confidence = AnomalyConfidence.LOW,
                contributingFactors = listOf(
                    "Signal change of the networks heard throughout: ${"%+.0f".format(sharedDelta)} dB " +
                        "(all networks: ${olderAvg.toInt()}dBm → ${recentAvg.toInt()}dBm)",
                    "Networks visible: ${snapshot.wifiNetworkCount}",
                    "Sustained for $consecutiveInterferenceReadings readings"
                ),
                // One row per place: every report used to be stored as a row of its own
                rowKey = environmentRows.rowKey(currentLatitude, currentLongitude, clock())
            )
            consecutiveInterferenceReadings = 0
        }
    }

    private fun updateStatus(snapshot: RfSnapshot) {
        val noiseLevel = when {
            snapshot.wifiNetworkCount > 50 -> NoiseLevel.EXTREME
            snapshot.wifiNetworkCount > 30 -> NoiseLevel.HIGH
            snapshot.wifiNetworkCount > 15 -> NoiseLevel.MODERATE
            else -> NoiseLevel.LOW
        }

        val maxChannelCount = snapshot.channelDistribution.values.maxOrNull() ?: 0
        val channelCongestion = when {
            maxChannelCount > 15 -> ChannelCongestion.SEVERE
            maxChannelCount > 10 -> ChannelCongestion.HEAVY
            maxChannelCount > 5 -> ChannelCongestion.MODERATE
            maxChannelCount > 2 -> ChannelCongestion.LIGHT
            else -> ChannelCongestion.CLEAR
        }

        // Calculate environment risk
        val riskFactors = mutableListOf<Int>()
        if (snapshot.surveillanceCameraCount > 0) riskFactors.add(snapshot.surveillanceCameraCount * 5)
        if (snapshot.droneNetworkCount > 0) riskFactors.add(30)
        if (snapshot.hiddenNetworkCount > 5) riskFactors.add(15)
        if (snapshot.openNetworkCount > 10) riskFactors.add(10)

        val totalRisk = riskFactors.sum()
        val environmentRisk = when {
            totalRisk > 50 -> EnvironmentRisk.HIGH
            totalRisk > 30 -> EnvironmentRisk.ELEVATED
            totalRisk > 15 -> EnvironmentRisk.MODERATE
            else -> EnvironmentRisk.LOW
        }

        val jammerSuspected = baselineNetworkCount?.let { baseline ->
            val threshold = (baseline * JAMMER_NETWORK_DROP_RATIO).toInt()
            snapshot.wifiNetworkCount <= threshold && baseline >= NORMAL_NETWORK_FLOOR &&
                (consecutiveJammerReadings >= MIN_CONSECUTIVE_ANOMALOUS_READINGS - 1 || jammerAlertActive)
        } ?: false

        _rfStatus.value = RfEnvironmentStatus(
            totalNetworks = snapshot.wifiNetworkCount,
            band24GHz = snapshot.band24Count,
            band5GHz = snapshot.band5Count,
            band6GHz = snapshot.band6Count,
            averageSignalStrength = snapshot.averageSignalStrength,
            noiseLevel = noiseLevel,
            jammerSuspected = jammerSuspected,
            dronesDetected = detectedDrones.size,
            surveillanceCameras = snapshot.surveillanceCameraCount,
            channelCongestion = channelCongestion,
            lastScanTime = snapshot.timestamp,
            environmentRisk = environmentRisk
        )
    }

    private fun reportAnomaly(
        type: RfAnomalyType,
        description: String,
        technicalDetails: String,
        confidence: AnomalyConfidence,
        contributingFactors: List<String>,
        bypassCooldown: Boolean = false,
        rowKey: String? = null
    ): Boolean {
        val now = clock()
        val lastTime = lastAnomalyTimes[type]

        // A clock set back must not extend the cooldown by the size of the step
        if (!bypassCooldown && lastTime != null && now - lastTime in 0 until ANOMALY_COOLDOWN_MS) {
            return false
        }
        lastAnomalyTimes[type] = now

        val severity = when (confidence) {
            AnomalyConfidence.CRITICAL -> ThreatLevel.CRITICAL
            AnomalyConfidence.HIGH -> ThreatLevel.HIGH
            AnomalyConfidence.MEDIUM -> ThreatLevel.MEDIUM
            AnomalyConfidence.LOW -> ThreatLevel.LOW
        }

        val anomaly = RfAnomaly(
            type = type,
            severity = severity,
            confidence = confidence,
            description = description,
            technicalDetails = technicalDetails,
            latitude = currentLatitude,
            longitude = currentLongitude,
            contributingFactors = contributingFactors,
            rowKey = rowKey
        )

        detectedAnomalies.add(anomaly)
        // Bounded, newest kept; an anomaly the service has not processed is never dropped
        // (only above the hard limit, for a consumer that is gone).
        if (detectedAnomalies.size > MAX_DETECTED_ANOMALIES) {
            val kept = trimAnomalyList(
                detectedAnomalies.toList(), MAX_DETECTED_ANOMALIES, ANOMALY_LIST_HARD_LIMIT
            ) { it.id in handledAnomalyIds }
            detectedAnomalies.clear()
            detectedAnomalies.addAll(kept)
            handledAnomalyIds.retainAll(kept.map { it.id }.toSet())
        }
        _anomalies.value = detectedAnomalies.toList()

        addTimelineEvent(
            type = RfEventType.ANOMALY_DETECTED,
            title = "${type.emoji} ${type.displayName}",
            description = description,
            isAnomaly = true,
            threatLevel = severity
        )

        Log.w(TAG, "RF ANOMALY [${confidence.displayName}]: ${type.displayName} - $description")
        return true
    }

    private fun addTimelineEvent(
        type: RfEventType,
        title: String,
        description: String,
        isAnomaly: Boolean = false,
        threatLevel: ThreatLevel = ThreatLevel.INFO
    ) {
        val event = RfEvent(
            type = type,
            title = title,
            description = description,
            isAnomaly = isAnomaly,
            threatLevel = threatLevel,
            latitude = currentLatitude,
            longitude = currentLongitude
        )

        // Reached from startMonitoring()/stopMonitoring() on other threads as well
        synchronized(stateLock) {
            eventHistory.add(0, event)
            while (eventHistory.size > maxEventHistory) {
                eventHistory.removeAt(eventHistory.size - 1)
            }
            _rfEvents.value = eventHistory.toList()
        }
    }

    private fun frequencyToChannel(frequency: Int): Int {
        return when {
            frequency == 2484 -> 14 // Channel 14 sits 12 MHz above channel 13, off the 5 MHz grid
            frequency in 2412..2472 -> (frequency - 2412) / 5 + 1
            frequency in 5170..5825 -> (frequency - 5170) / 5 + 34
            frequency in 5955..7115 -> (frequency - 5955) / 5 + 1
            else -> 0
        }
    }

    private fun rssiToDistance(rssi: Int): String {
        return when {
            rssi > -40 -> "< 5m"
            rssi > -50 -> "~5-15m"
            rssi > -60 -> "~15-30m"
            rssi > -70 -> "~30-50m"
            rssi > -80 -> "~50-100m"
            else -> "> 100m"
        }
    }

    /** The service has stored / acted on this anomaly, so the list may drop it when trimming. */
    fun markAnomalyHandled(id: String) {
        handledAnomalyIds.add(id)
    }

    fun clearAnomalies() {
        synchronized(stateLock) {
            detectedAnomalies.clear()
            handledAnomalyIds.clear()
            lastAnomalyTimes.clear()
            _anomalies.value = emptyList()
        }
    }

    fun clearHistory() {
        synchronized(stateLock) {
            clearScanComparison()
            lastScanSource = null
            lastAnalysedAt = 0L
            jammerEpisodeRow.clear()
            environmentRows.clear()
            cameraClusterRows.clear()
            currentLatitude = null
            currentLongitude = null
            locationFixTracker.clear()
            hiddenNetworkRows.clear()
            detectedDrones.clear()
            eventHistory.clear()
            pendingDroneSightings.clear()
            pendingDroneLastSeen.clear()
            hiddenBssidHistory.clear()
            hiddenNetworkFirstAppearance.clear()
            _rfEvents.value = emptyList()
            _detectedDrones.value = emptyList()
        }
    }

    fun destroy() {
        stopMonitoring()
    }

    /**
     * Export debug information for tuning detection algorithms.
     * Returns a JSON-formatted string with all internal state.
     */
    fun exportDebugInfo(): String = synchronized(stateLock) { exportDebugInfoLocked() }

    /** The latest analysed scan (RfReadings.kt); null before the first one. */
    internal fun latestScanFacts(): RfScanFacts? = synchronized(stateLock) {
        signalHistory.lastOrNull()?.let { snapshot ->
            RfScanFacts(snapshot, signalVarianceOf(scanRssiHistory.lastOrNull()?.values.orEmpty()))
        }
    }

    /** Convert RF anomaly to Detection for storage ([rfAnomalyToDetection]). */
    fun anomalyToDetection(anomaly: RfAnomaly): Detection = rfAnomalyToDetection(anomaly)

    /** Convert drone detection to Detection ([rfDroneToDetection]). */
    fun droneToDetection(drone: DroneInfo): Detection = rfDroneToDetection(drone)

    @Suppress("DEPRECATION")
    private fun defaultScanDataAvailable(): Boolean = try {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        val wifiScans = wifi == null || wifi.isWifiEnabled || wifi.isScanAlwaysAvailable
        val location = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
        val locationOn = location == null ||
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P || location.isLocationEnabled
        wifiScans && locationOn
    } catch (e: Exception) {
        // Unknown: treat the scan as real rather than drop evidence
        true
    }
}
