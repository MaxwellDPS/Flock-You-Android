package com.flockyou.service.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.AccessNetworkConstants
import android.telephony.BarringInfo
import android.telephony.ServiceState
import android.telephony.CellIdentity
import android.telephony.PhysicalChannelConfig
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.flockyou.data.OemCellularSettings
import com.flockyou.data.OemCellularSettingsRepository
import com.flockyou.data.model.ThreatLevel
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularAnomaly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Entry point for the cellular features that need system / OEM privileges:
 *
 *  - modem-reported security events (null/weak cipher, identifier disclosure)
 *  - registration reject causes, cell barring, physical channel configuration
 *  - a network scan after a high-severity anomaly ([OemNetworkScanner])
 *  - optional temporary 2G lockout ([TwoGLockout])
 *  - emergency alert plausibility checks ([EmergencyAlertMonitor])
 *
 * Use: [start] / [stop]; results arrive on [anomalies] and, through [OemTelephonyHost], in
 * CellularMonitor's normal anomaly list and timeline. [onHeuristicAnomaly] feeds the
 * heuristic anomalies in so the scan and lockout can react to them.
 *
 * Every platform call is gated three ways: privilege mode / granted permission, API level,
 * and a catch-all that turns any failure into "feature unavailable". Nothing here throws to
 * the caller and nothing leaves the device.
 */
class OemTelephonyMonitor(
    context: Context,
    private val host: OemTelephonyHost
) {
    private val context = context.applicationContext
    private val settingsRepository = OemCellularSettingsRepository(this.context)

    /**
     * Clock of every window below. Not the wall clock: network time (NITZ) can set that back,
     * and "had service moments ago" was then false for a phone that had just lost it, which
     * lowers an IMSI disclosure or a reject to "expected without service".
     */
    private val elapsedClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    private val corroboration = CorroborationTracker(clock = elapsedClock)
    private val registrationState = RegistrationStateTracker(clock = elapsedClock)

    private val _anomalies = MutableSharedFlow<CellularAnomaly>(
        extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    /** Anomalies raised by the privileged features, in the app's existing anomaly shape. */
    val anomalies: SharedFlow<CellularAnomaly> = _anomalies.asSharedFlow()

    private val lock = Any()
    private var scope: CoroutineScope? = null
    private var callbackExecutor: ExecutorService? = null
    private val registeredCallbacks = mutableListOf<TelephonyCallback>()
    @Volatile private var settings = OemCellularSettings()
    @Volatile private var started = false

    private var scanner: OemNetworkScanner? = null
    private var lockout: TwoGLockout? = null
    private var alertMonitor: EmergencyAlertMonitor? = null

    // Cooldowns: one report per distinct event per window; repeat counters see every event.
    private val rejectLimiter = KeyedRateLimiter(10 * 60_000L, clock = elapsedClock)
    private val rejectRepeats = RecentEventCounter(15 * 60_000L, elapsedClock)
    private val barringLimiter = KeyedRateLimiter(30 * 60_000L, clock = elapsedClock)
    private val channelLimiter = KeyedRateLimiter(30 * 60_000L, clock = elapsedClock)
    private val cipherLimiter = KeyedRateLimiter(5 * 60_000L, clock = elapsedClock)
    private val nullCipherSettle = ModemSecurityEvents.NullCipherSettle()
    private val disclosureLimiter = KeyedRateLimiter(2 * 60_000L, clock = elapsedClock)
    private val disclosureRepeats = RecentEventCounter(10 * 60_000L, elapsedClock)

    /** Set when the serving LTE carrier is unusually narrow; attached to other findings as context. */
    @Volatile private var narrowbandNote: String? = null

    // -------------------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------------------

    /**
     * Start whatever this build is allowed to run. Safe to call repeatedly and on any build:
     * without system/OEM privileges it returns immediately.
     */
    fun start(parentScope: CoroutineScope) {
        synchronized(lock) {
            if (started) return
            val privileged = try {
                PrivilegeModeDetector.detect(context).isPrivileged
            } catch (t: Throwable) {
                false
            }
            if (!privileged) {
                Log.d(TAG, "Not a privileged build; OEM telephony features stay off")
                return
            }
            started = true

            val job = SupervisorJob(parentScope.coroutineContext[Job])
            val newScope = CoroutineScope(parentScope.coroutineContext + job)
            scope = newScope
            val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "oem-telephony").apply { isDaemon = true } }
            callbackExecutor = executor
            val guarded = guardedExecutor(executor)

            scanner = OemNetworkScanner(context, ::telephony, host, guarded, ::emit)
            lockout = TwoGLockout(context, settingsRepository, host)
            alertMonitor = EmergencyAlertMonitor(context, host, ::homePlmn, corroboration, ::emit)

            newScope.launch {
                try {
                    settings = settingsRepository.current()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "Could not read OEM cellular settings; using defaults", t)
                }
                // Undo or re-arm a 2G lockout left by a previous process before anything else.
                runGuarded("2G lockout recovery") { lockout?.recover(newScope) }

                val status = mutableListOf<String>()
                // Registration state is context for both the reject and the disclosure checks
                if (settings.registrationEventsEnabled || settings.modemSecurityEventsEnabled) {
                    status += registerServiceStateListener(guarded)
                }
                if (settings.registrationEventsEnabled) status += registerRegistrationListeners(guarded)
                if (settings.modemSecurityEventsEnabled) status += registerSecurityListeners(guarded)
                if (settings.emergencyAlertChecksEnabled) {
                    status += "emergency alerts: " + if (alertMonitor?.start(newScope) == true) "on" else "unavailable"
                }
                status += "network scan: " + when {
                    !settings.networkScanOnAnomalyEnabled -> "off"
                    scanner?.isAvailable() == true -> "ready"
                    else -> "unavailable"
                }
                status += "2G lockout: " + when {
                    !settings.auto2gLockoutEnabled -> "off"
                    TwoGLockout.isSupported(context) -> "armed"
                    else -> "unavailable"
                }
                host.addTimelineNote("🛡️ Privileged cellular monitoring", status.joinToString(" · "))

                // Follow settings changes made in the UI process.
                settingsRepository.settings.collect { latest ->
                    val previous = settings
                    settings = latest
                    if (previous.emergencyAlertChecksEnabled != latest.emergencyAlertChecksEnabled) {
                        if (latest.emergencyAlertChecksEnabled) alertMonitor?.start(newScope) else alertMonitor?.stop()
                    }
                    // Listener on/off takes effect at the next start; the handlers also check
                    // the live flags, so disabling silences them immediately.
                }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            val tm = try { telephony() } catch (t: Throwable) { null }
            if (tm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registeredCallbacks.forEach { callback ->
                    try {
                        tm.unregisterTelephonyCallback(callback)
                    } catch (t: Throwable) {
                        Log.d(TAG, "unregister: ${t.message}")
                    }
                }
            }
            registeredCallbacks.clear()
            runCatchingQuietly { scanner?.stop() }
            runCatchingQuietly { lockout?.stop() }
            runCatchingQuietly { alertMonitor?.stop() }
            scanner = null
            lockout = null
            alertMonitor = null
            scope?.coroutineContext?.job?.cancel()
            scope = null
            callbackExecutor?.shutdown()
            callbackExecutor = null
            narrowbandNote = null
            nullCipherSettle.clear()
        }
    }

    /**
     * Feed in an anomaly raised by CellularMonitor's own heuristics. Returns immediately;
     * any follow-up (scan, lockout) runs on the monitor's scope.
     */
    fun onHeuristicAnomaly(anomaly: CellularAnomaly) {
        if (!started) return
        corroboration.record(anomaly.type, anomaly.severity)
        react(anomaly)
    }

    private fun react(anomaly: CellularAnomaly) {
        val activeScope = scope ?: return
        activeScope.launch {
            if (settings.networkScanOnAnomalyEnabled) {
                runGuarded("network scan") { scanner?.maybeScan(activeScope, anomaly) }
            }
            runGuarded("2G lockout") { lockout?.onAnomaly(activeScope, anomaly) }
        }
    }

    private fun emit(anomaly: CellularAnomaly) {
        if (!started) return
        val enriched = narrowbandNote?.let { note ->
            if (anomaly.type == AnomalyType.NETWORK_SCAN_FINDING || note in anomaly.contributingFactors) anomaly
            else anomaly.copy(contributingFactors = anomaly.contributingFactors + note)
        } ?: anomaly
        corroboration.record(enriched.type, enriched.severity)
        try {
            host.publishAnomaly(enriched)
        } catch (t: Throwable) {
            Log.w(TAG, "Host rejected anomaly", t)
        }
        _anomalies.tryEmit(enriched)
        react(enriched)
    }

    // -------------------------------------------------------------------------------------
    // (5) Registration failures, barring, physical channel configuration
    // -------------------------------------------------------------------------------------

    /**
     * `TelephonyCallback.RegistrationFailedListener`, `BarringInfoListener`,
     * `PhysicalChannelConfigListener`: public classes since API 31 (confirmed in the
     * android-34 stubs); all need READ_PRECISE_PHONE_STATE, barring also ACCESS_FINE_LOCATION.
     * Registered one by one so a refusal of one does not cost the others.
     */
    private fun registerRegistrationListeners(executor: Executor): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return "registration events: needs Android 12"
        if (!granted(Manifest.permission.READ_PRECISE_PHONE_STATE)) return "registration events: no permission"
        val results = listOf(
            "rejects" to register(executor) { RegistrationCallback() },
            "barring" to register(executor) { BarringCallback() },
            "channels" to register(executor) { ChannelCallback() }
        )
        return "registration events: " + results.joinToString(", ") { (name, ok) -> if (ok) name else "$name✗" }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class RegistrationCallback : TelephonyCallback(), TelephonyCallback.RegistrationFailedListener {
        override fun onRegistrationFailed(
            cellIdentity: CellIdentity, chosenPlmn: String, domain: Int, causeCode: Int, additionalCauseCode: Int
        ) = handleRegistrationFailed(chosenPlmn, domain, causeCode, additionalCauseCode)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class BarringCallback : TelephonyCallback(), TelephonyCallback.BarringInfoListener {
        override fun onBarringInfoChanged(barringInfo: BarringInfo) = handleBarring(barringInfo)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class ChannelCallback : TelephonyCallback(), TelephonyCallback.PhysicalChannelConfigListener {
        override fun onPhysicalChannelConfigChanged(configs: MutableList<PhysicalChannelConfig>) =
            handleChannelConfigs(configs)
    }

    private fun handleRegistrationFailed(chosenPlmn: String?, domain: Int, causeCode: Int, additionalCauseCode: Int) {
        // Recorded before any filtering: an ordinary reject is still context for disclosures
        registrationState.onReject(causeCode)
        if (!settings.registrationEventsEnabled) return
        val plmn = chosenPlmn.orEmpty()
        val key = "$causeCode|$plmn"
        val repeats = rejectRepeats.record(key)
        // Same registration context as the identifier disclosures: a reject to a phone that
        // had no cellular registration anyway is the carrier refusing the SIM.
        val registration = registrationState.context(
            corroboratedBesidesReject = corroboration.isCorroborated(
                setOf(AnomalyType.IDENTIFIER_DISCLOSURE, AnomalyType.REGISTRATION_REJECT)
            )
        )
        val assessment = TelephonyRejectCauses.classify(
            causeCode = causeCode,
            isHomePlmn = isHomePlmn(plmn),
            corroborated = corroboration.isCorroborated(AnomalyType.REGISTRATION_REJECT),
            repeatCount = repeats,
            registration = registration
        )
        val severity = assessment.severity ?: return // ordinary cause: nothing to say
        // The severity is part of the key so the first reject at a higher level (the phone
        // had service, or something else now agrees) is not swallowed by an earlier LOW one.
        if (!rejectLimiter.tryAcquire("$key|$severity")) return

        val factors = mutableListOf(
            "Reject cause #$causeCode: ${assessment.causeName}",
            "From network ${plmn.ifEmpty { "unknown" }} (${if (isHomePlmn(plmn)) "home" else "not home"})"
        )
        if (TelephonyRejectCauses.explainedByNoRegistration(causeCode, registration)) {
            factors += "Phone had no cellular registration before the reject (emergency calls only / no service)"
        }
        if (repeats >= 2) factors += "Seen $repeats times in 15 minutes"
        corroboration.describe(AnomalyType.REGISTRATION_REJECT)?.let { factors += "Shortly after: $it" }

        emit(
            host.buildOemAnomaly(
                type = AnomalyType.REGISTRATION_REJECT,
                severity = severity,
                description = "The network refused registration: ${assessment.causeName}. ${assessment.rationale}",
                technicalDetails = "Cause: #$causeCode (${assessment.causeName})\n" +
                    "Additional cause: $additionalCauseCode\n" +
                    "Domain: ${TelephonyRejectCauses.domainName(domain)}\n" +
                    "PLMN: ${plmn.ifEmpty { "unknown" }}\n" +
                    "Category: ${assessment.category}",
                factors = factors
            )
        )
    }

    /**
     * `TelephonyCallback.ServiceStateListener` (API 31, READ_PHONE_STATE): feeds
     * [registrationState]. Seeded with the current ServiceState so a disclosure right after
     * start is judged with the state the phone is already in.
     */
    @SuppressLint("MissingPermission")
    private fun registerServiceStateListener(executor: Executor): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return "service state: needs Android 12"
        if (!granted(Manifest.permission.READ_PHONE_STATE)) return "service state: no permission"
        try {
            telephony().serviceState?.let { registrationState.onServiceState(hasNormalCellularService(it)) }
        } catch (t: Throwable) {
            Log.d(TAG, "Initial service state unavailable: ${t.message}")
        }
        return "service state: " + if (register(executor) { ServiceStateCallback() }) "on" else "unavailable"
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class ServiceStateCallback : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
        override fun onServiceStateChanged(serviceState: ServiceState) {
            registrationState.onServiceState(hasNormalCellularService(serviceState))
        }
    }

    /**
     * Normal service on the cellular radio: a WWAN registration (home or roaming). Emergency
     * only, out of service and data carried over WiFi calling (IWLAN) all answer false.
     */
    @SuppressLint("NewApi") // only called on API 31+
    @Suppress("DEPRECATION") // isRegistered is the public getter; the raw state is not in the SDK
    private fun hasNormalCellularService(state: ServiceState): Boolean = try {
        RegistrationClassifier.hasNormalCellularService(
            state.networkRegistrationInfoList.map { info ->
                // isRegistered() is true for HOME and ROAMING only: EMERGENCY, DENIED and the
                // searching states all answer false.
                CellRegistration(
                    info.transportType,
                    if (info.isRegistered) RegistrationClassifier.STATE_HOME
                    else RegistrationClassifier.STATE_NOT_REGISTERED_OR_SEARCHING
                )
            },
            state.state
        )
    } catch (t: Throwable) {
        state.state == ServiceState.STATE_IN_SERVICE
    }

    @SuppressLint("NewApi") // BarringInfo is API 30; only reached from an API 31 callback
    private fun handleBarring(info: BarringInfo) {
        if (!settings.registrationEventsEnabled) return
        fun unconditional(service: Int): Boolean = try {
            val s = info.getBarringServiceInfo(service)
            s.isBarred && s.barringType == BarringInfo.BarringServiceInfo.BARRING_TYPE_UNCONDITIONAL
        } catch (t: Throwable) {
            false
        }
        val signalling = unconditional(BarringInfo.BARRING_SERVICE_TYPE_MO_SIGNALLING)
        val data = unconditional(BarringInfo.BARRING_SERVICE_TYPE_MO_DATA)
        val voice = unconditional(BarringInfo.BARRING_SERVICE_TYPE_MMTEL_VOICE) ||
            unconditional(BarringInfo.BARRING_SERVICE_TYPE_CS_VOICE)
        val emergency = unconditional(BarringInfo.BARRING_SERVICE_TYPE_EMERGENCY)

        // Conditional (probabilistic) barring is ordinary congestion control. Only a cell that
        // flatly bars signalling, or both data and voice, is worth a note.
        if (!(signalling || (data && voice))) return
        val cell = host.servingCell()
        val corroborated = corroboration.isCorroborated(AnomalyType.CELL_BARRING_ANOMALY)
        val severity = when {
            corroborated -> ThreatLevel.MEDIUM
            cell?.isTrusted == false -> ThreatLevel.LOW
            else -> null
        }
        if (!barringLimiter.tryAcquire(OemReportKeys.barring(cell?.cellId, severity))) return

        val barred = buildList {
            if (signalling) add("signalling")
            if (data) add("data")
            if (voice) add("voice")
            if (emergency) add("emergency calls")
        }
        val summary = "Serving cell unconditionally bars: ${barred.joinToString(", ")}"
        if (severity == null) {
            // Known cell, nothing else going on: maintenance or overload. Timeline only.
            host.addTimelineNote("🚧 Cell barring", summary)
            return
        }
        val factors = mutableListOf(summary)
        if (cell?.isTrusted == false) factors += "Cell not seen before"
        corroboration.describe(AnomalyType.CELL_BARRING_ANOMALY)?.let { factors += "Shortly after: $it" }
        emit(
            host.buildOemAnomaly(
                type = AnomalyType.CELL_BARRING_ANOMALY,
                severity = severity,
                description = "$summary. Usually congestion control or maintenance; noted because it " +
                    "coincides with other unusual network behaviour.",
                technicalDetails = "Unconditional barring: ${barred.joinToString(", ")}",
                factors = factors
            )
        )
    }

    @SuppressLint("NewApi") // only reached from an API 31 callback
    private fun handleChannelConfigs(configs: List<PhysicalChannelConfig>?) {
        if (!settings.registrationEventsEnabled || configs == null) return
        try {
            @Suppress("DEPRECATION") // replacement CellInfo.CONNECTION_PRIMARY_SERVING has the same value
            val primary = configs.firstOrNull {
                it.connectionStatus == PhysicalChannelConfig.CONNECTION_PRIMARY_SERVING
            }
            if (primary == null) {
                narrowbandNote = null
                return
            }
            val widthKhz = primary.cellBandwidthDownlinkKhz
            val isLte = primary.networkType == TelephonyManager.NETWORK_TYPE_LTE
            // Commercial LTE carriers are 5-20 MHz. 1.4 and 3 MHz carriers exist but are rare,
            // and are what low-cost SDR base stations typically transmit. Context, not a verdict.
            val narrow = isLte && widthKhz in 1..NARROWBAND_LTE_MAX_KHZ
            if (!narrow) {
                narrowbandNote = null
                return
            }
            val note = "Serving LTE carrier is only ${widthKhz / 1000.0} MHz wide"
            narrowbandNote = note
            if (channelLimiter.tryAcquire("narrow|${primary.physicalCellId}")) {
                host.addTimelineNote("📡 Narrow LTE carrier",
                    "$note (band ${primary.band}, PCI ${primary.physicalCellId}). Uncommon on commercial networks.")
            }
        } catch (t: Throwable) {
            Log.d(TAG, "Channel config parse failed: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------------------
    // (3) Modem-reported security events
    // -------------------------------------------------------------------------------------

    /**
     * Subscribes to the platform's cellular transparency events.
     *
     * Hidden API used (none of it is in the android-34 stubs; nothing below could be
     * confirmed against stubs and all of it is reached reflectively or through the
     * compile-time stubs described in [OemSecurityCallback]):
     *
     *  - `TelephonyManager.setNullCipherNotificationsEnabled(boolean)` /
     *    `isNullCipherNotificationsEnabled()` — @SystemApi, Android 15 (API 35);
     *    MODIFY_PHONE_STATE / READ_PRIVILEGED_PHONE_STATE. Earlier name
     *    `setEnableNullCipherNotifications` is tried as a fallback.
     *  - `TelephonyManager.setEnableCellularIdentifierDisclosureNotifications(boolean)` /
     *    `isCellularIdentifierDisclosureNotificationsEnabled()` — @SystemApi, Android 15.
     *  - `TelephonyCallback.SecurityAlgorithmsListener` and
     *    `TelephonyCallback.CellularIdentifierDisclosedListener` — @SystemApi, Android 16 line;
     *    READ_PRIVILEGED_PHONE_STATE. Requires a modem implementing IRadioNetwork v3+.
     *
     * The enable calls switch on the modem indications; they are left on at [stop] because
     * the platform's own safety notifications depend on the same switch.
     */
    private fun registerSecurityListeners(executor: Executor): String {
        if (Build.VERSION.SDK_INT < API_35) return "modem security events: needs Android 15+"
        if (!granted(PERMISSION_READ_PRIVILEGED_PHONE_STATE)) return "modem security events: no permission"

        val enabled = mutableListOf<String>()
        if (granted(Manifest.permission.MODIFY_PHONE_STATE)) {
            if (enableIndication("isNullCipherNotificationsEnabled",
                    "setNullCipherNotificationsEnabled", "setEnableNullCipherNotifications")) enabled += "cipher"
            if (enableIndication("isCellularIdentifierDisclosureNotificationsEnabled",
                    "setEnableCellularIdentifierDisclosureNotifications")) enabled += "identifier"
        }

        val platformListeners = SECURITY_LISTENER_CLASSES.mapNotNull { frameworkClassOrNull(it) }
        val platformHasListeners = platformListeners.isNotEmpty()
        // The listener method names are assumptions (see OemSecurityCallback). Where the platform
        // lets us see its interface, check the assumption before registering: a callback that
        // does not implement the platform's method would register, report "listening" and then
        // lose every event to AbstractMethodError.
        val mismatch = if (platformHasListeners) {
            try {
                ListenerSignatureCheck.unimplemented(
                    Class.forName(SECURITY_CALLBACK_CLASS), platformListeners
                )
            } catch (t: Throwable) {
                listOf("callback class did not load (${t.javaClass.simpleName})")
            }
        } else {
            emptyList()
        }
        // A mismatch does not stop registration: one listener or method may still match and
        // deliver events, and refusing would turn a partly working source off. It is logged and
        // shown in the status so "listening" is not read as "verified".
        if (mismatch.isNotEmpty()) {
            Log.w(TAG, "Modem security listener: platform interface differs, events may be lost: $mismatch")
        }
        val registered = platformHasListeners && register(executor) {
            // Reflective construction: see OemSecurityCallback for why.
            Class.forName(SECURITY_CALLBACK_CLASS)
                .getConstructor(OemSecuritySink::class.java)
                .newInstance(securitySink) as TelephonyCallback
        }
        return "modem security events: " + when {
            registered -> "listening" +
                (if (enabled.isNotEmpty()) " (${enabled.joinToString("+")} indications on)" else "") +
                (if (mismatch.isNotEmpty()) "; platform listener differs from the expected one, events may be lost" else "")
            !platformHasListeners -> "not offered by this Android version"
            else -> "registration refused"
        }
    }

    private val securitySink = object : OemSecuritySink {
        override fun onSecurityAlgorithmUpdate(update: Any?) {
            if (update != null) handleAlgorithmUpdate(update)
        }
        override fun onIdentifierDisclosure(disclosure: Any?) {
            if (disclosure != null) handleIdentifierDisclosure(disclosure)
        }
    }

    private fun handleAlgorithmUpdate(raw: Any) {
        if (!settings.modemSecurityEventsEnabled) return
        val update = ModemSecurityEvents.AlgorithmUpdate(
            connectionEvent = constantName(raw, "getConnectionEvent", "CONNECTION_EVENT_", emptyMap()),
            encryption = constantName(raw, "getEncryption", "SECURITY_ALGORITHM_", ModemSecurityEvents.FALLBACK_ALGORITHM_NAMES),
            integrity = constantName(raw, "getIntegrity", "SECURITY_ALGORITHM_", ModemSecurityEvents.FALLBACK_ALGORITHM_NAMES),
            isUnprotectedEmergency = callBoolean(raw, "isUnprotectedEmergency") ?: false
        )
        val now = android.os.SystemClock.elapsedRealtime()
        // A real cipher right after a held null one: the null was the state before security setup
        nullCipherSettle.supersededBy(update, now)?.let { prior ->
            reportAlgorithmUpdate(
                prior.update, ModemSecurityEvents.assessSettledNull(prior.update, update, now - prior.atMs)
            )
        }
        val activeScope = scope
        if (ModemSecurityEvents.isRadioNullCipher(update) && activeScope != null) {
            // Reported after the settle time unless a real cipher replaces it (NullCipherSettle)
            val token = nullCipherSettle.hold(update, now)
            if (token.update === update) {
                activeScope.launch {
                    delay(nullCipherSettle.settleMs)
                    if (nullCipherSettle.release(token)) reportAlgorithmUpdate(update, null)
                }
            }
            return
        }
        reportAlgorithmUpdate(update, null)
    }

    /** [settled] is the assessment of a null cipher that was replaced; null assesses [update] itself. */
    private fun reportAlgorithmUpdate(
        update: ModemSecurityEvents.AlgorithmUpdate,
        settled: ModemSecurityEvents.AlgorithmAssessment?
    ) {
        val assessment = settled ?: ModemSecurityEvents.assess(
            update, corroboration.isCorroborated(AnomalyType.MODEM_NULL_CIPHER)
        )
        val severity = assessment.severity ?: return
        val cell = host.servingCell()
        if (!cipherLimiter.tryAcquire(OemReportKeys.cipher(update, cell?.cellId, severity))) return

        emit(
            host.buildOemAnomaly(
                type = AnomalyType.MODEM_NULL_CIPHER,
                severity = severity,
                description = assessment.summary,
                technicalDetails = "Connection event: ${update.connectionEvent}\n" +
                    "Encryption: ${update.encryption}\n" +
                    "Integrity: ${update.integrity}\n" +
                    "Emergency: ${update.isUnprotectedEmergency}\n" +
                    "Source: modem security algorithm indication",
                factors = assessment.factors +
                    listOfNotNull(corroboration.describe(AnomalyType.MODEM_NULL_CIPHER)?.let { "Shortly after: $it" })
            )
        )
    }

    private fun handleIdentifierDisclosure(raw: Any) {
        if (!settings.modemSecurityEventsEnabled) return
        val disclosure = ModemSecurityEvents.IdentifierDisclosure(
            identifier = constantName(raw, "getCellularIdentifier", "CELLULAR_IDENTIFIER_", ModemSecurityEvents.FALLBACK_IDENTIFIER_NAMES),
            nasMessage = constantName(raw, "getNasProtocolMessage", "NAS_PROTOCOL_MESSAGE_", ModemSecurityEvents.FALLBACK_NAS_MESSAGE_NAMES),
            plmn = callAny(raw, "getPlmn") as? String,
            isEmergency = callBoolean(raw, "isEmergency") ?: false
        )
        val id = ModemSecurityEvents.normalise(disclosure.identifier)
        val repeats = disclosureRepeats.record(id)
        val assessment = ModemSecurityEvents.assess(
            disclosure, repeats, corroboration.isCorroborated(AnomalyType.IDENTIFIER_DISCLOSURE),
            registrationState.context(
                corroboratedBesidesReject = corroboration.isCorroborated(
                    setOf(AnomalyType.IDENTIFIER_DISCLOSURE, AnomalyType.REGISTRATION_REJECT)
                )
            )
        )
        val severity = assessment.severity ?: return
        if (!disclosureLimiter.tryAcquire(OemReportKeys.disclosure(id, disclosure.nasMessage, repeats, severity))) return

        emit(
            host.buildOemAnomaly(
                type = AnomalyType.IDENTIFIER_DISCLOSURE,
                severity = severity,
                description = assessment.summary,
                technicalDetails = "Identifier: ${disclosure.identifier}\n" +
                    "NAS message: ${disclosure.nasMessage}\n" +
                    "PLMN: ${disclosure.plmn ?: "unknown"}\n" +
                    "Emergency: ${disclosure.isEmergency}\n" +
                    "Source: modem identifier disclosure indication",
                factors = assessment.factors +
                    listOfNotNull(corroboration.describe(AnomalyType.IDENTIFIER_DISCLOSURE)?.let { "Shortly after: $it" })
            )
        )
    }

    /** Turn the indication on if it is off. Returns true when it is (now) on. */
    private fun enableIndication(getter: String, vararg setters: String): Boolean {
        val tm = try { telephony() } catch (t: Throwable) { return false }
        try {
            if (callBoolean(tm, getter) == true) return true
        } catch (t: Throwable) {
            // fall through and try to enable
        }
        for (setter in setters) {
            try {
                tm.javaClass.getMethod(setter, Boolean::class.javaPrimitiveType).invoke(tm, true)
                return true
            } catch (e: NoSuchMethodException) {
                continue
            } catch (t: Throwable) {
                // InvocationTargetException wrapping SecurityException / UnsupportedOperationException
                // (modem lacks the capability), or a hidden-API denial.
                Log.d(TAG, "$setter unavailable: ${(t.cause ?: t).javaClass.simpleName}")
                return false
            }
        }
        return false
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    private fun register(executor: Executor, factory: () -> TelephonyCallback): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            val callback = factory()
            val tm = telephony()
            tm.registerTelephonyCallback(executor, callback)
            synchronized(lock) {
                if (started) {
                    registeredCallbacks += callback
                } else {
                    // stop() ran while we were registering: do not leave it behind
                    try { tm.unregisterTelephonyCallback(callback) } catch (t: Throwable) { /* already gone */ }
                }
            }
            true
        } catch (e: SecurityException) {
            Log.d(TAG, "Telephony callback not permitted: ${e.message}")
            false
        } catch (t: Throwable) {
            // NoClassDefFoundError / LinkageError / IllegalStateException / reflection failures.
            // Warning level: release builds strip Log.d, and this is what a tester needs to see.
            Log.w(TAG, "Telephony callback unavailable: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    /**
     * The framework invokes listener methods inside the executor's runnable. Catching
     * everything there means a wrong assumption about a hidden interface (AbstractMethodError,
     * ClassCastException) costs one event instead of the scanning process.
     */
    private fun guardedExecutor(delegate: ExecutorService): Executor = Executor { runnable ->
        try {
            delegate.execute {
                try {
                    runnable.run()
                } catch (t: Throwable) {
                    Log.w(TAG, "Telephony callback failed: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        } catch (t: Throwable) {
            // RejectedExecutionException after stop()
        }
    }

    private fun telephony(): TelephonyManager {
        val base = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val subId = try { SubscriptionManager.getDefaultDataSubscriptionId() } catch (t: Throwable) {
            SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        return if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) base.createForSubscriptionId(subId) else base
    }

    private fun homePlmn(): String? = try {
        telephony().simOperator?.takeIf { it.length >= 5 }
    } catch (t: Throwable) {
        null
    }

    private fun isHomePlmn(plmn: String): Boolean {
        if (plmn.isEmpty()) return false
        if (plmn == homePlmn()) return true
        return try {
            val tm = telephony()
            // Equivalent home networks (MVNOs, merged carriers) register without roaming.
            !tm.isNetworkRoaming && plmn == tm.networkOperator
        } catch (t: Throwable) {
            false
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** [className] when it resolves to a class supplied by the platform, not our own stub. */
    private fun frameworkClassOrNull(className: String): Class<*>? = try {
        val cls = Class.forName(className)
        val loader = cls.classLoader
        cls.takeIf { loader == null || loader !== OemTelephonyMonitor::class.java.classLoader }
    } catch (t: Throwable) {
        null
    }

    private fun callAny(target: Any, method: String): Any? = try {
        target.javaClass.getMethod(method).invoke(target)
    } catch (t: Throwable) {
        null
    }

    private fun callBoolean(target: Any, method: String): Boolean? = callAny(target, method) as? Boolean

    /**
     * Read an int property and translate it to its constant name, preferring the names the
     * platform class itself declares (`public static final int PREFIX_*`) over [fallback].
     */
    private fun constantName(target: Any, getter: String, prefix: String, fallback: Map<Int, String>): String {
        val value = callAny(target, getter) as? Int ?: return "UNKNOWN"
        try {
            for (field in target.javaClass.fields) {
                if (java.lang.reflect.Modifier.isStatic(field.modifiers) &&
                    field.type == Int::class.javaPrimitiveType &&
                    field.name.startsWith(prefix) && field.getInt(null) == value
                ) return field.name.removePrefix(prefix)
            }
        } catch (t: Throwable) {
            // fall back to the table
        }
        return fallback[value] ?: value.toString()
    }

    private suspend fun runGuarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "$what failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private inline fun runCatchingQuietly(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.d(TAG, "cleanup: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "OemTelephonyMonitor"
        private const val API_35 = 35
        private const val NARROWBAND_LTE_MAX_KHZ = 3_000
        private const val PERMISSION_READ_PRIVILEGED_PHONE_STATE = "android.permission.READ_PRIVILEGED_PHONE_STATE"

        private const val SECURITY_CALLBACK_CLASS = "com.flockyou.service.telephony.OemSecurityCallback"

        private val SECURITY_LISTENER_CLASSES = listOf(
            "android.telephony.TelephonyCallback\$SecurityAlgorithmsListener",
            "android.telephony.TelephonyCallback\$SecurityAlgorithmUpdateListener",
            "android.telephony.TelephonyCallback\$CellularIdentifierDisclosedListener"
        )

        /** Displayed threat score for an anomaly whose severity was assigned at the source. */
        fun scoreForSeverity(severity: ThreatLevel): Int = when (severity) {
            ThreatLevel.CRITICAL -> 95
            ThreatLevel.HIGH -> 80
            ThreatLevel.MEDIUM -> 60
            ThreatLevel.LOW -> 35
            ThreatLevel.INFO -> 15
        }
    }
}
