package com.flockyou.monitoring

import android.Manifest
import android.content.Context
import android.location.GnssStatus
import android.location.GnssMeasurementsEvent
import android.location.GnssMeasurement
import android.location.GnssClock
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.SignalStrength
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID
import kotlin.math.abs

/**
 * GnssSatelliteMonitor - Collects raw GNSS satellite data for spoofing/jamming detection
 *
 * Collects:
 * - Satellite positions (azimuth, elevation)
 * - Signal-to-noise ratios (C/N0)
 * - Constellation info (GPS, GLONASS, Galileo, BeiDou, QZSS, SBAS, IRNSS)
 * - Ephemeris/almanac availability
 * - Carrier frequency info
 * - Raw measurements (pseudorange, Doppler, carrier phase)
 *
 * Detects:
 * - GNSS spoofing (inconsistent C/N0, impossible satellite positions)
 * - GNSS jamming (sudden signal loss across all satellites; graded by AGC evidence and
 *   persistence so that entering a tunnel or car park is not reported as confirmed jamming,
 *   see com.flockyou.detection.gnss.GnssSignalLossClassifier)
 * - Constellation anomalies (unexpected satellite configurations)
 * - Multipath interference
 *
 * Not run as live detections: the Kremlin-circle (GPS-vs-GLONASS), gradual position drift
 * and constellation-targeting analysers further down ([detectKremlinPattern],
 * [detectGradualDrift], [detectConstellationTargeting]) are not called. As written they would
 * raise false alarms (see each function's KDoc), so the knowledge base below describes those
 * attacks as background for LLM analysis, not as checks this monitor performs.
 *
 * ===================================================================================
 * ANDROID GNSS API FEASIBILITY AND CHIPSET CONSIDERATIONS
 * ===================================================================================
 *
 * GnssStatus API (Android 7.0 / API 24+):
 * -----------------------------------------
 * - Available on ALL devices with GPS, provides: satellite count, C/N0, elevation,
 *   azimuth, constellation type, ephemeris/almanac flags, usedInFix.
 * - Carrier frequency (hasCarrierFrequencyHz): Android 8.0+ (API 26), but
 *   chipset-dependent. Qualcomm Snapdragon 845+ and Samsung Exynos 990+ support
 *   dual-frequency (L1+L5); older/budget chipsets report L1 only or null.
 * - Baseband C/N0 (hasBasebandCn0DbHz): Android 11+ (API 30), chipset-dependent.
 *   Provides pre-AGC signal strength useful for jamming detection. Not available
 *   on most MediaTek chipsets as of 2025.
 *
 * GnssMeasurementsEvent API (Android 7.0 / API 24+):
 * ---------------------------------------------------
 * - Provides raw pseudorange, carrier phase, Doppler, and clock data.
 * - CRITICAL: Availability is chipset-dependent, NOT just API-level dependent.
 *   - Qualcomm Snapdragon 835+: Full raw measurements supported.
 *   - Samsung Exynos 9810+: Supported, but carrier phase may have quality issues.
 *   - MediaTek Dimensity 700+: Partial support; older MediaTek chips (Helio series)
 *     often return STATUS_NOT_SUPPORTED.
 *   - Google Tensor (Pixel 6+): Full support via Samsung/Exynos modem.
 * - Clock bias/drift accuracy varies significantly between chipsets. Qualcomm
 *   provides the most reliable clock data for drift analysis.
 * - Hardware clock discontinuity count (hardwareClockDiscontinuityCount):
 *   Android 9.0+ (API 28). Essential for distinguishing real clock anomalies
 *   from normal receiver resets.
 *
 * AGC (Automatic Gain Control) for Jamming Detection:
 * ----------------------------------------------------
 * - AGC level is the primary hardware indicator for RF jamming detection: strong in-band
 *   interference makes the level fall, while blocked sky (tunnel, building) makes it rise.
 * - Reported, where the chipset supports it, by GnssMeasurement.getAutomaticGainControlLevelDb()
 *   (API 26) and GnssMeasurementsEvent.getGnssAutomaticGainControls() (API 33); both are used.
 * - Qualcomm: May expose via QMI/DIAG interface (requires system/root access).
 * - Without AGC, jamming detection relies on indirect indicators: satellite
 *   count drop, C/N0 degradation, and loss of fix. Those cannot tell jamming from a
 *   tunnel, so without AGC evidence a loss is reported as possibly environmental and only
 *   escalated if it persists.
 *
 * HDOP/PDOP (Dilution of Precision):
 * ------------------------------------
 * - Android does not expose DOP values directly via GnssStatus.
 * - Location.getAccuracy() provides horizontal accuracy in meters, which is
 *   derived from HDOP internally but does not expose the raw DOP value.
 * - Some vendor implementations populate DOP via Location extras bundle
 *   (non-standard, unreliable across devices).
 * - Our geometry analysis uses elevation/azimuth distribution as a proxy for
 *   DOP, which is available on all chipsets.
 *
 * GrapheneOS Location Privacy Impact:
 * ------------------------------------
 * - GrapheneOS can redirect location requests through its privacy proxy,
 *   which may affect raw GNSS measurement availability.
 * - "Sensors Off" quick tile disables all GNSS hardware access entirely.
 * - Location permissions in GrapheneOS may restrict GnssMeasurementsEvent
 *   callbacks even when ACCESS_FINE_LOCATION is granted, depending on the
 *   per-app sensor permission toggles.
 * - Mock location detection: GrapheneOS allows per-app mock location
 *   providers without developer options, which can affect position data
 *   without affecting raw GNSS measurements (detectable discrepancy).
 *
 * Chipset Detection Strategy:
 * ----------------------------
 * - We register for GnssMeasurementsEvent and handle STATUS_NOT_SUPPORTED
 *   gracefully, falling back to GnssStatus-only analysis.
 * - Clock drift analysis requires GnssMeasurementsEvent; if unavailable,
 *   the CLOCK_ANOMALY detection pattern is effectively disabled.
 * - Multipath indicator (GnssMeasurement.getMultipathIndicator()) is
 *   chipset-dependent; many budget chipsets always return UNKNOWN.
 * ===================================================================================
 *
 * ===================================================================================
 * REAL-WORLD GNSS SPOOFING/JAMMING KNOWLEDGE BASE
 * ===================================================================================
 *
 * KNOWN SPOOFING SCENARIOS:
 * -------------------------
 * 1. Russian GPS Spoofing (Kremlin Circle Pattern):
 *    - Documented around Moscow Kremlin since 2017
 *    - Ships in Black Sea report being located at Vnukovo Airport (37km away)
 *    - Creates "circular" spoofing pattern centered on protected location
 *    - GLONASS (Russian system) often unaffected - key detection indicator
 *    - Affects GPS L1 C/A code primarily; military P(Y) code harder to spoof
 *    - Detection: If GPS shows anomaly but GLONASS is consistent, suspect spoofing
 *
 * 2. Iranian GPS Spoofing (RQ-170 Drone Capture, 2011):
 *    - Gradually shifts position to lead aircraft to wrong location
 *    - "Meaconing" technique: record and replay real signals with modified timing
 *    - Position drift is gradual (meters per second) to avoid detection
 *    - Detection: Look for steady position drift in one direction over time
 *
 * 3. Chinese GPS Interference (Shanghai Port):
 *    - Documented interference in Shanghai Huangpu River area
 *    - Affects commercial shipping GPS receivers
 *    - May be inadvertent from nearby military installations
 *    - Detection: Regional pattern affecting multiple vessels simultaneously
 *
 * 4. Trucking/Fleet Spoofing (Privacy-motivated):
 *    - Drivers hiding location from employer tracking systems
 *    - Typically single-frequency, affects GPS L1 only
 *    - Low power, affects only the vehicle with the device
 *    - Detection: Single device affected while others nearby are normal
 *
 * 5. Pokemon GO / Gaming Spoofing:
 *    - Consumer-grade, very weak signal
 *    - Typically software-only (mock location providers)
 *    - Does not affect raw GNSS measurements, only location API
 *    - Detection: Raw GNSS measurements normal, but reported location impossible
 *
 * SPOOFING SIGNATURE DETECTION:
 * -----------------------------
 * - ALL satellites same signal strength = STRONG spoofing indicator
 *   (Real sky: signals vary 10-20 dB based on elevation, atmosphere)
 * - ALL satellites same elevation angle = spoofing
 *   (Real sky: satellites range from horizon to zenith)
 * - Carrier phase discontinuities = meaconing or replay attack
 *   (Replay attacks can't maintain phase coherence)
 * - Navigation message bit errors = possible attack
 *   (Legitimate broadcasts have FEC and parity protection)
 * - C/N0 significantly higher than expected = nearby transmitter
 *   (Space-based signals have max ~55 dB-Hz; stronger suggests terrestrial)
 * - Position drifts steadily in one direction = gradual spoofing attack
 *   (Iranian-style "lead away" attack)
 *
 * JAMMING VS SPOOFING DIFFERENTIATION:
 * ------------------------------------
 * - JAMMING: Total signal loss, no fix possible, AGC level drops sharply (gain reduced)
 *   - Noise floor rises across all frequencies
 *   - Receiver reports "no satellites" or very weak signals
 *   - Recovery is immediate when jamming stops
 *
 * - SPOOFING: Fix acquired but position is WRONG
 *   - Signals appear healthy (good C/N0, proper modulation)
 *   - Position is internally consistent but externally wrong
 *   - May see position "jump" when spoofing starts/stops
 *
 * - MEACONING: Delayed replay of real signals (hardest to detect)
 *   - Signals are genuine but time-shifted
 *   - Position error is proportional to delay
 *   - Detection: Compare with authenticated time sources (NTP, Galileo OSNMA)
 *
 * CONSTELLATION-SPECIFIC KNOWLEDGE:
 * ---------------------------------
 * - GPS (USA): Most commonly spoofed; L1 C/A code is publicly documented
 * - GLONASS (Russia): FDMA-based, harder to spoof all frequencies simultaneously
 * - Galileo (EU): Has OSNMA authentication (since 2023) - detect auth failures!
 * - BeiDou (China): Primarily Asia-Pacific coverage; suspicious if strong elsewhere
 * - QZSS (Japan): Asia-Oceania service area (Japan, East/South-East Asia, Australia)
 * - IRNSS/NavIC (India): India and about 1500 km around it; geostationary component
 *
 * ENVIRONMENTAL FALSE POSITIVE AWARENESS:
 * ---------------------------------------
 * - Urban canyons: Multipath is NORMAL, signals bounce off buildings
 * - Indoors: Weak/no signal is NORMAL, not jamming
 * - Near water: Strong reflections are common (specular multipath)
 * - Mountains: Poor satellite geometry can be legitimate
 * - Dense forest: Signal attenuation of 10-20 dB is expected
 * - Parking garages: Near-total signal loss is normal
 *
 * TECHNICAL BACKGROUND (FOR LLM ANALYSIS):
 * ----------------------------------------
 * - Ephemeris: Precise orbital parameters valid for ~4 hours
 *   - Allows receiver to predict satellite positions
 *   - Spoofing may provide stale ephemeris (detectable)
 *
 * - PRN Codes: Pseudo-random sequences unique to each satellite
 *   - GPS C/A code: 1023 chips, 1ms period
 *   - Spoofing must generate correct PRN for claimed satellite
 *
 * - Multi-constellation: Attacker must spoof ALL systems coherently
 *   - GPS + GLONASS + Galileo = very difficult to spoof together
 *   - Cross-constellation consistency check is powerful defense
 *
 * - RAIM (Receiver Autonomous Integrity Monitoring):
 *   - Requires 5+ satellites to detect single faulty signal
 *   - Requires 6+ satellites to exclude faulty signal
 *   - Modern receivers implement RAIM; check its status
 * ===================================================================================
 */
class GnssSatelliteMonitor(
    private val context: Context,
    private val errorCallback: com.flockyou.service.DetectorCallback? = null
) {

    companion object {
        internal const val TAG = "GnssSatelliteMonitor"

        // Spoofing detection thresholds
        const val MIN_SATELLITES_FOR_FIX = 4
        const val GOOD_FIX_SATELLITES = 10  // When fix is this good, suppress low-confidence anomalies
        const val EXCELLENT_FIX_SATELLITES = 20  // Excellent fix - very high confidence in legitimate operation
        const val STRONG_FIX_SATELLITES = 30  // Strong fix - suppress nearly all low-confidence anomalies

        // Signal uniformity - ONLY flag if EXTREMELY uniform (clear spoofing indicator)
        // Normal GNSS has variance due to different elevation angles, atmospheric conditions, etc.
        // Variance of 0.5-3.0 is NORMAL. Only variance < 0.1 suggests spoofing (all signals identical)
        const val SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD = 0.15  // dB-Hz - extremely low variance = spoofing
        const val CN0_UNIFORMITY_WARNING_THRESHOLD = 0.5  // dB-Hz - low variance, only flag with other indicators

        const val MAX_VALID_CN0_DBH = 55.0  // Above this is suspicious
        const val MIN_VALID_CN0_DBH = 10.0  // Below this is noise
        const val JAMMING_CN0_DROP_THRESHOLD = 15.0  // Sudden drop in dB-Hz
        const val SPOOFING_ELEVATION_THRESHOLD = 5.0  // Satellites claiming <5° elevation suspiciously strong

        // Multipath detection - VERY conservative to avoid false positives
        // Multipath is NORMAL in: urban environments, indoors, near water/metal/vehicles
        // Only flag multipath if it's actually degrading position quality
        const val MULTIPATH_SNR_VARIANCE_THRESHOLD = 8.0  // High variance = multipath
        const val MULTIPATH_MIN_RATIO = 0.85f  // >85% of measurements must show multipath AND poor fix
        const val MULTIPATH_SUPPRESS_ABOVE_SATELLITES = 15  // Don't report multipath with this many sats used

        // Jamming detection - require ACTUAL jamming indicators
        // True jamming causes: satellite count drop, signal degradation across ALL satellites, loss of fix
        // 70% jamming likelihood with 32 satellites used is IMPOSSIBLE
        const val JAMMING_MIN_SATELLITE_LOSS = 10  // Must lose at least this many satellites
        const val JAMMING_MIN_SIGNAL_DROP_DB = 10.0  // Signal must drop by at least this much
        const val JAMMING_MAX_SATELLITES_FOR_DETECTION = 8  // Can't claim jamming with more than this many sats

        // Timing thresholds
        const val MAX_CLOCK_DRIFT_NS = 1_000_000L  // 1ms max drift between measurements
        const val HISTORY_SIZE = 100
        const val DEFAULT_ANOMALY_COOLDOWN_MS = 300_000L  // 5 minutes between same anomaly type

        // ==================== REAL-WORLD SPOOFING DETECTION THRESHOLDS ====================

        // Position drift detection (Iranian-style gradual spoofing attack)
        const val POSITION_DRIFT_WINDOW_SIZE = 10  // Number of positions to track
        const val SUSPICIOUS_DRIFT_RATE_M_PER_S = 5.0  // Steady drift > 5 m/s in one direction
        const val DRIFT_DIRECTION_CONSISTENCY_THRESHOLD = 0.8f  // 80% same direction = suspicious

        // Elevation angle uniformity (spoofing indicator - real satellites have varied elevations)
        const val ELEVATION_VARIANCE_SUSPICIOUS_THRESHOLD = 100.0  // degrees^2 - low variance is suspicious
        const val ELEVATION_MEAN_SUSPICIOUS_HIGH = 60.0  // All satellites at high elevation is unusual

        // Cross-constellation consistency thresholds
        const val CROSS_CONSTELLATION_SIGNAL_RANGE_SUSPICIOUS = 2.0  // dB-Hz - all same is suspicious
        const val MIN_CONSTELLATIONS_FOR_CROSS_CHECK = 3

        // Kremlin-style spoofing detection (GPS affected, GLONASS normal)
        const val GPS_GLONASS_DEVIATION_THRESHOLD = 15.0  // dB-Hz difference triggers alert

        // Signal strength anomalies
        const val TERRESTRIAL_SIGNAL_THRESHOLD = 55.0  // dB-Hz - signals stronger suggest terrestrial source
        const val LOW_ELEVATION_HIGH_SIGNAL_CN0 = 40.0  // dB-Hz - low elev satellites shouldn't be this strong

        // Doppler shift consistency (for future raw measurement analysis)
        const val DOPPLER_VARIANCE_SUSPICIOUS_THRESHOLD = 50.0  // Hz^2 - all same Doppler is suspicious

        // Indoor/environment detection for false positive suppression
        const val INDOOR_SIGNAL_THRESHOLD = 25.0  // dB-Hz - below this likely indoors
        const val INDOOR_SUPPRESSION_DURATION_MS = 300_000L  // 5 minutes suppression after indoor detection (was 2 minutes)
        const val URBAN_MULTIPATH_CN0_VARIANCE_THRESHOLD = 8.0  // High variance = multipath environment
    }

    private val locationManager: LocationManager by lazy {
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    private var coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Configurable timing
    internal var anomalyCooldownMs: Long = DEFAULT_ANOMALY_COOLDOWN_MS
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    // Current satellite status
    internal val _gnssStatus = MutableStateFlow<GnssEnvironmentStatus?>(null)
    val gnssStatus: StateFlow<GnssEnvironmentStatus?> = _gnssStatus.asStateFlow()

    // Per-satellite info
    internal val _satellites = MutableStateFlow<List<SatelliteInfo>>(emptyList())
    val satellites: StateFlow<List<SatelliteInfo>> = _satellites.asStateFlow()

    // Anomalies
    internal val _anomalies = MutableStateFlow<List<GnssAnomaly>>(emptyList())
    val anomalies: StateFlow<List<GnssAnomaly>> = _anomalies.asStateFlow()
    internal val detectedAnomalies = mutableListOf<GnssAnomaly>()

    // Timeline events
    private val _events = MutableStateFlow<List<GnssEvent>>(emptyList())
    val events: StateFlow<List<GnssEvent>> = _events.asStateFlow()
    private val eventHistory = mutableListOf<GnssEvent>()

    // Raw measurements (when available)
    internal val _measurements = MutableStateFlow<GnssMeasurementData?>(null)
    val measurements: StateFlow<GnssMeasurementData?> = _measurements.asStateFlow()

    // Callbacks
    private var gnssStatusCallback: GnssStatus.Callback? = null
    private var gnssMeasurementsCallback: GnssMeasurementsEvent.Callback? = null

    // History for anomaly detection - use synchronized access for thread safety
    internal val cn0History = mutableListOf<Double>()
    internal val satelliteCountHistory = mutableListOf<Int>()
    @Volatile internal var lastClockBiasNs: Long? = null
    @Volatile internal var lastDiscontinuityCount: Int? = null  // Track hardware clock discontinuities

    // Enhanced tracking for enrichments - use synchronized access
    internal val clockDriftHistory = mutableListOf<Long>()     // Accumulated drift values
    internal var cumulativeClockDriftNs: Long = 0L
    internal val constellationHistory = mutableListOf<Set<ConstellationType>>()
    internal var cn0BaselineMean: Double = 0.0
    internal var cn0BaselineStdDev: Double = 0.0
    internal var cn0BaselineCalculated: Boolean = false
    internal val maxDriftHistorySize = 50
    // User-tunable thresholds (see applyThresholds). Defaults are the built-in constants.
    @Volatile internal var driftJumpThresholdNs = 100_000L  // 100 microseconds
    @Volatile internal var minSatellitesForFix: Int = MIN_SATELLITES_FOR_FIX
    @Volatile internal var jammingMinSignalDropDb: Double = JAMMING_MIN_SIGNAL_DROP_DB
    @Volatile internal var maxClockDriftNs: Long = MAX_CLOCK_DRIFT_NS

    // ==================== REAL-WORLD SPOOFING PATTERN TRACKING ====================

    // Position drift tracking for gradual spoofing detection (Iranian-style attack)
    internal val positionHistory = mutableListOf<PositionSample>()
    internal data class PositionSample(
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double,
        val accuracy: Float?
    )

    // Per-constellation signal tracking for Kremlin-style detection
    private val constellationSignalHistory = mutableMapOf<ConstellationType, MutableList<Double>>()

    // Environment context for false positive suppression
    internal var lastIndoorDetectionTime: Long = 0L
    internal var likelyIndoorEnvironment: Boolean = false
    internal var likelyUrbanEnvironment: Boolean = false
    internal var lastEnvironmentAssessmentTime: Long = 0L

    // Attack pattern tracking
    internal var suspectedAttackType: SuspectedAttackType? = null
    internal var attackPatternConfidence: Float = 0f

    // ==================== CONFIRMATION PERIOD SYSTEM ====================
    // Require multiple detections within a time window before alerting
    // This prevents single-detection false positives from transient conditions

    /**
     * Tracks confirmation state for an anomaly type
     */
    data class ConfirmationState(
        val firstDetectionTime: Long,
        val detectionCount: Int,
        val requiredCount: Int,
        val windowMs: Long
    )

    // Pending confirmations by anomaly type
    internal val pendingConfirmations = mutableMapOf<GnssAnomalyType, ConfirmationState>()

    // Detections (GnssStatus frames, ~1 Hz) needed before a CRITICAL-confidence anomaly alerts
    internal val CRITICAL_CONFIRMATION_COUNT = 3

    /**
     * Confirmation requirements by anomaly type.
     * Pair<requiredCount, windowMs> - e.g., 3 detections within 60 seconds
     */
    // Confirmation requirements - placed outside companion object to avoid duplicate companion
    internal val ANOMALY_CONFIRMATION_REQUIREMENTS = mapOf(
            GnssAnomalyType.SPOOFING_DETECTED to Pair(6, 120_000L),      // 6 in 2 min
            GnssAnomalyType.JAMMING_DETECTED to Pair(6, 120_000L),        // 6 in 2 min
            GnssAnomalyType.SIGNAL_UNIFORMITY to Pair(8, 300_000L),      // 8 in 5 min
            GnssAnomalyType.CLOCK_ANOMALY to Pair(10, 300_000L),         // 10 in 5 min
            GnssAnomalyType.MULTIPATH_SEVERE to Pair(10, 600_000L),      // 10 in 10 min
            GnssAnomalyType.IMPOSSIBLE_GEOMETRY to Pair(6, 120_000L),    // 6 in 2 min
            GnssAnomalyType.SUDDEN_SIGNAL_LOSS to Pair(4, 60_000L),     // 4 in 60s
            GnssAnomalyType.CONSTELLATION_DROPOUT to Pair(8, 300_000L),  // 8 in 5 min
            GnssAnomalyType.CN0_SPIKE to Pair(6, 120_000L),              // 6 in 2 min
            GnssAnomalyType.ELEVATION_ANOMALY to Pair(8, 300_000L)       // 8 in 5 min
        )

    /**
     * Real-world attack types based on documented incidents
     */
    enum class SuspectedAttackType(val displayName: String, val description: String) {
        KREMLIN_CIRCLE(
            "Kremlin-Circle Pattern",
            "GPS affected while GLONASS remains normal - typical of Russian military GPS spoofing"
        ),
        GRADUAL_DRIFT(
            "Gradual Position Drift",
            "Position slowly shifting in consistent direction - Iranian-style lead-away attack"
        ),
        SIGNAL_REPLAY(
            "Signal Replay/Meaconing",
            "Signals appear genuine but time-shifted - carrier phase discontinuities detected"
        ),
        UNIFORM_SPOOFING(
            "Uniform Signal Spoofing",
            "All satellites show identical signal strength - single transmitter spoofing"
        ),
        SELECTIVE_JAMMING(
            "Selective Constellation Jamming",
            "Specific constellation(s) degraded while others normal - targeted interference"
        ),
        CONSUMER_SPOOFER(
            "Consumer-Grade Spoofer",
            "Weak spoofing signal - possibly personal privacy device or gaming spoofer"
        )
    }

    // Anomaly rate limiting
    internal val lastAnomalyTimes = mutableMapOf<GnssAnomalyType, Long>()
    internal val lastAnomalySeverities = mutableMapOf<GnssAnomalyType, ThreatLevel>()

    // Receiver automatic gain control (see GnssSignalLossClassifier): baseline during healthy
    // reception, latest sample and its time.
    @Volatile internal var agcBaselineDb: Double? = null
    @Volatile internal var lastAgcDb: Double? = null
    @Volatile internal var lastAgcTimeMs: Long = 0L

    // Start of the current sudden-signal-loss episode, null when signals are not lost
    internal var signalLossOnsetMs: Long? = null

    // Every constellation this receiver has listed (tracked or not). A chipset capability,
    // not session state, so it survives restarts. See GnssConstellationMatcher.match.
    internal val reportedConstellations: MutableSet<ConstellationType> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()

    // Location tracking
    internal var currentLatitude: Double? = null
    internal var currentLongitude: Double? = null

    // Monitoring state
    private var isMonitoring = false

    // ==================== Data Classes ====================

    data class GnssEnvironmentStatus(
        val timestamp: Long = System.currentTimeMillis(),
        val totalSatellites: Int = 0,
        val satellitesUsedInFix: Int = 0,
        val constellationCounts: Map<ConstellationType, Int> = emptyMap(),
        val averageCn0DbHz: Double = 0.0,
        val hasFix: Boolean = false,
        val fixAccuracyMeters: Float? = null,
        val hdop: Float? = null,
        val vdop: Float? = null,
        val pdop: Float? = null,
        val spoofingRiskLevel: SpoofingRiskLevel = SpoofingRiskLevel.UNKNOWN,
        val jammingDetected: Boolean = false,
        val hasRawMeasurements: Boolean = false
    )

    data class SatelliteInfo(
        val svid: Int,
        val constellation: ConstellationType,
        val cn0DbHz: Float,
        val elevationDegrees: Float,
        val azimuthDegrees: Float,
        val hasEphemeris: Boolean,
        val hasAlmanac: Boolean,
        val usedInFix: Boolean,
        val carrierFrequencyHz: Float? = null,
        val basebandCn0DbHz: Float? = null
    )

    data class GnssMeasurementData(
        val timestamp: Long = System.currentTimeMillis(),
        val clockBiasNs: Double? = null,
        val clockDriftNsPerSec: Double? = null,
        val clockDiscontinuityCount: Int? = null,
        val measurementCount: Int = 0,
        val hasPseudorange: Boolean = false,
        val hasCarrierPhase: Boolean = false,
        val hasDoppler: Boolean = false,
        val multipathIndicators: List<Int> = emptyList()
    )

    enum class ConstellationType(val displayName: String, val code: String) {
        GPS("GPS", "G"),
        GLONASS("GLONASS", "R"),
        GALILEO("Galileo", "E"),
        BEIDOU("BeiDou", "C"),
        QZSS("QZSS", "J"),
        SBAS("SBAS", "S"),
        IRNSS("NavIC/IRNSS", "I"),
        UNKNOWN("Unknown", "?")
    }

    enum class SpoofingRiskLevel(val displayName: String) {
        UNKNOWN("Unknown"),
        NONE("None Detected"),
        LOW("Low Risk"),
        MEDIUM("Medium Risk"),
        HIGH("High Risk"),
        CRITICAL("Active Spoofing Likely")
    }

    data class GnssAnomaly(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: GnssAnomalyType,
        val severity: ThreatLevel,
        val confidence: AnomalyConfidence,
        val description: String,
        val technicalDetails: String,
        val affectedConstellations: List<ConstellationType> = emptyList(),
        val contributingFactors: List<String> = emptyList(),
        val latitude: Double? = null,
        val longitude: Double? = null,
        // Full heuristics analysis for LLM processing
        val analysis: GnssAnomalyAnalysis? = null
    )

    enum class GnssAnomalyType(val displayName: String, val baseScore: Int, val emoji: String) {
        SPOOFING_DETECTED("GNSS Spoofing", 90, "🎯"),
        JAMMING_DETECTED("GNSS Jamming", 85, "📵"),
        SIGNAL_UNIFORMITY("Suspicious Signal Uniformity", 70, "📊"),
        IMPOSSIBLE_GEOMETRY("Impossible Satellite Geometry", 80, "🛰️"),
        SUDDEN_SIGNAL_LOSS("Sudden Signal Loss", 65, "📉"),
        CLOCK_ANOMALY("Clock Discontinuity", 60, "⏰"),
        MULTIPATH_SEVERE("Severe Multipath", 40, "🔀"),
        CONSTELLATION_DROPOUT("Constellation Dropout", 50, "❌"),
        CN0_SPIKE("Abnormal Signal Strength", 55, "📈"),
        ELEVATION_ANOMALY("Elevation Angle Anomaly", 65, "📐")
    }

    enum class AnomalyConfidence(val displayName: String, val minFactors: Int) {
        LOW("Low", 1),
        MEDIUM("Medium", 2),
        HIGH("High", 3),
        CRITICAL("Critical", 4)
    }

    data class GnssEvent(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: GnssEventType,
        val title: String,
        val description: String,
        val isAnomaly: Boolean = false,
        val threatLevel: ThreatLevel = ThreatLevel.INFO,
        val latitude: Double? = null,
        val longitude: Double? = null
    )

    enum class GnssEventType {
        MONITORING_STARTED,
        MONITORING_STOPPED,
        FIX_ACQUIRED,
        FIX_LOST,
        SATELLITES_CHANGED,
        ANOMALY_DETECTED,
        CONSTELLATION_AVAILABLE,
        CONSTELLATION_LOST,
        MEASUREMENTS_AVAILABLE
    }

    /**
     * Clock drift trend classification
     */
    enum class DriftTrend(val displayName: String) {
        STABLE("Stable"),
        INCREASING("Increasing"),
        DECREASING("Decreasing"),
        ERRATIC("Erratic")
    }

    /**
     * Comprehensive GNSS anomaly analysis with enriched data.
     *
     * This is the primary data structure passed to the LLM for GNSS anomaly analysis.
     * All fields should be populated by [buildGnssAnalysis] to give the LLM maximum
     * context for accurate assessment.
     */
    data class GnssAnomalyAnalysis(
        // Constellation Fingerprinting
        val expectedConstellations: Set<ConstellationType>,
        val observedConstellations: Set<ConstellationType>,
        val missingConstellations: Set<ConstellationType>,
        val unexpectedConstellation: Boolean,
        val constellationMatchScore: Int,        // 0-100

        // C/N0 Baseline Analysis
        val historicalCn0Mean: Double,
        val historicalCn0StdDev: Double,
        val currentCn0Mean: Double,
        val cn0DeviationSigmas: Double,          // How many std devs from mean
        val cn0Anomalous: Boolean,
        val cn0TooUniform: Boolean,              // Spoofing indicator
        val cn0Variance: Double,

        // Clock Drift Accumulation
        val cumulativeDriftNs: Long,
        val driftTrend: DriftTrend,
        val driftAnomalous: Boolean,
        val maxDriftInWindowNs: Long,
        val driftJumpCount: Int,                 // Number of large jumps

        // Satellite Geometry Analysis
        val geometryScore: Float,                // 0-1.0, DOP-like
        val elevationDistribution: String,       // "Normal", "Clustered", "Suspicious"
        val azimuthCoverage: Float,              // 0-360 coverage percentage
        val lowElevHighSignalCount: Int,         // Spoofing indicator

        // Signal Anomaly Scoring
        val uniformityScore: Float,              // 0-1.0, lower = more uniform (suspicious)
        val signalSpikeCount: Int,
        val signalDropCount: Int,

        // Composite Spoofing Score
        val spoofingLikelihood: Float,           // 0-100%
        val jammingLikelihood: Float,            // 0-100%
        val spoofingIndicators: List<String>,
        val jammingIndicators: List<String>,

        // Cross-Constellation Validation
        val crossConstellationCount: Int = 0,
        val crossConstellationConsistent: Boolean = true,
        val allConstellationsIdenticalSignals: Boolean = false,
        val crossConstellationSpoofingAdjustment: Float = 0f,

        // False Positive Heuristics
        val falsePositiveLikelihood: Float = 0f, // 0-100%
        val fpIndicators: List<String> = emptyList(),
        val isLikelyNormalOperation: Boolean = false,
        val isLikelyUrbanMultipath: Boolean = false,
        val isLikelyIndoorSignalLoss: Boolean = false,

        // Satellite Count & Fix Quality (for LLM context)
        val totalSatellitesVisible: Int = 0,
        val satellitesUsedInFix: Int = 0,
        val hasFix: Boolean = false,

        // DOP Values (Dilution of Precision) - null when unavailable from chipset
        // HDOP/PDOP are not directly exposed via GnssStatus API; they require
        // the Location object's accuracy or vendor-specific extensions.
        val hdop: Float? = null,
        val pdop: Float? = null,

        // Environment Context (for false positive suppression and LLM prompts)
        val environmentType: String = "Unknown",       // "Indoor", "Urban Canyon", "Open Sky", etc.
        val environmentConfidence: Float = 0f,         // 0-1
        val environmentGuidance: String = ""           // User-facing guidance about environment
    )

    // ==================== Lifecycle ====================

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    fun startMonitoring() {
        if (isMonitoring) {
            Log.w(TAG, "Already monitoring")
            return
        }

        Log.i(TAG, "Starting GNSS Satellite Monitor")
        resetSessionState()
        isMonitoring = true

        try {
            registerGnssStatusCallback()
            registerGnssMeasurementsCallback()
        } catch (e: Exception) {
            Log.e(TAG, "Error starting GNSS monitoring", e)
        }

        // The register functions swallow their own failures and null the callback. Without the
        // status callback nothing is monitored (raw measurements are optional), so do not
        // claim to be running: report the error and allow a later retry.
        if (gnssStatusCallback == null) {
            try {
                unregisterCallbacks()
            } catch (e: Exception) {
                Log.e(TAG, "Error cleaning up GNSS callbacks", e)
            }
            isMonitoring = false
            errorCallback?.onError(
                com.flockyou.service.DetectorHealthStatus.DETECTOR_GNSS,
                "Failed to register GNSS status callback (location permission or provider unavailable)",
                recoverable = true
            )
            return
        }
        errorCallback?.onDetectorStarted(com.flockyou.service.DetectorHealthStatus.DETECTOR_GNSS)

        addTimelineEvent(
            type = GnssEventType.MONITORING_STARTED,
            title = "GNSS Monitoring Started",
            description = "Collecting satellite data for spoofing/jamming detection"
        )
    }

    fun stopMonitoring() {
        if (!isMonitoring) return

        Log.i(TAG, "Stopping GNSS Satellite Monitor")
        isMonitoring = false

        try {
            unregisterCallbacks()
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering GNSS callbacks", e)
        }

        // Cancel and recreate scope for potential restart
        coroutineScope.cancel()
        coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

        // This instance outlives scan stop/start and health-check restarts. Comparisons made
        // by the next session must not reach back into this one (e.g. an outdoor C/N0 history
        // followed by an indoor restart looked like sudden total signal loss).
        resetSessionState()

        addTimelineEvent(
            type = GnssEventType.MONITORING_STOPPED,
            title = "GNSS Monitoring Stopped",
            description = "Satellite data collection ended"
        )

        errorCallback?.onDetectorStopped(com.flockyou.service.DetectorHealthStatus.DETECTOR_GNSS)
    }

    /**
     * Clear everything one monitoring session derives from the signals it saw: histories,
     * baselines, environment/attack tracking, pending confirmations and cooldowns. The
     * user-visible anomaly list and timeline are kept.
     */
    private fun resetSessionState() {
        synchronized(cn0History) { cn0History.clear() }
        synchronized(satelliteCountHistory) { satelliteCountHistory.clear() }
        synchronized(clockDriftHistory) { clockDriftHistory.clear() }
        lastClockBiasNs = null
        lastDiscontinuityCount = null
        cumulativeClockDriftNs = 0L
        constellationHistory.clear()
        cn0BaselineMean = 0.0
        cn0BaselineStdDev = 0.0
        cn0BaselineCalculated = false
        positionHistory.clear()
        constellationSignalHistory.clear()
        lastIndoorDetectionTime = 0L
        likelyIndoorEnvironment = false
        likelyUrbanEnvironment = false
        lastEnvironmentAssessmentTime = 0L
        suspectedAttackType = null
        attackPatternConfidence = 0f
        pendingConfirmations.clear()
        lastAnomalyTimes.clear()
        lastAnomalySeverities.clear()
        agcBaselineDb = null
        lastAgcDb = null
        lastAgcTimeMs = 0L
        signalLossOnsetMs = null
    }

    fun updateLocation(latitude: Double, longitude: Double) {
        currentLatitude = latitude
        currentLongitude = longitude
    }

    /**
     * Update scan timing configuration.
     *
     * NOTE: This controls the per-type cooldown between confirmed anomaly reports.
     * Setting this too low will cause alert flooding. The default is 5 minutes
     * ([DEFAULT_ANOMALY_COOLDOWN_MS] = 300,000 ms) which is the recommended value.
     * The minimum is clamped to 60 seconds to prevent excessive alerting.
     *
     * This cooldown is applied AFTER the confirmation period (Stage 1).
     * The confirmation period requirements are fixed per anomaly type and are
     * not affected by this setting.
     *
     * @param intervalSeconds Cooldown time between same anomaly type reports (60-300 seconds)
     */
    fun updateScanTiming(intervalSeconds: Int) {
        // Enforce minimum 60-second cooldown to prevent alert flooding.
        // Maximum 300 seconds (5 minutes) which is the default.
        anomalyCooldownMs = (intervalSeconds.coerceIn(60, 300) * 1000L)
        Log.d(TAG, "Updated anomaly cooldown: ${anomalyCooldownMs}ms")
    }

    /**
     * Apply the user's GNSS threshold sliders (C/N0 deviation, clock drift, minimum
     * satellites). Default sliders leave behaviour unchanged; see
     * [com.flockyou.detection.config.ThresholdMapping]. The position-jump slider has no
     * matching check in this monitor and is not applied.
     */
    fun applyThresholds(thresholds: com.flockyou.data.GnssThresholds) {
        val effective = com.flockyou.detection.config.ThresholdMapping.gnss(thresholds)
        jammingMinSignalDropDb = effective.jammingMinSignalDropDb
        maxClockDriftNs = effective.maxClockDriftNs
        driftJumpThresholdNs = effective.driftJumpThresholdNs
        minSatellitesForFix = effective.minSatellitesForFix
    }

    // ==================== GNSS Status Callback ====================

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun registerGnssStatusCallback() {
        gnssStatusCallback = object : GnssStatus.Callback() {
            override fun onStarted() {
                Log.d(TAG, "GNSS engine started")
            }

            override fun onStopped() {
                Log.d(TAG, "GNSS engine stopped")
            }

            override fun onFirstFix(ttffMillis: Int) {
                Log.d(TAG, "First fix in ${ttffMillis}ms")
                addTimelineEvent(
                    type = GnssEventType.FIX_ACQUIRED,
                    title = "GNSS Fix Acquired",
                    description = "Time to first fix: ${ttffMillis}ms"
                )
            }

            override fun onSatelliteStatusChanged(status: GnssStatus) {
                processGnssStatus(status)
            }
        }

        try {
            locationManager.registerGnssStatusCallback(gnssStatusCallback!!, mainHandler)
            Log.i(TAG, "GNSS status callback registered")
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission denied for GNSS status callback", e)
            gnssStatusCallback = null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register GNSS status callback", e)
            gnssStatusCallback = null
        }
    }

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun registerGnssMeasurementsCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return

        gnssMeasurementsCallback = object : GnssMeasurementsEvent.Callback() {
            override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
                processGnssMeasurements(event)
            }

            override fun onStatusChanged(status: Int) {
                val statusStr = when (status) {
                    GnssMeasurementsEvent.Callback.STATUS_NOT_SUPPORTED -> "NOT_SUPPORTED"
                    GnssMeasurementsEvent.Callback.STATUS_READY -> "READY"
                    GnssMeasurementsEvent.Callback.STATUS_LOCATION_DISABLED -> "LOCATION_DISABLED"
                    else -> "UNKNOWN($status)"
                }
                Log.d(TAG, "GNSS measurements status: $statusStr")

                if (status == GnssMeasurementsEvent.Callback.STATUS_READY) {
                    addTimelineEvent(
                        type = GnssEventType.MEASUREMENTS_AVAILABLE,
                        title = "Raw Measurements Available",
                        description = "Device supports GNSS raw measurements"
                    )
                }
            }
        }

        try {
            val registered = locationManager.registerGnssMeasurementsCallback(
                gnssMeasurementsCallback!!,
                mainHandler
            )
            Log.i(TAG, "GNSS measurements callback registered: $registered")
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission denied for GNSS measurements callback", e)
            gnssMeasurementsCallback = null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register GNSS measurements callback", e)
            gnssMeasurementsCallback = null
        }
    }

    private fun unregisterCallbacks() {
        gnssStatusCallback?.let {
            locationManager.unregisterGnssStatusCallback(it)
            gnssStatusCallback = null
        }
        gnssMeasurementsCallback?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                locationManager.unregisterGnssMeasurementsCallback(it)
            }
            gnssMeasurementsCallback = null
        }
    }

    // ==================== Data Processing ====================

    private fun processGnssStatus(status: GnssStatus) {
        val satelliteList = mutableListOf<SatelliteInfo>()
        var usedInFix = 0

        for (i in 0 until status.satelliteCount) {
            val constellation = mapConstellationType(status.getConstellationType(i))
            val cn0 = status.getCn0DbHz(i)

            val satInfo = SatelliteInfo(
                svid = status.getSvid(i),
                constellation = constellation,
                cn0DbHz = cn0,
                elevationDegrees = status.getElevationDegrees(i),
                azimuthDegrees = status.getAzimuthDegrees(i),
                hasEphemeris = status.hasEphemerisData(i),
                hasAlmanac = status.hasAlmanacData(i),
                usedInFix = status.usedInFix(i),
                carrierFrequencyHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    status.hasCarrierFrequencyHz(i)) status.getCarrierFrequencyHz(i) else null,
                basebandCn0DbHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    status.hasBasebandCn0DbHz(i)) status.getBasebandCn0DbHz(i) else null
            )

            satelliteList.add(satInfo)
            if (status.usedInFix(i)) usedInFix++
        }

        // Scan capture tap: a throttled summary of the frame, only while the user is recording
        com.flockyou.capture.CaptureTaps.recorder?.record { t ->
            com.flockyou.capture.CaptureSummaries.gnss(
                t, satelliteList.map { it.constellation.name to it.cn0DbHz }, usedInFix
            )
        }
        processSatelliteFrame(satelliteList, usedInFix)
    }

    /**
     * Analyse one GnssStatus frame (already converted from the platform object).
     */
    @androidx.annotation.VisibleForTesting
    internal fun processSatelliteFrame(satelliteList: List<SatelliteInfo>, usedInFix: Int) {
        satelliteList.forEach { if (it.constellation != ConstellationType.UNKNOWN) reportedConstellations.add(it.constellation) }

        // Statistics use only satellites the receiver is actually tracking (C/N0 > 0).
        // Many chipsets keep listing almanac-predicted satellites with C/N0 = 0; counting
        // them dragged the average C/N0 down (suppressing spoofing reports as "indoor") and
        // kept the satellite count above the jamming ceiling even with every signal lost.
        // The full list is still published in _satellites for display.
        val trackedSatellites = satelliteList.filter { it.cn0DbHz > 0f }
        val trackedConstellationCounts = trackedSatellites.groupingBy { it.constellation }.eachCount()
        val avgCn0 = if (trackedSatellites.isNotEmpty()) {
            trackedSatellites.sumOf { it.cn0DbHz.toDouble() } / trackedSatellites.size
        } else 0.0

        // Update history for anomaly detection - synchronized to prevent concurrent modification
        synchronized(cn0History) {
            cn0History.add(avgCn0)
            while (cn0History.size > HISTORY_SIZE) cn0History.removeAt(0)
        }
        synchronized(satelliteCountHistory) {
            satelliteCountHistory.add(trackedSatellites.size)
            while (satelliteCountHistory.size > HISTORY_SIZE) satelliteCountHistory.removeAt(0)
        }

        // Analyze for anomalies
        val spoofingRisk = analyzeSpoofingRisk(trackedSatellites, avgCn0)
        val jammingDetected = analyzeJamming(trackedSatellites, avgCn0)

        val envStatus = GnssEnvironmentStatus(
            totalSatellites = trackedSatellites.size,
            satellitesUsedInFix = usedInFix,
            constellationCounts = trackedConstellationCounts,
            averageCn0DbHz = avgCn0,
            hasFix = usedInFix >= minSatellitesForFix,
            spoofingRiskLevel = spoofingRisk,
            jammingDetected = jammingDetected,
            hasRawMeasurements = gnssMeasurementsCallback != null
        )

        _satellites.value = satelliteList
        _gnssStatus.value = envStatus

        // Run anomaly detection
        runAnomalyDetection(trackedSatellites, envStatus)

        // Report successful scan
        errorCallback?.onScanSuccess(com.flockyou.service.DetectorHealthStatus.DETECTOR_GNSS)
    }

    /**
     * Record an AGC level. The baseline follows the level slowly, and only while reception is
     * healthy (a fix is held), so a jammer cannot drag it down with it.
     */
    @androidx.annotation.VisibleForTesting
    internal fun recordAgcSample(levelDb: Double, nowMs: Long, receptionHealthy: Boolean) {
        if (!levelDb.isFinite()) return
        if (receptionHealthy) {
            agcBaselineDb = agcBaselineDb?.let { it * 0.95 + levelDb * 0.05 } ?: levelDb
        }
        lastAgcDb = levelDb
        lastAgcTimeMs = nowMs
    }

    // ==================== Anomaly Detection ====================

    // ==================== Utility ====================

    /**
     * Safe variance calculation that returns null instead of 0.0 for invalid inputs.
     * Use this when the result will be used as a divisor.
     */
    private fun calculateVarianceOrNull(values: List<Double>): Double? {
        if (values.size < 2) return null
        val mean = values.average()
        val variance = values.map { (it - mean) * (it - mean) }.average()
        return if (variance > 0.0) variance else null
    }

    internal fun addTimelineEvent(
        type: GnssEventType,
        title: String,
        description: String,
        isAnomaly: Boolean = false,
        threatLevel: ThreatLevel = ThreatLevel.INFO
    ) {
        val event = GnssEvent(
            type = type,
            title = title,
            description = description,
            isAnomaly = isAnomaly,
            threatLevel = threatLevel,
            latitude = currentLatitude,
            longitude = currentLongitude
        )

        eventHistory.add(0, event)
        if (eventHistory.size > HISTORY_SIZE) {
            eventHistory.removeAt(eventHistory.size - 1)
        }
        _events.value = eventHistory.toList()
    }

    // ==================== ENRICHMENT ANALYSIS FUNCTIONS ====================

    // Expected constellations per location: see detection/gnss/GnssConstellationMatcher.

    /**
     * Cross-constellation validation for spoofing detection.
     *
     * Real GNSS signals from different constellations should be CONSISTENT:
     * - GPS, GLONASS, Galileo, BeiDou should all produce the same approximate position
     * - Signal characteristics should vary naturally between constellations
     * - Clock offsets between constellations should be stable
     *
     * Spoofing typically affects all constellations identically, which is suspicious.
     */
    data class CrossConstellationAnalysis(
        val constellationCount: Int,
        val constellationsPresent: Set<ConstellationType>,
        val signalStrengthsByConstellation: Map<ConstellationType, Double>,
        val signalVarianceByConstellation: Map<ConstellationType, Double>,
        val allConstellationsIdenticalSignals: Boolean,  // Strong spoofing indicator
        val singleConstellationAnomaly: ConstellationType?,  // One constellation behaving differently
        val constellationsConsistent: Boolean,  // Are constellations giving consistent results?
        val spoofingIndicators: List<String>,
        val spoofingLikelihoodAdjustment: Float  // Positive = more likely spoofing, negative = less likely
    )

    // ==================== REAL-WORLD ATTACK PATTERN DETECTION ====================

    /**
     * Detect Kremlin-Circle Pattern spoofing.
     *
     * REAL-WORLD CONTEXT:
     * Russian GPS spoofing around the Kremlin and other protected sites has been
     * documented since 2017. Ships in the Black Sea have reported being "teleported"
     * to Vnukovo Airport, 37km from the Kremlin.
     *
     * KEY DETECTION INDICATOR:
     * - GPS satellites show anomalies (signal uniformity, position errors)
     * - GLONASS satellites remain NORMAL (Russian system, not targeted)
     *
     * This pattern is highly specific to state-level GPS spoofing where the
     * operator doesn't need to (or can't easily) spoof their own GLONASS system.
     */
    data class KremlinPatternAnalysis(
        val detected: Boolean,
        val gpsAnomalyScore: Float,
        val glonassHealthScore: Float,
        val gpsGlonassDeviation: Double,  // dB-Hz difference
        val description: String,
        val confidence: Float
    )

    /**
     * Detect gradual position drift (Iranian-style "lead-away" attack).
     *
     * REAL-WORLD CONTEXT:
     * The 2011 capture of the RQ-170 drone allegedly used gradual GPS spoofing
     * to lead the aircraft to a wrong landing site. The key characteristic is
     * a steady drift in position that accumulates over time.
     *
     * DETECTION METHOD:
     * Track position history and look for consistent drift in one direction
     * that exceeds normal GPS error/drift patterns.
     */
    data class GradualDriftAnalysis(
        val detected: Boolean,
        val driftRateMetersPerSec: Double,
        val driftDirectionDegrees: Double,  // 0-360, 0=North
        val driftConsistency: Float,  // 0-1, higher = more consistent direction
        val totalDriftMeters: Double,
        val description: String,
        val confidence: Float
    )

    /**
     * Update position history for drift detection.
     * Call this whenever a new position is obtained.
     */
    // No caller at present (see detectGradualDrift).
    fun updatePositionForDriftDetection(latitude: Double, longitude: Double, accuracy: Float?) {
        val now = System.currentTimeMillis()
        positionHistory.add(PositionSample(now, latitude, longitude, accuracy))

        // Keep history manageable
        while (positionHistory.size > POSITION_DRIFT_WINDOW_SIZE * 2) {
            positionHistory.removeAt(0)
        }

        // Also update standard location tracking
        currentLatitude = latitude
        currentLongitude = longitude
    }

    /**
     * Assess environment context for false positive suppression.
     *
     * REAL-WORLD CONTEXT:
     * Many GNSS anomalies are caused by environment, not attacks:
     * - Urban canyons cause severe multipath (signals bounce off buildings)
     * - Indoor locations have weak/no signal (not jamming!)
     * - Parking garages block signals almost completely
     * - Tunnels and underpasses cause temporary signal loss
     */
    data class EnvironmentAssessment(
        val likelyIndoor: Boolean,
        val likelyUrbanCanyon: Boolean,
        val likelyNaturalObstruction: Boolean,
        val signalCharacteristic: String,
        val falsePositiveSuppression: Float,  // 0-1, how much to reduce threat score
        val userGuidance: String
    )

    /**
     * Detect constellation-specific targeting (selective jamming/spoofing).
     *
     * REAL-WORLD CONTEXT:
     * Some interference targets specific constellations:
     * - GPS-only jammers (most common, cheap consumer devices)
     * - Regional systems (BeiDou, QZSS, IRNSS) may be targeted in conflicts
     * - Galileo has OSNMA authentication - failures may indicate spoofing attempt
     */
    data class ConstellationTargetingAnalysis(
        val targetedConstellation: ConstellationType?,
        val targetingType: String,  // "JAMMING", "SPOOFING", "NONE"
        val healthyConstellations: Set<ConstellationType>,
        val degradedConstellations: Set<ConstellationType>,
        val description: String
    )

    // ==================== GEOGRAPHIC/MATH UTILITIES ====================

    /**
     * Calculate angle difference (handles wraparound)
     */
    internal fun angleDifference(a1: Double, a2: Double): Double {
        val diff = abs(a1 - a2)
        return if (diff > 180) 360 - diff else diff
    }

    // ==================== Detection Conversion ====================

    fun anomalyToDetection(anomaly: GnssAnomaly): Detection {
        val detectionMethod = when (anomaly.type) {
            GnssAnomalyType.SPOOFING_DETECTED -> DetectionMethod.GNSS_SPOOFING
            GnssAnomalyType.JAMMING_DETECTED -> DetectionMethod.GNSS_JAMMING
            GnssAnomalyType.SIGNAL_UNIFORMITY -> DetectionMethod.GNSS_SIGNAL_ANOMALY
            GnssAnomalyType.IMPOSSIBLE_GEOMETRY -> DetectionMethod.GNSS_GEOMETRY_ANOMALY
            GnssAnomalyType.SUDDEN_SIGNAL_LOSS -> DetectionMethod.GNSS_SIGNAL_LOSS
            GnssAnomalyType.CLOCK_ANOMALY -> DetectionMethod.GNSS_CLOCK_ANOMALY
            GnssAnomalyType.MULTIPATH_SEVERE -> DetectionMethod.GNSS_MULTIPATH
            GnssAnomalyType.CONSTELLATION_DROPOUT -> DetectionMethod.GNSS_CONSTELLATION_ANOMALY
            GnssAnomalyType.CN0_SPIKE -> DetectionMethod.GNSS_SIGNAL_ANOMALY
            GnssAnomalyType.ELEVATION_ANOMALY -> DetectionMethod.GNSS_GEOMETRY_ANOMALY
        }

        val threatScore = when (anomaly.confidence) {
            AnomalyConfidence.CRITICAL -> 95
            AnomalyConfidence.HIGH -> 75
            AnomalyConfidence.MEDIUM -> 50
            AnomalyConfidence.LOW -> 25
        }

        return Detection(
            deviceType = DeviceType.GNSS_SPOOFER,
            protocol = DetectionProtocol.GNSS,
            detectionMethod = detectionMethod,
            deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}",
            macAddress = null,
            ssid = null,
            rssi = _gnssStatus.value?.averageCn0DbHz?.toInt() ?: 0,
            signalStrength = SignalStrength.UNKNOWN,
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            threatLevel = anomaly.severity,
            threatScore = threatScore,
            manufacturer = anomaly.affectedConstellations.joinToString(", ") { it.displayName },
            matchedPatterns = anomaly.contributingFactors.joinToString(", ")
        )
    }
}
