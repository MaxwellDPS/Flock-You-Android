package com.flockyou.monitoring

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoNr
import android.telephony.CellSignalStrengthNr
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.telephony.SignalStrength as TelephonySignalStrength
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.SignalStrength as DetectionSignalStrength
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.Instant
import java.time.Duration

/**
 * SatelliteMonitor - Detects and monitors satellite connectivity for surveillance detection
 *
 * Supports:
 * - T-Mobile Starlink Direct to Cell (3GPP Release 17, launched July 2025)
 * - Skylo NTN (Pixel 9/10 Satellite SOS)
 * - Generic NB-IoT NTN and NR-NTN detection
 *
 * Surveillance Detection Heuristics:
 * - Unexpected satellite connections in covered areas
 * - Forced network handoffs to satellite
 * - Unusual NTN parameters suggesting IMSI catcher activity
 * - Satellite connection when terrestrial coverage is available
 *
 * == NTN Service Allowlisting ==
 *
 * This monitor identifies and tracks known legitimate NTN services via detectProvider()
 * and detectSatelliteConnectionType(). Known providers are assigned specific
 * SatelliteProvider and SatelliteConnectionType values rather than UNKNOWN:
 *
 * - T-Mobile Starlink: SatelliteConnectionType.T_MOBILE_STARLINK
 *   Identified by STARLINK_NETWORK_NAMES and T-Mobile PLMNs + NTN indicators
 * - Skylo NTN: SatelliteConnectionType.SKYLO_NTN
 *   Identified by SKYLO_NETWORK_NAMES
 * - Generic 3GPP NTN: SatelliteConnectionType.GENERIC_NTN
 *   For known carriers (AT&T/AST SpaceMobile) on NTN-indicator PLMNs
 *
 * UNKNOWN_SATELLITE_NETWORK is raised only for a session known solely by a generic
 * operator-name token with no identifiable provider. A session the platform confirms
 * (explicit NTN registration flag or SatelliteManager modem link) is not flagged just
 * because its provider cannot be named.
 *
 * Legitimate services still emit SATELLITE_SWITCHOVER (INFO) on every connection
 * for the monitor's own history (the detection handler does not store it). Higher-severity anomalies (UNEXPECTED_SATELLITE, FORCED_HANDOFF,
 * etc.) fire only when contextual indicators suggest the connection is abnormal for
 * the environment (e.g., good terrestrial signal available, urban area, rapid switching).
 *
 * == Rate Limiting ==
 *
 * - periodicCheckIntervalMs: default 3s, configurable 5-60s via updateScanTiming()
 * - anomalyDetectionIntervalMs: runs at 2x the periodic check interval (default 5s)
 * - Connection-based anomalies fire only on state transitions (not repeated while
 *   connected), providing implicit deduplication
 * - RAPID_SATELLITE_SWITCHING uses a 60-second sliding window over connectionHistory
 *   and triggers at 3+ events
 * - connectionHistory is capped at 1000 entries to bound memory usage
 *
 * == Android API Usage ==
 *
 * Primary detection path (API 31+/Android 12):
 *   TelephonyCallback.DisplayInfoListener -> handleDisplayInfoChange()
 *   TelephonyCallback.ServiceStateListener -> handleServiceStateChange()
 *   TelephonyCallback.SignalStrengthsListener -> handleSignalStrengthChange()
 *
 * ServiceState NTN detection (API 30+/Android 11):
 *   ServiceState.getNetworkRegistrationInfoList() is checked for NTN keywords
 *   in the registration info toString() output, plus NRARFCN NTN band validation
 *
 * SatelliteManager (API 34+/Android 14, reflection-based):
 *   requestIsEnabled(), requestIsProvisioned(), requestIsSupported()
 *   registerForModemStateChanged() / NTN signal strength / provisioning / enablement
 *   listeners via SatelliteManagerBridge (needs SATELLITE_COMMUNICATION; a live modem link
 *   is treated as authoritative in applySatelliteDetermination())
 *   requestNtnSignalStrength() (API 35+/Android 15)
 *
 * CellInfoNr extraction:
 *   CellIdentityNr.getNrarfcn() for NTN band identification
 *   CellSignalStrengthNr for ssRSRP/ssRSRQ/ssSINR measurements
 *
 * Network RTT measurement:
 *   Not performed. An earlier version timed HTTPS HEAD requests to third-party
 *   hosts every analysis cycle. That sent traffic off-device (privacy invariant),
 *   was not bound to the cellular network, and measured DNS + TCP + TLS + HTTP
 *   rather than the radio round trip, so it could not tell LEO from GEO. Android
 *   exposes no on-device radio RTT for NTN links, so measuredRttMs stays null.
 */
class SatelliteMonitor(
    internal val context: Context,
    internal val errorCallback: com.flockyou.service.DetectorCallback? = null
) {
    
    companion object {
        internal const val TAG = "SatelliteMonitor"

        // T-Mobile Starlink Network Identifiers (launched July 2025)
        val STARLINK_NETWORK_NAMES = setOf(
            "T-Mobile SpaceX",
            "T-Sat+Starlink",
            "Starlink",
            "T-Satellite",
            "T-SAT",
            "TSAT",
            "TMO SAT",
            "SpaceX"
        )
        
        // Skylo NTN Network Identifiers (Pixel 9/10)
        val SKYLO_NETWORK_NAMES = setOf(
            "Skylo",
            "Skylo NTN",
            "Satellite SOS"
        )
        
        // Generic Satellite Indicators
        val SATELLITE_NETWORK_INDICATORS = setOf(
            "SAT",
            "Satellite",
            "NTN",
            "D2D"  // Direct to Device
        )
        
        // 3GPP Release 17 NTN Bands
        object NTNBands {
            // L-band (n253-n255)
            val L_BAND_LOW = 1525  // MHz - Downlink start
            val L_BAND_HIGH = 1559 // MHz - Downlink end
            val L_BAND_UL_LOW = 1626 // MHz - Uplink start
            val L_BAND_UL_HIGH = 1660 // MHz - Uplink end

            // S-band (n256)
            val S_BAND_LOW = 1980  // MHz
            val S_BAND_HIGH = 2010 // MHz
            val S_BAND_UL_LOW = 2170 // MHz
            val S_BAND_UL_HIGH = 2200 // MHz

            // NR-ARFCN ranges for the NTN downlink bands (3GPP TS 38.101-5).
            // Below 3 GHz the global raster is 5 kHz (TS 38.104 section 5.4.2.1), so
            // N_REF = F_REF[MHz] / 0.005 = F_REF[MHz] * 200:
            //   n253 DL 1518.0-1525.0 MHz -> 303600-305000
            //   n255 DL 1525.0-1559.0 MHz -> 305000-311800
            //   n256 DL 2170.0-2200.0 MHz -> 434000-440000
            //   n254 DL 2483.5-2500.0 MHz -> 496700-500000
            // (The previous 422000-434000 "L-band" range is 2110-2170 MHz, i.e. the
            // terrestrial n1/n66 downlink.)
            // These ranges overlap terrestrial bands (n24, n65/n66, n53/n41), so an ARFCN
            // inside them is consistent with NTN but never proves it on its own.
            val NRARFCN_NTN_L_BAND_LOW = 303600
            val NRARFCN_NTN_L_BAND_HIGH = 311800
            val NRARFCN_NTN_S_BAND_LOW = 434000
            val NRARFCN_NTN_S_BAND_HIGH = 440000
            val NRARFCN_NTN_N254_LOW = 496700
            val NRARFCN_NTN_N254_HIGH = 500000

            // Check if frequency is in NTN band
            fun isNTNFrequency(freqMHz: Int): Boolean {
                return (freqMHz in L_BAND_LOW..L_BAND_HIGH) ||
                       (freqMHz in L_BAND_UL_LOW..L_BAND_UL_HIGH) ||
                       (freqMHz in S_BAND_LOW..S_BAND_HIGH) ||
                       (freqMHz in S_BAND_UL_LOW..S_BAND_UL_HIGH)
            }

            /**
             * Check if NR ARFCN is within valid NTN band ranges
             */
            fun isValidNtnArfcn(nrarfcn: Int): Boolean {
                return nrarfcn in NRARFCN_NTN_L_BAND_LOW..NRARFCN_NTN_L_BAND_HIGH ||
                       nrarfcn in NRARFCN_NTN_S_BAND_LOW..NRARFCN_NTN_S_BAND_HIGH ||
                       nrarfcn in NRARFCN_NTN_N254_LOW..NRARFCN_NTN_N254_HIGH
            }

            /**
             * Get band name from NRARFCN
             */
            fun getNtnBandFromArfcn(nrarfcn: Int): String? {
                return when (nrarfcn) {
                    in NRARFCN_NTN_L_BAND_LOW..NRARFCN_NTN_L_BAND_HIGH -> "L-band (n253/n255)"
                    in NRARFCN_NTN_S_BAND_LOW..NRARFCN_NTN_S_BAND_HIGH -> "S-band (n256)"
                    in NRARFCN_NTN_N254_LOW..NRARFCN_NTN_N254_HIGH -> "S-band (n254)"
                    else -> null
                }
            }
        }

        // ====================================================================
        // Comprehensive Detection Thresholds and Constants
        // ====================================================================

        object DetectionThresholds {
            // Timing thresholds
            const val MIN_SATELLITE_RTT_MS = 15          // Anything faster is spoofed
            const val LEO_RTT_MAX_MS = 100               // LEO upper bound
            const val MEO_RTT_MAX_MS = 200               // MEO upper bound
            const val GEO_RTT_MAX_MS = 700               // GEO upper bound
            const val MAX_LEO_PASS_DURATION_MS = 15 * 60 * 1000L  // 15 minutes
            const val MIN_HANDOVER_INTERVAL_MS = 30_000  // 30 seconds minimum between handovers
            const val TIMING_ADVANCE_MIN_SATELLITE_KM = 200.0  // Min distance for satellite

            // Signal thresholds
            const val NTN_SIGNAL_MAX_DBM = -80           // Too strong for satellite
            const val NTN_SIGNAL_MIN_DBM = -140          // Too weak to be real
            const val NTN_EXPECTED_RSRP_MIN = -130       // Expected RSRP range
            const val NTN_EXPECTED_RSRP_MAX = -100
            const val MAX_NTN_BANDWIDTH_MHZ = 30         // Max NTN channel bandwidth
            val VALID_SCS_NTN = setOf(15, 30)            // Valid subcarrier spacing kHz

            // Doppler thresholds for LEO (~7.5 km/s velocity)
            const val LEO_DOPPLER_SHIFT_MIN_HZ = 20_000.0
            const val LEO_DOPPLER_SHIFT_MAX_HZ = 50_000.0
            const val DOPPLER_TOLERANCE_PERCENT = 20.0

            // Protocol thresholds
            const val MIN_NTN_DRX_CYCLE_MS = 320         // NTN uses extended DRX
            const val MIN_NTN_PAGING_CYCLE_MS = 1280     // Extended paging for NTN
            const val NTN_HARQ_PROCESSES = 32           // NTN uses up to 32 vs 16 terrestrial
            const val MAX_TERRESTRIAL_HARQ_RTT_MS = 8.0

            // Coverage thresholds
            const val INDOOR_SIGNAL_THRESHOLD_DBM = -85  // If stronger, probably not satellite
            const val MIN_SKY_VIEW_FACTOR = 0.3          // Need at least 30% sky view
            const val EXCELLENT_TERRESTRIAL_DBM = -75    // Excellent terrestrial coverage

            // Behavioral thresholds
            const val TRACKING_CORRELATION_THRESHOLD = 0.7
            const val MAX_IDENTITY_REQUESTS_PER_HOUR = 5
            const val SUSPICIOUS_NTN_AFTER_CALL_WINDOW_MS = 60_000  // 1 minute

            // Time thresholds
            const val MAX_GNSS_NTN_TIME_DIFF_MS = 500    // Half second max difference
            const val STALE_TLE_AGE_HOURS = 24           // TLE older than 24h is stale
        }

        // Known NTN PLMNs (Mobile Country Code + Network Code)
        val KNOWN_NTN_PLMNS = setOf(
            "310260",   // T-Mobile US (Starlink)
            "311490",   // T-Mobile US
            "310410",   // AT&T (AST SpaceMobile)
            "310120",   // Sprint/T-Mobile
            "001001",   // Test PLMN
            "901001",   // Satellite operator reserved
            "901087",   // Satellite operator reserved
        )

        // Provider-specific orbital parameters
        object ProviderOrbitalData {
            // Starlink LEO constellation
            val STARLINK = ProviderOrbitalParams(
                altitudeKm = 540.0 to 570.0,
                orbitalSpeedKph = 27_000.0 to 28_000.0,
                expectedLatencyMs = 20 to 50,
                constellationSize = 6000,
                orbitalPeriodMin = 95.0,
                maxPassDurationMin = 12.0
            )

            // Skylo (uses various GEO/LEO)
            val SKYLO = ProviderOrbitalParams(
                altitudeKm = 500.0 to 2000.0,
                orbitalSpeedKph = 25_000.0 to 28_000.0,
                expectedLatencyMs = 30 to 100,
                constellationSize = 100,
                orbitalPeriodMin = 90.0,
                maxPassDurationMin = 15.0
            )

            // Iridium LEO
            val IRIDIUM = ProviderOrbitalParams(
                altitudeKm = 780.0 to 785.0,
                orbitalSpeedKph = 26_500.0 to 27_500.0,
                expectedLatencyMs = 30 to 50,
                constellationSize = 66,
                orbitalPeriodMin = 100.4,
                maxPassDurationMin = 10.0
            )

            // Globalstar LEO
            val GLOBALSTAR = ProviderOrbitalParams(
                altitudeKm = 1400.0 to 1420.0,
                orbitalSpeedKph = 25_000.0 to 26_000.0,
                expectedLatencyMs = 40 to 80,
                constellationSize = 24,
                orbitalPeriodMin = 114.0,
                maxPassDurationMin = 15.0
            )

            // AST SpaceMobile LEO
            val AST_SPACEMOBILE = ProviderOrbitalParams(
                altitudeKm = 700.0 to 740.0,
                orbitalSpeedKph = 26_500.0 to 27_500.0,
                expectedLatencyMs = 25 to 45,
                constellationSize = 243, // Planned
                orbitalPeriodMin = 99.0,
                maxPassDurationMin = 10.0
            )

            // Inmarsat GEO
            val INMARSAT = ProviderOrbitalParams(
                altitudeKm = 35_780.0 to 35_790.0,
                orbitalSpeedKph = 11_000.0 to 11_100.0,
                expectedLatencyMs = 250 to 600,
                constellationSize = 14,
                orbitalPeriodMin = 1436.0, // ~24 hours
                maxPassDurationMin = Double.MAX_VALUE // Always visible
            )

            fun getForProvider(provider: SatelliteProvider): ProviderOrbitalParams? {
                return when (provider) {
                    SatelliteProvider.STARLINK -> STARLINK
                    SatelliteProvider.SKYLO -> SKYLO
                    SatelliteProvider.IRIDIUM -> IRIDIUM
                    SatelliteProvider.GLOBALSTAR -> GLOBALSTAR
                    SatelliteProvider.AST_SPACEMOBILE -> AST_SPACEMOBILE
                    SatelliteProvider.INMARSAT -> INMARSAT
                    SatelliteProvider.LYNK -> STARLINK // Similar to Starlink
                    SatelliteProvider.UNKNOWN -> null
                }
            }
        }

        data class ProviderOrbitalParams(
            val altitudeKm: Pair<Double, Double>,
            val orbitalSpeedKph: Pair<Double, Double>,
            val expectedLatencyMs: Pair<Int, Int>,
            val constellationSize: Int,
            val orbitalPeriodMin: Double,
            val maxPassDurationMin: Double
        )

        // Device-specific NTN modem requirements
        val SKYLO_CAPABLE_MODEMS = setOf(
            "Exynos 5400",
            "MT T900",
            "MediaTek T900",
            "Dimensity 9400"
        )

        val STARLINK_D2D_COMPATIBLE_BANDS = setOf(
            // T-Mobile PCS bands used for Starlink D2D
            25, 26, 41, 66, 71
        )

        // Commercial launch dates (Unix timestamp milliseconds)
        object ProviderLaunchDates {
            const val STARLINK_D2D = 1719792000000L      // July 2024 beta, Jan 2025 full
            const val SKYLO_PIXEL = 1694563200000L       // Sept 2023 for Pixel
            const val AST_SPACEMOBILE = 1735689600000L   // Expected 2025 commercial
            const val GLOBALSTAR_APPLE = 1668470400000L  // Nov 2022 iPhone 14
        }

        // NTN Coverage regions (simplified)
        object CoverageRegions {
            val STARLINK_D2D = setOf("US", "CA") // Initially US and Canada
            val SKYLO = setOf("US", "CA", "EU", "AU", "JP")
            val GLOBALSTAR_SOS = setOf("US", "CA", "EU", "AU", "NZ", "JP")
        }

        // Valid modem state transitions
        val VALID_MODEM_TRANSITIONS = mapOf(
            SatelliteModemState.UNKNOWN to setOf(SatelliteModemState.IDLE, SatelliteModemState.DISABLED),
            SatelliteModemState.IDLE to setOf(SatelliteModemState.LISTENING, SatelliteModemState.DISABLED),
            SatelliteModemState.LISTENING to setOf(SatelliteModemState.NOT_CONNECTED, SatelliteModemState.CONNECTED, SatelliteModemState.IDLE),
            SatelliteModemState.NOT_CONNECTED to setOf(SatelliteModemState.CONNECTED, SatelliteModemState.LISTENING, SatelliteModemState.IDLE),
            SatelliteModemState.CONNECTED to setOf(SatelliteModemState.DATAGRAM_TRANSFERRING, SatelliteModemState.NOT_CONNECTED, SatelliteModemState.IDLE),
            SatelliteModemState.DATAGRAM_TRANSFERRING to setOf(SatelliteModemState.CONNECTED, SatelliteModemState.DATAGRAM_RETRYING, SatelliteModemState.NOT_CONNECTED),
            SatelliteModemState.DATAGRAM_RETRYING to setOf(SatelliteModemState.DATAGRAM_TRANSFERRING, SatelliteModemState.CONNECTED, SatelliteModemState.NOT_CONNECTED),
            SatelliteModemState.DISABLED to setOf(SatelliteModemState.IDLE)
        )

        // NTN Radio Technologies (from Android SatelliteManager)
        object NTRadioTechnology {
            const val UNKNOWN = 0
            const val NB_IOT_NTN = 1      // 3GPP NB-IoT over NTN
            const val NR_NTN = 2           // 3GPP 5G NR over NTN
            const val EMTC_NTN = 3         // 3GPP eMTC over NTN
            const val PROPRIETARY = 4      // Proprietary (e.g., Globalstar/Apple)
        }
        
        // T-Mobile Starlink Direct to Cell Specifications
        object StarlinkDTC {
            const val ORBITAL_ALTITUDE_KM = 540  // LEO orbit
            const val SATELLITE_COUNT = 650      // As of January 2026
            const val SPEED_MPH = 17000          // Orbital velocity
            const val COVERAGE_AREA_SQ_MILES = 500000  // US coverage
            
            // 3GPP Release 17 characteristics
            const val MAX_CHANNEL_BW_MHZ = 30    // Max NTN channel bandwidth
            const val TYPICAL_LATENCY_MS = 30   // LEO typical latency
            const val GEO_LATENCY_MS = 250      // GEO worst case
            
            // HARQ processes for NTN (increased from 16 to 32)
            const val MAX_HARQ_PROCESSES = 32
        }
        
        // Anomaly thresholds
        const val UNEXPECTED_SATELLITE_THRESHOLD_MS = 5000L
        const val RAPID_HANDOFF_THRESHOLD_MS = 2000L
        const val MIN_SIGNAL_FOR_TERRESTRIAL_DBM = -100

        // Default timing values (can be overridden by updateScanTiming)
        const val DEFAULT_PERIODIC_CHECK_INTERVAL_MS = 3000L  // More frequent checks
        const val DEFAULT_ANOMALY_DETECTION_INTERVAL_MS = 5000L  // More frequent anomaly detection
    }
    
    internal val telephonyManager: TelephonyManager by lazy {
        context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    }
    
    internal var coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Telephony callback reference for proper cleanup
    private var telephonyCallback: TelephonyCallback? = null

    // Configurable timing
    private var periodicCheckIntervalMs: Long = DEFAULT_PERIODIC_CHECK_INTERVAL_MS
    private var anomalyDetectionIntervalMs: Long = DEFAULT_ANOMALY_DETECTION_INTERVAL_MS

    // State flows
    internal val _satelliteState = MutableStateFlow(SatelliteConnectionState())
    val satelliteState: StateFlow<SatelliteConnectionState> = _satelliteState.asStateFlow()
    
    // No replay: this monitor outlives scan stop/start, and a replay cache made every new
    // collector re-process up to 100 old anomalies as fresh detections.
    internal val _anomalies = MutableSharedFlow<SatelliteAnomaly>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val anomalies: SharedFlow<SatelliteAnomaly> = _anomalies.asSharedFlow()
    
    // Connection history for pattern detection (thread-safe)
    internal val connectionHistory = java.util.Collections.synchronizedList(mutableListOf<SatelliteConnectionEvent>())
    internal val maxHistorySize = 1000
    
    // Terrestrial signal baseline
    internal var lastTerrestrialSignal: Int? = null
    internal var lastTerrestrialTimestamp: Long = 0

    // SatelliteManager for API 31+ (Android 12+)
    // Note: SatelliteManager is in android.telephony.satellite package (API 31+)
    internal var satelliteManagerSupported = false
    internal var satelliteManagerInstance: Any? = null  // Stored via reflection
    internal var currentModemState: SatelliteModemState = SatelliteModemState.UNKNOWN
    internal var satelliteEnabled: Boolean? = null
    internal var satelliteProvisioned: Boolean? = null
    @Suppress("unused")
    private var lastRttMeasurementMs: Long? = null
    internal var lastNrarfcn: Int? = null

    /**
     * Last NTN determination from NetworkRegistrationInfo, shared by every detection path:
     * true = registered on NTN, false = platform explicitly reports terrestrial (API 35+),
     * null = unknown (older API, or no ServiceState seen yet).
     */
    @Volatile
    internal var lastRegInfoNtn: Boolean? = null

    /** Reflective SatelliteManager listener registrations; null until support is probed. */
    internal var satelliteManagerBridge: SatelliteManagerBridge? = null

    /**
     * Platform modem state says the modem holds a satellite link: true / false once a
     * SatelliteManager modem-state callback has fired, null when none has (no permission,
     * API absent). Only `true` is treated as authoritative; see [applySatelliteDetermination].
     */
    @Volatile
    internal var modemReportsSatelliteLink: Boolean? = null

    /** True once [currentModemState] comes from a real modem-state callback. */
    @Volatile
    internal var modemStateFromPlatform = false

    /** NRARFCN already reported as outside the NTN bands for the current connection. */
    @Volatile
    internal var lastReportedInvalidNrarfcn: Int? = null
    
    /**
     * Satellite Connection State
     */
    data class SatelliteConnectionState(
        val isConnected: Boolean = false,
        val connectionType: SatelliteConnectionType = SatelliteConnectionType.NONE,
        val networkName: String? = null,
        val operatorName: String? = null,
        val radioTechnology: Int = NTRadioTechnology.UNKNOWN,
        val signalStrength: Int? = null,
        val frequency: Int? = null,
        val isNTNBand: Boolean = false,
        val lastUpdate: Long = System.currentTimeMillis(),
        val provider: SatelliteProvider = SatelliteProvider.UNKNOWN,
        val capabilities: SatelliteCapabilities = SatelliteCapabilities(),
        // New fields for enhanced NTN detection
        val modemState: SatelliteModemState = SatelliteModemState.UNKNOWN,
        val ntnSignalStrength: NtnSignalStrength? = null,
        val nrarfcn: Int? = null,                    // NR ARFCN from CellInfoNr
        val measuredRttMs: Long? = null,             // Network round-trip time
        val estimatedOrbit: OrbitType = OrbitType.UNKNOWN,
        val satelliteManagerSupported: Boolean = false,
        // Satellite cell info
        val cellInfo: SatelliteCellInfo? = null
    )
    
    enum class SatelliteConnectionType {
        NONE,
        T_MOBILE_STARLINK,      // T-Mobile + SpaceX Direct to Cell
        SKYLO_NTN,              // Pixel 9/10 Satellite SOS
        GENERIC_NTN,            // Other 3GPP NTN
        PROPRIETARY,            // Apple/Globalstar style
        UNKNOWN_SATELLITE
    }
    
    enum class SatelliteProvider {
        UNKNOWN,
        STARLINK,           // SpaceX
        SKYLO,              // Pixel partner
        GLOBALSTAR,         // Apple partner
        AST_SPACEMOBILE,    // AT&T partner
        LYNK,               // Other D2D
        IRIDIUM,
        INMARSAT
    }

    /**
     * Satellite modem state from Android SatelliteManager (API 31+)
     */
    enum class SatelliteModemState {
        UNKNOWN,
        IDLE,                    // Modem idle, not actively communicating
        LISTENING,               // Modem scanning for satellites
        NOT_CONNECTED,           // Modem active but not connected
        CONNECTED,               // Connected to satellite
        DATAGRAM_TRANSFERRING,   // Actively sending/receiving data
        DATAGRAM_RETRYING,       // Retrying failed transmission
        DISABLED                 // Modem disabled by user/system
    }

    /**
     * Orbit type estimation based on RTT measurement
     */
    enum class OrbitType(val displayName: String, val expectedRttRangeMs: IntRange) {
        LEO("Low Earth Orbit", 20..80),           // Starlink, OneWeb (~540-1200km)
        MEO("Medium Earth Orbit", 80..150),       // O3b (~8000km)
        GEO("Geostationary", 200..700),           // Traditional GEO (~35,786km)
        UNKNOWN("Unknown", 0..Int.MAX_VALUE),     // Cannot determine
        SPOOFED("Possible Spoof", 0..15)          // RTT too fast for any satellite
    }

    /**
     * NTN signal strength from direct SatelliteManager API
     */
    data class NtnSignalStrength(
        val level: Int,          // 0-4 signal level
        val dbm: Int?            // dBm value if available
    )

    /**
     * Extracted cell info when on satellite NTN connection
     */
    data class SatelliteCellInfo(
        val mcc: String? = null,           // Mobile Country Code
        val mnc: String? = null,           // Mobile Network Code
        val plmn: String? = null,          // Combined MCC+MNC
        val nci: Long? = null,             // NR Cell Identity
        val tac: Int? = null,              // Tracking Area Code
        val pci: Int? = null,              // Physical Cell ID
        val nrarfcn: Int? = null,          // NR ARFCN
        val rsrp: Int? = null,            // Reference Signal Received Power (dBm)
        val rsrq: Int? = null,            // Reference Signal Received Quality (dB)
        val sinr: Int? = null,            // Signal to Interference+Noise Ratio (dB)
        val csiRsrp: Int? = null,         // CSI-RSRP
        val csiRsrq: Int? = null,         // CSI-RSRQ
        val csiSinr: Int? = null,         // CSI-SINR
        val ssRsrp: Int? = null,          // SS-RSRP
        val ssRsrq: Int? = null,          // SS-RSRQ
        val ssSinr: Int? = null,          // SS-SINR
        val signalStrength: NtnSignalStrength? = null,
        val isNtnBand: Boolean = false,
        val bandName: String? = null,
        val timestamp: Long = System.currentTimeMillis()
    )

    data class SatelliteCapabilities(
        val supportsSMS: Boolean = false,
        val supportsMMS: Boolean = false,
        val supportsVoice: Boolean = false,
        val supportsData: Boolean = false,
        val supportsEmergency: Boolean = false,
        val supportsLocationSharing: Boolean = false,
        val maxMessageLength: Int? = null
    )

    // ========================================================================
    // Extended Data Structures for Comprehensive NTN Detection
    // ========================================================================

    /**
     * Two-Line Element (TLE) data for satellite orbital tracking
     */
    data class TleData(
        val satelliteId: String,
        val satelliteName: String,
        val line1: String,
        val line2: String,
        val epoch: Long,
        // Parsed orbital elements
        val inclination: Double,        // degrees
        val raan: Double,               // Right Ascension of Ascending Node (degrees)
        val eccentricity: Double,
        val argOfPerigee: Double,       // degrees
        val meanAnomaly: Double,        // degrees
        val meanMotion: Double,         // revolutions per day
        val altitude: Double            // km (approximate)
    )

    /**
     * Satellite position at a given time
     */
    data class SatellitePosition(
        val satelliteId: String,
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double,
        val altitude: Double,           // km
        val azimuth: Double,            // degrees from observer
        val elevation: Double,          // degrees above horizon
        val range: Double,              // km from observer
        val velocity: Double,           // km/s
        val isVisible: Boolean,
        val dopplerShift: Double        // Hz (expected)
    )

    /**
     * Extended signal characteristics for NTN validation
     */
    data class NtnSignalCharacteristics(
        val rsrp: Int?,                         // Reference Signal Received Power (dBm)
        val rsrq: Int?,                         // Reference Signal Received Quality (dB)
        val sinr: Int?,                         // Signal to Interference+Noise Ratio (dB)
        val rssi: Int?,                         // Received Signal Strength Indicator (dBm)
        val cqi: Int?,                          // Channel Quality Indicator
        val timingAdvance: Int?,                // Timing Advance value
        val timingAdvanceMs: Double?,           // Timing Advance in milliseconds
        val estimatedDistance: Double?,         // Estimated distance from TA (km)
        val dopplerMeasured: Double?,           // Measured Doppler shift (Hz)
        val dopplerExpected: Double?,           // Expected Doppler for claimed satellite
        val subcarrierSpacing: Int?,            // kHz (15 or 30 for NTN)
        val channelBandwidth: Int?,             // MHz
        val polarization: Polarization?,
        val multipathIndicator: Double?,        // Multipath severity (0-1)
        val snr: Double?                        // Signal-to-Noise ratio
    )

    enum class Polarization {
        CIRCULAR_LEFT,
        CIRCULAR_RIGHT,
        LINEAR_HORIZONTAL,
        LINEAR_VERTICAL,
        UNKNOWN
    }

    /**
     * Network protocol parameters for NTN validation
     */
    data class NtnProtocolParameters(
        val mcc: String?,                       // Mobile Country Code
        val mnc: String?,                       // Mobile Network Code
        val plmn: String?,                      // Combined PLMN
        val cellId: Long?,                      // Cell Identity
        val tac: Int?,                          // Tracking Area Code
        val pci: Int?,                          // Physical Cell ID
        val earfcn: Int?,                       // E-UTRA ARFCN (for LTE)
        val nrarfcn: Int?,                      // NR ARFCN (for 5G)
        val band: Int?,                         // Band number
        val drxCycle: Int?,                     // DRX cycle in ms
        val pagingCycle: Int?,                  // Paging cycle in ms
        val harqProcesses: Int?,                // Number of HARQ processes
        val harqRttMs: Double?,                 // HARQ round-trip time
        val rachPreambleFormat: Int?,           // RACH preamble format
        val measurementGapConfig: Boolean?,     // Whether measurement gaps configured
        val gnssAssistanceSupported: Boolean?,
        val encryptionAlgorithm: String?,       // NEA0, NEA1, NEA2, NEA3
        val integrityAlgorithm: String?         // NIA0, NIA1, NIA2, NIA3
    )

    /**
     * Location and coverage context
     */
    data class LocationCoverageContext(
        val latitude: Double?,
        val longitude: Double?,
        val altitude: Double?,                  // meters
        val accuracy: Float?,
        val isIndoors: Boolean?,
        val skyViewFactor: Double?,             // 0-1, estimate of sky visibility
        val urbanDensity: UrbanDensity?,
        val terrestrialSignalDbm: Int?,
        val terrestrialNetworkType: String?,
        val hasTerrestrialCoverage: Boolean?,
        val isInProviderCoverageArea: Boolean?,
        val gnssFixAvailable: Boolean?,
        val gnssTime: Long?,
        val networkTime: Long?,
        val timeDiscrepancyMs: Long?
    )

    enum class UrbanDensity {
        RURAL,
        SUBURBAN,
        URBAN,
        DENSE_URBAN,
        UNKNOWN
    }

    /**
     * Behavioral tracking for pattern detection
     */
    data class BehavioralContext(
        val ntnConnectionHistory: List<NtnConnectionEvent>,
        val recentCalls: List<CallEvent>,
        val recentSms: List<SmsEvent>,
        val movementPattern: MovementPattern?,
        val peerDeviceStates: List<PeerDeviceState>?,
        val currentConnectionDuration: Long?,
        val handoverAttempts: Int?,
        val handoverBlockedCount: Int?,
        val ntnCampingDuration: Long?,
        val lastTerrestrialConnection: Long?
    )

    data class NtnConnectionEvent(
        val timestamp: Long,
        val provider: SatelliteProvider,
        val satelliteId: String?,
        val duration: Long?,
        val wasUserInitiated: Boolean,
        val precedingEvent: String?             // What happened before NTN connection
    )

    data class CallEvent(
        val timestamp: Long,
        val isIncoming: Boolean,
        val duration: Long?,
        val wasOnNtn: Boolean
    )

    data class SmsEvent(
        val timestamp: Long,
        val isIncoming: Boolean,
        val wasOnNtn: Boolean,
        val deliveryLatencyMs: Long?
    )

    data class MovementPattern(
        val isStationary: Boolean,
        val averageSpeed: Double?,              // m/s
        val recentLocations: List<Pair<Double, Double>>,
        val ntnConnectionsCorrelateWithMovement: Boolean?
    )

    data class PeerDeviceState(
        val deviceId: String,
        val isOnNtn: Boolean,
        val networkType: String?,
        val signalStrength: Int?,
        val distance: Float?                    // meters from this device
    )

    /**
     * Hardware and modem state context
     */
    data class HardwareContext(
        val modemState: SatelliteModemState,
        val previousModemState: SatelliteModemState?,
        val modemStateTransitions: List<ModemStateTransition>,
        val announcedCapabilities: Set<String>,
        val expectedCapabilities: Set<String>,
        val basebandVersion: String?,
        val expectedBasebandVersion: String?,
        val activeAntennas: List<String>?,
        val txPowerClass: Int?,
        val expectedTxPowerClass: Int?,
        val activeBands: List<Int>?,
        val conflictingBands: List<Int>?
    )

    data class ModemStateTransition(
        val fromState: SatelliteModemState,
        val toState: SatelliteModemState,
        val timestamp: Long,
        val wasValid: Boolean
    )

    /**
     * Provider-specific validation data
     */
    data class ProviderValidation(
        val provider: SatelliteProvider,
        val expectedAltitudeKm: DoubleRange,
        val expectedOrbitalSpeedKph: DoubleRange,
        val expectedLatencyMs: IntRange,
        val expectedConstellationSize: Int,
        val requiredModems: List<String>,
        val requiredBands: List<Int>,
        val launchDate: Long?,                  // Commercial launch date
        val coverageRegions: List<String>
    )

    data class DoubleRange(val start: Double, val end: Double) {
        operator fun contains(value: Double) = value in start..end
    }

    /**
     * Emergency services context
     */
    data class EmergencyContext(
        val isEmergencyCallActive: Boolean,
        val emergencyCallRoute: String?,
        val reportedLocation: Pair<Double, Double>?,
        val actualGpsLocation: Pair<Double, Double>?,
        val locationDiscrepancyMeters: Double?,
        val recentAlerts: List<EmergencyAlert>,
        val isEmergencyBlocked: Boolean?
    )

    data class EmergencyAlert(
        val timestamp: Long,
        val type: String,                       // WEA, CMAS, etc.
        val source: String,
        val isVerified: Boolean
    )

    /**
     * Complete detection context aggregating all data
     */
    data class ComprehensiveDetectionContext(
        val timestamp: Long,
        val connectionState: SatelliteConnectionState,
        val signalCharacteristics: NtnSignalCharacteristics?,
        val protocolParameters: NtnProtocolParameters?,
        val locationContext: LocationCoverageContext?,
        val behavioralContext: BehavioralContext?,
        val hardwareContext: HardwareContext?,
        val providerValidation: ProviderValidation?,
        val emergencyContext: EmergencyContext?,
        val claimedSatellitePosition: SatellitePosition?,
        val calculatedSatellitePosition: SatellitePosition?,
        val tleData: TleData?
    )
    
    /**
     * Satellite Anomaly Detection
     */
    data class SatelliteAnomaly(
        val type: SatelliteAnomalyType,
        val severity: AnomalySeverity,
        val timestamp: Long = System.currentTimeMillis(),
        val description: String,
        val technicalDetails: Map<String, Any> = emptyMap(),
        val recommendations: List<String> = emptyList()
    )
    
    enum class SatelliteAnomalyType {
        // === Informational ===
        SATELLITE_SWITCHOVER,               // Normal terrestrial-to-satellite transition (always fires)

        // === Original Anomalies ===
        UNEXPECTED_SATELLITE_CONNECTION,    // Connected to satellite when terrestrial available
        FORCED_SATELLITE_HANDOFF,           // Rapid or suspicious handoff to satellite
        SUSPICIOUS_NTN_PARAMETERS,          // Unusual NTN config suggesting spoofing
        UNKNOWN_SATELLITE_NETWORK,          // Unrecognized satellite network
        SATELLITE_IN_COVERED_AREA,          // Satellite used despite good coverage
        RAPID_SATELLITE_SWITCHING,          // Abnormal satellite handoff patterns
        NTN_BAND_MISMATCH,                  // Claimed satellite but wrong frequency
        TIMING_ADVANCE_ANOMALY,             // NTN timing doesn't match claimed orbit
        EPHEMERIS_MISMATCH,                 // Satellite position doesn't match known data
        DOWNGRADE_TO_SATELLITE,             // Forced from better tech to satellite
        RTT_ORBIT_MISMATCH,                 // Measured RTT doesn't match expected orbit
        UNEXPECTED_MODEM_STATE,             // Satellite modem in inconsistent state
        CAPABILITY_MISMATCH,                // Advertised capabilities don't match known provider specs
        NRARFCN_NTN_BAND_INVALID,           // NRARFCN outside valid NTN band ranges

        // === Timing & Latency Anomalies ===
        DOPPLER_SHIFT_MISMATCH,             // LEO Doppler shift missing or incorrect
        HANDOVER_TIMING_IMPOSSIBLE,         // Satellite handover faster than physically possible
        PROPAGATION_DELAY_VARIANCE_WRONG,   // Delay variance doesn't match LEO pass pattern
        HARQ_RETRANSMISSION_TIMING_WRONG,   // HARQ timing terrestrial instead of NTN-extended
        TIMING_ADVANCE_TOO_SMALL,           // TA suggests <200km when claiming satellite

        // === Orbital & Ephemeris Anomalies ===
        SATELLITE_BELOW_HORIZON,            // Claimed satellite is below horizon for GPS location
        WRONG_ORBITAL_PLANE,                // Satellite ID doesn't match expected orbital plane
        PASS_DURATION_EXCEEDED,             // Connection longer than max LEO pass (~15 min)
        ELEVATION_ANGLE_IMPOSSIBLE,         // Claimed elevation incompatible with signal
        TLE_POSITION_MISMATCH,              // Real-time TLE position doesn't match network ephemeris
        SATELLITE_ID_REUSE,                 // Same satellite ID from incompatible locations

        // === Signal & RF Anomalies ===
        SIGNAL_TOO_STRONG,                  // NTN signal stronger than expected (-100 to -130 dBm)
        WRONG_POLARIZATION,                 // Linear polarization instead of circular
        BANDWIDTH_MISMATCH,                 // Channel bandwidth exceeds NTN limits (>30 MHz)
        CARRIER_FREQUENCY_DRIFT_WRONG,      // Doppler drift pattern incorrect for orbit
        MULTIPATH_IN_CLEAR_SKY,             // Multipath when LOS expected
        SUBCARRIER_SPACING_WRONG,           // SCS not 15/30 kHz as required for NTN

        // === Protocol & Network Behavior Anomalies ===
        MIB_SIB_INCONSISTENT,               // System info contains non-NTN parameters
        PLMN_NOT_NTN_REGISTERED,            // PLMN ID not in known NTN operator list
        CELL_ID_FORMAT_WRONG,               // Cell ID format incorrect for NTN
        PAGING_CYCLE_TERRESTRIAL,           // Paging cycle too short for NTN
        DRX_TOO_SHORT,                      // Discontinuous reception cycle not extended
        RACH_PROCEDURE_WRONG,               // Random access using terrestrial timing
        MEASUREMENT_GAP_MISSING,            // No measurement gaps for Doppler/delay tracking
        GNSS_ASSISTANCE_REJECTED,           // Network rejecting required GNSS assistance

        // === Authentication & Security Anomalies ===
        ENCRYPTION_DOWNGRADE,               // NTN attempting weaker/no encryption
        IDENTITY_REQUEST_FLOOD,             // Excessive IMSI/IMEI requests over satellite
        REPLAY_ATTACK_DETECTED,             // Same auth challenge/response seen multiple times
        CERTIFICATE_MISMATCH,               // TLS cert doesn't match known provider
        NULL_CIPHER_OFFERED,                // Network offering null cipher on satellite
        AUTH_REJECT_LOOP,                   // Repeated auth rejects then accepts (probing)
        SUPI_CONCEALMENT_DISABLED,          // 5G NTN not using SUPI concealment

        // === Coverage & Location Anomalies ===
        NTN_IN_FULL_TERRESTRIAL_COVERAGE,   // NTN forced when excellent terrestrial available
        COVERAGE_HOLE_IMPOSSIBLE,           // Claimed hole where mapping shows coverage
        GEOFENCE_VIOLATION,                 // NTN in region without license/coverage
        INDOOR_SATELLITE_CONNECTION,        // Satellite connection with no sky view
        ALTITUDE_INCOMPATIBLE,              // Device altitude prevents satellite visibility
        URBAN_CANYON_SATELLITE,             // Satellite in dense urban with blocked sky

        // === Multi-System Correlation Anomalies ===
        GNSS_NTN_TIME_CONFLICT,             // GNSS time differs from NTN network time
        GNSS_POSITION_COVERAGE_MISMATCH,    // GNSS position outside NTN coverage area
        SIMULTANEOUS_GNSS_JAMMING,          // GNSS jamming during NTN connection
        CELLULAR_NTN_GEOMETRY_IMPOSSIBLE,   // Cell tower + satellite geometry impossible
        WIFI_SATELLITE_CONFLICT,            // WiFi AP location vs satellite visibility

        // === Behavioral & Pattern Anomalies ===
        NTN_TRACKING_PATTERN,               // NTN connections correlate with movement
        FORCED_NTN_AFTER_CALL,              // Forced to NTN after specific call/SMS
        SELECTIVE_NTN_ROUTING,              // Only certain traffic through NTN
        NTN_CAMPING_PERSISTENT,             // Persistently on NTN despite terrestrial
        HANDOVER_BACK_BLOCKED,              // Network blocking return to terrestrial
        PEER_DEVICE_DIVERGENCE,             // Your device on NTN, nearby on terrestrial
        TIME_OF_DAY_VISIBILITY_ANOMALY,     // NTN when satellite shouldn't be visible

        // === Hardware/Modem Anomalies ===
        MODEM_STATE_TRANSITION_IMPOSSIBLE,  // State transition skipped required phases
        CAPABILITY_ANNOUNCEMENT_WRONG,      // Device announcing wrong NTN capabilities
        BASEBAND_FIRMWARE_TAMPERED,         // Baseband version inconsistent
        ANTENNA_CONFIGURATION_WRONG,        // Using wrong antenna for claimed band
        POWER_CLASS_MISMATCH,               // TX power wrong for NTN
        SIMULTANEOUS_BAND_CONFLICT,         // Incompatible band usage

        // === Provider-Specific Anomalies ===
        STARLINK_ORBITAL_PARAMS_WRONG,      // Starlink but wrong speed/altitude
        SKYLO_MODEM_MISSING,                // Claimed Skylo without correct modem
        IRIDIUM_CONSTELLATION_MISMATCH,     // Iridium geometry doesn't match 66-sat
        GLOBALSTAR_BAND_WRONG,              // Globalstar not on S-band
        AST_SPACEMOBILE_PREMATURE,          // AST connection before commercial launch
        PROVIDER_CAPABILITY_MISMATCH,       // Provider can't support claimed feature

        // === Message/Data Anomalies ===
        SMS_ROUTING_SUSPICIOUS,             // SMS via NTN when terrestrial faster
        DATAGRAM_SIZE_EXCEEDED,             // Datagram exceeds satellite limits
        MESSAGE_LATENCY_WRONG,              // Delivery time inconsistent with satellite
        ACK_TIMING_TERRESTRIAL,             // ACK timing matches terrestrial, not satellite
        STORE_FORWARD_MISSING,              // No store-forward during satellite transit

        // === Emergency Services Anomalies ===
        SOS_REDIRECT_SUSPICIOUS,            // Emergency SOS through unexpected path
        E911_LOCATION_INJECTION,            // Emergency call location doesn't match GPS
        EMERGENCY_CALL_BLOCKED,             // Emergency blocked while claiming satellite
        FAKE_EMERGENCY_ALERT                // WEA/CMAS from unverified satellite source
    }
    
    enum class AnomalySeverity {
        INFO,       // Informational
        LOW,        // Unusual but possibly legitimate
        MEDIUM,     // Suspicious activity
        HIGH,       // Likely surveillance attempt
        CRITICAL    // Confirmed anomaly
    }
    
    data class SatelliteConnectionEvent(
        val timestamp: Long,
        val connectionType: SatelliteConnectionType,
        val networkName: String?,
        val wasExpected: Boolean,
        val terrestrialSignalAtSwitch: Int?,
        val duration: Long? = null
    )
    
    /**
     * Start satellite monitoring
     */
    @RequiresPermission(allOf = [
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.ACCESS_FINE_LOCATION
    ])
    fun startMonitoring() {
        Log.i(TAG, "Starting Satellite Monitor")

        try {
            // Register telephony callback for network changes
            registerTelephonyCallback()

            // Start periodic satellite state checks
            startPeriodicChecks()

            // Start anomaly detection
            startAnomalyDetection()

            // Check for satellite support on device
            checkDeviceSatelliteSupport()

            errorCallback?.onDetectorStarted(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
        } catch (e: Exception) {
            Log.e(TAG, "Error starting satellite monitoring", e)
            errorCallback?.onError(
                com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE,
                "Failed to start monitoring: ${e.message}",
                recoverable = true
            )
        }
    }
    
    /**
     * Update scan timing configuration.
     * @param intervalSeconds Time between satellite state checks (5-60 seconds)
     */
    fun updateScanTiming(intervalSeconds: Int) {
        periodicCheckIntervalMs = (intervalSeconds.coerceIn(5, 60) * 1000L)
        anomalyDetectionIntervalMs = (intervalSeconds.coerceIn(5, 60) * 2 * 1000L) // Anomaly check at 2x interval
        Log.d(TAG, "Updated scan timing: periodic=${periodicCheckIntervalMs}ms, anomaly=${anomalyDetectionIntervalMs}ms")
    }

    /**
     * Stop monitoring
     */
    fun stopMonitoring() {
        Log.i(TAG, "Stopping Satellite Monitor")

        try {
            // Unregister telephony callback to prevent memory leak
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephonyCallback?.let {
                    telephonyManager.unregisterTelephonyCallback(it)
                    telephonyCallback = null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering telephony callback", e)
        }

        // Unregister SatelliteManager listeners (they hold a reference to this monitor)
        try {
            satelliteManagerBridge?.unregisterAll()
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering SatelliteManager listeners", e)
        }
        satelliteManagerBridge = null
        modemReportsSatelliteLink = null
        modemStateFromPlatform = false

        // Cancel and recreate scope for potential restart
        coroutineScope.cancel()
        coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

        // Drop connection state so a stale "connected" does not survive a stop/start
        _satelliteState.update { cur ->
            SatelliteConnectionState(
                isConnected = false,
                satelliteManagerSupported = cur.satelliteManagerSupported
            )
        }
        lastRegInfoNtn = null
        lastReportedInvalidNrarfcn = null
        connectionHistory.clear()

        errorCallback?.onDetectorStopped(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
    }
    
    /**
     * Register telephony callback
     */
    @RequiresPermission(Manifest.permission.READ_PHONE_STATE)
    private fun registerTelephonyCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Unregister existing callback if any
            telephonyCallback?.let {
                telephonyManager.unregisterTelephonyCallback(it)
            }

            val callback = object : TelephonyCallback(),
                TelephonyCallback.DisplayInfoListener,
                TelephonyCallback.ServiceStateListener,
                TelephonyCallback.SignalStrengthsListener {

                override fun onDisplayInfoChanged(displayInfo: TelephonyDisplayInfo) {
                    handleDisplayInfoChange(displayInfo)
                }

                override fun onServiceStateChanged(serviceState: ServiceState) {
                    handleServiceStateChange(serviceState)
                }

                override fun onSignalStrengthsChanged(signalStrength: TelephonySignalStrength) {
                    handleSignalStrengthChange(signalStrength)
                }
            }

            // Store reference for cleanup
            telephonyCallback = callback

            telephonyManager.registerTelephonyCallback(
                context.mainExecutor,
                callback
            )
        }
    }
    
    /** Set once isNonTerrestrialNetwork() is found missing, so the lookup is not retried. */
    @Volatile
    internal var nonTerrestrialAccessorMissing = false

    /**
     * Start periodic satellite state checks
     */
    @SuppressLint("MissingPermission")
    private fun startPeriodicChecks() {
        coroutineScope.launch {
            while (isActive) {
                try {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
                        == PackageManager.PERMISSION_GRANTED) {
                        checkCurrentState()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error in periodic check", e)
                }
                delay(periodicCheckIntervalMs)
            }
        }
    }
    
    /**
     * Start anomaly detection coroutine
     */
    private fun startAnomalyDetection() {
        coroutineScope.launch {
            // Monitor for timing-based anomalies
            while (isActive) {
                delay(anomalyDetectionIntervalMs)
                
                if (_satelliteState.value.isConnected) {
                    performTimingAnalysis()
                }
            }
        }
    }
    
    internal val satelliteManagerListener = object : SatelliteManagerBridge.Listener {
        override fun onModemState(rawState: Int, stateName: String) {
            val mapped = SatelliteManagerBridge.toMonitorState(stateName)
            val linkActive = SatelliteManagerBridge.isLinkActive(stateName)
            val wasActive = modemReportsSatelliteLink == true
            Log.i(TAG, "Satellite modem state: $stateName ($rawState) linkActive=$linkActive")

            modemStateFromPlatform = true
            currentModemState = mapped
            modemReportsSatelliteLink = linkActive
            _satelliteState.update { it.copy(modemState = mapped, satelliteManagerSupported = true) }

            if (linkActive != wasActive) {
                // Positive: the platform itself says the modem is on a satellite link.
                // Negative: the satellite session ended; re-run the shared determination, and
                // force the cleared state through even when the device has no service at all.
                // A session that is merely off never suppresses carrier-roaming NTN, which is
                // still detected from the registration info / operator names.
                coroutineScope.launch { redetermineAfterModemChange(force = !linkActive) }
            }
        }

        override fun onNtnSignalLevel(level: Int) {
            _satelliteState.update { cur ->
                if (cur.isConnected) {
                    cur.copy(
                        ntnSignalStrength = NtnSignalStrength(level = level, dbm = cur.ntnSignalStrength?.dbm),
                        signalStrength = cur.signalStrength ?: level,
                        lastUpdate = System.currentTimeMillis()
                    )
                } else {
                    cur
                }
            }
        }

        override fun onProvisionedChanged(provisioned: Boolean) {
            satelliteProvisioned = provisioned
            updateModemStateInUI()
        }

        override fun onEnabledChanged(enabled: Boolean) {
            satelliteEnabled = enabled
            updateModemStateInUI()
        }
    }

    /**
     * Connection type to report when only the platform modem state says "on satellite" (no
     * operator name or registration flag identifies the provider). The SatelliteManager
     * session on Pixel is Skylo; elsewhere the provider is not knowable from this signal.
     */
    internal fun modemSessionConnectionType(): SatelliteConnectionType =
        if (Build.MANUFACTURER.equals("Google", ignoreCase = true)) {
            SatelliteConnectionType.SKYLO_NTN
        } else {
            SatelliteConnectionType.GENERIC_NTN
        }

    /**
     * Get current satellite status summary
     */
    fun getSatelliteStatusSummary(): SatelliteStatusSummary {
        val state = _satelliteState.value

        return SatelliteStatusSummary(
            isConnected = state.isConnected,
            connectionType = state.connectionType,
            provider = state.provider,
            networkName = state.networkName,
            signalStrength = state.signalStrength,
            capabilities = state.capabilities,
            recentAnomalyCount = connectionHistory.count {
                System.currentTimeMillis() - it.timestamp < 3600000 && !it.wasExpected
            },
            deviceSupported = isDeviceSatelliteCapable(),
            // New fields for enhanced NTN detection
            modemState = state.modemState,
            nrarfcn = state.nrarfcn,
            ntnBand = state.nrarfcn?.let { NTNBands.getNtnBandFromArfcn(it) },
            measuredRttMs = state.measuredRttMs,
            estimatedOrbit = state.estimatedOrbit,
            satelliteManagerSupported = satelliteManagerSupported
        )
    }

    data class SatelliteStatusSummary(
        val isConnected: Boolean,
        val connectionType: SatelliteConnectionType,
        val provider: SatelliteProvider,
        val networkName: String?,
        val signalStrength: Int?,
        val capabilities: SatelliteCapabilities,
        val recentAnomalyCount: Int,
        val deviceSupported: Boolean,
        // New fields for enhanced NTN detection
        val modemState: SatelliteModemState = SatelliteModemState.UNKNOWN,
        val nrarfcn: Int? = null,
        val ntnBand: String? = null,
        val measuredRttMs: Long? = null,
        val estimatedOrbit: OrbitType = OrbitType.UNKNOWN,
        val satelliteManagerSupported: Boolean = false
    )

    /**
     * Convert satellite anomaly to Detection for storage
     */
    fun anomalyToDetection(anomaly: SatelliteAnomaly): Detection {
        val detectionMethod = mapAnomalyToDetectionMethod(anomaly.type)

        val threatLevel = when (anomaly.severity) {
            AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL
            AnomalySeverity.HIGH -> ThreatLevel.HIGH
            AnomalySeverity.MEDIUM -> ThreatLevel.MEDIUM
            AnomalySeverity.LOW -> ThreatLevel.LOW
            AnomalySeverity.INFO -> ThreatLevel.INFO
        }

        val threatScore = when (anomaly.severity) {
            AnomalySeverity.CRITICAL -> 95
            AnomalySeverity.HIGH -> 80
            AnomalySeverity.MEDIUM -> 60
            AnomalySeverity.LOW -> 40
            AnomalySeverity.INFO -> 20
        }

        // Build description from technical details
        val detailsStr = anomaly.technicalDetails.entries.joinToString(", ") { "${it.key}: ${it.value}" }

        return Detection(
            deviceType = DeviceType.SATELLITE_NTN,
            protocol = DetectionProtocol.SATELLITE,
            detectionMethod = detectionMethod,
            deviceName = "🛰️ ${formatAnomalyTypeName(anomaly.type)}",
            macAddress = null,
            ssid = _satelliteState.value.networkName,
            // Level 0 (none) .. 4 (excellent) -> approx. -120 .. -40 dBm
            rssi = _satelliteState.value.signalStrength?.let { -120 + it.coerceIn(0, 4) * 20 } ?: -80,
            signalStrength = when (_satelliteState.value.signalStrength) {
                4 -> DetectionSignalStrength.EXCELLENT
                3 -> DetectionSignalStrength.GOOD
                2 -> DetectionSignalStrength.MEDIUM
                1 -> DetectionSignalStrength.WEAK
                else -> DetectionSignalStrength.VERY_WEAK
            },
            latitude = null, // Could add from location service
            longitude = null,
            threatLevel = threatLevel,
            threatScore = threatScore,
            manufacturer = formatProviderName(_satelliteState.value.provider),
            matchedPatterns = if (detailsStr.isNotEmpty()) detailsStr else anomaly.description,
            // Seen through the telephony stack (NTN is a cellular registration); there is no
            // separate satellite source value
            detectionSource = com.flockyou.data.model.DetectionSource.CELLULAR
        )
    }

    private fun formatAnomalyTypeName(type: SatelliteAnomalyType): String {
        return type.name.split("_").joinToString(" ") { word ->
            word.lowercase().replaceFirstChar { it.uppercase() }
        }
    }

    // ========================================================================
    // Comprehensive Anomaly Detection Engine
    // ========================================================================

    /**
     * Run all anomaly detection checks against the current context
     */
    suspend fun runComprehensiveDetection(context: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
        val anomalies = mutableListOf<SatelliteAnomaly>()

        // Run all detection categories
        anomalies.addAll(detectTimingAnomalies(context))
        anomalies.addAll(detectOrbitalAnomalies(context))
        anomalies.addAll(detectSignalAnomalies(context))
        anomalies.addAll(detectProtocolAnomalies(context))
        anomalies.addAll(detectSecurityAnomalies(context))
        anomalies.addAll(detectCoverageAnomalies(context))
        anomalies.addAll(detectCorrelationAnomalies(context))
        anomalies.addAll(detectBehavioralAnomalies(context))
        anomalies.addAll(detectHardwareAnomalies(context))
        anomalies.addAll(detectProviderAnomalies(context))
        anomalies.addAll(detectMessageAnomalies(context))
        anomalies.addAll(detectEmergencyAnomalies(context))

        // Emit all detected anomalies
        for (anomaly in anomalies) {
            _anomalies.emit(anomaly)
        }

        return anomalies
    }

    // ---------- Timing & Latency Detection ----------

    // ---------- Orbital & Ephemeris Detection ----------

    // ---------- Signal & RF Detection ----------

    // ---------- Protocol & Network Detection ----------

    // ---------- Security Detection ----------

    // ---------- Coverage & Location Detection ----------

    // ---------- Multi-System Correlation Detection ----------

    // ---------- Behavioral Detection ----------

    // ---------- Hardware Detection ----------

    // ---------- Provider-Specific Detection ----------

    // ---------- Message/Data Detection ----------

    // ---------- Emergency Services Detection ----------

    // ---------- Helper Methods ----------

    /**
     * Validate modem state transition
     */
    fun isValidModemTransition(from: SatelliteModemState, to: SatelliteModemState): Boolean {
        return VALID_MODEM_TRANSITIONS[from]?.contains(to) ?: false
    }
}
