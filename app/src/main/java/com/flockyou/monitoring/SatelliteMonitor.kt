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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
 *  - UNEXPECTED_SATELLITE_CONNECTION: on satellite shortly after a usable terrestrial signal.
 *  - SATELLITE_IN_COVERED_AREA: on satellite out of steady, strong terrestrial coverage.
 *  - UNKNOWN_SATELLITE_NETWORK: a satellite-looking network name with no identifiable
 *    provider and no platform confirmation.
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
 * disconnected -> connected transition only.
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

    /** Terrestrial signal record per subscription id ([DEFAULT_SUBSCRIPTION] when unknown). */
    private val baselines = java.util.concurrent.ConcurrentHashMap<Int, TerrestrialBaseline>()

    /** Wakes the evaluation loop early (telephony callbacks, modem state changes). */
    private val evaluationRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /** The platform said the satellite link ended: clear the state even with no service. */
    @Volatile
    private var forceNextEvaluation = false

    private val evaluationMutex = Mutex()

    // SatelliteManager (reflective; see SatelliteMonitorManager.kt)
    internal var satelliteManagerSupported = false
    internal var currentModemState: SatelliteModemState = SatelliteModemState.UNKNOWN
    internal var satelliteEnabled: Boolean? = null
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

    /** Set once isNonTerrestrialNetwork() is found missing, so the lookup is not retried. */
    @Volatile
    internal var nonTerrestrialAccessorMissing = false

    /** Set once isNonTerrestrialNetwork() answered: the registration flag is first-hand. */
    @Volatile
    internal var nonTerrestrialAccessorWorked = false

    /** NR-ARFCN already reported as outside the NTN bands for the current connection. */
    @Volatile
    private var lastReportedInvalidNrarfcn: Int? = null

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

    /** The current connection's attach time and the forced-to-satellite signs already reported. */
    private class ForcedCheck(val attachWallMs: Long, var reportedSigns: Int = 0)

    private var forcedCheck: ForcedCheck? = null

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
         * The platform itself confirmed the session (registration NTN flag or modem link),
         * as opposed to an operator name alone.
         */
        val platformConfirmed: Boolean = false,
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
        val observation: SatelliteObservation = SatelliteObservation()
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
        /** SatelliteManager modem callbacks are registered (system / OEM installs). */
        val modemCallbacks: Boolean = false,
        val subscriptionsMonitored: Int = 0,
        /** The satellite network transport callback is registered (Android 15+). */
        val transportCallback: Boolean = false,
        /** The public satellite enabled-state listener is registered (Android 16+). */
        val sessionListener: Boolean = false
    ) {
        /** Nothing identifies a satellite link here except the network name. */
        val nameOnly: Boolean
            get() = registrationFlag == RegistrationFlagSource.UNAVAILABLE && !modemCallbacks &&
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
        val recommendations: List<String> = emptyList()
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
        modemReportsSatelliteLink = null
        modemStateFromPlatform = false
        // A stale "enabled" would read as a satellite session after a restart
        satelliteEnabled = null

        transportWatcher?.stop()
        transportWatcher = null

        // Cancel and recreate the scope for a later restart
        coroutineScope.cancel()
        coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

        // Drop connection state so a stale "connected" does not survive a stop/start
        _satelliteState.update { cur ->
            SatelliteConnectionState(satelliteManagerSupported = cur.satelliteManagerSupported)
        }
        lastReportedInvalidNrarfcn = null
        forcedCheck = null
        forceNextEvaluation = false
        baselines.clear()
        _connectionHistory.value = emptyList()

        errorCallback?.onDetectorStopped(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
    }

    /** Ask for an evaluation now instead of at the next interval. */
    internal fun requestEvaluation(force: Boolean = false) {
        if (force) forceNextEvaluation = true
        evaluationRequests.tryEmit(Unit)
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

            val callback = object : TelephonyCallback(),
                TelephonyCallback.ServiceStateListener,
                TelephonyCallback.SignalStrengthsListener {

                override fun onServiceStateChanged(serviceState: ServiceState) {
                    requestEvaluation()
                }

                override fun onSignalStrengthsChanged(signalStrength: TelephonySignalStrength) {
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
                delay(MIN_EVALUATION_SPACING_MS)
                withTimeoutOrNull((periodicCheckIntervalMs - MIN_EVALUATION_SPACING_MS).coerceAtLeast(1L)) {
                    evaluationRequests.first()
                }
            }
        }
    }

    /**
     * One evaluation: read every subscription, keep the terrestrial baselines fresh, run the
     * state machine and raise the anomalies of whatever changed.
     */
    internal suspend fun evaluate() = evaluationMutex.withLock {
        val force = forceNextEvaluation
        forceNextEvaluation = false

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
        val platformSession = modemLink || transportActive || sessionEnabled
        val current = _satelliteState.value

        // Refresh the terrestrial baseline of every subscription that is not on satellite.
        // (It used to be refreshed only by change-driven callbacks, so the last sample was
        // usually older than the window and "unexpected satellite" almost never fired.)
        if (!platformSession) {
            snapshots.forEach { snap ->
                val dbm = snap.signalDbm
                if (snap.connectionType == SatelliteConnectionType.NONE && dbm != null) {
                    baselines.getOrPut(snap.subscriptionId) { TerrestrialBaseline() }.record(nowElapsed, dbm)
                }
            }
        }

        val chosen = chooseSnapshot(snapshots, current.subscriptionId)
        val onSatellite = chosen != null && chosen.connectionType != SatelliteConnectionType.NONE
        val cellInfo = if (onSatellite || platformSession) extractSatelliteCellInfo(chosen?.telephony ?: telephonyManager) else null

        val input = SatelliteDetermination.Input(
            connectionType = chosen?.connectionType ?: SatelliteConnectionType.NONE,
            networkName = chosen?.operatorName.orEmpty(),
            simOperatorName = chosen?.simOperatorName.orEmpty(),
            plmn = chosen?.plmn.orEmpty(),
            ntnFlag = chosen?.ntnFlag,
            radioTechnology = chosen?.radioTechnology?.takeIf { onSatellite },
            modemLinkActive = modemLink,
            modemSessionType = modemSessionConnectionType(),
            satelliteTransportActive = transportActive,
            sessionEnabled = sessionEnabled,
            serviceExpected = SatelliteExpectation.serviceExpected(serviceExpectedByUser, satelliteFeatureDeclared),
            homeCarrier = chosen != null && onSatellite && SatelliteClassification.isHomeCarrier(
                chosen.operatorName, chosen.plmn, chosen.simPlmn, chosen.simOperatorName
            ),
            legacyRadio = chosen?.legacyRadio == true && onSatellite,
            subscriptionId = chosen?.subscriptionId?.takeIf { onSatellite },
            cellInfo = cellInfo,
            force = force,
            nowMs = nowWall
        )

        val observation = SatelliteObservation(
            evaluated = true,
            operatorInfoReadable = snapshots.any { it.operatorName.isNotBlank() || it.plmn.isNotBlank() },
            registrationFlag = when {
                nonTerrestrialAccessorWorked -> RegistrationFlagSource.PLATFORM
                snapshots.any { it.registrationReadable } -> RegistrationFlagSource.TEXT
                else -> RegistrationFlagSource.UNAVAILABLE
            },
            terrestrialSignalReadable = snapshots.any { it.signalReadable },
            modemCallbacks = (satelliteManagerBridge?.privilegedRegistrations ?: 0) > 0,
            subscriptionsMonitored = snapshots.size,
            transportCallback = transportWatcher?.registered == true,
            sessionListener = (satelliteManagerBridge?.publicRegistrations ?: 0) > 0
        )

        var result: SatelliteDetermination.Result? = null
        _satelliteState.update { cur ->
            val r = SatelliteDetermination.reduce(cur, input)
            result = r
            val level = chosen?.signalLevel
            r.state.copy(
                observation = observation,
                signalStrength = if (r.state.isConnected) (level ?: r.state.signalStrength) else null
            )
        }
        val outcome = result ?: return@withLock
        val state = _satelliteState.value

        when (outcome.transition) {
            SatelliteDetermination.Transition.CONNECTED -> onConnected(state, chosen, nowWall, nowElapsed)
            SatelliteDetermination.Transition.DISCONNECTED -> {
                lastReportedInvalidNrarfcn = null
                forcedCheck = null
                closeLastHistoryEvent(nowWall)
            }
            // Jamming may be reported a little after the switch: look again for a while
            SatelliteDetermination.Transition.UPDATED, SatelliteDetermination.Transition.UNCHANGED ->
                if (state.isConnected) checkForcedToSatellite(state, nowWall)
        }

        // Band check: once per NR-ARFCN per connection
        val nrarfcn = state.nrarfcn
        if (state.isConnected && nrarfcn != null && nrarfcn != lastReportedInvalidNrarfcn) {
            SatelliteAnomalyRules.bandAnomaly(state, nrarfcn, nowWall)?.let {
                lastReportedInvalidNrarfcn = nrarfcn
                _anomalies.emit(it)
            }
        }

        // Health: a check only counts when something could be read
        if (observation.operatorInfoReadable || observation.registrationFlag != RegistrationFlagSource.UNAVAILABLE) {
            errorCallback?.onScanSuccess(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
        }
    }

    private suspend fun onConnected(
        state: SatelliteConnectionState,
        snapshot: SubscriptionSnapshot?,
        nowWall: Long,
        nowElapsed: Long
    ) {
        lastReportedInvalidNrarfcn = null
        val effective = thresholds

        // A sample is at most one evaluation interval old even in continuous coverage, so
        // the window is measured from the last evaluation rather than from the switch.
        val window = effective.unexpectedWindowMs + periodicCheckIntervalMs
        val subscriptionId = state.subscriptionId
        val assessment = (
            if (subscriptionId != null) {
                baselines[subscriptionId]?.assess(nowElapsed, effective.minTerrestrialDbm, window)
            } else {
                // Modem-only session: any subscription's terrestrial record is relevant
                baselines.values
                    .map { it.assess(nowElapsed, effective.minTerrestrialDbm, window) }
                    .filter { it.lastGoodAgeMs != null }
                    .minByOrNull { it.lastGoodAgeMs ?: Long.MAX_VALUE }
            }
            ) ?: TerrestrialBaseline.Assessment()

        val event = SatelliteConnectionEvent(
            timestamp = nowWall,
            connectionType = state.connectionType,
            networkName = state.networkName,
            wasExpected = !assessment.goodSignalWithinWindow,
            terrestrialSignalAtSwitch = assessment.lastGoodDbm
        )
        _connectionHistory.update { (it + event).takeLast(MAX_HISTORY_SIZE) }

        val verdict = SatelliteClassification.unknownNetworkVerdict(
            provider = state.provider,
            networkName = state.networkName,
            platformConfirmed = state.platformConfirmed,
            servingPlmn = snapshot?.plmn.orEmpty(),
            simPlmn = snapshot?.simPlmn.orEmpty(),
            simOperatorName = snapshot?.simOperatorName.orEmpty(),
            legacyRadio = snapshot?.legacyRadio == true
        )
        val recent = SatelliteAnomalyRules.recentConnections(
            _connectionHistory.value, nowWall, effective.rapidSwitchWindowMs
        )
        SatelliteAnomalyRules.onConnection(state, assessment, verdict, recent, effective, nowWall)
            .forEach { _anomalies.emit(it) }

        forcedCheck = ForcedCheck(nowWall)
        checkForcedToSatellite(state, nowWall)
    }

    /**
     * Forced-to-satellite correlation for the current connection: at the attach, and again on
     * later evaluations until the grace period for late jamming reports is over. Raised when
     * the number of agreeing signs grows, so a connection reports each level once.
     */
    private suspend fun checkForcedToSatellite(state: SatelliteConnectionState, nowWall: Long) {
        val check = forcedCheck ?: return
        if (nowWall - check.attachWallMs > ForcedSatelliteCorrelation.JAMMING_GRACE_MS + periodicCheckIntervalMs) {
            forcedCheck = null
            return
        }
        val provider = forcedEvidenceProvider ?: return
        val evidence = (
            try {
                withTimeoutOrNull(FORCED_EVIDENCE_TIMEOUT_MS) { provider(check.attachWallMs) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Forced-to-satellite evidence unavailable: ${e.message}")
                null
            }
            ) ?: return
        val finding = ForcedSatelliteCorrelation.assess(check.attachWallMs, evidence) ?: return
        if (finding.agreeing <= check.reportedSigns) return
        check.reportedSigns = finding.agreeing
        _anomalies.emit(ForcedSatelliteCorrelation.anomaly(state, finding, check.attachWallMs, nowWall))
    }

    private fun closeLastHistoryEvent(nowWall: Long) {
        _connectionHistory.update { history ->
            val last = history.lastOrNull() ?: return@update history
            if (last.duration != null) history
            else history.dropLast(1) + last.copy(duration = (nowWall - last.timestamp).coerceAtLeast(0L))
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
            satelliteManagerSupported = true
            _satelliteState.update { it.copy(modemState = mapped, satelliteManagerSupported = true) }

            if (linkActive != wasActive) {
                // Positive: the platform itself says the modem is on a satellite link.
                // Negative: the session ended; force the cleared state through even when
                // the device has no service at all. A session that is merely off never
                // suppresses carrier-roaming NTN, which is still detected from the
                // registration info / operator names.
                requestEvaluation(force = !linkActive)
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
        }

        override fun onEnabledChanged(enabled: Boolean) {
            val was = satelliteEnabled
            satelliteEnabled = enabled
            publishModemState()
            // Session signal: the satellite radio was switched on or off. On: evaluate now.
            // Off after on: the session ended, force the cleared state through even with no
            // service. (Where modem-state callbacks exist they decide; see evaluate().)
            if (was != enabled && (enabled || was == true)) requestEvaluation(force = !enabled)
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
