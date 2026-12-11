// These constants are compile-time ints/strings that are only compared or passed on; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.service

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.telephony.*
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.util.UUID

/**
 * Monitors cellular network for anomalies that could indicate IMSI catchers (StingRay)
 * or other cell site simulators.
 * 
 * IMPROVED DETECTION with reduced false positives:
 * - Context-aware analysis considering location, time, and history
 * - Confidence scoring based on multiple indicators
 * - Distinguishes between normal network behavior and suspicious activity
 * - Tracks "trusted" cells based on historical observation
 * 
 * Detection methods:
 * 1. Encryption downgrade (4G/5G → 2G) - especially suspicious if sudden
 * 2. Suspicious MCC/MNC (test networks)
 * 3. Cell tower changes without movement (considering confidence)
 * 4. Rapid cell switching beyond normal driving speeds
 * 5. Unknown cells in familiar locations
 * 6. Signal strength anomalies (unusual spikes)
 * 7. LAC/TAC changes without cell change
 */
class CellularMonitor(
    internal val context: Context,
    private val errorCallback: DetectorCallback? = null
) {
    
    companion object {
        internal const val TAG = "CellularMonitor"

        // Thresholds - tuned to reduce false positives
        internal const val SIGNAL_SPIKE_THRESHOLD = 25 // dBm - increased from 20
        internal const val SIGNAL_SPIKE_TIME_WINDOW = 5_000L // Must occur within 5 seconds
        private const val DEFAULT_MIN_ANOMALY_INTERVAL_MS = 60_000L // 1 minute between same anomaly type
        private const val DEFAULT_GLOBAL_ANOMALY_COOLDOWN_MS = 30_000L // 30 seconds between ANY anomaly
        private const val CELL_HISTORY_SIZE = 100
        // Longest the first evaluation waits for the persisted baseline (database open + three queries)
        private const val BASELINE_LOAD_TIMEOUT_MS = 10_000L
        internal const val TRUSTED_CELL_THRESHOLD = 5 // Seen 5+ times = trusted
        private const val TRUSTED_CELL_RECOUNT_INTERVAL_MS = 10 * 60_000L // Re-count a camped cell every 10 min
        internal const val MIN_SPEED_SAMPLE_INTERVAL_MS = 5_000L // Shortest baseline for a GPS speed estimate
        internal const val EDGE_TRIGGERED_ANOMALY_INTERVAL_MS = 10_000L // Rate limit for one-shot events
        internal const val TRUSTED_CELL_LOCATION_RADIUS = 0.002 // ~200m in lat/lon (was 500m - too broad)

        // Rapid switching thresholds - more lenient
        internal const val RAPID_SWITCH_COUNT_WALKING = 5 // 5 changes/min while stationary (was 3)
        internal const val RAPID_SWITCH_COUNT_DRIVING = 12 // 12 changes/min while moving fast (was 8)
        private const val MOVEMENT_SPEED_THRESHOLD = 0.0005 // ~50m in lat/lon per minute

        // How stale location data can be before we consider movement unknown
        private const val LOCATION_STALENESS_THRESHOLD_MS = 30_000L // 30 seconds

        // Anomaly list bound. The list is Gson-serialised to IPC clients on every emission,
        // so it must not grow for the lifetime of the service.
        internal const val MAX_DETECTED_ANOMALIES = 200
        // Safety valve if the consumer stops marking anomalies handled
        internal const val ANOMALY_LIST_HARD_LIMIT = 1_000

        // ==================== KNOWN IMSI CATCHER SIGNATURES ====================
        // Real-world IMSI catcher device characteristics based on documented deployments

        /**
         * Known IMSI Catcher Device Types:
         *
         * 1. Harris StingRay/StingRay II:
         *    - Most common law enforcement IMSI catcher in the US
         *    - Often uses LAC 1 or very low LAC values (1-10)
         *    - Forces 2G downgrade for interception
         *    - Typical cell IDs: sequential or round numbers
         *
         * 2. Harris Hailstorm:
         *    - Upgraded StingRay with 4G/LTE capability
         *    - Can intercept LTE but still often forces 2G for content
         *    - Similar LAC patterns to StingRay
         *
         * 3. DRT (DRTbox/Dirtbox):
         *    - Airplane-mounted IMSI catcher (used by US Marshals, FBI)
         *    - Characterized by VERY strong signals from above
         *    - Larger coverage area, signals from unusual elevation
         *    - Often -50 dBm or stronger signal
         *
         * 4. Septier IMSI Catcher:
         *    - Israeli-made, common in Middle East and Europe
         *    - Similar characteristics to StingRay
         *
         * 5. Ability Unlimited ULIN:
         *    - Passive collection variant (harder to detect)
         *    - May not force downgrades
         */

        // Suspicious LAC values commonly associated with IMSI catchers
        // StingRay devices often use LAC 1 or very low LAC values
        internal val SUSPICIOUS_LAC_VALUES = setOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)

        // Very low TAC values are also suspicious for LTE
        internal val SUSPICIOUS_TAC_VALUES = setOf(0, 1, 2, 3, 4, 5)

        // Known suspicious/test MCC-MNC codes that should NEVER appear on real networks
        internal val SUSPICIOUS_MCC_MNC = setOf(
            // ITU Test Networks (used by IMSI catchers)
            "001-01", "001-00", "001-02", "001-001",
            // Reserved test networks
            "999-99", "999-01", "999-00",
            // Invalid codes
            "000-00", "000-01",
            // Additional test codes sometimes seen
            "002-01", "002-02",
            // Codes that should never be broadcast
            "901-01", "901-18"  // International networks - shouldn't appear as primary
        )

        // ==================== US CARRIER MCC-MNC CODES ====================
        // Legitimate US carrier codes - if connected to US but NOT one of these, suspicious

        // T-Mobile USA and subsidiaries
        private val TMOBILE_MNC_CODES = setOf(
            "260", "200", "210", "220", "230", "240", "250", "260", "270",
            "310", "490", "660", "800", "160", "026"
        )

        // AT&T USA
        private val ATT_MNC_CODES = setOf(
            "410", "150", "170", "380", "560", "680", "980", "070"
        )

        // Verizon Wireless
        private val VERIZON_MNC_CODES = setOf(
            "480", "481", "482", "483", "484", "485", "486", "487", "488", "489",
            "012", "110"
        )

        // US Cellular
        private val US_CELLULAR_MNC_CODES = setOf(
            "580", "581", "582", "583", "584", "585", "586", "587", "588"
        )

        // All known legitimate US MNCs (MCC 310 and 311)
        internal val KNOWN_US_MNC_CODES_310 = TMOBILE_MNC_CODES + ATT_MNC_CODES + setOf(
            // Sprint (now T-Mobile)
            "120", "130", "140", "150", "160", "170", "180", "190",
            // Other legitimate carriers
            "030", "032", "033", "034", "040", "050", "060", "070", "080", "090"
        )

        internal val KNOWN_US_MNC_CODES_311 = VERIZON_MNC_CODES + US_CELLULAR_MNC_CODES + setOf(
            // Other legitimate carriers
            "040", "050", "060", "070", "080", "090", "100", "110", "120", "220"
        )

        // ==================== IMSI CATCHER CELL ID PATTERNS ====================

        /**
         * Check if a cell ID has suspicious patterns:
         * - Sequential numbers (12345, 11111)
         * - Round numbers (10000, 50000, 100000)
         * - Very low values (1-100) - often test values
         */
        internal fun isSuspiciousCellIdPattern(cellId: Long?): Boolean {
            if (cellId == null) return false

            // Very low cell IDs are suspicious
            if (cellId in 1..100) return true

            // Round numbers (divisible by 1000 or 10000)
            if (cellId % 10000L == 0L && cellId > 0) return true
            if (cellId % 1000L == 0L && cellId < 100000L && cellId > 0) return true

            // Check for repeated digits (11111, 22222, etc.)
            val str = cellId.toString()
            if (str.length >= 4 && str.all { it == str[0] }) return true

            // Check for sequential (12345, 54321)
            if (str.length >= 5) {
                val ascending = str.zipWithNext().all { (a, b) -> b.code == a.code + 1 }
                val descending = str.zipWithNext().all { (a, b) -> b.code == a.code - 1 }
                if (ascending || descending) return true
            }

            return false
        }

        // Very strong signal threshold - signals stronger than this are suspicious
        // especially if they appear suddenly or are from an unknown cell
        // DRTbox (airplane-mounted) often produces -50 dBm or stronger
        internal const val SUSPICIOUSLY_STRONG_SIGNAL_DBM = -55
        internal const val UNAVAILABLE_INT = Int.MAX_VALUE // CellInfo.UNAVAILABLE

        // Carriers known to have aggressive handoffs (reduce FPs)
        internal val AGGRESSIVE_HANDOFF_CARRIERS = setOf(
            "T-Mobile", "Metro", "Sprint", "T-Mobile USA" // These carriers hand off more frequently
        )

        // 5G-specific thresholds - 5G has more frequent handoffs due to smaller cells and beam management
        private const val NR_5G_STATIONARY_HANDOFF_GRACE_PERIOD_MS = 120_000L // 2 minutes grace period for new 5G cells
        internal const val NR_5G_MINIMUM_IMSI_SCORE_TO_REPORT = 40 // Higher threshold for 5G (was implicit 0)
    }
    
    internal val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager

    // Database for persistence
    internal val database by lazy { FlockYouDatabase.getDatabase(context) }
    internal val cellularDao by lazy { database.cellularDao() }
    internal val persistenceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile internal var isDataLoaded = false

    // Serving-cell snapshots wait here until the persisted baseline (trusted cells, seen
    // towers) is in memory, so the first evaluation after a process restart is not made
    // against an empty baseline. See BaselineGate.
    internal val baselineGate = BaselineGate<CellSnapshot>()
    private val baselineLoadLock = Any()
    private var baselineLoadJob: Job? = null
    private val baselineReadyActions = mutableListOf<() -> Unit>()
    /** Thread the telephony callback runs on; held snapshots are replayed there. */
    internal var runOnCallbackThread: (Runnable) -> Unit = { ContextCompat.getMainExecutor(context).execute(it) }
    // Anomalies rebuilt from stored detections at start; already stored and alerted
    private val restoredAnomalyIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // Ephemeral mode - when enabled, no data is persisted to database
    @Volatile internal var ephemeralModeEnabled = false

    /**
     * The stored privacy settings are not known yet (they could not be read when scanning
     * started): write nothing until they are, but delete nothing either. Set by the service.
     */
    @Volatile internal var persistenceHeld = false

    /** Whether cellular history may be written to the database right now. */
    internal val persistenceAllowed: Boolean get() = !ephemeralModeEnabled && !persistenceHeld

    /**
     * Set ephemeral mode state. When enabled, cellular data is stored in RAM only
     * and NOT persisted to the database for maximum privacy.
     */
    fun setEphemeralMode(enabled: Boolean) {
        val wasEnabled = ephemeralModeEnabled
        if (!enabled && wasEnabled) {
            // Leaving ephemeral mode: what was observed during it is dropped, never written.
            // (It used to be persisted here: towers, trusted cells and timeline events of the
            // ephemeral session, with their coordinates, ended up in the database.)
            // Cleared while the flag still blocks writes, so a callback in between cannot
            // persist a part of it.
            Log.d(TAG, "Ephemeral mode disabled - dropping the cellular data held in memory")
            clearSensitiveData()
        }
        ephemeralModeEnabled = enabled

        if (enabled && !wasEnabled) {
            // Transitioning to ephemeral mode - clear any persisted data
            Log.d(TAG, "Ephemeral mode enabled - clearing persisted cellular data")
            clearPersistedData()
        }
    }

    // Configurable timing
    internal var minAnomalyIntervalMs: Long = DEFAULT_MIN_ANOMALY_INTERVAL_MS
    internal var globalAnomalyCooldownMs: Long = DEFAULT_GLOBAL_ANOMALY_COOLDOWN_MS

    // User-tunable thresholds (applyThresholds() in CellularMonitorSupport.kt, mapped by
    // ThresholdMapping.cellular()). The defaults are the built-in constants.
    @Volatile internal var signalSpikeThresholdDbm: Int = SIGNAL_SPIKE_THRESHOLD
    @Volatile internal var rapidSwitchCountStationary: Int = RAPID_SWITCH_COUNT_WALKING
    @Volatile internal var rapidSwitchCountMoving: Int = RAPID_SWITCH_COUNT_DRIVING
    @Volatile internal var trustedCellThreshold: Int = TRUSTED_CELL_THRESHOLD

    // Monitoring state - use volatile for thread visibility
    @Volatile private var isMonitoring = false
    @Volatile internal var currentLatitude: Double? = null
    @Volatile internal var currentLongitude: Double? = null

    // Cell history for pattern detection - synchronized access required
    internal val cellHistory = mutableListOf<CellSnapshot>()
    internal val cellHistoryLock = Any()
    @Volatile internal var lastKnownCell: CellSnapshot? = null
    internal val lastAnomalyTimes = mutableMapOf<AnomalyType, Long>()
    internal val anomalyTimesLock = Any()
    
    // Anomalies flow
    private val _anomalies = MutableStateFlow<List<CellularAnomaly>>(emptyList())
    val anomalies: StateFlow<List<CellularAnomaly>> = _anomalies.asStateFlow()
    
    // Current cell status flow
    internal val _cellStatus = MutableStateFlow<CellStatus?>(null)
    val cellStatus: StateFlow<CellStatus?> = _cellStatus.asStateFlow()
    
    // Cellular event timeline
    private val _cellularEvents = MutableStateFlow<List<CellularEvent>>(emptyList())
    val cellularEvents: StateFlow<List<CellularEvent>> = _cellularEvents.asStateFlow()

    // Per-SIM serving / neighbour cell report for the Cell info page (CellularMonitorCellInfoReport.kt)
    internal val _cellInfoReport = MutableStateFlow<com.flockyou.service.cellinfo.CellInfoReport?>(null)
    val cellInfoReport: StateFlow<com.flockyou.service.cellinfo.CellInfoReport?> = _cellInfoReport.asStateFlow()
    // Touched from the telephony callback (main thread) and the persistence scope (IO)
    internal val eventHistory = java.util.concurrent.CopyOnWriteArrayList<CellularEvent>()
    internal val maxEventHistory = 200
    // Rows kept in cellular_events; older ones are also pruned by age (DataRetentionWorker)
    internal val maxPersistedEvents = 10_000

    // Radio details of the serving cell from the latest CellInfo list (CellularMonitorCellInfo.kt)
    @Volatile internal var servingRadio: ServingRadio? = null
    // Snapshot being processed: timeline events written during its analysis describe it
    @Volatile internal var processingCell: CellSnapshot? = null
    // Accuracy of the newest location fix, metres (null when the caller does not supply it)
    @Volatile internal var currentLocationAccuracyM: Float? = null
    // Last modem cipher report (MODEM_NULL_CIPHER, system / OEM builds only): cell id to text
    @Volatile internal var lastModemCipherReport: Pair<Long?, String>? = null
    // Last recorded sighting per cell, for CellSightingPolicy
    internal val lastSightings = java.util.concurrent.ConcurrentHashMap<String, LastSighting>()
    @Volatile internal var lastSightingCellId: String? = null
    // Writes the sighting history to the database (cell_sightings); opened on first use
    internal val sightingWriter = CellSightingWriter { CellSightingRepository(database.cellSightingDao()) }
    // PrivacySettings.storeLocationWithDetections, for cell_sightings, seen_cell_towers and
    // cellular_events; off until the stored setting has been read
    @Volatile internal var storeLocation = false
    
    private val detectedAnomalies = java.util.concurrent.CopyOnWriteArrayList<CellularAnomaly>()
    private val anomalyListLock = Any()
    // Anomalies the consumer (ScanningService) has finished evaluating; only these are trimmed
    private val handledAnomalyIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Monotonic clock for every interval, cooldown and freshness check. Wall-clock time can
     * be pushed backwards by a fake base station (NITZ), which would mute later detections.
     * Wall-clock time is still used for the timestamps stored and shown to the user.
     */
    internal var elapsedClock: () -> Long = { SystemClock.elapsedRealtime() }

    // ---- Privileged telephony features (system / OEM builds). All logic lives in
    // service/telephony/; this class only hosts it. Inert on sideload builds.
    private val oemTelephonyHost = object : com.flockyou.service.telephony.OemTelephonyHost {
        override fun servingCell(): com.flockyou.service.telephony.OemTelephonyHost.ServingCell? =
            lastKnownCell?.let { cell ->
                com.flockyou.service.telephony.OemTelephonyHost.ServingCell(
                    cellId = cell.cellId,
                    mcc = cell.mcc,
                    mnc = cell.mnc,
                    signalDbm = cell.signalStrength,
                    networkTypeName = getNetworkTypeName(cell.networkType),
                    isTrusted = cell.cellId?.let { isCellTrusted(it.toString()) } ?: false,
                    latitude = currentLatitude,
                    longitude = currentLongitude
                )
            }

        override fun publishAnomaly(anomaly: CellularAnomaly) {
            if (anomaly.type == AnomalyType.MODEM_NULL_CIPHER) {
                lastModemCipherReport = anomaly.cellId to anomaly.description
            }
            addDetectedAnomaly(anomaly)
            addTimelineEvent(
                type = CellularEventType.ANOMALY_DETECTED,
                title = "${anomaly.type.emoji} ${anomaly.type.displayName}",
                description = anomaly.description,
                cellId = anomaly.cellId?.toString(),
                networkType = anomaly.networkType,
                signalStrength = anomaly.signalStrength,
                isAnomaly = true,
                threatLevel = anomaly.severity
            )
        }

        override fun addTimelineNote(title: String, description: String) {
            addTimelineEvent(
                type = CellularEventType.NETWORK_CHANGE,
                title = title,
                description = description,
                cellId = lastKnownCell?.cellId?.toString()
            )
        }
    }
    internal val oemTelephonyMonitor by lazy {
        com.flockyou.service.telephony.OemTelephonyMonitor(context, oemTelephonyHost)
    }
    
    // Track known/trusted cells with location context
    internal val trustedCells = java.util.concurrent.ConcurrentHashMap<String, TrustedCellInfo>()
    
    // Track movement for context: newest location fix, by the fix's own time
    private val locationFixes = LocationFixTracker(LOCATION_STALENESS_THRESHOLD_MS)
    internal var lastAnyAnomalyTime: Long = 0L // Global cooldown for all anomalies

    // Downgrade chain tracking for IMSI catcher signature detection
    internal val downgradeHistory = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, String>>() // timestamp to network generation
    internal val maxDowngradeHistorySize = 20
    internal var lastOperator: String? = null

    // Stationary cell change pattern tracking for improved heuristics
    internal data class StationaryCellChangeEvent(
        val timestamp: Long,
        val fromCellId: Long?,
        val toCellId: Long?,
        val returnedToOriginal: Boolean = false
    )
    internal val stationaryCellChanges = java.util.concurrent.CopyOnWriteArrayList<StationaryCellChangeEvent>()
    internal val maxStationaryCellChangeHistory = 20
    // Neighbour list collapse / timing advance near zero (CellularMonitorRadioWatch.kt)
    internal val radioWatch = CellularNeighbourWatch()
    @Volatile internal var neighbourCollapseRuleEnabled = true
    @Volatile internal var timingAdvanceRuleEnabled = true
    @Volatile internal var pendingNeighbourCollapseReport = false
    @Volatile internal var pendingTimingAdvanceReport = false
    /** Registered for normal cellular service; null until the first ServiceState arrives. */
    @Volatile internal var normalCellularService: Boolean? = null

    internal val stationaryChangeWindowMs = 300_000L // 5 minute window for pattern analysis
    internal val quickReturnThresholdMs = 60_000L // If we return to original cell within 1 minute, likely network optimization

    // Callback for cell info changes
    @Suppress("DEPRECATION")
    private var phoneStateListener: PhoneStateListener? = null
    private var telephonyCallback: Any? = null // TelephonyCallback for API 31+

    // 5G NSA detection: In NSA mode, CellInfo only shows LTE anchor but TelephonyDisplayInfo shows 5G
    // This tracks the override network type from TelephonyDisplayInfo
    internal var displayInfoOverrideType: Int = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE
    
    data class CellSnapshot(
        val timestamp: Long,
        val cellId: Long?,  // Changed to Long for 5G NCI support (36-bit value)
        val lac: Int?, // Location Area Code (2G/3G)
        val tac: Int?, // Tracking Area Code (4G/5G)
        val mcc: String?,
        val mnc: String?,
        val signalStrength: Int, // dBm
        val networkType: Int,
        val latitude: Double?,
        val longitude: Double?,
        // Inputs of the neighbour / timing advance rules (CellularNeighbourWatch). Null when
        // not known, e.g. for snapshots replayed from a capture.
        val neighbourCount: Int? = null,   // non-serving cells of the serving technology
        val timingAdvance: Int? = null,    // LTE only, 0..1282
        val cellInfoAgeMs: Long? = null    // age of the CellInfo when the snapshot was taken
    )
    
    /** This snapshot as a scan-capture event at capture time [t] (ms since recording start). */
    internal fun CellSnapshot.toCaptureEvent(t: Long) = com.flockyou.capture.CaptureEvent.Cell(
        t = t, cellId = cellId, lac = lac, tac = tac, mcc = mcc, mnc = mnc,
        signalDbm = signalStrength, networkType = networkType
    )

    data class LocationSnapshot(
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double
    )
    
    data class TrustedCellInfo(
        val cellId: String,
        var seenCount: Int = 0,
        var firstSeen: Long = System.currentTimeMillis(),
        var lastSeen: Long = System.currentTimeMillis(),
        val locations: MutableList<Pair<Double, Double>> = mutableListOf(), // lat/lon pairs
        var operator: String? = null,
        var networkType: String? = null,
        // When seenCount was last incremented (sightings are counted per visit, not per
        // callback). elapsedRealtime, in memory only - not persisted.
        var lastCountedAt: Long = 0L
    )

    /**
     * Movement classification based on speed
     */
    enum class MovementType(val displayName: String, val maxSpeedKmh: Double) {
        STATIONARY("Stationary", 1.0),
        WALKING("Walking", 7.0),
        RUNNING("Running", 20.0),
        CYCLING("Cycling", 40.0),
        VEHICLE("Vehicle", 150.0),
        HIGH_SPEED_VEHICLE("High-Speed Vehicle", 350.0),
        IMPOSSIBLE("Impossible/Teleport", Double.MAX_VALUE)
    }

    /**
     * Encryption strength classification
     */
    enum class EncryptionStrength(val displayName: String, val description: String) {
        STRONG("Strong", "5G/LTE with modern encryption (AES-256)"),
        MODERATE("Moderate", "3G UMTS encryption (KASUMI)"),
        WEAK("Weak", "2G with A5/1 cipher (crackable)"),
        NONE("None/Broken", "2G with A5/0 or no encryption")
    }

    /**
     * Comprehensive analysis of cellular anomalies including IMSI catcher signatures
     */
    data class CellularAnomalyAnalysis(
        // IMSI Catcher Signature Detection
        val encryptionDowngradeChain: List<String>,    // ["5G", "4G", "3G", "2G"] sequence
        val downgradeWithSignalSpike: Boolean,         // Downgrade coincided with signal increase
        val downgradeWithNewTower: Boolean,            // Downgrade coincided with unknown tower
        val imsiCatcherScore: Int,                     // 0-100 composite IMSI catcher likelihood

        // Movement Analysis (Haversine)
        val distanceMeters: Double,                    // Distance from last position
        val speedKmh: Double,                          // Calculated speed
        val movementType: MovementType,                // Inferred movement type
        val impossibleSpeed: Boolean,                  // Speed exceeds physical possibility
        val timeBetweenSamplesMs: Long,               // Time between measurements

        // Cell Trust Analysis
        val cellTrustScore: Int,                       // 0-100 trust score
        val cellSeenCount: Int,                        // Times this cell has been seen
        val isInFamiliarArea: Boolean,                 // User is in known area
        val nearbyTrustedCells: Int,                   // Count of trusted cells in vicinity
        val cellAgeSeconds: Long,                      // How long cell has been in database

        // Encryption Assessment
        val currentEncryption: EncryptionStrength,
        val previousEncryption: EncryptionStrength?,
        val encryptionDowngraded: Boolean,
        val vulnerabilityNote: String?,

        // Network Context
        val networkGenerationChange: String?,          // e.g., "5G → 2G"
        val lacTacChanged: Boolean,
        val operatorChanged: Boolean,
        val isRoaming: Boolean,

        // Signal Analysis
        val signalDeltaDbm: Int,                       // Change in signal strength
        val signalSpikeDetected: Boolean,
        val currentSignalDbm: Int,
        val signalQuality: String,                     // "Excellent", "Good", "Fair", "Poor"

        // False Positive Heuristics
        val falsePositiveLikelihood: Float = 0f,       // 0-100%
        val fpIndicators: List<String> = emptyList(),
        // False when there was no fresh location fix, so movementType is a guess
        val movementKnown: Boolean = true,
        val isLikelyNormalHandoff: Boolean = false,    // Normal cell tower switching
        val isLikelyCarrierBehavior: Boolean = false,  // Known aggressive carrier handoff patterns
        val isLikelyEdgeCoverage: Boolean = false,     // User at edge of cell coverage
        val isLikely5gBeamSteering: Boolean = false    // 5G beam management causing handoffs
    )
    
    /**
     * Event types for the cellular timeline
     */
    enum class CellularEventType(val displayName: String, val emoji: String) {
        CELL_HANDOFF("Cell Handoff", "🔄"),
        // Generation went down, or the direction is unknown (one side reported no generation)
        NETWORK_CHANGE("Network Type Change", "📶"),
        NETWORK_UPGRADE("Network Upgrade", "⏫"),
        LAC_TAC_CHANGE("Location Area Change", "📍"),
        SIGNAL_CHANGE("Signal Change", "📊"),
        ENCRYPTION_DOWNGRADE("Encryption Downgrade", "🔓"),
        MONITORING_STARTED("Monitoring Started", "▶️"),
        MONITORING_STOPPED("Monitoring Stopped", "⏹️"),
        ANOMALY_DETECTED("Anomaly Detected", "⚠️"),
        NEW_CELL_DISCOVERED("New Cell Discovered", "🆕"),
        RETURNED_TO_TRUSTED("Returned to Trusted Cell", "✅")
    }
    
    /**
     * Timeline event for cellular activity
     */
    data class CellularEvent(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: CellularEventType,
        val title: String,
        val description: String,
        val cellId: String?,
        val networkType: String?,
        val signalStrength: Int?,
        val isAnomaly: Boolean = false,
        val threatLevel: ThreatLevel = ThreatLevel.INFO,
        // The user's location when the event happened (never a tower position)
        val latitude: Double? = null,
        val longitude: Double? = null,
        // Serving cell at the time of the event. All nullable with defaults: events restored
        // from older rows and Gson / IPC payloads of older builds simply leave them null.
        val mcc: String? = null,
        val mnc: String? = null,
        val lac: Int? = null,
        val tac: Int? = null,
        val pci: Int? = null,
        val arfcn: Int? = null,
        val band: String? = null,
        val operatorName: String? = null,
        val networkGeneration: String? = null,
        val previousCellId: String? = null,
        val previousNetworkGeneration: String? = null,
        val simSlot: Int? = null,
        val locationAccuracyM: Float? = null
    )
    
    data class CellularAnomaly(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: AnomalyType,
        val severity: ThreatLevel,
        val confidence: AnomalyConfidence,
        val description: String,
        val technicalDetails: String,
        // Long: a 5G NCI is 36 bits and does not fit an Int
        val cellId: Long?,
        val previousCellId: Long?,
        val signalStrength: Int,
        val previousSignalStrength: Int?,
        val networkType: String,
        val previousNetworkType: String?,
        val mccMnc: String?,
        val latitude: Double?,
        val longitude: Double?,
        val contributingFactors: List<String> = emptyList(),
        // Full heuristics analysis for LLM processing
        val analysis: CellularAnomalyAnalysis? = null
    )
    
    /**
     * Confidence level for anomaly - helps filter noise
     */
    enum class AnomalyConfidence(val displayName: String, val minFactors: Int) {
        LOW("Low - Possibly Normal", 1),
        MEDIUM("Medium - Suspicious", 2),
        HIGH("High - Likely Threat", 3),
        CRITICAL("Critical - Strong Indicators", 4)
    }
    
    /**
     * Anomaly types with calibrated base scores.
     *
     * SCORING PHILOSOPHY:
     * - Base scores represent the MINIMUM suspicion level for the anomaly type
     * - Additional factors ADD to the score (never exceed 100)
     * - Score determines severity: 90-100=CRITICAL, 70-89=HIGH, 50-69=MEDIUM, 30-49=LOW, 0-29=INFO
     *
     * IMPORTANT: Base scores are intentionally LOW for common events that need context.
     * A single cell change while stationary is common (network optimization).
     * Multiple cell changes, or changes combined with other factors, are suspicious.
     */
    enum class AnomalyType(
        val displayName: String,
        val baseScore: Int,
        val emoji: String,
        val requiresMultipleFactors: Boolean,
        val userFriendlyExplanation: String
    ) {
        SIGNAL_SPIKE("Sudden Signal Spike", 15, "📶", true,
            "Your phone's signal strength jumped unusually high, which can indicate a nearby fake cell tower broadcasting a strong signal to attract your phone."),
        CELL_TOWER_CHANGE("Cell Tower Change", 10, "🗼", true,
            "Your phone switched to a different cell tower. This is usually normal, but can be suspicious if combined with other indicators."),
        ENCRYPTION_DOWNGRADE("Encryption Downgrade", 60, "🔓", false,
            "Your phone was forced to use an older, weaker network (like 2G) that has known encryption vulnerabilities. IMSI catchers often force this downgrade to intercept communications."),
        SUSPICIOUS_NETWORK("Suspicious Network ID", 90, "⚠️", false,
            "Your phone connected to a network using test/invalid identifiers. Legitimate networks never use these codes. This is a strong indicator of surveillance equipment."),
        UNKNOWN_CELL_FAMILIAR_AREA("Unknown Cell in Familiar Area", 25, "❓", true,
            "A cell tower appeared in an area where you've been before, but this specific tower has never been seen. Could indicate a new legitimate tower or a temporary fake one."),
        RAPID_CELL_SWITCHING("Rapid Cell Switching", 20, "🔄", true,
            "Your phone is switching between cell towers more frequently than normal, which can indicate competing signals from surveillance equipment."),
        LAC_TAC_ANOMALY("Location Area Anomaly", 20, "📍", true,
            "The cell tower's location area code changed without actually changing towers. This is technically unusual and can indicate network manipulation."),
        STATIONARY_CELL_CHANGE("Cell Changed While Stationary", 15, "🚫", true,
            "Your phone switched towers even though you weren't moving. Single occurrences are often normal (network load balancing), but repeated changes are suspicious."),
        // Weak signals from public APIs (CellularNeighbourWatch); never above MEDIUM on their own
        NEIGHBOUR_LIST_COLLAPSE("Neighbour Cells Disappeared", 15, "📡", true,
            "Your phone normally sees several nearby cells but now reports none, although the cell it is using is strong. Fake cell towers often announce no neighbours so that phones stay on them. This can also be normal right next to a real tower or indoors."),
        TIMING_ADVANCE_NEAR_ZERO("Cell Unusually Close", 10, "📏", true,
            "The cell your phone is using is strong and reports a distance of at most about 150 metres, and it is not a cell this phone knows. That fits a portable cell placed close by. It can also be normal indoors or with a small cell nearby."),

        // ---- Privileged (system / OEM build) sources, raised by service/telephony/OemTelephonyMonitor.
        // These carry their own severity; they are not scored by the IMSI heuristics above.
        MODEM_NULL_CIPHER("Modem Reported Weak/No Encryption", 80, "🔓", false,
            "The phone's modem reported that the connection is using no encryption or a broken cipher. This comes from the modem itself rather than from guesswork."),
        IDENTIFIER_DISCLOSURE("Identity Sent Unencrypted", 40, "🪪", false,
            "The modem reported that a permanent identifier (IMSI or IMEI) was sent to the network without encryption. This happens occasionally on real networks, and is also how IMSI catchers collect identities."),
        REGISTRATION_REJECT("Suspicious Network Reject", 40, "⛔", false,
            "The network refused the phone's registration with a cause that can be used to push a phone off 4G/5G or deny it service. The same causes are sent to deactivated SIMs."),
        CELL_BARRING_ANOMALY("Cell Barring Anomaly", 20, "🚧", true,
            "The serving cell announced that normal services are barred. Usually congestion control or maintenance; noted because it can also be used to steer phones."),
        NETWORK_SCAN_FINDING("Network Scan Finding", 25, "🔎", true,
            "A scan of nearby cells run after an anomaly found something that supports it, such as a test network identifier or a 2G cell outshouting every modern cell."),
        SUSPICIOUS_EMERGENCY_ALERT("Suspicious Emergency Alert", 50, "🚨", false,
            "An emergency alert arrived with signs of not coming from your real network. Fake base stations can broadcast forged alerts.")
    }
    
    /**
     * Current cell tower status for UI display
     */
    data class CellStatus(
        val cellId: String,
        val lac: Int?,
        val tac: Int?,
        val mcc: String?,
        val mnc: String?,
        val operator: String?,
        val networkType: String,
        val networkGeneration: String,
        val signalStrength: Int,
        val signalBars: Int,
        val isTrustedCell: Boolean,
        val trustScore: Int, // 0-100
        val isRoaming: Boolean,
        val latitude: Double?,
        val longitude: Double?,
        // Radio details of the serving cell (see ServingRadio); null when the modem does not report them
        val pci: Int? = null,
        val arfcn: Int? = null,
        val arfcnKind: String? = null,
        val bands: String? = null,
        val bandwidthKhz: Int? = null,
        val rsrp: Int? = null,
        val rsrq: Int? = null,
        val sinr: Int? = null,
        val timingAdvance: Int? = null,
        val asu: Int? = null,
        val encryption: String? = null,
        val simSlot: Int? = null
    )
    
    /**
     * Record of a seen cell tower for history
     */
    data class SeenCellTower(
        val cellId: String,
        val lac: Int?,
        val tac: Int?,
        val mcc: String?,
        val mnc: String?,
        val operator: String?,
        val networkType: String,
        val networkGeneration: String,
        val firstSeen: Long,
        val lastSeen: Long,
        val seenCount: Int,
        val minSignal: Int,
        val maxSignal: Int,
        val lastSignal: Int,
        val latitude: Double?,
        val longitude: Double?,
        val isTrusted: Boolean,
        // Radio details of the last sighting (same columns as SeenCellTowerEntity v12)
        val pci: Int? = null,
        val psc: Int? = null,
        val arfcn: Int? = null,
        val arfcnKind: String? = null,
        val bands: String? = null,
        val bandwidthKhz: Int? = null,
        val simSlot: Int? = null,
        val subscriptionId: Int? = null,
        val lastRsrp: Int? = null,
        val lastRsrq: Int? = null,
        val lastSinr: Int? = null,
        val lastTimingAdvance: Int? = null,
        val encryption: String? = null,
        val rat: String? = null
    )
    
    // Cell tower history flow
    internal val _seenCellTowers = MutableStateFlow<List<SeenCellTower>>(emptyList())
    val seenCellTowers: StateFlow<List<SeenCellTower>> = _seenCellTowers.asStateFlow()
    
    internal val seenCellTowerMap = java.util.concurrent.ConcurrentHashMap<String, SeenCellTower>()
    
    fun startMonitoring() {
        if (isMonitoring) return

        if (!hasPermissions()) {
            Log.w(TAG, "Missing required permissions for cellular monitoring")
            publishPermissionMissingReport()
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_CELLULAR,
                "Missing required cellular permissions (phone state and precise location)",
                recoverable = false
            )
            return
        }

        isMonitoring = true
        Log.d(TAG, "Starting cellular monitoring")

        // Add timeline event
        addTimelineEvent(
            type = CellularEventType.MONITORING_STARTED,
            title = "Cellular Monitoring Started",
            description = "Now monitoring for IMSI catcher indicators"
        )

        try {
            registerCellListener()
            errorCallback?.onDetectorStarted(DetectorHealthStatus.DETECTOR_CELLULAR)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register cell listener", e)
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_CELLULAR,
                "Failed to register cell listener: ${e.message}",
                recoverable = true
            )
        }

        // Load the persisted baseline, then judge the serving cell. Cell callbacks that
        // arrive in between are held by baselineGate and replayed in order.
        loadPersistedData { takeInitialSnapshot() }

        // Privileged extras (no-op without system/OEM privileges)
        try {
            oemTelephonyMonitor.start(persistenceScope)
        } catch (e: Exception) {
            Log.w(TAG, "OEM telephony monitor failed to start", e)
        }
    }

    private fun takeInitialSnapshot() {
        // A held callback snapshot has already been processed, or monitoring was stopped
        if (!isMonitoring || lastKnownCell != null) return
        try {
            takeCellSnapshot()?.let { snapshot ->
                synchronized(cellHistoryLock) {
                    cellHistory.add(snapshot)
                }
                lastKnownCell = snapshot

                // Mark initial cell as potentially trusted
                snapshot.cellId?.let { cellId ->
                    val info = getOrCreateTrustedCellInfo(cellId.toString()).apply {
                        seenCount++
                        lastSeen = System.currentTimeMillis()
                        lastCountedAt = elapsedClock()
                        snapshot.latitude?.let { lat ->
                            snapshot.longitude?.let { lon ->
                                if (locations.size < 10) locations.add(lat to lon)
                            }
                        }
                    }
                    persistTrustedCell(cellId.toString(), info)
                }
                updateSeenCellTower(snapshot)
                updateCellStatus(snapshot)
                errorCallback?.onScanSuccess(DetectorHealthStatus.DETECTOR_CELLULAR)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error taking initial cell snapshot", e)
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_CELLULAR,
                "Error taking cell snapshot: ${e.message}",
                recoverable = true
            )
        }
    }

    fun stopMonitoring() {
        isMonitoring = false
        try {
            oemTelephonyMonitor.stop()
        } catch (e: Exception) {
            Log.w(TAG, "OEM telephony monitor failed to stop", e)
        }
        try {
            unregisterCellListener()
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering cell listener", e)
        }

        addTimelineEvent(
            type = CellularEventType.MONITORING_STOPPED,
            title = "Cellular Monitoring Stopped",
            description = "IMSI catcher detection paused"
        )

        servingRadio = null
        processingCell = null
        _cellInfoReport.value = null

        errorCallback?.onDetectorStopped(DetectorHealthStatus.DETECTOR_CELLULAR)
        Log.d(TAG, "Stopped cellular monitoring")
    }

    /**
     * Update scan timing configuration.
     * @param intervalSeconds Cooldown time between anomaly reports (1-30 seconds)
     */
    fun updateScanTiming(intervalSeconds: Int) {
        minAnomalyIntervalMs = (intervalSeconds.coerceIn(1, 30) * 1000L)
        globalAnomalyCooldownMs = (intervalSeconds.coerceIn(1, 30) * 500L) // Half the min interval
        Log.d(TAG, "Updated anomaly cooldown: min=${minAnomalyIntervalMs}ms, global=${globalAnomalyCooldownMs}ms")
    }

    /**
     * Update the current location.
     *
     * @param fixElapsedRealtimeMs when the fix was taken, on the elapsedRealtime clock
     *   (Location.elapsedRealtimeNanos / 1e6). The caller re-pushes its cached fix
     *   periodically; a re-push of the same fix does not make it fresh again.
     */
    fun updateLocation(latitude: Double, longitude: Double, fixElapsedRealtimeMs: Long, accuracyM: Float? = null) {
        locationFixes.update(latitude, longitude, fixElapsedRealtimeMs)
        currentLatitude = latitude
        currentLongitude = longitude
        currentLocationAccuracyM = accuracyM
    }

    /**
     * Check if we have recent location data to reliably determine movement state.
     * If location data is stale, we cannot confidently say the user is stationary.
     */
    internal fun hasRecentLocationData(): Boolean = locationFixes.isFresh(elapsedClock())

    /**
     * Append an anomaly and keep the list bounded: the oldest anomalies the consumer has
     * already handled are dropped first; unhandled ones are kept (see [trimAnomalyList]).
     */
    internal fun addDetectedAnomaly(anomaly: CellularAnomaly) {
        synchronized(anomalyListLock) {
            detectedAnomalies.add(anomaly)
            if (detectedAnomalies.size > MAX_DETECTED_ANOMALIES) {
                val kept = trimAnomalyList(
                    detectedAnomalies, MAX_DETECTED_ANOMALIES, ANOMALY_LIST_HARD_LIMIT
                ) { it.id in handledAnomalyIds }
                detectedAnomalies.clear()
                detectedAnomalies.addAll(kept)
                val keptIds = kept.map { it.id }.toSet()
                handledAnomalyIds.retainAll(keptIds)
                restoredAnomalyIds.retainAll(keptIds)
            }
            _anomalies.value = detectedAnomalies.toList()
        }
    }

    /**
     * Called by the consumer once an anomaly has been evaluated for good (reported or
     * rejected). Only handled anomalies are trimmed from the bounded list.
     */
    fun markAnomalyHandled(id: String) {
        handledAnomalyIds.add(id)
    }

    fun clearAnomalies() {
        synchronized(anomalyListLock) {
            detectedAnomalies.clear()
            handledAnomalyIds.clear()
            restoredAnomalyIds.clear()
            _anomalies.value = emptyList()
        }
    }

    /**
     * Put anomalies rebuilt from stored detections (CellularAnomalyRestore) back into the
     * list after a process restart. They count as handled: the consumer must not store,
     * broadcast or alert them again ([isRestoredAnomaly]).
     */
    internal fun restoreAnomalies(restored: List<CellularAnomaly>) {
        if (restored.isEmpty()) return
        synchronized(anomalyListLock) {
            val liveIds = detectedAnomalies.map { it.id }.toSet()
            val added = restored.filter { it.id !in liveIds }
            if (added.isEmpty()) return
            added.forEach {
                restoredAnomalyIds.add(it.id)
                handledAnomalyIds.add(it.id)
            }
            val merged = (added + detectedAnomalies).sortedBy { it.timestamp }
            detectedAnomalies.clear()
            detectedAnomalies.addAll(merged)
            _anomalies.value = detectedAnomalies.toList()
        }
    }

    /** True for an anomaly that was rebuilt from a stored detection, not detected in this process. */
    fun isRestoredAnomaly(id: String): Boolean = id in restoredAnomalyIds

    /**
     * Clear the user-visible cell tower history and timeline, in memory and in the database
     * (otherwise it reloads at the next start). Trusted cells are kept - they are the learned
     * baseline the detection relies on, and are wiped only through [clearPersistedData].
     */
    fun clearHistory() {
        synchronized(cellHistoryLock) {
            cellHistory.clear()
        }
        seenCellTowerMap.clear()
        _seenCellTowers.value = emptyList()
        eventHistory.clear()
        _cellularEvents.value = emptyList()
        downgradeHistory.clear()
        lastOperator = null
        lastSightings.clear()
        lastSightingCellId = null
        persistenceScope.launch {
            try {
                cellularDao.deleteAllSeenCellTowers()
                cellularDao.deleteAllCellularEvents()
                deletePersistedSightings()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear persisted cell tower history", e)
            }
        }
    }
    
    fun destroy() {
        stopMonitoring()
        cancelPersistence()
        clearSensitiveData()
    }

    /**
     * Clear all sensitive cellular data from memory.
     * Call this when:
     * - User locks the app
     * - App goes to background (if configured)
     * - Service is being destroyed
     *
     * This helps protect sensitive location and cellular network data from
     * memory-based attacks.
     */
    fun clearSensitiveData() {
        // Memory only. The trusted-cell database is the learned baseline and is wiped
        // separately through clearPersistedData() (ephemeral mode, nuke).

        // Clear anomaly data
        clearAnomalies()

        // Clear cell history
        synchronized(cellHistoryLock) {
            cellHistory.clear()
        }
        lastKnownCell = null

        // Clear event history
        eventHistory.clear()
        _cellularEvents.value = emptyList()

        // Clear trusted cells (contains location correlations)
        trustedCells.clear()

        // Clear seen cell towers
        seenCellTowerMap.clear()
        _seenCellTowers.value = emptyList()

        // Clear location tracking
        locationFixes.clear()
        currentLatitude = null
        currentLongitude = null

        // Clear downgrade tracking
        downgradeHistory.clear()
        lastOperator = null

        // Clear stationary cell change tracking
        stationaryCellChanges.clear()
        resetRadioWatch()

        // Clear status and radio details
        _cellStatus.value = null
        servingRadio = null
        processingCell = null
        _cellInfoReport.value = null
        lastModemCipherReport = null
        currentLocationAccuracyM = null
        lastSightings.clear()
        lastSightingCellId = null

        // Clear anomaly timestamps
        lastAnomalyTimes.clear()
        lastAnyAnomalyTime = 0L

        Log.d(TAG, "Cleared all sensitive cellular data from memory")
    }

    internal fun hasPermissions(): Boolean {
        // Cell info (CellInfoListener, allCellInfo) needs fine location as well as phone state
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }
    
    private fun registerCellListener() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // API 31+ uses TelephonyCallback with DisplayInfoListener for 5G NSA detection
            try {
                val callback = object : TelephonyCallback(),
                    TelephonyCallback.CellInfoListener,
                    TelephonyCallback.ServiceStateListener,
                    TelephonyCallback.DisplayInfoListener {
                    override fun onServiceStateChanged(serviceState: ServiceState) {
                        onServiceStateForRadioWatch(serviceState)
                    }

                    override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) {
                        processCellInfoChange(cellInfo)
                    }

                    override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                        // Track the override type for 5G NSA detection
                        // In 5G NSA mode, CellInfo shows LTE but DisplayInfo shows NR_NSA
                        displayInfoOverrideType = telephonyDisplayInfo.overrideNetworkType
                        Log.d(TAG, "DisplayInfo changed: override=${getOverrideTypeName(displayInfoOverrideType)}")

                        // Re-update cell status if we have a current snapshot to reflect 5G NSA
                        lastKnownCell?.let { updateCellStatus(it) }
                    }
                }
                telephonyManager.registerTelephonyCallback(
                    context.mainExecutor,
                    callback
                )
                telephonyCallback = callback
            } catch (e: SecurityException) {
                // Rethrow so startMonitoring reports the failure instead of showing "active"
                Log.e(TAG, "Security exception registering callback", e)
                throw e
            }
        } else {
            // Legacy PhoneStateListener
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in API 31")
                override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) {
                    cellInfo?.let { processCellInfoChange(it) }
                }

                @Deprecated("Deprecated in API 31")
                override fun onServiceStateChanged(serviceState: ServiceState?) {
                    onServiceStateForRadioWatch(serviceState)
                }
            }
            @Suppress("DEPRECATION")
            telephonyManager.listen(
                listener,
                PhoneStateListener.LISTEN_CELL_INFO or PhoneStateListener.LISTEN_SERVICE_STATE
            )
            phoneStateListener = listener
        }
    }
    
    private fun unregisterCellListener() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (telephonyCallback as? TelephonyCallback)?.let {
                    telephonyManager.unregisterTelephonyCallback(it)
                }
            } else {
                @Suppress("DEPRECATION")
                phoneStateListener?.let {
                    telephonyManager.listen(it, PhoneStateListener.LISTEN_NONE)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering cell listener", e)
        }
    }
    
    private fun processCellInfoChange(cellInfoList: List<CellInfo>) {
        if (!isMonitoring) return

        publishCellInfoReport(cellInfoList)
        val snapshot = extractCellSnapshot(cellInfoList) ?: run {
            // No registered cell (airplane mode, no SIM, no coverage): earlier neighbour and
            // timing advance observations no longer describe the situation
            resetRadioWatch()
            return
        }
        // Scan capture tap (capture/ScanCaptureRecorder): one volatile read when not recording
        com.flockyou.capture.CaptureTaps.recorder?.record { t -> snapshot.toCaptureEvent(t) }
        processSnapshot(snapshot)
    }

    /**
     * Replay-only session (capture/ServiceCaptureController): a separate instance that never
     * registers a telephony listener and never touches the cellular database, so replayed
     * cells cannot become "trusted" towers of the live monitor. [clock] supplies capture time.
     */
    internal fun beginReplaySession(clock: () -> Long) {
        ephemeralModeEnabled = true // direct: setEphemeralMode() would wipe the persisted data
        isDataLoaded = true
        baselineGate.open()
        elapsedClock = clock
        isMonitoring = true
    }

    /** Run one serving-cell snapshot through the tracking and anomaly analysis. */
    internal fun processSnapshot(snapshot: CellSnapshot) {
        if (!isMonitoring) return
        // Not before the persisted baseline is loaded: held and replayed by openBaselineGate()
        if (!baselineGate.offer(snapshot)) return
        val previous = lastKnownCell
        processingCell = snapshot

        // Always update history - synchronized for thread safety
        synchronized(cellHistoryLock) {
            cellHistory.add(snapshot)
            while (cellHistory.size > CELL_HISTORY_SIZE) {
                cellHistory.removeAt(0)
            }
        }
        
        // Update seen cell towers
        updateSeenCellTower(snapshot)
        
        // Update trusted cell info
        snapshot.cellId?.let { cellId ->
            val cellIdStr = cellId.toString()
            val trusted = getOrCreateTrustedCellInfo(cellIdStr)
            // Count a sighting once per visit (arrival on the cell, or every
            // TRUSTED_CELL_RECOUNT_INTERVAL_MS while camped on it). onCellInfoChanged also
            // fires on plain signal updates, which would otherwise make a brand-new
            // (possibly rogue) cell "trusted" within seconds.
            val nowMs = System.currentTimeMillis()
            val elapsedNow = elapsedClock()
            val arrivedOnCell = previous == null || previous.cellId != cellId
            if (arrivedOnCell || elapsedNow - trusted.lastCountedAt >= TRUSTED_CELL_RECOUNT_INTERVAL_MS) {
                trusted.seenCount++
                trusted.lastCountedAt = elapsedNow
            }
            trusted.lastSeen = nowMs
            trusted.operator = telephonyManager.networkOperatorName
            trusted.networkType = getNetworkTypeName(snapshot.networkType)
            snapshot.latitude?.let { lat ->
                snapshot.longitude?.let { lon ->
                    if (trusted.locations.size < 10) {
                        trusted.locations.add(lat to lon)
                    }
                }
            }
            // Persist trusted cell update
            persistTrustedCell(cellIdStr, trusted)
        }

        // Update current status
        updateCellStatus(snapshot)

        // Neighbour list / timing advance rules; their verdict is read by the analysis below
        feedRadioWatch(snapshot)
        
        // Sighting history (user location per cell over time); nothing on disk in ephemeral mode
        recordSightingIfDue(snapshot)

        // Generation and location-area transitions (timeline only; scoring is unchanged)
        if (previous != null) {
            recordTransitionEvents(previous, snapshot)
        }

        // Analyze for anomalies with improved heuristics
        if (previous != null) {
            analyzeForAnomaliesImproved(previous, snapshot)
        }
        
        lastKnownCell = snapshot
        processingCell = null
    }
    
    internal fun addTimelineEvent(
        type: CellularEventType,
        title: String,
        description: String,
        cellId: String? = null,
        networkType: String? = null,
        signalStrength: Int? = null,
        isAnomaly: Boolean = false,
        threatLevel: ThreatLevel = ThreatLevel.INFO,
        previousCellId: String? = null,
        previousNetworkGeneration: String? = null
    ) {
        val event = withServingCellContext(
            CellularEvent(
                type = type,
                title = title,
                description = description,
                cellId = cellId,
                networkType = networkType,
                signalStrength = signalStrength,
                isAnomaly = isAnomaly,
                threatLevel = threatLevel,
                latitude = currentLatitude,
                longitude = currentLongitude,
                locationAccuracyM = currentLocationAccuracyM
            ),
            previousCellId,
            previousNetworkGeneration
        )
        
        eventHistory.add(0, event) // Add to beginning
        if (eventHistory.size > maxEventHistory) {
            eventHistory.removeAt(eventHistory.size - 1)
        }
        _cellularEvents.value = eventHistory.toList()

        // Persist the event
        persistCellularEvent(event)
    }

    internal fun publishEventHistory() {
        _cellularEvents.value = eventHistory.toList()
    }

    internal fun getOrCreateTrustedCellInfo(cellId: String): TrustedCellInfo {
        return trustedCells.computeIfAbsent(cellId) { TrustedCellInfo(cellId = it) }
    }
    
    internal fun isCellTrusted(cellId: String?): Boolean {
        if (cellId == null) return false
        val info = trustedCells[cellId] ?: return false
        return info.seenCount >= trustedCellThreshold
    }
    
    // ==================== STATIONARY CELL CHANGE PATTERN ANALYSIS ====================

    /**
     * Result of analyzing stationary cell change patterns.
     */
    internal data class StationaryCellPatternResult(
        val recentChangesCount: Int,           // Number of changes in tracking window
        val isQuickReturn: Boolean,            // Changed and quickly returned to original
        val isOscillating: Boolean,            // Bouncing between same 2-3 cells
        val uniqueCellsCount: Int,             // Number of unique cells seen recently
        val timeSinceFirstChange: Long         // Time since first change in window
    )

    // ==================== RICH DESCRIPTION GENERATION ====================

    // ==================== ENRICHMENT ANALYSIS FUNCTIONS ====================

    /**
     * Convert a cellular anomaly to a Detection for storage
     */
    fun anomalyToDetection(anomaly: CellularAnomaly): Detection {
        val detectionMethod = when (anomaly.type) {
            AnomalyType.ENCRYPTION_DOWNGRADE -> DetectionMethod.CELL_ENCRYPTION_DOWNGRADE
            AnomalyType.SUSPICIOUS_NETWORK -> DetectionMethod.CELL_SUSPICIOUS_NETWORK
            AnomalyType.CELL_TOWER_CHANGE -> DetectionMethod.CELL_TOWER_CHANGE
            AnomalyType.STATIONARY_CELL_CHANGE -> DetectionMethod.CELL_TOWER_CHANGE
            AnomalyType.RAPID_CELL_SWITCHING -> DetectionMethod.CELL_RAPID_SWITCHING
            AnomalyType.SIGNAL_SPIKE -> DetectionMethod.CELL_SIGNAL_ANOMALY
            AnomalyType.LAC_TAC_ANOMALY -> DetectionMethod.CELL_LAC_TAC_ANOMALY
            AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> DetectionMethod.CELL_TOWER_CHANGE
            AnomalyType.NEIGHBOUR_LIST_COLLAPSE -> DetectionMethod.CELL_NEIGHBOUR_COLLAPSE
            AnomalyType.TIMING_ADVANCE_NEAR_ZERO -> DetectionMethod.CELL_TIMING_ADVANCE_NEAR_ZERO
            AnomalyType.MODEM_NULL_CIPHER -> DetectionMethod.CELL_MODEM_NULL_CIPHER
            AnomalyType.IDENTIFIER_DISCLOSURE -> DetectionMethod.CELL_IDENTIFIER_DISCLOSURE
            AnomalyType.REGISTRATION_REJECT -> DetectionMethod.CELL_REGISTRATION_REJECT
            AnomalyType.CELL_BARRING_ANOMALY -> DetectionMethod.CELL_BARRING_ANOMALY
            AnomalyType.NETWORK_SCAN_FINDING -> DetectionMethod.CELL_NETWORK_SCAN_FINDING
            AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> DetectionMethod.CELL_FAKE_EMERGENCY_ALERT
        }
        
        val deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}"
        
        return Detection(
            deviceType = DeviceType.STINGRAY_IMSI,
            protocol = DetectionProtocol.CELLULAR,
            detectionMethod = detectionMethod,
            deviceName = deviceName,
            macAddress = null,
            ssid = null,
            rssi = anomaly.signalStrength,
            signalStrength = cellularDbmToSignalStrength(anomaly.signalStrength),
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            threatLevel = anomaly.severity,
            threatScore = when (anomaly.confidence) {
                AnomalyConfidence.CRITICAL -> 95
                AnomalyConfidence.HIGH -> 75
                AnomalyConfidence.MEDIUM -> 50
                AnomalyConfidence.LOW -> 25
            },
            manufacturer = "Cell: ${anomaly.cellId ?: "Unknown"}",
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = anomaly.contributingFactors.joinToString(", "),
            detectionSource = com.flockyou.data.model.DetectionSource.CELLULAR
        )
    }

    // ==================== Persistence ====================

    /**
     * Load persisted cellular data (trusted cells, seen towers, timeline, anomaly list) from
     * the database, once per process. [onReady] runs on the callback thread when the baseline
     * is in memory, or when the load failed or timed out: detection then starts without the
     * baseline instead of not at all.
     */
    fun loadPersistedData(onReady: (() -> Unit)? = null) {
        val runNow = synchronized(baselineLoadLock) {
            when {
                // Ephemeral mode keeps nothing on disk: nothing to wait for
                isDataLoaded || ephemeralModeEnabled -> {
                    isDataLoaded = true
                    true
                }
                else -> {
                    onReady?.let { baselineReadyActions.add(it) }
                    if (baselineLoadJob?.isActive != true) {
                        baselineLoadJob = persistenceScope.launch {
                            try {
                                val loaded = withTimeoutOrNull(BASELINE_LOAD_TIMEOUT_MS) {
                                    loadBaselineFromDatabase()
                                    true
                                }
                                if (loaded == null) Log.w(TAG, "Loading persisted cellular data timed out; starting without it")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed to load persisted cellular data", e)
                            } finally {
                                runOnCallbackThread(Runnable { openBaselineGate() })
                            }
                        }
                    }
                    false
                }
            }
        }
        if (runNow) {
            openBaselineGate()
            onReady?.invoke()
        }
    }

    /** Replay the snapshots held during the load, then run the waiting start actions. */
    private fun openBaselineGate() {
        val (held, actions) = synchronized(baselineLoadLock) {
            val waiting = baselineReadyActions.toList()
            baselineReadyActions.clear()
            baselineGate.open() to waiting
        }
        held.forEach { processSnapshot(it) }
        actions.forEach { it() }
    }

    /**
     * Clear all persisted cellular data.
     */
    fun clearPersistedData() {
        persistenceScope.launch {
            try {
                cellularDao.deleteAllSeenCellTowers()
                cellularDao.deleteAllTrustedCells()
                cellularDao.deleteAllCellularEvents()
                deletePersistedSightings()
                Log.d(TAG, "Cleared all persisted cellular data")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear persisted cellular data", e)
            }
        }
    }

    // ==================== Entity Conversions ====================

    /**
     * Cancel persistence operations on cleanup.
     */
    fun cancelPersistence() {
        persistenceScope.cancel()
    }
}
