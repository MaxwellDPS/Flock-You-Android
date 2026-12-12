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
 * Detection methods (all WiFi-proxy based):
 * 1. Jammer Detection - Inferred from sustained WiFi signal loss (INDIRECT)
 * 2. Unusual 2.4GHz/5GHz Activity - Dense hidden network patterns
 * 3. Signal Fingerprinting - Matching known surveillance device WiFi OUIs
 * 4. Spectrum Anomalies - WiFi signal statistics changes (NOT true spectrum analysis)
 * 5. Drone Detection - Drone controller WiFi OUI/SSID matching
 * 6. Hidden Transmitter Detection - Hidden WiFi network clusters (NOT RF sweep)
 *
 * The enableHiddenNetworkRfAnomaly setting controls detection of high hidden WiFi
 * network density. This is conceptually a WiFi feature placed in the RF analyzer.
 * It is disabled by default due to high false positive rates in urban environments.
 */
class RfSignalAnalyzer(
    internal val context: Context,
    private val errorCallback: DetectorCallback? = null
) {
    // Setting to control hidden network RF anomaly detection (disabled by default).
    // Note: This is conceptually a WiFi feature (analyzes hidden WiFi SSIDs) placed in
    // the RF analyzer. Consider refactoring to WifiDetectionHandler in a future release.
    // The RF analyzer itself is gated by DetectionSettings.enableRfDetection (defaults false).
    // OEM_FEATURE_FLIPPER_ENABLED controls Flipper Zero sub-GHz access but does NOT gate
    // this WiFi-proxy RF analysis, which operates independently of SDR hardware.
    var enableHiddenNetworkRfAnomaly: Boolean = false

    /** Thresholds derived from the user's RF sliders; defaults equal the built-in constants. */
    @Volatile
    internal var effectiveThresholds: com.flockyou.detection.config.ThresholdMapping.RfEffective =
        com.flockyou.detection.config.ThresholdMapping.rf(com.flockyou.data.RfThresholds())

    /**
     * Sub-GHz frequencies (MHz) the user asked to monitor. This analyzer only infers RF
     * conditions from WiFi/BLE scans; the list is kept here for whichever sub-GHz source
     * (Flipper Zero) feeds it.
     */
    val monitoredSubGhzFrequenciesMhz: List<Int> get() = effectiveThresholds.subGhzFrequenciesMhz

    /**
     * Apply the user's RF sliders (jammer signal drop, hidden network count, sub-GHz
     * frequencies). Default sliders leave behaviour unchanged; see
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
        internal const val MIN_DRONE_SIGHTINGS = 2 // See drone multiple times before alerting
        internal const val SIGNAL_INTERFERENCE_THRESHOLD_DBM = 20 // Significant signal change
        internal const val HIDDEN_NETWORK_SUSPICIOUS_RATIO = 0.4f // 40% hidden is suspicious
        internal const val MIN_SURVEILLANCE_CAMERAS = 8 // Camera count for surveillance alert
        internal const val JAMMER_NETWORK_DROP_RATIO = 0.33f // Networks must drop to 1/3 (was 1/2)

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
            Regex("(?i)^skydio[-_]?[0-9].*"),     // Skydio with model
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

        // DJI OUI prefixes (DJI drones use specific MAC ranges)
        private val DRONE_OUIS = setOf(
            "60:60:1F", // DJI
            "34:D2:62", // DJI
            "48:1C:B9", // DJI
            // "60:C7:98" was listed as DJI; the IEEE registry (assets/oui.csv) assigns it
            // to Verifone, Inc. (payment terminals), so it was removed.
            "8C:58:23", // DJI (IEEE: SZ DJI Technology)
            "0C:9A:E6", // DJI
            "E4:7A:2C", // DJI
            "88:29:85", // DJI
            "58:B8:58", // DJI
            "04:A8:5A", // DJI
            "4C:43:F6", // DJI
            "A0:14:3D", // Parrot
            "90:03:B7", // Parrot
            "00:12:1C", // Parrot
            "00:26:7E", // Parrot
            "90:3A:E6", // Parrot
            "38:1D:14", // Skydio
        )

        // Surveillance area indicators (many cameras/IoT in one place)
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

        // Common frequencies and their uses (for reference/display)
        private val FREQUENCY_BANDS = mapOf(
            2400..2500 to "2.4 GHz WiFi/BT/IoT",
            5150..5350 to "5 GHz WiFi (UNII-1/2)",
            5470..5725 to "5 GHz WiFi (UNII-2C/3)",
            5725..5875 to "5.8 GHz ISM (Drones/FPV)",
            5955..7125 to "6 GHz WiFi 6E"
        )
    }

    // Monitoring state
    @Volatile internal var isMonitoring = false
    @Volatile private var currentLatitude: Double? = null
    @Volatile private var currentLongitude: Double? = null
    private val locationFixTracker = LocationFixTracker(stalenessThresholdMs = 120_000L)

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
    internal var lastScanNetworkCount = 0
    internal var lastScanTimestamp = 0L
    internal var baselineNetworkCount: Int? = null
    internal var baselineSignalStrength: Int? = null
    internal var lastAnomalyTimes = mutableMapOf<RfAnomalyType, Long>()

    // Consecutive anomaly counters to reduce false positives
    internal var consecutiveJammerReadings = 0
    // Total low readings in a row (not reset by alerting), to re-baseline a new normal
    private var sustainedLowReadings = 0
    // True from the scan that raised a jammer alert until the environment recovers
    private var jammerAlertActive = false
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
        val contributingFactors: List<String> = emptyList()
    ) {
        /**
         * Returns true if this anomaly should only be shown to advanced users.
         * Low-confidence anomalies like signal interference and spectrum anomalies
         * are hidden by default to reduce noise for regular users.
         */
        val isAdvancedOnly: Boolean
            get() = confidence == AnomalyConfidence.LOW ||
                type == RfAnomalyType.SIGNAL_INTERFERENCE ||
                type == RfAnomalyType.SPECTRUM_ANOMALY ||
                type == RfAnomalyType.UNUSUAL_ACTIVITY

        /**
         * User-friendly display name that's more descriptive than the raw type.
         */
        val displayName: String
            get() = when (type) {
                RfAnomalyType.POSSIBLE_JAMMER -> "RF Jammer Detected"
                RfAnomalyType.DRONE_DETECTED -> "Drone Nearby"
                RfAnomalyType.SURVEILLANCE_AREA -> "Surveillance Zone"
                RfAnomalyType.SIGNAL_INTERFERENCE -> "RF Interference"
                RfAnomalyType.SPECTRUM_ANOMALY -> "RF Environment Change"
                RfAnomalyType.UNUSUAL_ACTIVITY -> "Unusual RF Pattern"
                RfAnomalyType.HIDDEN_TRANSMITTER -> "Hidden Transmitter"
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
        POSSIBLE_JAMMER("Possible RF Jammer", 85, "📵"),
        SPECTRUM_ANOMALY("Spectrum Anomaly", 60, "📊"),
        DRONE_DETECTED("Drone Detected", 70, "🚁"),
        SURVEILLANCE_AREA("High Surveillance Area", 65, "📹"),
        UNUSUAL_ACTIVITY("Unusual RF Activity", 50, "📡"),
        SIGNAL_INTERFERENCE("Signal Interference", 55, "⚡"),
        HIDDEN_TRANSMITTER("Possible Hidden Transmitter", 75, "📻")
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
     * Analyze WiFi scan results for RF anomalies
     */
    fun analyzeWifiScan(results: List<ScanResult>) {
        if (!isMonitoring) return

        try {
            synchronized(stateLock) { analyzeWifiScanInternal(results) }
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
     */
    private fun analyzeWifiScanInternal(results: List<ScanResult>) {
        val now = System.currentTimeMillis()

        // Filter out invalid results (RSSI of 0 is invalid, valid range is typically -100 to -20 dBm)
        val validResults = results.filter { result ->
            val rssi = result.level
            rssi != 0 && rssi in -120..-10
        }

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
        val scanRssi = HashMap<String, Int>(validResults.size)
        for (result in validResults) {
            val bssid = result.BSSID?.uppercase() ?: continue
            scanRssi[bssid] = result.level
        }
        lastJammerEvidence = strongBssidTracker.update(scanRssi)

        // Check for jammers
        checkForJammer(snapshot)

        // Check for drones
        checkForDrones(validResults)

        // Check for surveillance area
        checkForSurveillanceArea(validResults, snapshot)

        // Check for spectrum anomalies
        checkForSpectrumAnomalies(snapshot)

        // Update status
        updateStatus(snapshot)

        lastScanNetworkCount = validResults.size
        lastScanTimestamp = now
    }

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
            if (oui in DRONE_OUIS || DRONE_SSID_PATTERNS.any { it.matches(ssid) }) {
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

        // Check if current reading looks like jamming (significant drop to 1/3 or less)
        val networkDropThreshold = (baseline * JAMMER_NETWORK_DROP_RATIO).toInt()
        // The drop in network count must come with evidence that networks were knocked out
        // rather than left behind. Jamming removes the weak networks first, so the average
        // RSSI of the survivors rises: it cannot be the main test. The main test is the loss
        // of networks that were strong and stable up to the scan they vanished in (walking
        // or driving away, a network fades before it is lost). See StrongBssidTracker.
        // With no networks at all, the network drop alone carries it. The user's "signal
        // drop" slider still applies to the survivors' average as an additional route.
        val signalDropped = current == 0 ||
            StrongBssidTracker.indicatesJamming(lastJammerEvidence) ||
            snapshot.averageSignalStrength < baselineSignal - effectiveThresholds.jammerSignalDropDb
        val looksLikeJamming = baseline >= NORMAL_NETWORK_FLOOR &&
            current <= networkDropThreshold &&
            signalDropped

        if (looksLikeJamming) {
            consecutiveJammerReadings++
            sustainedLowReadings++
            Log.d(TAG, "Potential jammer reading $consecutiveJammerReadings/$MIN_CONSECUTIVE_ANOMALOUS_READINGS")

            // Low for a long time (rural road, underground car park): this is where the
            // user is now, not an ongoing attack. Adopt it so the alert does not repeat forever.
            if (sustainedLowReadings >= REBASELINE_AFTER_LOW_READINGS) {
                val recent = signalHistory.takeLast(MIN_BASELINE_SAMPLES)
                baselineNetworkCount = recent.map { it.wifiNetworkCount }.average().toInt()
                baselineSignalStrength = recent.map { it.averageSignalStrength }.average().toInt()
                Log.d(TAG, "Re-baselined after sustained low readings: $baselineNetworkCount networks, ${baselineSignalStrength}dBm avg")
                consecutiveJammerReadings = 0
                sustainedLowReadings = 0
                jammerAlertActive = false
                return
            }
        } else {
            // Reset counter if environment looks normal
            if (consecutiveJammerReadings > 0) {
                Log.d(TAG, "Jammer counter reset - environment normalized")
            }
            consecutiveJammerReadings = 0
            sustainedLowReadings = 0
            jammerAlertActive = false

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

        // Only alert after sustained anomalous readings
        if (consecutiveJammerReadings >= MIN_CONSECUTIVE_ANOMALOUS_READINGS) {
            val recentAvgSignal = signalHistory.takeLast(MIN_CONSECUTIVE_ANOMALOUS_READINGS)
                .map { it.averageSignalStrength }
                .average()
                .toInt()

            reportAnomaly(
                type = RfAnomalyType.POSSIBLE_JAMMER,
                description = "Sustained RF signal disruption detected - possible jammer",
                technicalDetails = "Network count dropped from $baseline to $current for " +
                    "$consecutiveJammerReadings consecutive scans. Signal: ${baselineSignal}dBm → ${recentAvgSignal}dBm.",
                confidence = if (consecutiveJammerReadings >= 5) AnomalyConfidence.HIGH else AnomalyConfidence.MEDIUM,
                contributingFactors = listOf(
                    "Network count: $baseline → $current (${((baseline - current) * 100 / baseline)}% drop)",
                    "Strong, stable networks lost abruptly: ${lastJammerEvidence.lostStrong} of ${lastJammerEvidence.strongTotal}",
                    "Signal strength: ${baselineSignal}dBm → ${recentAvgSignal}dBm",
                    "Sustained for $consecutiveJammerReadings readings"
                )
            )
            // Reset after alerting
            consecutiveJammerReadings = 0
            jammerAlertActive = true
        }
    }

    private fun checkForDrones(results: List<ScanResult>) {
        val now = System.currentTimeMillis()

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
            val ouiMatch = oui in DRONE_OUIS
            val ssidMatch = DRONE_SSID_PATTERNS.any { it.matches(ssid) }

            // High confidence: OUI matches known drone manufacturer
            // Medium confidence: SSID matches drone pattern (requires multiple sightings)
            val isDrone = ouiMatch || ssidMatch
            val isHighConfidence = ouiMatch

            if (isDrone) {
                val existing = detectedDrones[bssid]
                val manufacturer = when {
                    oui.startsWith("60:60:1F") || oui.startsWith("34:D2:62") ||
                    oui.startsWith("48:1C:B9") -> "DJI"
                    oui.startsWith("A0:14:3D") || oui.startsWith("90:03:B7") ||
                    oui.startsWith("00:12:1C") || oui.startsWith("00:26:7E") -> "Parrot"
                    ssid.lowercase().contains("skydio") -> "Skydio"
                    ssid.lowercase().contains("autel") || ssid.lowercase().contains("evo") -> "Autel"
                    ssid.lowercase().contains("yuneec") -> "Yuneec"
                    else -> "Unknown"
                }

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
                )
            )
        }

        // Hidden network detection - requires BOTH high density AND high hidden ratio
        // Only check if enableHiddenNetworkRfAnomaly is true (disabled by default due to high false positive rate)
        if (enableHiddenNetworkRfAnomaly && snapshot.wifiNetworkCount > DENSE_NETWORK_THRESHOLD) {
            val hiddenRatio = snapshot.hiddenNetworkCount.toFloat() / snapshot.wifiNetworkCount

            // Stricter threshold: 40% hidden AND at least 15 hidden networks
            if (hiddenRatio > HIDDEN_NETWORK_SUSPICIOUS_RATIO &&
                snapshot.hiddenNetworkCount >= effectiveThresholds.hiddenNetworkMinCount) {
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
                    contributingFactors = contributingFactors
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

        val recentAvg = recentSnapshots.map { it.averageSignalStrength }.average()
        val olderAvg = olderSnapshots.map { it.averageSignalStrength }.average()
        val signalDelta = kotlin.math.abs(recentAvg - olderAvg)

        // Check if the change is significant AND sustained
        val isSignificantChange = signalDelta > SIGNAL_INTERFERENCE_THRESHOLD_DBM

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
                technicalDetails = "Average signal strength changed by ${signalDelta.toInt()}dBm " +
                    "sustained over $consecutiveInterferenceReadings scans. May indicate interference.",
                confidence = AnomalyConfidence.LOW,
                contributingFactors = listOf(
                    "Signal change: ${olderAvg.toInt()}dBm → ${recentAvg.toInt()}dBm",
                    "Networks visible: ${snapshot.wifiNetworkCount}",
                    "Sustained for $consecutiveInterferenceReadings readings"
                )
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
        contributingFactors: List<String>
    ) {
        val now = System.currentTimeMillis()
        val lastTime = lastAnomalyTimes[type] ?: 0

        if (now - lastTime < ANOMALY_COOLDOWN_MS) {
            return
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
            contributingFactors = contributingFactors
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
            strongBssidTracker.clear()
            lastJammerEvidence = StrongBssidTracker.Evidence(0, 0)
            sustainedLowReadings = 0
            jammerAlertActive = false
            currentLatitude = null
            currentLongitude = null
            locationFixTracker.clear()
            signalHistory.clear()
            detectedDrones.clear()
            eventHistory.clear()
            pendingDroneSightings.clear()
            pendingDroneLastSeen.clear()
            hiddenBssidHistory.clear()
            lastHiddenBssidSet = emptySet()
            hiddenNetworkFirstAppearance.clear()
            _rfEvents.value = emptyList()
            _detectedDrones.value = emptyList()
            baselineNetworkCount = null
            baselineSignalStrength = null
            consecutiveJammerReadings = 0
            consecutiveInterferenceReadings = 0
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

    /**
     * Convert RF anomaly to Detection for storage
     */
    fun anomalyToDetection(anomaly: RfAnomaly): Detection {
        val detectionMethod = when (anomaly.type) {
            RfAnomalyType.POSSIBLE_JAMMER -> DetectionMethod.RF_JAMMER
            RfAnomalyType.DRONE_DETECTED -> DetectionMethod.RF_DRONE
            RfAnomalyType.SURVEILLANCE_AREA -> DetectionMethod.RF_SURVEILLANCE_AREA
            RfAnomalyType.SPECTRUM_ANOMALY -> DetectionMethod.RF_SPECTRUM_ANOMALY
            RfAnomalyType.UNUSUAL_ACTIVITY -> DetectionMethod.RF_UNUSUAL_ACTIVITY
            RfAnomalyType.SIGNAL_INTERFERENCE -> DetectionMethod.RF_INTERFERENCE
            RfAnomalyType.HIDDEN_TRANSMITTER -> DetectionMethod.RF_HIDDEN_TRANSMITTER
        }

        val deviceType = when (anomaly.type) {
            RfAnomalyType.POSSIBLE_JAMMER -> DeviceType.RF_JAMMER
            RfAnomalyType.DRONE_DETECTED -> DeviceType.DRONE
            RfAnomalyType.SURVEILLANCE_AREA -> DeviceType.SURVEILLANCE_INFRASTRUCTURE
            RfAnomalyType.SIGNAL_INTERFERENCE -> DeviceType.RF_INTERFERENCE
            RfAnomalyType.SPECTRUM_ANOMALY -> DeviceType.RF_ANOMALY
            RfAnomalyType.UNUSUAL_ACTIVITY -> DeviceType.RF_ANOMALY
            RfAnomalyType.HIDDEN_TRANSMITTER -> DeviceType.HIDDEN_TRANSMITTER
        }

        return Detection(
            deviceType = deviceType,
            protocol = DetectionProtocol.WIFI, // RF analysis uses WiFi as proxy
            detectionMethod = detectionMethod,
            deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}",
            macAddress = null,
            ssid = null,
            rssi = -50, // Approximate
            signalStrength = SignalStrength.MEDIUM,
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            threatLevel = anomaly.severity,
            threatScore = anomaly.type.baseScore,
            matchedPatterns = anomaly.contributingFactors.joinToString(", ")
        )
    }

    /**
     * Convert drone detection to Detection
     */
    fun droneToDetection(drone: DroneInfo): Detection {
        return Detection(
            deviceType = DeviceType.DRONE,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.RF_DRONE,
            deviceName = "🚁 ${drone.manufacturer} Drone",
            macAddress = drone.bssid,
            ssid = drone.ssid,
            rssi = drone.rssi,
            signalStrength = rssiToSignalStrength(drone.rssi),
            latitude = drone.latitude,
            longitude = drone.longitude,
            threatLevel = ThreatLevel.MEDIUM,
            threatScore = 70,
            manufacturer = drone.manufacturer,
            matchedPatterns = "Drone WiFi pattern, Est. distance: ${drone.estimatedDistance}"
        )
    }
}
