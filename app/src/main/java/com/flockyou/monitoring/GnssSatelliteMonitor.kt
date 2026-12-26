package com.flockyou.monitoring

import android.Manifest
import android.content.Context
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresPermission
import com.flockyou.data.GnssPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.gnss.GnssAgcTracker
import com.flockyou.detection.gnss.GnssBaroAltitudeCheck
import com.flockyou.detection.gnss.GnssClockAnalyzer
import com.flockyou.detection.gnss.GnssCn0Flatness
import com.flockyou.detection.gnss.GnssDop
import com.flockyou.detection.gnss.GnssDualBandCheck
import com.flockyou.detection.gnss.GnssPositionCrossCheck
import com.flockyou.detection.gnss.GnssPositionJumpDetector
import com.flockyou.detection.gnss.GnssRawConsistency
import com.flockyou.detection.gnss.GnssReportGate
import com.flockyou.detection.gnss.GnssSignalLossClassifier
import com.flockyou.detection.gnss.GnssSignalTimeline
import com.flockyou.detection.gnss.InertialStillnessTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * GnssSatelliteMonitor - GNSS spoofing / jamming detection from the phone's own receiver.
 *
 * Inputs (all on-device, nothing is sent anywhere):
 *  - GnssStatus frames: per-satellite C/N0, elevation, azimuth, constellation, carrier
 *    frequency, ephemeris/almanac flags, used-in-fix flag;
 *  - GnssMeasurementsEvent (where the chipset supports it): receiver clock, AGC level,
 *    multipath indicator, pseudorange rate and transmit time per signal;
 *  - the receiver's own position fixes (GPS provider), time-stamped;
 *  - the accelerometer, only to know whether the device is lying still;
 *  - the platform's network-derived position (cell / Wi-Fi), only as passive updates that
 *    other clients cause; the monitor never requests one (see [GnssNetworkFixSource]);
 *  - the pressure sensor, where the device has one (see [GnssPressureSensor]).
 *
 * While monitoring is enabled the monitor holds its own GPS-provider location request at the
 * GNSS scan interval, because GnssStatus and measurement callbacks are only delivered while
 * some client keeps the GNSS engine running. The app's shared location request (30 s / 25 m,
 * usually served by the fused provider) left the engine off most of the time, so frames
 * arrived in bursts with gaps between them. Continuous GNSS costs battery (tens of mA on
 * current phones); GNSS detection is off by default for that reason and because of its
 * false-positive risk, and the request is removed as soon as monitoring stops.
 *
 * What is detected, and by which code:
 *  - spoofing: signal strength that does not vary across the sky ([GnssCn0Flatness]),
 *    strong signals at the horizon, signals above the physical ceiling, position and clock
 *    discontinuities, receiver gain falling under a healthy fix - combined by
 *    [com.flockyou.detection.gnss.GnssSpoofingScorer];
 *  - jamming: sudden total loss or collapse of signal strength ([GnssSignalTimeline]),
 *    graded by receiver gain and by whether the device was moving
 *    ([GnssSignalLossClassifier]);
 *  - position jumps ([GnssPositionJumpDetector]);
 *  - receiver clock steps ([GnssClockAnalyzer]);
 *  - one constellation disappearing while another carries on
 *    ([com.flockyou.detection.gnss.GnssConstellationDropout]);
 *  - severe multipath (the receiver's own multipath indicator);
 *  - the GNSS position against the network-derived position
 *    ([GnssPositionCrossCheck]), code against carrier and Doppler changes common to every
 *    satellite ([GnssRawConsistency]), the two frequency bands against each other
 *    ([GnssDualBandCheck]) and the GNSS altitude against the barometer
 *    ([GnssBaroAltitudeCheck]); see GnssSatelliteMonitorCrossChecks.kt.
 *
 * What is NOT done, so no text may claim it: no network time (NTP) comparison - that would
 * send traffic off-device - and no Galileo OSNMA verification. A spoofer that is
 * time-synchronised, radiates each satellite at a realistic strength on every band and moves
 * the position smoothly and by less than the network position can resolve is not detected.
 *
 * Android API availability: GnssStatus on every device with GNSS (API 24); carrier frequency
 * API 26 and chipset-dependent; raw measurements are chipset-dependent and may report
 * STATUS_NOT_SUPPORTED, in which case the clock, AGC and multipath checks do not run; AGC
 * per measurement API 26, per band API 33, absent on many devices.
 *
 * Threading: platform callbacks arrive on the monitor's own HandlerThread, not on the main
 * thread. All mutable analysis state is guarded by [lock]; the published StateFlows are safe
 * to read from anywhere.
 */
class GnssSatelliteMonitor(
    private val context: Context,
    private val errorCallback: com.flockyou.service.DetectorCallback? = null
) {

    companion object {
        internal const val TAG = "GnssSatelliteMonitor"

        const val MIN_SATELLITES_FOR_FIX = 4
        const val GOOD_FIX_SATELLITES = 10
        const val STRONG_FIX_SATELLITES = 30

        /**
         * C/N0 variance (dB squared) below which the signals count as flat; the square of
         * [GnssCn0Flatness.FLAT_STDDEV_DB]. Kept under its old name for the UI, which shows
         * the variance of the tracked signals against it. The detector itself uses
         * [GnssCn0Flatness], which also requires the satellites to span the sky.
         */
        const val SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD =
            GnssCn0Flatness.FLAT_STDDEV_DB * GnssCn0Flatness.FLAT_STDDEV_DB

        /** A satellite cannot deliver more than about 55 dB-Hz to a phone antenna. */
        const val MAX_VALID_CN0_DBH = 55.0

        /** Satellites this close to the horizon are always weak. */
        const val SPOOFING_ELEVATION_THRESHOLD = 5.0
        const val LOW_ELEVATION_HIGH_SIGNAL_CN0 = 40.0

        /** A tracked satellite reported this far below the horizon cannot be received. */
        const val BELOW_HORIZON_ELEVATION = -5.0
        const val BELOW_HORIZON_MIN_CN0 = 30.0

        const val MULTIPATH_MIN_RATIO = 0.85f
        const val MULTIPATH_SUPPRESS_ABOVE_SATELLITES = 15

        const val JAMMING_MIN_SIGNAL_DROP_DB = 10.0
        const val MAX_CLOCK_DRIFT_NS = 1_000_000L
        const val HISTORY_SIZE = 100
        const val DEFAULT_ANOMALY_COOLDOWN_MS = GnssReportGate.DEFAULT_COOLDOWN_MS

        /** Below this mean C/N0 uniform signals are indoor attenuation. */
        const val INDOOR_SIGNAL_THRESHOLD = GnssCn0Flatness.MIN_MEAN_CN0_DBHZ
        const val INDOOR_SUPPRESSION_DURATION_MS = 300_000L

        /** How long a position jump or clock step keeps counting as spoofing evidence. */
        const val CORROBORATION_WINDOW_MS = 60_000L

        /** A fix or mock-provider flag older than this is not "current". */
        const val FIX_FRESH_MS = 10_000L

        const val DEFAULT_SCAN_INTERVAL_SECONDS = 3

        /** How often an ongoing interference episode is re-published. */
        const val EPISODE_KEEPALIVE_MS = 60_000L
    }

    private val locationManager: LocationManager by lazy {
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    /** Guards every field below that is not a StateFlow or @Volatile. */
    internal val lock = Any()

    /** Monotonic clock in milliseconds; replaced in unit tests. */
    @Volatile
    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

    // ==================== Published state ====================

    internal val _gnssStatus = MutableStateFlow<GnssEnvironmentStatus?>(null)
    val gnssStatus: StateFlow<GnssEnvironmentStatus?> = _gnssStatus.asStateFlow()

    internal val _satellites = MutableStateFlow<List<SatelliteInfo>>(emptyList())
    val satellites: StateFlow<List<SatelliteInfo>> = _satellites.asStateFlow()

    internal val _anomalies = MutableStateFlow<List<GnssAnomaly>>(emptyList())
    val anomalies: StateFlow<List<GnssAnomaly>> = _anomalies.asStateFlow()
    internal val detectedAnomalies = mutableListOf<GnssAnomaly>()

    private val _events = MutableStateFlow<List<GnssEvent>>(emptyList())
    val events: StateFlow<List<GnssEvent>> = _events.asStateFlow()
    private val eventHistory = mutableListOf<GnssEvent>()

    internal val _measurements = MutableStateFlow<GnssMeasurementData?>(null)
    val measurements: StateFlow<GnssMeasurementData?> = _measurements.asStateFlow()

    /**
     * The reported loss or jamming episode while it lasts, null otherwise. Re-published every
     * [EPISODE_KEEPALIVE_MS] with a new [InterferenceEpisodeInfo.lastSeenAt], so the scanning
     * service can keep the stored detection's last-seen time current and the cross-domain
     * analysis sees GNSS interference as present for as long as it is
     * (ai/correlation/BroadbandJammingRule.kt).
     */
    internal val _interferenceEpisode = MutableStateFlow<InterferenceEpisodeInfo?>(null)
    val interferenceEpisode: StateFlow<InterferenceEpisodeInfo?> = _interferenceEpisode.asStateFlow()

    // ==================== Platform registrations ====================

    private var gnssStatusCallback: GnssStatus.Callback? = null
    private var gnssMeasurementsCallback: GnssMeasurementsEvent.Callback? = null
    private var gnssFixListener: LocationListener? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var motionSensor: GnssMotionSensor? = null

    /**
     * Serialises start, stop, the fix-interval change and the aux-source sync. They are called
     * from settings collectors and the health restart on Dispatchers.IO, i.e. from several
     * threads; without it a stop racing a start or an interval change could leak a GPS
     * listener or HandlerThread and leave GPS powered after GNSS was switched off. Never taken
     * while holding [lock] (the reverse order is used by resetSessionState).
     */
    private val lifecycleLock = Any()

    /** Guards the two optional sources below (started and stopped with their pattern toggles). */
    private val auxLock = Any()
    private var networkFixSource: GnssNetworkFixSource? = null
    private var pressureSensor: GnssPressureSensor? = null

    @Volatile private var isMonitoring = false
    @Volatile private var scanIntervalSeconds: Int = DEFAULT_SCAN_INTERVAL_SECONDS

    /**
     * True once the chipset has delivered a raw measurements event; false after
     * STATUS_NOT_SUPPORTED or before any event. (It used to be "the callback object exists".)
     */
    @Volatile internal var rawMeasurementsSupported: Boolean = false

    /**
     * Whether the receiver stamps its clock samples with elapsed realtime (GnssClock API 29),
     * which the GNSS-time-against-phone-clock check needs; null before the first raw event.
     */
    @Volatile internal var clockTimeCheckAvailable: Boolean? = null

    // ==================== Analysis state (guarded by lock) ====================

    internal val timeline = GnssSignalTimeline()
    internal val agcTracker = GnssAgcTracker()
    internal val reportGate = GnssReportGate()
    internal val clockAnalyzer = GnssClockAnalyzer()
    internal val jumpDetector = GnssPositionJumpDetector()
    internal val stillness = InertialStillnessTracker()
    internal val positionCrossCheck = GnssPositionCrossCheck()
    internal val rawConsistency = GnssRawConsistency()
    internal val dualBandCheck = GnssDualBandCheck()
    internal val baroCheck = GnssBaroAltitudeCheck()

    /** Latest raw-measurement consistency result; null before the first epoch or with the check off. */
    internal var lastRawConsistency: GnssRawConsistency.Result? = null

    /**
     * Constellations for which the platform states lower-band support (API 34); null when
     * unknown. Read once per session, see [GnssDualBandCheck.assess].
     */
    @Volatile internal var lowerBandConstellations: Set<String>? = null

    /** An ongoing loss or collapse of signal strength. */
    internal class InterferenceEpisode(
        val id: Long,
        var kind: GnssSignalLossClassifier.Kind,
        val onsetMs: Long,
        val baselineStrongCn0: Double,
        /** Fall of signal strength; raised while an episode opened by the gain fall deepens. */
        var signalDropDb: Double,
        val stationaryAtOnset: Boolean?,
        /** Opened by a receiver-gain fall with a C/N0 fall below the collapse threshold. */
        val agcOpened: Boolean = false
    ) {
        /**
         * Since when all signals have been gone, as opposed to weak; null while they are only
         * weak. An episode can be weak for minutes before (or without) losing everything, so
         * its age says nothing about how long the total loss has lasted.
         */
        var lostSinceMs: Long? = null
        /** The last frame with all signals gone. */
        var lastLostMs: Long = onsetMs
        /** The accelerometer showed the device moving after the onset (latched). */
        var movedDuringLoss: Boolean = false
        /**
         * Id of the first anomaly reported for this episode: the stored detection's address,
         * kept for every later report of the episode so it stays one row; null until one is.
         */
        var reportedAnomalyId: String? = null
        var reportedType: GnssAnomalyType? = null
        /** Largest AGC fall seen at any time in the episode. */
        var maxAgcDropDb: Double? = null
        /** AGC fall measured from samples taken well after the onset; null when none. */
        var postOnsetAgcDropDb: Double? = null
        var agcResponsive: Boolean = false
    }

    internal var episode: InterferenceEpisode? = null

    internal var lastJump: GnssPositionJumpDetector.Jump? = null
    internal var lastMockFixMs: Long? = null
    internal var lastFixAccuracyM: Float? = null
    internal var lastFixTimeMs: Long? = null

    /** Share of raw measurements the receiver flagged as multipath, and when. */
    internal var lastMultipathRatio: Float? = null
    internal var lastMultipathTimeMs: Long = 0L

    internal var lastIndoorDetectionTime: Long = 0L
    internal var likelyIndoorEnvironment: Boolean = false

    // User-tunable thresholds (see applyThresholds). Defaults are the built-in constants.
    @Volatile internal var minSatellitesForFix: Int = MIN_SATELLITES_FOR_FIX
    @Volatile internal var jammingMinSignalDropDb: Double = JAMMING_MIN_SIGNAL_DROP_DB
    /** Receiver clock step (ns) that is reported on its own. */
    @Volatile internal var maxClockDriftNs: Long = MAX_CLOCK_DRIFT_NS

    /** Pattern toggles; a check whose pattern is off does not run and reports nothing. */
    @Volatile internal var enabledPatterns: Set<GnssPattern> =
        GnssPattern.values().filter { it.defaultEnabled }.toSet()

    // Every constellation this receiver has listed (tracked or not). A chipset capability,
    // not session state, so it survives restarts. See GnssConstellationMatcher.match.
    internal val reportedConstellations: MutableSet<ConstellationType> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()

    // Location used to geo-tag anomalies (from the app's shared location updates)
    @Volatile internal var currentLatitude: Double? = null
    @Volatile internal var currentLongitude: Double? = null

    // ==================== Data Classes ====================

    data class GnssEnvironmentStatus(
        val timestamp: Long = System.currentTimeMillis(),
        val totalSatellites: Int = 0,
        val satellitesUsedInFix: Int = 0,
        val constellationCounts: Map<ConstellationType, Int> = emptyMap(),
        val averageCn0DbHz: Double = 0.0,
        val hasFix: Boolean = false,
        /** Accuracy of the receiver's latest fix; null when there is no recent fix. */
        val fixAccuracyMeters: Float? = null,
        /** Geometric DOP of the satellites used in the fix (see GnssDop); null without a fix. */
        val hdop: Float? = null,
        val vdop: Float? = null,
        val pdop: Float? = null,
        val spoofingRiskLevel: SpoofingRiskLevel = SpoofingRiskLevel.UNKNOWN,
        val jammingDetected: Boolean = false,
        val hasRawMeasurements: Boolean = false,
        /** What every check found in this frame, anomaly or not (advanced UI). */
        val detectorState: GnssDetectorState? = null
    )

    /**
     * Per-frame state of the detector, shown in the advanced "Detector state" section. Each
     * group is label to value, already formatted; a group is empty when its check is switched
     * off or has nothing to say yet.
     */
    data class GnssDetectorState(
        /** Anomaly types part-way through confirmation: type name to observations so far. */
        val pendingConfirmations: Map<String, Int> = emptyMap(),
        val spoofing: Map<String, String> = emptyMap(),
        val interference: Map<String, String> = emptyMap(),
        val positionCrossCheck: Map<String, String> = emptyMap(),
        val rawMeasurements: Map<String, String> = emptyMap(),
        val dualBand: Map<String, String> = emptyMap(),
        val barometer: Map<String, String> = emptyMap()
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

    /**
     * Summary of one raw measurements event.
     *
     * @property hasPseudorange at least one signal has code lock and a decoded or known time
     *           of week, which is what a pseudorange needs
     * @property hasCarrierPhase at least one signal has a valid accumulated delta range
     * @property hasDoppler at least one signal has a pseudorange rate with a usable stated
     *           uncertainty
     */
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
        val analysis: GnssAnomalyAnalysis? = null,
        /**
         * Address of the stored detection this anomaly belongs to. Every report of one
         * interference episode, and of any other condition that goes on
         * (GnssReportGate.rowKey), carries the id of its first report, so a later one updates
         * that row instead of storing another; null = its own row ([id]).
         */
        val rowKey: String? = null
    ) {
        /** Address of the stored detection (see [rowKey]). */
        val storedRowKey: String get() = rowKey ?: id
    }

    /**
     * Every type has a producer in this monitor (see runAnomalyDetection, processFix and
     * processGnssMeasurements). baseScore is shown in the UI; the stored score comes from the
     * anomaly's confidence (95 / 75 / 50 / 25, see anomalyToDetection).
     */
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
        ELEVATION_ANOMALY("Elevation Angle Anomaly", 65, "📐"),
        POSITION_JUMP("Impossible Position Jump", 75, "📍"),
        POSITION_MISMATCH("Position Disagrees With Network", 75, "🧭"),
        MEASUREMENT_INCONSISTENCY("Inconsistent Raw Measurements", 50, "📡"),
        DUAL_BAND_MISMATCH("Frequency Bands Disagree", 40, "🎚️"),
        ALTITUDE_MISMATCH("Altitude Disagrees With Barometer", 40, "⛰️")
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

    /**
     * An interference episode that has been reported and is still going on.
     *
     * @property anomalyId the stored detection's address: id of the first [GnssAnomaly]
     *           reported for the episode (see [GnssAnomaly.rowKey])
     * @property startedAt wall-clock time the signals went
     * @property lastSeenAt wall-clock time of the latest frame that still showed the loss
     */
    data class InterferenceEpisodeInfo(
        val anomalyId: String,
        val type: GnssAnomalyType,
        val startedAt: Long,
        val lastSeenAt: Long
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

    /** Receiver clock behaviour over the recent samples. */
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
     * All fields are populated by [buildGnssAnalysis] from what this monitor measured.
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
        val cn0TooUniform: Boolean,              // Flat across the sky (GnssCn0Flatness)
        val cn0Variance: Double,                 // dB squared, all tracked signals

        // Receiver clock
        val cumulativeDriftNs: Long,             // Sum of unexplained clock steps
        val driftTrend: DriftTrend,
        val driftAnomalous: Boolean,
        val maxDriftInWindowNs: Long,            // Largest unexplained step
        val driftJumpCount: Int,                 // Unexplained steps in the last 5 minutes

        // Satellite Geometry Analysis
        val geometryScore: Float,                // 0-1.0, from PDOP when available
        val elevationDistribution: String,       // "Normal", "Narrow", "Clustered", ...
        val azimuthCoverage: Float,              // percent of 30-degree sectors occupied
        val lowElevHighSignalCount: Int,         // Spoofing indicator

        // Signal Anomaly Scoring
        val uniformityScore: Float,              // 0-1.0, lower = more uniform (suspicious)
        val signalSpikeCount: Int,
        val signalDropCount: Int,

        // Composite scores
        val spoofingLikelihood: Float,           // 0-100, GnssSpoofingScorer
        val jammingLikelihood: Float,            // 0-100, from the interference grading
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

        // Geometric DOP of the satellites used in the fix; null without a fix
        val hdop: Float? = null,
        val pdop: Float? = null,

        // Environment Context (for false positive suppression and LLM prompts)
        val environmentType: String = "Unknown",
        val environmentConfidence: Float = 0f,         // 0-1
        val environmentGuidance: String = "",

        // Evidence added with the rewritten detector
        val cn0StdDevDb: Double = 0.0,                 // of the group the flatness verdict is about
        val agcDropDb: Double? = null,                 // largest receiver gain fall, null = no AGC
        val positionJumpMeters: Double? = null,        // latest position discontinuity, if recent

        // Independent cross-checks (null / false = not assessed or nothing found)
        val networkPositionChecked: Boolean = false,   // a GNSS-vs-network comparison is current
        val networkPositionOffsetM: Double? = null,    // distance between the two positions
        val networkPositionAllowanceM: Double? = null, // what both accuracies and travel allow
        val networkPositionSustained: Boolean = false, // divergent over several network fixes
        val dopplerCommonMode: Boolean = false,        // Doppler changes common to every satellite
        val codeCarrierMismatch: Boolean = false,      // code range change against carrier Doppler
        val dualBandFinding: String? = null,           // GnssDualBandCheck verdict when suspicious
        val altitudeMismatchM: Double? = null          // GNSS altitude change the barometer did not see
    )

    /** Environment context used for false positive assessment and wording. */
    data class EnvironmentAssessment(
        val likelyIndoor: Boolean,
        val likelyUrbanCanyon: Boolean,
        val likelyNaturalObstruction: Boolean,
        val signalCharacteristic: String,
        val falsePositiveSuppression: Float,
        val userGuidance: String
    )

    // ==================== Lifecycle ====================

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    fun startMonitoring() {
        synchronized(lifecycleLock) { startMonitoringLocked() }
    }

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun startMonitoringLocked() {
        if (isMonitoring) {
            Log.w(TAG, "Already monitoring")
            return
        }

        Log.i(TAG, "Starting GNSS Satellite Monitor")
        // Anything a failed or interrupted earlier start left behind
        unregisterCallbacks()
        resetSessionState()
        isMonitoring = true

        try {
            val thread = HandlerThread("gnss-monitor").also { it.start() }
            workerThread = thread
            val handler = Handler(thread.looper)
            workerHandler = handler
            registerGnssStatusCallback(handler)
            registerGnssMeasurementsCallback(handler)
            requestGnssFixes(handler)
            startMotionSensor(handler)
            lowerBandConstellations = readLowerBandConstellations()
            syncAuxSources()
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

    /**
     * Idempotent and final: every registration is removed whatever state the monitor is in,
     * and nothing can re-register until the next [startMonitoring] (see [lifecycleLock]).
     */
    fun stopMonitoring() {
        synchronized(lifecycleLock) {
            val wasMonitoring = isMonitoring
            isMonitoring = false

            try {
                unregisterCallbacks()
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering GNSS callbacks", e)
            }
            if (!wasMonitoring) return@synchronized
            Log.i(TAG, "Stopping GNSS Satellite Monitor")

            // This instance outlives scan stop/start and health-check restarts. Comparisons made
            // by the next session must not reach back into this one (e.g. an outdoor C/N0 history
            // followed by an indoor restart looked like sudden total signal loss).
            resetSessionState()
            // Live readings of the ended session: not the current sky any more
            _gnssStatus.value = null
            _satellites.value = emptyList()
            _measurements.value = null

            addTimelineEvent(
                type = GnssEventType.MONITORING_STOPPED,
                title = "GNSS Monitoring Stopped",
                description = "Satellite data collection ended"
            )

            errorCallback?.onDetectorStopped(com.flockyou.service.DetectorHealthStatus.DETECTOR_GNSS)
        }
    }

    /**
     * Clear everything one monitoring session derives from the signals it saw: histories,
     * baselines, episodes, pending confirmations and cooldowns. The user-visible anomaly list
     * and timeline are kept. Takes [lock], so it cannot interleave with a frame being
     * analysed on the worker thread.
     */
    private fun resetSessionState() = synchronized(lock) {
        timeline.clear()
        agcTracker.reset()
        reportGate.reset()
        clockAnalyzer.reset()
        jumpDetector.reset()
        stillness.reset()
        positionCrossCheck.reset()
        rawConsistency.reset()
        dualBandCheck.reset()
        baroCheck.reset()
        lastRawConsistency = null
        _interferenceEpisode.value = null
        episode = null
        lastJump = null
        lastMockFixMs = null
        lastFixAccuracyM = null
        lastFixTimeMs = null
        lastMultipathRatio = null
        lastMultipathTimeMs = 0L
        lastIndoorDetectionTime = 0L
        likelyIndoorEnvironment = false
        rawMeasurementsSupported = false
        clockTimeCheckAvailable = null
    }

    /**
     * Wipe what this monitor holds about where the user was: the anomaly and event lists
     * (latitude / longitude), the fix buffers of the position checks and the current location,
     * with the rest of the session state. Monitoring carries on if it is running. Part of
     * clear history and every purge path (ScanningService.clearGnssMemory).
     */
    fun clearHistory() {
        resetSessionState()
        synchronized(lock) {
            detectedAnomalies.clear()
            _anomalies.value = emptyList()
            currentLatitude = null
            currentLongitude = null
        }
        synchronized(eventHistory) {
            eventHistory.clear()
            _events.value = emptyList()
        }
    }

    /** Location for geo-tagging anomalies (the app's shared location updates). */
    fun updateLocation(latitude: Double, longitude: Double) {
        currentLatitude = latitude
        currentLongitude = longitude
    }

    /**
     * Set how often the monitor asks the GNSS receiver for a fix (the "GNSS scan interval"
     * setting, 1-30 s). This is the interval of the monitor's own GPS-provider request; a
     * longer interval lets the receiver duty-cycle and saves battery, at the cost of gaps in
     * the satellite frames. It does NOT change the anomaly cooldown, which is fixed at
     * [DEFAULT_ANOMALY_COOLDOWN_MS].
     */
    @android.annotation.SuppressLint("MissingPermission") // permission was checked when monitoring started
    fun updateScanInterval(intervalSeconds: Int) {
        synchronized(lifecycleLock) {
            val clamped = intervalSeconds.coerceIn(1, 30)
            if (clamped == scanIntervalSeconds) return@synchronized
            scanIntervalSeconds = clamped
            val handler = workerHandler
            if (isMonitoring && handler != null) {
                try {
                    removeGnssFixRequest()
                    requestGnssFixes(handler)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to change the GNSS fix interval", e)
                }
            }
        }
    }

    /**
     * Apply the user's GNSS threshold sliders (signal drop, clock step, minimum satellites,
     * position jump). Default sliders leave behaviour unchanged; see
     * [com.flockyou.detection.config.ThresholdMapping].
     */
    fun applyThresholds(thresholds: com.flockyou.data.GnssThresholds) {
        val effective = com.flockyou.detection.config.ThresholdMapping.gnss(thresholds)
        jammingMinSignalDropDb = effective.jammingMinSignalDropDb
        maxClockDriftNs = effective.maxClockDriftNs
        minSatellitesForFix = effective.minSatellitesForFix
        synchronized(lock) {
            clockAnalyzer.jumpThresholdNs = effective.driftJumpThresholdNs
            jumpDetector.thresholdM = effective.positionJumpThresholdM
        }
    }

    /**
     * Start or stop the network-fix listener and the pressure sensor so that each runs only
     * while monitoring is on and its pattern is enabled.
     */
    private fun syncAuxSources() {
        synchronized(auxLock) {
            val handler = workerHandler
            val running = isMonitoring && handler != null

            val wantNetwork = running && patternEnabled(GnssPattern.NETWORK_POSITION_CROSSCHECK)
            if (wantNetwork && networkFixSource == null && handler != null) {
                val source = GnssNetworkFixSource(context) { onNetworkFix(it) }
                if (source.start(handler)) networkFixSource = source
            } else if (!wantNetwork) {
                networkFixSource?.stop()
                networkFixSource = null
            }

            val wantPressure = running && patternEnabled(GnssPattern.BARO_ALTITUDE)
            if (wantPressure && pressureSensor == null && handler != null) {
                val sensor = GnssPressureSensor(context) { timeMs, hPa -> processPressure(timeMs, hPa.toDouble()) }
                if (sensor.start(handler)) pressureSensor = sensor
            } else if (!wantPressure) {
                pressureSensor?.stop()
                pressureSensor = null
            }
        }
    }

    private fun stopAuxSources() = synchronized(auxLock) {
        networkFixSource?.stop()
        networkFixSource = null
        pressureSensor?.stop()
        pressureSensor = null
    }

    /**
     * Lower-band support as the platform states it (GnssCapabilities signal types, API 34).
     * Null below API 34 or when the list is empty or unreadable.
     */
    private fun readLowerBandConstellations(): Set<String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return try {
            locationManager.gnssCapabilities.gnssSignalTypes
                .filter { GnssAgcTracker.bandOf(it.carrierFrequencyHz) != GnssDualBandCheck.PRIMARY_BAND }
                .map { mapConstellationType(it.constellationType).displayName }
                .toSet()
                .takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.d(TAG, "GNSS signal types unavailable: ${e.message}")
            null
        }
    }

    /**
     * Apply the GNSS pattern toggles. A check whose pattern is off is skipped inside the
     * monitor: it reports nothing, adds nothing to the timeline and uses no cooldown.
     */
    fun applyEnabledPatterns(patterns: Set<GnssPattern>) {
        synchronized(lifecycleLock) {
            enabledPatterns = patterns.toSet()
            if (isMonitoring) {
                try {
                    syncAuxSources()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to apply the GNSS cross-check sources", e)
                }
            }
        }
    }

    internal fun patternEnabled(pattern: GnssPattern): Boolean = pattern in enabledPatterns

    // ==================== Platform registration ====================

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun registerGnssStatusCallback(handler: Handler) {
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
            locationManager.registerGnssStatusCallback(gnssStatusCallback!!, handler)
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
    private fun registerGnssMeasurementsCallback(handler: Handler) {
        gnssMeasurementsCallback = object : GnssMeasurementsEvent.Callback() {
            override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
                processGnssMeasurements(event)
            }

            @Suppress("DEPRECATION") // deprecated status callback, still delivered on older Android versions
            override fun onStatusChanged(status: Int) {
                val statusStr = when (status) {
                    GnssMeasurementsEvent.Callback.STATUS_NOT_SUPPORTED -> "NOT_SUPPORTED"
                    GnssMeasurementsEvent.Callback.STATUS_READY -> "READY"
                    GnssMeasurementsEvent.Callback.STATUS_LOCATION_DISABLED -> "LOCATION_DISABLED"
                    else -> "UNKNOWN($status)"
                }
                Log.d(TAG, "GNSS measurements status: $statusStr")
                if (status == GnssMeasurementsEvent.Callback.STATUS_NOT_SUPPORTED) {
                    rawMeasurementsSupported = false
                }
            }
        }

        try {
            val registered = locationManager.registerGnssMeasurementsCallback(
                gnssMeasurementsCallback!!,
                handler
            )
            Log.i(TAG, "GNSS measurements callback registered: $registered")
            if (!registered) gnssMeasurementsCallback = null
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission denied for GNSS measurements callback", e)
            gnssMeasurementsCallback = null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register GNSS measurements callback", e)
            gnssMeasurementsCallback = null
        }
    }

    /**
     * Ask the GPS provider for fixes at the scan interval. This is what keeps the GNSS engine
     * running, and with it the status and measurement callbacks; the fixes themselves feed
     * the position-jump check. Failure is not fatal: the status callback still delivers
     * frames whenever another client runs the receiver.
     */
    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun requestGnssFixes(handler: Handler) {
        // Never two requests: an overwritten listener could not be removed any more
        removeGnssFixRequest()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                onGnssFix(location)
            }

            @Deprecated("Deprecated in Java")
            @Suppress("DEPRECATION")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
            }

            override fun onProviderEnabled(provider: String) {
            }

            override fun onProviderDisabled(provider: String) {
            }
        }
        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                scanIntervalSeconds * 1000L,
                0f,
                listener,
                handler.looper
            )
            gnssFixListener = listener
            Log.i(TAG, "GNSS fix request registered (${scanIntervalSeconds}s)")
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission denied for GNSS fixes", e)
        } catch (e: Exception) {
            // IllegalArgumentException when the device has no GPS provider
            Log.e(TAG, "Failed to request GNSS fixes", e)
        }
    }

    private fun removeGnssFixRequest() {
        gnssFixListener?.let {
            locationManager.removeUpdates(it)
            gnssFixListener = null
        }
    }

    private fun startMotionSensor(handler: Handler) {
        val sensor = GnssMotionSensor(context) { timeMs, x, y, z ->
            synchronized(lock) { stillness.addSample(timeMs, x, y, z) }
        }
        if (sensor.start(handler)) motionSensor = sensor
    }

    private fun unregisterCallbacks() {
        gnssStatusCallback?.let {
            locationManager.unregisterGnssStatusCallback(it)
            gnssStatusCallback = null
        }
        gnssMeasurementsCallback?.let {
            locationManager.unregisterGnssMeasurementsCallback(it)
            gnssMeasurementsCallback = null
        }
        removeGnssFixRequest()
        motionSensor?.stop()
        motionSensor = null
        stopAuxSources()
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
    }

    // ==================== Data Processing ====================

    private fun processGnssStatus(status: GnssStatus) {
        val satelliteList = ArrayList<SatelliteInfo>(status.satelliteCount)
        var usedInFix = 0

        for (i in 0 until status.satelliteCount) {
            val satInfo = SatelliteInfo(
                svid = status.getSvid(i),
                constellation = mapConstellationType(status.getConstellationType(i)),
                cn0DbHz = status.getCn0DbHz(i),
                elevationDegrees = status.getElevationDegrees(i),
                azimuthDegrees = status.getAzimuthDegrees(i),
                hasEphemeris = status.hasEphemerisData(i),
                hasAlmanac = status.hasAlmanacData(i),
                usedInFix = status.usedInFix(i),
                carrierFrequencyHz = if (status.hasCarrierFrequencyHz(i)) status.getCarrierFrequencyHz(i) else null,
                basebandCn0DbHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    status.hasBasebandCn0DbHz(i)) status.getBasebandCn0DbHz(i) else null
            )

            satelliteList.add(satInfo)
            if (satInfo.usedInFix) usedInFix++
        }

        // Scan capture tap: a throttled summary of the frame, only while the user is recording
        com.flockyou.capture.CaptureTaps.recorder?.record { t ->
            com.flockyou.capture.CaptureSummaries.gnss(
                t, satelliteList.map { it.constellation.name to it.cn0DbHz }, usedInFix
            )
        }
        processSatelliteFrame(satelliteList, usedInFix)
    }

    private fun onGnssFix(location: Location) {
        @Suppress("DEPRECATION") // isFromMockProvider: isMock needs API 31
        val mock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) location.isMock else location.isFromMockProvider
        processFix(
            GnssPositionJumpDetector.Fix(
                timeMs = location.elapsedRealtimeNanos / 1_000_000L,
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyM = if (location.hasAccuracy()) location.accuracy else null,
                speedMps = if (location.hasSpeed()) location.speed else null,
                speedAccuracyMps = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null,
                isMock = mock
            )
        )
        val timeMs = location.elapsedRealtimeNanos / 1_000_000L
        if (location.hasAltitude()) {
            processAltitude(
                timeMs = timeMs,
                altitudeM = location.altitude,
                // vertical accuracy: API 26, which is the app's minimum
                verticalAccuracyM = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else null,
                speedMps = if (location.hasSpeed()) location.speed else null
            )
        }
    }

    private fun onNetworkFix(location: Location) {
        processNetworkFix(
            GnssPositionCrossCheck.Fix(
                timeMs = location.elapsedRealtimeNanos / 1_000_000L,
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyM = if (location.hasAccuracy()) location.accuracy else null
            )
        )
    }

    /**
     * Record an AGC level for one constellation/band (see [GnssAgcTracker]).
     *
     * @param receptionHealthy a fix is held and no loss or collapse is in progress
     */
    internal fun recordAgcSample(band: String, levelDb: Double, nowMs: Long, receptionHealthy: Boolean) =
        synchronized(lock) { agcTracker.record(band, levelDb, nowMs, receptionHealthy) }

    /** True while a fix is held and no interference episode is in progress. Call under [lock]. */
    internal fun receptionHealthy(): Boolean = _gnssStatus.value?.hasFix == true && episode == null

    // ==================== Utility ====================

    internal fun reportScanSuccess() {
        errorCallback?.onScanSuccess(com.flockyou.service.DetectorHealthStatus.DETECTOR_GNSS)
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
        synchronized(eventHistory) {
            eventHistory.add(0, event)
            if (eventHistory.size > HISTORY_SIZE) {
                eventHistory.removeAt(eventHistory.size - 1)
            }
            _events.value = eventHistory.toList()
        }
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
            GnssAnomalyType.POSITION_JUMP -> DetectionMethod.GNSS_POSITION_JUMP
            GnssAnomalyType.POSITION_MISMATCH -> DetectionMethod.GNSS_POSITION_MISMATCH
            GnssAnomalyType.MEASUREMENT_INCONSISTENCY -> DetectionMethod.GNSS_MEASUREMENT_INCONSISTENCY
            GnssAnomalyType.DUAL_BAND_MISMATCH -> DetectionMethod.GNSS_DUAL_BAND_MISMATCH
            GnssAnomalyType.ALTITUDE_MISMATCH -> DetectionMethod.GNSS_ALTITUDE_MISMATCH
        }

        val threatScore = when (anomaly.confidence) {
            AnomalyConfidence.CRITICAL -> 95
            AnomalyConfidence.HIGH -> 75
            AnomalyConfidence.MEDIUM -> 50
            AnomalyConfidence.LOW -> 25
        }

        return Detection(
            // Multipath / signal loss / inconsistent measurements below HIGH are observations
            // (GNSS_ANOMALY); at HIGH and for spoofing, jamming, position jump the attacker type
            deviceType = com.flockyou.detection.ObservationDeviceTypes.gnssType(
                detectionMethod, anomaly.severity, deviceTypeFor(anomaly.type)
            ),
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
            matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(anomaly.contributingFactors)
        )
    }

    /**
     * Interference (signals denied) is a jammer; everything that points at counterfeit or
     * manipulated signals is a spoofer. Jamming used to be stored as GNSS_SPOOFER as well,
     * which made the cross-domain analysis score it as spoofing.
     */
    internal fun deviceTypeFor(type: GnssAnomalyType): DeviceType = when (type) {
        GnssAnomalyType.JAMMING_DETECTED,
        GnssAnomalyType.SUDDEN_SIGNAL_LOSS,
        GnssAnomalyType.CONSTELLATION_DROPOUT,
        GnssAnomalyType.MULTIPATH_SEVERE -> DeviceType.GNSS_JAMMER
        GnssAnomalyType.SPOOFING_DETECTED,
        GnssAnomalyType.SIGNAL_UNIFORMITY,
        GnssAnomalyType.IMPOSSIBLE_GEOMETRY,
        GnssAnomalyType.CLOCK_ANOMALY,
        GnssAnomalyType.CN0_SPIKE,
        GnssAnomalyType.ELEVATION_ANOMALY,
        GnssAnomalyType.POSITION_JUMP,
        GnssAnomalyType.POSITION_MISMATCH,
        GnssAnomalyType.MEASUREMENT_INCONSISTENCY,
        GnssAnomalyType.DUAL_BAND_MISMATCH,
        GnssAnomalyType.ALTITUDE_MISMATCH -> DeviceType.GNSS_SPOOFER
    }
}
