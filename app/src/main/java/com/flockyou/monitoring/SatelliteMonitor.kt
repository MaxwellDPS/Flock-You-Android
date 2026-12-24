package com.flockyou.monitoring

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.telephony.ServiceState
import android.telephony.SignalStrength as TelephonySignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.SatelliteThresholds
import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.service.telephony.NullSafeSignalCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Watches whether the phone's cellular registration is a satellite (non-terrestrial, NTN)
 * link and reports the few things about such a link that an Android app can really observe.
 *
 * == What is read ==
 *  - Operator name, SIM operator name and PLMN of every active subscription (any API level).
 *  - NetworkRegistrationInfo's non-terrestrial flag: isNonTerrestrialNetwork() on Android 15+
 *    (some Android 14 builds), its string form from Android 11. Needs READ_PHONE_STATE and
 *    location permission.
 *  - The registered NR cell (NR-ARFCN, signal) and the terrestrial signal strength.
 *  - SatelliteManager modem state, only where SATELLITE_COMMUNICATION is granted (system /
 *    OEM installs); see [SatelliteManagerBridge].
 *  - Networks carrying NetworkCapabilities.TRANSPORT_SATELLITE (Android 15+, any install);
 *    see [SatelliteTransportWatcher]. Listening only.
 *  - The public satellite enabled-state listener (Android 16+, any install): the satellite
 *    radio was switched on, i.e. the phone entered a satellite session.
 *
 * == What is reported ==
 *  - SATELLITE_SWITCHOVER (INFO): every new satellite connection. Not stored as a detection.
 *  - UNEXPECTED_SATELLITE_CONNECTION: on satellite shortly after a usable terrestrial signal,
 *    or after a good terrestrial signal was lost abruptly ([TerrestrialBaseline]).
 *  - SATELLITE_IN_COVERED_AREA: on satellite out of steady, strong terrestrial coverage.
 *  - UNKNOWN_SATELLITE_NETWORK: a satellite-looking network name with no identifiable
 *    provider, whose network Android did not confirm (device-level signals do not count).
 *  - RAPID_SATELLITE_SWITCHING: repeated satellite connections inside a window.
 *  - NRARFCN_NTN_BAND_INVALID: a name-only satellite link whose NR cell is on a terrestrial
 *    frequency.
 *  - FORCED_TO_SATELLITE: a satellite connection that coincides with other detectors'
 *    evidence of disrupted terrestrial service ([ForcedSatelliteCorrelation]).
 * A link that is the user's own declared service is marked expected ([SatelliteExpectation]).
 * The rules are in [SatelliteAnomalyRules], the state machine in [SatelliteDetermination],
 * the name / flag classification in [SatelliteClassification].
 *
 * == What is not measured ==
 * Nothing about the satellite link itself: Android exposes no round-trip time, timing
 * advance, Doppler, HARQ, cipher or ephemeris data for NTN to an app. An earlier network RTT
 * probe was removed because it sent traffic off-device and did not measure the radio link.
 * Nothing in this monitor touches the network.
 *
 * == Timing ==
 * One loop evaluates every [periodicCheckIntervalMs] (5-60 s, [updateScanTiming]); telephony
 * callbacks (API 31+) only wake that loop early. Connection anomalies fire on the
 * disconnected -> connected transition only, for every subscription on its own
 * ([SatelliteTracker]); the published state is the primary subscription's.
 */
class SatelliteMonitor(
    internal val context: Context,
    internal val errorCallback: com.flockyou.service.DetectorCallback? = null
) {

    companion object {
        internal const val TAG = "SatelliteMonitor"

        // T-Mobile / Starlink direct-to-cell network names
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

        // Skylo NTN network names (Pixel Satellite SOS)
        val SKYLO_NETWORK_NAMES = setOf(
            "Skylo",
            "Skylo NTN",
            "Satellite SOS"
        )

        /** 3GPP NTN bands, as NR-ARFCN ranges of the downlink. */
        object NTNBands {
            // NR-ARFCN ranges for the NTN downlink bands (3GPP TS 38.101-5).
            // Below 3 GHz the global raster is 5 kHz (TS 38.104 section 5.4.2.1), so
            // N_REF = F_REF[MHz] / 0.005 = F_REF[MHz] * 200:
            //   n253 DL 1518.0-1525.0 MHz -> 303600-305000
            //   n255 DL 1525.0-1559.0 MHz -> 305000-311800
            //   n256 DL 2170.0-2200.0 MHz -> 434000-440000
            //   n254 DL 2483.5-2500.0 MHz -> 496700-500000
            // These ranges overlap terrestrial bands (n24, n65/n66, n53/n41), so an ARFCN
            // inside them is consistent with NTN but never proves it on its own.
            const val NRARFCN_NTN_L_BAND_LOW = 303600
            const val NRARFCN_NTN_L_BAND_HIGH = 311800
            const val NRARFCN_NTN_S_BAND_LOW = 434000
            const val NRARFCN_NTN_S_BAND_HIGH = 440000
            const val NRARFCN_NTN_N254_LOW = 496700
            const val NRARFCN_NTN_N254_HIGH = 500000

            fun isValidNtnArfcn(nrarfcn: Int): Boolean =
                nrarfcn in NRARFCN_NTN_L_BAND_LOW..NRARFCN_NTN_L_BAND_HIGH ||
                    nrarfcn in NRARFCN_NTN_S_BAND_LOW..NRARFCN_NTN_S_BAND_HIGH ||
                    nrarfcn in NRARFCN_NTN_N254_LOW..NRARFCN_NTN_N254_HIGH

            fun getNtnBandFromArfcn(nrarfcn: Int): String? = when (nrarfcn) {
                in NRARFCN_NTN_L_BAND_LOW..NRARFCN_NTN_L_BAND_HIGH -> "L-band (n253/n255)"
                in NRARFCN_NTN_S_BAND_LOW..NRARFCN_NTN_S_BAND_HIGH -> "S-band (n256)"
                in NRARFCN_NTN_N254_LOW..NRARFCN_NTN_N254_HIGH -> "S-band (n254)"
                else -> null
            }
        }

        /**
         * Radio technology of the registration that is on satellite, from the subscription's
         * data network type. Android does not say which NTN flavour (NB-IoT / eMTC) a link
         * uses, so only what the network type states is reported.
         */
        object NTRadioTechnology {
            const val UNKNOWN = 0
            const val NR_NTN = 2
            const val LTE = 5
        }

        const val DEFAULT_PERIODIC_CHECK_INTERVAL_MS = 5000L

        /** Shortest gap between two evaluations when callbacks keep waking the loop. */
        internal const val MIN_EVALUATION_SPACING_MS = 1000L

        internal const val MAX_HISTORY_SIZE = 100

        /** Longest wait for the other detectors' evidence (a small local database read). */
        private const val FORCED_EVIDENCE_TIMEOUT_MS = 3000L

        const val FEATURE_TELEPHONY_SATELLITE = "android.hardware.telephony.satellite"
    }

    internal val telephonyManager: TelephonyManager by lazy {
        context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    }

    internal var coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private var telephonyCallback: TelephonyCallback? = null

    @Volatile
    private var periodicCheckIntervalMs: Long = DEFAULT_PERIODIC_CHECK_INTERVAL_MS

    /** Effective thresholds; the defaults reproduce the built-in constants. */
    @Volatile
    internal var thresholds: ThresholdMapping.SatelliteEffective =
        ThresholdMapping.satellite(SatelliteThresholds())

    internal val _satelliteState = MutableStateFlow(SatelliteConnectionState())
    val satelliteState: StateFlow<SatelliteConnectionState> = _satelliteState.asStateFlow()

    // No replay: this monitor outlives scan stop/start, and a replay cache made every new
    // collector re-process old anomalies as fresh detections.
    internal val _anomalies = MutableSharedFlow<SatelliteAnomaly>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val anomalies: SharedFlow<SatelliteAnomaly> = _anomalies.asSharedFlow()

    private val _connectionHistory = MutableStateFlow<List<SatelliteConnectionEvent>>(emptyList())

    /** Satellite connections seen since monitoring started, oldest first. */
    val connectionHistory: StateFlow<List<SatelliteConnectionEvent>> = _connectionHistory.asStateFlow()

    /** Per-subscription connection state, baselines and history (pure; see [SatelliteTracker]). */
    private val tracker = SatelliteTracker()

    /**
     * Serializes the tracker and the published state between an evaluation and
     * [stopMonitoring]. An evaluation that began before a stop commits nothing after it:
     * [generation] changes under this lock, and every commit checks it under the same lock.
     */
    private val lifecycleLock = Any()

    @Volatile
    internal var generation = 0L

    /** Wakes the evaluation loop early (telephony callbacks, modem state changes). */
    private val evaluationRequests = EvaluationRequests(MIN_EVALUATION_SPACING_MS)

    private val evaluationMutex = Mutex()

    // SatelliteManager (reflective; see SatelliteMonitorManager.kt)
    // Written by SatelliteManager callbacks and stopMonitoring, read by the evaluation loop
    @Volatile
    internal var satelliteManagerSupported = false
    @Volatile
    internal var currentModemState: SatelliteModemState = SatelliteModemState.UNKNOWN
    @Volatile
    internal var satelliteEnabled: Boolean? = null

    /** Last provisioning answer of SatelliteManager; the tracker's state does not carry it. */
    @Volatile
    internal var satelliteProvisioned: Boolean? = null
    @Volatile
    internal var satelliteManagerBridge: SatelliteManagerBridge? = null

    /**
     * Platform modem state says the modem holds a satellite link: true / false once a
     * SatelliteManager modem-state callback has fired, null when none has (no permission,
     * API absent). Only `true` is treated as authoritative.
     */
    @Volatile
    internal var modemReportsSatelliteLink: Boolean? = null

    /** True once [currentModemState] comes from a real modem-state callback. */
    @Volatile
    internal var modemStateFromPlatform = false

    /**
     * The modem-state callback says a satellite session is open: the modem is in any state but
     * off, a link or not. Cellular service may be down because of it. See [satelliteSessionOpen].
     */
    @Volatile
    internal var modemSessionOpen = false

    /** The modem is switching to satellite: an "enabled = false" now is the old answer. */
    @Volatile
    private var modemEnabling = false

    /** Repeats failed SatelliteManager registrations (see SatelliteMonitorManager.kt). */
    internal var registrationRetryJob: Job? = null

    /** Set once isNonTerrestrialNetwork() is found missing, so the lookup is not retried. */
    @Volatile
    internal var nonTerrestrialAccessorMissing = false

    /** Set once isNonTerrestrialNetwork() answered: the registration flag is first-hand. */
    @Volatile
    internal var nonTerrestrialAccessorWorked = false

    /** The phone has the satellite telephony system feature (pre-fills the expectation). */
    @Volatile
    internal var satelliteFeatureDeclared = false

    /** The user's "my carrier or phone has satellite service" choice; null = not chosen. */
    @Volatile
    private var serviceExpectedByUser: Boolean? = null

    /** Satellite network transport callback (Android 15+); null while stopped. */
    private var transportWatcher: SatelliteTransportWatcher? = null

    /**
     * Supplies what the other detectors know around a satellite attach (recent cellular and
     * jamming detections, trusted cells near the place) for [ForcedSatelliteCorrelation].
     * Set by the scanning service; without it the correlation does not run.
     */
    @Volatile
    internal var forcedEvidenceProvider: (suspend (attachWallMs: Long) -> ForcedSatelliteCorrelation.Evidence)? = null

    data class SatelliteConnectionState(
        val isConnected: Boolean = false,
        val connectionType: SatelliteConnectionType = SatelliteConnectionType.NONE,
        val networkName: String? = null,
        /** Registered PLMN (or the SIM operator name when the PLMN is not readable). */
        val operatorName: String? = null,
        /** One of [NTRadioTechnology]. */
        val radioTechnology: Int = NTRadioTechnology.UNKNOWN,
        /** Signal level 0-4 while connected. */
        val signalStrength: Int? = null,
        val lastUpdate: Long = System.currentTimeMillis(),
        val provider: SatelliteProvider = SatelliteProvider.UNKNOWN,
        /**
         * Android itself says a satellite link exists, as opposed to an operator name alone:
         * the registration NTN flag, the satellite modem state, a network with the satellite
         * transport, or the satellite radio switched on. The last three are device-level:
         * they confirm that the phone has a satellite link, not which network it is.
         */
        val platformConfirmed: Boolean = false,
        /**
         * The identity of the named network is confirmed: the subscription's own registration
         * NTN flag, or a link that relies on no network name (modem / transport / session
         * only). Device-level signals do not set it, so they never suppress the unknown-network
         * finding, the band check or the expected-service lowering for a named network.
         */
        val networkConfirmed: Boolean = false,
        /** Every source that currently says "satellite"; empty while not connected. */
        val evidence: Set<SatelliteEvidence> = emptySet(),
        /**
         * The link is the user's own, expected satellite service: the user (or the phone's
         * declared satellite feature) says there is such a service and the link is
         * platform-confirmed or on the SIM's own carrier. See [SatelliteExpectation].
         */
        val expectedService: Boolean = false,
        /** Subscription that is on satellite; null for a modem-only session. */
        val subscriptionId: Int? = null,
        val modemState: SatelliteModemState = SatelliteModemState.UNKNOWN,
        val ntnSignalStrength: NtnSignalStrength? = null,
        /** NR-ARFCN of the registered NR cell, when there is one. */
        val nrarfcn: Int? = null,
        /** The device declares satellite support (system feature or SatelliteManager). */
        val satelliteManagerSupported: Boolean = false,
        val cellInfo: SatelliteCellInfo? = null,
        val observation: SatelliteObservation = SatelliteObservation(),
        /** Wall time the current connection was first seen; null while not connected. */
        val connectedSince: Long? = null,
        /**
         * What the primary subscription is on while there is no satellite link, so the screen
         * has something to show between connections. Null while connected and when nothing
         * about the serving network could be read.
         */
        val terrestrial: TerrestrialLink? = null,
        /**
         * The device is set up (provisioned) for satellite service, as SatelliteManager says
         * (system / OEM installs); null when it has not said. Display only.
         */
        val provisioned: Boolean? = null
    )

    /** The ground network a subscription is registered on (display only; no rule reads it). */
    data class TerrestrialLink(
        val networkName: String? = null,
        /** Registered PLMN (MCC+MNC). */
        val plmn: String? = null,
        val signalDbm: Int? = null
    )

    /** An independent source saying the phone is on a satellite link. */
    enum class SatelliteEvidence {
        /** Operator / SIM operator name. The only source that is not a platform confirmation. */
        NETWORK_NAME,

        /** NetworkRegistrationInfo non-terrestrial flag. */
        REGISTRATION_FLAG,

        /** SatelliteManager modem state (system / OEM installs). */
        MODEM_STATE,

        /** A network with NetworkCapabilities.TRANSPORT_SATELLITE (Android 15+). */
        NETWORK_TRANSPORT,

        /** Satellite radio switched on, from the public enabled-state listener (Android 16+). */
        SESSION_ENABLED
    }

    /** Where the registration's "non-terrestrial" answer comes from on this device. */
    enum class RegistrationFlagSource {
        /** Not readable: below Android 11, or permission missing. Names are the only evidence. */
        UNAVAILABLE,

        /** Parsed from the registration's text form (Android 11-14). */
        TEXT,

        /** NetworkRegistrationInfo.isNonTerrestrialNetwork() (Android 15+). */
        PLATFORM
    }

    /** What this install can actually observe; shown in the UI instead of a blanket "monitoring". */
    data class SatelliteObservation(
        /** The evaluation loop has run at least once. */
        val evaluated: Boolean = false,
        /** At least one subscription reported an operator name or PLMN. */
        val operatorInfoReadable: Boolean = false,
        val registrationFlag: RegistrationFlagSource = RegistrationFlagSource.UNAVAILABLE,
        /** Terrestrial signal strength is readable (needed for the "unexpected" checks). */
        val terrestrialSignalReadable: Boolean = false,
        /** At least one privileged SatelliteManager callback is registered (system / OEM installs). */
        val modemCallbacks: Boolean = false,
        /** The modem-state callback itself is registered: the only one that reports a satellite link. */
        val modemStateCallback: Boolean = false,
        val subscriptionsMonitored: Int = 0,
        /** The satellite network transport callback is registered (Android 15+). */
        val transportCallback: Boolean = false,
        /**
         * Why the transport callback is not registered on a device where it could be (Android
         * 15+): the platform lacks the transport, or registration was refused. Null below
         * Android 15 and when registered.
         */
        val transportCallbackProblem: String? = null,
        /** The public satellite enabled-state listener is registered (Android 16+). */
        val sessionListener: Boolean = false
    ) {
        /** Nothing identifies a satellite link here except the network name. */
        val nameOnly: Boolean
            get() = registrationFlag == RegistrationFlagSource.UNAVAILABLE && !modemStateCallback &&
                !transportCallback && !sessionListener
    }

    enum class SatelliteConnectionType {
        NONE,
        T_MOBILE_STARLINK,      // T-Mobile + SpaceX direct to cell
        SKYLO_NTN,              // Pixel Satellite SOS
        GENERIC_NTN,            // Other 3GPP NTN
        PROPRIETARY,            // Not produced; kept for stored / serialized values
        UNKNOWN_SATELLITE       // Not produced; kept for stored / serialized values
    }

    enum class SatelliteProvider {
        UNKNOWN,
        STARLINK,
        SKYLO,
        GLOBALSTAR,
        AST_SPACEMOBILE,
        LYNK,
        IRIDIUM,
        INMARSAT
    }

    /** Satellite modem state from SatelliteManager (system / OEM installs only). */
    enum class SatelliteModemState {
        UNKNOWN,
        IDLE,
        LISTENING,
        NOT_CONNECTED,
        CONNECTED,
        DATAGRAM_TRANSFERRING,
        DATAGRAM_RETRYING,
        DISABLED
    }

    data class NtnSignalStrength(
        val level: Int,          // 0-4
        val dbm: Int?
    )

    /** The registered NR cell while on a satellite connection. */
    data class SatelliteCellInfo(
        val mcc: String? = null,
        val mnc: String? = null,
        val plmn: String? = null,
        val nci: Long? = null,
        val tac: Int? = null,
        val pci: Int? = null,
        val nrarfcn: Int? = null,
        val csiRsrp: Int? = null,
        val csiRsrq: Int? = null,
        val csiSinr: Int? = null,
        val ssRsrp: Int? = null,
        val ssRsrq: Int? = null,
        val ssSinr: Int? = null,
        val signalStrength: NtnSignalStrength? = null,
        /** The NR-ARFCN lies in a 3GPP NTN band (consistent with NTN, not proof of it). */
        val isNtnBand: Boolean = false,
        val bandName: String? = null,
        val timestamp: Long = System.currentTimeMillis()
    )

    data class SatelliteAnomaly(
        val type: SatelliteAnomalyType,
        val severity: AnomalySeverity,
        val timestamp: Long = System.currentTimeMillis(),
        val description: String,
        val technicalDetails: Map<String, Any> = emptyMap(),
        val recommendations: List<String> = emptyList(),
        /**
         * The satellite connection this anomaly belongs to (subscription and attach time).
         * With the anomaly type it is the stored row's identity: one row per type per
         * connection. Null only for anomalies built outside the monitor.
         */
        val episodeKey: String? = null,
        /**
         * The connection state the anomaly was raised for (with two SIMs it may not be the
         * published one). Not sent over IPC.
         */
        @Transient val connection: SatelliteConnectionState? = null
    )

    /** Every value has a producer in [SatelliteAnomalyRules] or [ForcedSatelliteCorrelation]. */
    enum class SatelliteAnomalyType {
        /** Informational: a new satellite connection. */
        SATELLITE_SWITCHOVER,

        /** On satellite shortly after a usable terrestrial signal. */
        UNEXPECTED_SATELLITE_CONNECTION,

        /** Satellite-looking network name, no identifiable provider, no platform confirmation. */
        UNKNOWN_SATELLITE_NETWORK,

        /** On satellite out of steady, strong terrestrial coverage. */
        SATELLITE_IN_COVERED_AREA,

        /** Repeated satellite connections inside the rapid-switching window. */
        RAPID_SATELLITE_SWITCHING,

        /** Name-only satellite link whose NR cell is outside the NTN bands. */
        NRARFCN_NTN_BAND_INVALID,

        /** Satellite connection together with evidence of disrupted terrestrial service. */
        FORCED_TO_SATELLITE
    }

    enum class AnomalySeverity {
        INFO,
        LOW,
        MEDIUM,
        HIGH,
        CRITICAL
    }

    data class SatelliteConnectionEvent(
        val timestamp: Long,
        val connectionType: SatelliteConnectionType,
        val networkName: String?,
        /** False when a usable terrestrial signal was seen just before the switch. */
        val wasExpected: Boolean,
        val terrestrialSignalAtSwitch: Int?,
        /** How long the connection lasted, once it has ended. */
        val duration: Long? = null
    )

    /**
     * Start monitoring. Needs READ_PHONE_STATE for anything beyond operator names; the caller
     * checks it and reports the missing permission.
     */
    fun startMonitoring() {
        Log.i(TAG, "Starting Satellite Monitor")
        try {
            checkDeviceSatelliteSupport()
            registerTelephonyCallback()
            startTransportWatcher()
            startEvaluationLoop()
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

    /** @param intervalSeconds time between evaluations (5-60 seconds) */
    fun updateScanTiming(intervalSeconds: Int) {
        periodicCheckIntervalMs = intervalSeconds.coerceIn(5, 60) * 1000L
        Log.d(TAG, "Updated scan timing: ${periodicCheckIntervalMs}ms")
    }

    /** Apply the user's threshold sliders (defaults reproduce the built-in constants). */
    fun applyThresholds(settings: SatelliteThresholds) {
        thresholds = ThresholdMapping.satellite(settings)
    }

    /**
     * The user's "my carrier or phone has satellite service" setting (null = not chosen, the
     * phone's declared satellite feature decides). Takes effect at the next evaluation.
     */
    fun setServiceExpected(userChoice: Boolean?) {
        if (serviceExpectedByUser == userChoice) return
        serviceExpectedByUser = userChoice
        requestEvaluation()
    }

    /**
     * Android 15+: observe networks that carry the satellite transport. A network appearing
     * wakes the loop; the last one going away also forces the cleared state through.
     */
    private fun startTransportWatcher() {
        transportWatcher?.stop()
        val watcher = SatelliteTransportWatcher(context) { active -> requestEvaluation(force = !active) }
        transportWatcher = watcher
        watcher.start()
    }

    fun stopMonitoring() {
        Log.i(TAG, "Stopping Satellite Monitor")

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephonyCallback?.let { telephonyManager.unregisterTelephonyCallback(it) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering telephony callback", e)
        }
        telephonyCallback = null

        // SatelliteManager listeners hold a reference to this monitor
        try {
            satelliteManagerBridge?.unregisterAll()
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering SatelliteManager listeners", e)
        }
        satelliteManagerBridge = null
        registrationRetryJob?.cancel()
        registrationRetryJob = null
        // A stale link or "enabled" would read as a satellite session after a restart
        clearModemCallbackState()
        satelliteProvisioned = null

        transportWatcher?.stop()
        transportWatcher = null

        // Cancel and recreate the scope for a later restart
        coroutineScope.cancel()
        coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

        // Drop connection state so a stale "connected" does not survive a stop/start. Under
        // the lifecycle lock with a new generation: an evaluation still in flight (the scope
        // is cancelled cooperatively) cannot write a connected state after this reset, which
        // would make the next attach after a restart an update with no connection anomalies.
        synchronized(lifecycleLock) {
            generation++
            tracker.reset()
            _satelliteState.update { cur ->
                SatelliteConnectionState(satelliteManagerSupported = cur.satelliteManagerSupported)
            }
            evaluationRequests.clear()
            _connectionHistory.value = emptyList()
        }

        errorCallback?.onDetectorStopped(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
    }

    /** Ask for an evaluation now instead of at the next interval. */
    internal fun requestEvaluation(force: Boolean = false) {
        evaluationRequests.request(force)
    }

    /**
     * Telephony callbacks (API 31+) only wake the evaluation loop: every path then reads the
     * same per-subscription snapshot, so a callback and the poll cannot disagree. Below
     * API 31 the loop alone runs.
     */
    private fun registerTelephonyCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            telephonyCallback?.let { telephonyManager.unregisterTelephonyCallback(it) }

            // Null payloads are dropped by the Java base class (see NullSafeCellCallback)
            val callback = object : NullSafeSignalCallback() {
                override fun onService(state: ServiceState) {
                    requestEvaluation()
                }

                override fun onSignal(signal: TelephonySignalStrength) {
                    requestEvaluation()
                }
            }
            telephonyCallback = callback
            telephonyManager.registerTelephonyCallback(context.mainExecutor, callback)
        } catch (e: Exception) {
            // The loop still polls; callbacks only make it react sooner
            Log.w(TAG, "Telephony callback not registered: ${e.message}")
            telephonyCallback = null
        }
    }

    private fun startEvaluationLoop() {
        coroutineScope.launch {
            while (isActive) {
                try {
                    evaluate()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error in satellite evaluation", e)
                }
                evaluationRequests.awaitNext(periodicCheckIntervalMs)
            }
        }
    }

    /**
     * One evaluation: read every subscription, then hand the readings to the [tracker], which
     * keeps the terrestrial baselines fresh, runs the state machine for every subscription
     * and raises the anomalies of whatever changed. Only the reads and the forced-to-satellite
     * evidence lookup happen outside the lifecycle lock.
     */
    internal suspend fun evaluate() = evaluationMutex.withLock {
        val gen = generation
        val force = evaluationRequests.takeForce()

        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val hasPhoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED

        val snapshots = readSubscriptions(hasPhoneState)
        val modemLink = modemReportsSatelliteLink == true
        val transportActive = transportWatcher?.active == true
        // Android 16 public listener: the satellite radio is switched on. Used only where no
        // modem-state callback gives the precise link state (then that decides).
        val sessionEnabled = satelliteEnabled == true && !modemStateFromPlatform
        // Read after the snapshots: the modem reports the session before cellular goes down, so
        // a snapshot without service never comes with a stale "no session"
        val sessionOpen = satelliteSessionOpen()

        val observation = SatelliteObservation(
            evaluated = true,
            operatorInfoReadable = snapshots.any { it.operatorName.isNotBlank() || it.plmn.isNotBlank() },
            // TEXT only when the text really carried the value (stock Android 11-13 text has
            // none: detection is then name-only and the UI says so)
            registrationFlag = when {
                nonTerrestrialAccessorWorked -> RegistrationFlagSource.PLATFORM
                snapshots.any { it.registrationFlagInText } -> RegistrationFlagSource.TEXT
                else -> RegistrationFlagSource.UNAVAILABLE
            },
            terrestrialSignalReadable = snapshots.any { it.signalReadable },
            modemCallbacks = (satelliteManagerBridge?.privilegedRegistrations ?: 0) > 0,
            modemStateCallback = satelliteManagerBridge?.modemStateRegistered == true,
            subscriptionsMonitored = snapshots.size,
            transportCallback = transportWatcher?.registered == true,
            transportCallbackProblem = transportWatcher?.failure,
            sessionListener = (satelliteManagerBridge?.publicRegistrations ?: 0) > 0
        )

        val poll = SatelliteTracker.Poll(
            snapshots = snapshots,
            modemLinkActive = modemLink,
            transportActive = transportActive,
            sessionEnabled = sessionEnabled,
            sessionOpen = sessionOpen,
            modemSessionType = modemSessionConnectionType(),
            serviceExpected = SatelliteExpectation.serviceExpected(serviceExpectedByUser, satelliteFeatureDeclared),
            force = force,
            nowWall = nowWall,
            nowElapsed = nowElapsed,
            thresholds = thresholds,
            intervalMs = periodicCheckIntervalMs,
            observation = observation
        )

        val step = synchronized(lifecycleLock) {
            if (gen != generation) return@withLock
            val result = tracker.step(_satelliteState.value, poll) { snap ->
                extractSatelliteCellInfo(snap.telephony ?: telephonyManager)
            }
            // The SatelliteManager callbacks own the modem fields; keep what they wrote meanwhile
            _satelliteState.update { cur ->
                result.state.copy(
                    modemState = cur.modemState,
                    provisioned = satelliteProvisioned,
                    satelliteManagerSupported = cur.satelliteManagerSupported || result.state.satelliteManagerSupported
                )
            }
            _connectionHistory.value = tracker.history
            result.anomalies.forEach { _anomalies.tryEmit(it) }
            result
        }

        // Forced-to-satellite: the other detectors' evidence is a small local read
        for (request in step.forcedRequests) {
            val evidence = fetchForcedEvidence(request.attachWallMs)
            synchronized(lifecycleLock) {
                if (gen != generation) return@withLock
                tracker.completeForced(request, evidence, System.currentTimeMillis())?.let { _anomalies.tryEmit(it) }
            }
        }

        // Health: a check only counts when something could be read
        if (observation.operatorInfoReadable || observation.registrationFlag != RegistrationFlagSource.UNAVAILABLE) {
            errorCallback?.onScanSuccess(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
        }
    }

    /** What the other detectors know around the attach; empty without a provider, null when unreadable. */
    private suspend fun fetchForcedEvidence(attachWallMs: Long): ForcedSatelliteCorrelation.Evidence? {
        val provider = forcedEvidenceProvider ?: return ForcedSatelliteCorrelation.Evidence()
        return try {
            withTimeoutOrNull(FORCED_EVIDENCE_TIMEOUT_MS) { provider(attachWallMs) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Forced-to-satellite evidence unavailable: ${e.message}")
            null
        }
    }

    /**
     * A satellite session is open on the device, linked or not. The modem-state callback
     * decides where there is one, so a stale "enabled" cannot keep a session open after the
     * modem reported off; otherwise the enabled state does.
     */
    private fun satelliteSessionOpen(): Boolean =
        if (modemStateFromPlatform) modemSessionOpen else satelliteEnabled == true

    /** Forget everything the SatelliteManager callbacks said about a session or link. */
    private fun clearModemCallbackState() {
        modemReportsSatelliteLink = null
        modemSessionOpen = false
        modemEnabling = false
        modemStateFromPlatform = false
        satelliteEnabled = null
        currentModemState = SatelliteModemState.UNKNOWN
    }

    internal val satelliteManagerListener = object : SatelliteManagerBridge.Listener {
        override fun onModemState(rawState: Int, stateName: String) {
            val mapped = SatelliteManagerBridge.toMonitorState(stateName)
            val linkActive = SatelliteManagerBridge.isLinkActive(stateName)
            val sessionOpen = SatelliteManagerBridge.isSessionOpen(stateName)
            val wasActive = modemReportsSatelliteLink == true
            val wasOpen = modemSessionOpen
            Log.i(TAG, "Satellite modem state: $stateName ($rawState) linkActive=$linkActive")

            modemSessionOpen = sessionOpen
            modemEnabling = stateName == SatelliteManagerBridge.STATE_ENABLING
            modemStateFromPlatform = true
            currentModemState = mapped
            modemReportsSatelliteLink = linkActive
            satelliteManagerSupported = true
            _satelliteState.update { it.copy(modemState = mapped, satelliteManagerSupported = true) }

            if (linkActive != wasActive || sessionOpen != wasOpen) {
                // Positive: the platform itself says the modem is on a satellite link.
                // Negative: the session ended; force the cleared state through even when
                // the device has no service at all. A link lost while the session stays open
                // is kept by the tracker (one session, one connection); the session closing
                // ends it. A session that is merely off never
                // suppresses carrier-roaming NTN, which is still detected from the
                // registration info / operator names.
                requestEvaluation(force = !linkActive && (wasActive || wasOpen))
            }
        }

        override fun onNtnSignalLevel(level: Int) {
            _satelliteState.update { cur ->
                if (cur.isConnected) {
                    cur.copy(
                        ntnSignalStrength = NtnSignalStrength(level = level, dbm = cur.ntnSignalStrength?.dbm),
                        signalStrength = level,
                        lastUpdate = System.currentTimeMillis()
                    )
                } else {
                    cur
                }
            }
        }

        override fun onProvisionedChanged(provisioned: Boolean) {
            Log.i(TAG, "Satellite provisioned: $provisioned")
            satelliteProvisioned = provisioned
            _satelliteState.update { it.copy(provisioned = provisioned) }
        }

        override fun onEnabledChanged(enabled: Boolean) {
            val was = satelliteEnabled
            satelliteEnabled = enabled
            // Off is off: a link or session the modem callback never ended (its last callback
            // lost) must not stay
            val stale = !enabled && !modemEnabling && (modemReportsSatelliteLink == true || modemSessionOpen)
            if (stale) {
                modemReportsSatelliteLink = false
                modemSessionOpen = false
                currentModemState = SatelliteModemState.DISABLED
            }
            publishModemState()
            // Session signal: the satellite radio was switched on or off. On: evaluate now.
            // Off after on: the session ended, force the cleared state through even with no
            // service. (Where modem-state callbacks exist they decide; see evaluate().)
            if (stale || (was != enabled && (enabled || was == true))) requestEvaluation(force = !enabled)
        }

        override fun onCallbacksLost() {
            Log.w(TAG, "Phone process died: satellite callbacks lost, registering again")
            clearModemCallbackState()
            publishModemState()
            requestEvaluation(force = true)
            scheduleRegistrationRetry()
        }
    }

    /**
     * Connection type to report when only the platform modem state says "on satellite" (no
     * operator name or registration flag identifies the provider); also used for the enabled-
     * state session signal. The SatelliteManager session on Pixel is Skylo; elsewhere the
     * provider is not knowable from this signal.
     */
    internal fun modemSessionConnectionType(): SatelliteConnectionType =
        if (Build.MANUFACTURER.equals("Google", ignoreCase = true)) {
            SatelliteConnectionType.SKYLO_NTN
        } else {
            SatelliteConnectionType.GENERIC_NTN
        }
}
