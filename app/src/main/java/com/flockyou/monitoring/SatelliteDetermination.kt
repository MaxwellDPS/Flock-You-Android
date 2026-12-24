package com.flockyou.monitoring

import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTNBands
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTRadioTechnology
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteEvidence
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider

// Pure parts of SatelliteMonitor: the terrestrial signal baseline, the connection state
// machine and the anomaly rules. No Android types; unit tested directly.

/**
 * Rolling record of the terrestrial signal of one subscription, sampled on every poll while
 * that subscription is NOT on satellite. A poll that could read the signal but found no
 * usable reading (no service: Android lists no cell signal) is recorded as a loss sample.
 *
 * The record answers the questions the connection anomalies ask at the moment a satellite
 * connection appears: was there a usable terrestrial signal just before, did it vanish
 * abruptly from a good level or fade out, and had coverage been steadily strong.
 */
internal class TerrestrialBaseline(private val retentionMs: Long = RETENTION_MS) {

    /** @property dbm null for a reading with no usable terrestrial signal (no service) */
    data class Sample(val timestampMs: Long, val dbm: Int?)

    /**
     * @property lastGoodDbm most recent sample stronger than the "usable" level, if any
     * @property lastGoodAgeMs its age
     * @property goodSignalWithinWindow that sample is recent enough to call the switch unexpected
     * @property sustainedStrong coverage was steadily strong up to the switch (see [assess])
     * @property strongSamples number of samples behind [sustainedStrong]
     * @property abruptLoss the usable signal was lost abruptly (see [assess]) within the loss window
     * @property lossAgeMs age of the first reading after the last usable one (the loss), when abrupt
     */
    data class Assessment(
        val lastGoodDbm: Int? = null,
        val lastGoodAgeMs: Long? = null,
        val goodSignalWithinWindow: Boolean = false,
        val sustainedStrong: Boolean = false,
        val strongSamples: Int = 0,
        val abruptLoss: Boolean = false,
        val lossAgeMs: Long? = null
    ) {
        /** A usable terrestrial signal shortly before the switch, by either rule. */
        val terrestrialBeforeSwitch: Boolean get() = goodSignalWithinWindow || abruptLoss
    }

    private val samples = ArrayDeque<Sample>()

    @Synchronized
    fun record(nowMs: Long, dbm: Int) {
        samples.addLast(Sample(nowMs, dbm))
        prune(nowMs)
    }

    /** A poll that read the signal and found no usable terrestrial reading. */
    @Synchronized
    fun recordLoss(nowMs: Long) {
        samples.addLast(Sample(nowMs, null))
        prune(nowMs)
    }

    @Synchronized
    fun clear() = samples.clear()

    @Synchronized
    fun size(): Int = samples.size

    /**
     * @param minGoodDbm a sample must be stronger than this to count as usable terrestrial signal
     * @param windowMs how old the last usable sample may be
     * @param lossWindowMs how old the last usable sample may be when it was lost abruptly
     *
     * "Abrupt loss": the last usable sample was at a good level (at least
     * [ABRUPT_FROM_MARGIN_DB] above the usable level, -92 dBm with the default -100) and the
     * very next reading had no usable signal at all, or was [ABRUPT_DROP_DB] or more weaker.
     * A phone fading out of coverage passes through the levels between, so its last usable
     * reading sits just above the usable level and is followed by a small step: that is a
     * gradual fade, not abrupt. Only an observed loss reading counts; with no reading after
     * the last usable one nothing is known about how service ended.
     *
     * "Sustained strong": every sample of the last [COVERAGE_LOOKBACK_MS] up to the last
     * usable one is at least [STRONG_MARGIN_DB] above the usable level, there are at least
     * [COVERAGE_MIN_SAMPLES] of them, and either that sample is the newest and inside the
     * window, or the signal was lost abruptly right after it. A phone walking out of
     * coverage shows falling samples and does not qualify; a phone sitting in good coverage
     * that is suddenly without service, then on satellite, does.
     */
    @Synchronized
    fun assess(
        nowMs: Long,
        minGoodDbm: Int,
        windowMs: Long,
        lossWindowMs: Long = ABRUPT_LOSS_WINDOW_MS
    ): Assessment {
        prune(nowMs)
        val idx = samples.indexOfLast { s -> s.dbm.let { it != null && it > minGoodDbm } }
        if (idx < 0) return Assessment()
        val lastGood = samples[idx]
        val goodDbm = lastGood.dbm ?: return Assessment()
        val age = (nowMs - lastGood.timestampMs).coerceAtLeast(0L)
        val within = age < windowMs

        // The reading right after the last usable one is, by construction, not usable
        val next = samples.getOrNull(idx + 1)
        val nextDbm = next?.dbm
        val abrupt = next != null &&
            goodDbm >= minGoodDbm + ABRUPT_FROM_MARGIN_DB &&
            (nextDbm == null || goodDbm - nextDbm >= ABRUPT_DROP_DB) &&
            age < lossWindowMs

        val recent = samples.subList(0, idx + 1).filter { lastGood.timestampMs - it.timestampMs <= COVERAGE_LOOKBACK_MS }
        val strongLevel = minGoodDbm + STRONG_MARGIN_DB
        val endedWell = (within && idx == samples.lastIndex) || abrupt
        val sustained = endedWell &&
            recent.size >= COVERAGE_MIN_SAMPLES &&
            recent.all { s -> s.dbm.let { it != null && it >= strongLevel } }

        return Assessment(
            lastGoodDbm = goodDbm,
            lastGoodAgeMs = age,
            goodSignalWithinWindow = within,
            sustainedStrong = sustained,
            strongSamples = if (sustained) recent.size else 0,
            abruptLoss = abrupt,
            lossAgeMs = if (abrupt && next != null) (nowMs - next.timestampMs).coerceAtLeast(0L) else null
        )
    }

    private fun prune(nowMs: Long) {
        while (samples.isNotEmpty() && nowMs - samples.first().timestampMs > retentionMs) samples.removeFirst()
        while (samples.size > MAX_SAMPLES) samples.removeFirst()
    }

    companion object {
        const val RETENTION_MS = 10 * 60_000L
        const val MAX_SAMPLES = 400

        /** How far back "steadily strong" looks. */
        const val COVERAGE_LOOKBACK_MS = 2 * 60_000L
        const val COVERAGE_MIN_SAMPLES = 4

        /** dB above the usable level that counts as strong (-90 dBm with the default -100). */
        const val STRONG_MARGIN_DB = 10

        /** dB above the usable level a signal must have had to be "lost abruptly" (-92 dBm by default). */
        const val ABRUPT_FROM_MARGIN_DB = 8

        /** A single-step drop at least this large (to an unusable level) is abrupt. */
        const val ABRUPT_DROP_DB = 15

        /**
         * How long before the satellite connection an abruptly lost signal still counts.
         * After losing terrestrial service a phone first searches its terrestrial bands and
         * networks (out-of-coverage scans, then PLMN selection) and only then registers on a
         * satellite network; a phone jammed off its cell typically sits in "no service" for
         * tens of seconds to a couple of minutes before the attach. The normal window
         * (unexpected-satellite slider + one poll, 10 s by default) misses all of that. Three
         * minutes covers the sequence; the loss must still be abrupt from a good level, so
         * the longer window does not take in a slow drive out of coverage.
         */
        const val ABRUPT_LOSS_WINDOW_MS = 3 * 60_000L
    }
}

/**
 * The connection state machine: one determination in, the next state and what changed out.
 * Every detection path (poll, telephony callbacks, SatelliteManager modem state) ends here,
 * so they cannot disagree.
 */
internal object SatelliteDetermination {

    data class Input(
        /** Result of [SatelliteClassification.classifyConnection] for the chosen subscription. */
        val connectionType: SatelliteConnectionType,
        val networkName: String = "",
        val simOperatorName: String = "",
        val plmn: String = "",
        /** NetworkRegistrationInfo NTN flag of that subscription (null = unknown). */
        val ntnFlag: Boolean? = null,
        /** One of [NTRadioTechnology], when the radio technology is known. */
        val radioTechnology: Int? = null,
        /** SatelliteManager reports a live modem satellite link (system / OEM installs only). */
        val modemLinkActive: Boolean = false,
        /** Connection type to use when only the modem link or the session signal says "on satellite". */
        val modemSessionType: SatelliteConnectionType = SatelliteConnectionType.GENERIC_NTN,
        /**
         * A network with NetworkCapabilities.TRANSPORT_SATELLITE exists (Android 15+, any
         * install; see [SatelliteTransportWatcher]).
         */
        val satelliteTransportActive: Boolean = false,
        /**
         * Android reports the satellite radio switched on (public enabled-state listener,
         * Android 16+) and no modem-state callback gives the precise link state. The phone is
         * in a satellite session; whether it has reached a satellite is not known from this.
         */
        val sessionEnabled: Boolean = false,
        /** The user has satellite service ([SatelliteExpectation.serviceExpected]). */
        val serviceExpected: Boolean = false,
        /** The serving network is the SIM's own carrier ([SatelliteClassification.isHomeCarrier]). */
        val homeCarrier: Boolean = false,
        /**
         * The network name may be unauthenticated: registered on 2G, or the radio type is
         * unknown (see [SubscriptionSnapshot.nameUnauthenticated]).
         */
        val legacyRadio: Boolean = false,
        val subscriptionId: Int? = null,
        val cellInfo: SatelliteCellInfo? = null,
        /** The platform said the satellite link is gone: clear even with no service at all. */
        val force: Boolean = false,
        val nowMs: Long = System.currentTimeMillis()
    )

    enum class Transition { UNCHANGED, CONNECTED, UPDATED, DISCONNECTED }

    data class Result(val state: SatelliteConnectionState, val transition: Transition)

    fun reduce(cur: SatelliteConnectionState, input: Input): Result {
        // A platform signal (modem link, satellite radio switched on, satellite network
        // transport) is authoritative while live: name / registration heuristics saying
        // "not satellite" must not clear the state (and make it flap) meanwhile.
        val type = when {
            input.connectionType != SatelliteConnectionType.NONE -> input.connectionType
            input.modemLinkActive || input.sessionEnabled -> input.modemSessionType
            input.satelliteTransportActive -> SatelliteConnectionType.GENERIC_NTN
            else -> SatelliteConnectionType.NONE
        }

        if (type == SatelliteConnectionType.NONE) {
            // No service / no operator info and no explicit terrestrial flag: nothing to
            // conclude, unless the platform just told us the satellite link is gone.
            val nothingKnown = input.networkName.isBlank() && input.plmn.isBlank() && input.ntnFlag != false
            if (!input.force && nothingKnown) return Result(cur, Transition.UNCHANGED)
            return if (cur.isConnected) {
                Result(disconnected(cur, input.nowMs), Transition.DISCONNECTED)
            } else {
                Result(cur, Transition.UNCHANGED)
            }
        }

        val provider = SatelliteClassification.classifyProvider(
            type, input.networkName, input.simOperatorName, input.plmn
        )
        // Every independent source that says "satellite" right now
        val evidence = buildSet<SatelliteEvidence> {
            if (input.ntnFlag == true) add(SatelliteEvidence.REGISTRATION_FLAG)
            if (input.modemLinkActive) add(SatelliteEvidence.MODEM_STATE)
            if (input.satelliteTransportActive) add(SatelliteEvidence.NETWORK_TRANSPORT)
            if (input.sessionEnabled) add(SatelliteEvidence.SESSION_ENABLED)
            if (input.connectionType != SatelliteConnectionType.NONE && input.ntnFlag != true) {
                add(SatelliteEvidence.NETWORK_NAME)
            }
        }
        val platformConfirmed = evidence.any { it != SatelliteEvidence.NETWORK_NAME }
        // The named network's identity: its own registration flag, or no name relied upon
        // (a modem / transport / session-only link). Device-level signals confirm that a
        // satellite link exists, not that the named network is it.
        val networkConfirmed = SatelliteEvidence.REGISTRATION_FLAG in evidence ||
            SatelliteEvidence.NETWORK_NAME !in evidence
        val expected = SatelliteExpectation.linkExpected(
            input.serviceExpected, networkConfirmed, input.homeCarrier, input.legacyRadio
        )
        val cellInfo = input.cellInfo

        if (cur.isConnected) {
            return Result(
                cur.copy(
                    connectionType = type,
                    networkName = input.networkName.ifEmpty { cur.networkName },
                    operatorName = input.plmn.ifEmpty { cur.operatorName },
                    radioTechnology = input.radioTechnology ?: cur.radioTechnology,
                    provider = provider,
                    platformConfirmed = platformConfirmed,
                    networkConfirmed = networkConfirmed,
                    evidence = evidence,
                    expectedService = expected,
                    subscriptionId = input.subscriptionId ?: cur.subscriptionId,
                    nrarfcn = cellInfo?.nrarfcn ?: cur.nrarfcn,
                    ntnSignalStrength = cellInfo?.signalStrength ?: cur.ntnSignalStrength,
                    cellInfo = cellInfo ?: cur.cellInfo,
                    lastUpdate = input.nowMs
                ),
                Transition.UPDATED
            )
        }

        return Result(
            cur.copy(
                isConnected = true,
                connectionType = type,
                networkName = input.networkName,
                operatorName = input.plmn.ifEmpty { input.simOperatorName },
                radioTechnology = input.radioTechnology ?: NTRadioTechnology.UNKNOWN,
                signalStrength = null,
                provider = provider,
                platformConfirmed = platformConfirmed,
                networkConfirmed = networkConfirmed,
                evidence = evidence,
                expectedService = expected,
                subscriptionId = input.subscriptionId,
                nrarfcn = cellInfo?.nrarfcn,
                ntnSignalStrength = cellInfo?.signalStrength,
                cellInfo = cellInfo,
                lastUpdate = input.nowMs,
                connectedSince = input.nowMs,
                terrestrial = null
            ),
            Transition.CONNECTED
        )
    }

    private val SESSION_EVIDENCE = setOf(SatelliteEvidence.MODEM_STATE, SatelliteEvidence.SESSION_ENABLED)
    private val DEVICE_EVIDENCE = SESSION_EVIDENCE + SatelliteEvidence.NETWORK_TRANSPORT

    /** The connection is known only from the device's own satellite session (modem state, radio on). */
    fun isSessionOnly(state: SatelliteConnectionState): Boolean =
        state.isConnected && state.evidence.isNotEmpty() && state.evidence.all { it in SESSION_EVIDENCE }

    /** The connection is known only from device-level signals, which belong to no subscription. */
    fun isDeviceOnly(state: SatelliteConnectionState): Boolean =
        state.isConnected && state.evidence.isNotEmpty() && state.evidence.all { it in DEVICE_EVIDENCE }

    /** Some device-level signal supports the connection. */
    fun hasDeviceEvidence(state: SatelliteConnectionState): Boolean =
        state.isConnected && state.evidence.any { it in DEVICE_EVIDENCE }

    /** [cur] with the connection dropped; what describes the device (not the link) is kept. */
    fun disconnected(cur: SatelliteConnectionState, nowMs: Long): SatelliteConnectionState =
        SatelliteConnectionState(
            isConnected = false,
            lastUpdate = nowMs,
            modemState = cur.modemState,
            satelliteManagerSupported = cur.satelliteManagerSupported,
            observation = cur.observation
        )
}

/**
 * The anomaly rules. Each one states exactly what was observed; none of them measures the
 * satellite link itself (Android exposes no Doppler, timing advance, HARQ, cipher or orbit
 * data for NTN to an app).
 */
internal object SatelliteAnomalyRules {

    /** Connection events newer than [windowMs], counting the one just recorded. */
    fun recentConnections(history: List<SatelliteConnectionEvent>, nowMs: Long, windowMs: Long): List<SatelliteConnectionEvent> =
        history.filter { (nowMs - it.timestamp) in 0L until windowMs }

    /**
     * Anomalies of a new satellite connection (disconnected -> connected).
     *
     * @param baseline terrestrial signal record of the subscription that went to satellite
     * @param recent connection events inside the rapid-switching window, this one included
     *
     * Detection-lowering when [SatelliteConnectionState.expectedService] is set (the user has
     * satellite service AND this link is platform-confirmed or on the SIM's own carrier; the
     * full argument is on [SatelliteExpectation]):
     *  - UNEXPECTED_SATELLITE_CONNECTION is LOW instead of MEDIUM. A usable terrestrial sample
     *    seconds before a switch is what a manual satellite session or the edge of coverage
     *    looks like on a phone with the service. It is still raised and stored.
     *  - The UNVERIFIED_HOME_CARRIER form of UNKNOWN_SATELLITE_NETWORK (MEDIUM, "your
     *    carrier's name says satellite, Android cannot confirm") is not raised: what it
     *    reports is the user's stated service on a name that cannot be forged on 4G/5G.
     * Unchanged by the expectation: unknown non-home networks (HIGH), satellite out of steady
     * strong coverage, rapid switching, the band mismatch and FORCED_TO_SATELLITE.
     */
    fun onConnection(
        state: SatelliteConnectionState,
        baseline: TerrestrialBaseline.Assessment,
        unknownVerdict: SatelliteClassification.UnknownNetworkVerdict,
        recent: List<SatelliteConnectionEvent>,
        thresholds: ThresholdMapping.SatelliteEffective,
        nowMs: Long
    ): List<SatelliteAnomaly> = buildList<SatelliteAnomaly> {
        val network = state.networkName?.takeIf { it.isNotBlank() } ?: state.connectionType.name

        // Informational, on every connection; never stored as a detection.
        add(
            SatelliteAnomaly(
                type = SatelliteAnomalyType.SATELLITE_SWITCHOVER,
                severity = AnomalySeverity.INFO,
                timestamp = nowMs,
                description = "Device switched to a satellite connection ($network)",
                technicalDetails = mapOf(
                    "satelliteNetwork" to network,
                    "connectionType" to state.connectionType.name,
                    "provider" to state.provider.name,
                    SatelliteAnomalyKeys.PLATFORM_CONFIRMED to state.platformConfirmed,
                    SatelliteAnomalyKeys.EXPECTED_SERVICE to state.expectedService,
                    "identifiedBy" to state.evidence.joinToString(", ") { it.name }
                ),
                recommendations = listOfNotNull(
                    "Your device is now using a satellite connection instead of terrestrial cellular",
                    "This is normal in areas with poor cellular coverage",
                    "Matches the satellite service you said your carrier or phone has".takeIf { state.expectedService }
                )
            )
        )

        val lastGoodDbm = baseline.lastGoodDbm
        val lastGoodAgeMs = baseline.lastGoodAgeMs
        // A usable sample inside the window, or a good signal lost abruptly shortly before
        // (the jammed-into-no-service-then-satellite sequence, see TerrestrialBaseline)
        if (baseline.terrestrialBeforeSwitch && lastGoodDbm != null && lastGoodAgeMs != null) {
            val abrupt = baseline.abruptLoss
            val terrestrialDetails = buildMap<String, Any> {
                put(SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL, lastGoodDbm)
                put(SatelliteAnomalyKeys.TIME_SINCE_TERRESTRIAL_MS, lastGoodAgeMs)
                put("satelliteNetwork", network)
                put("connectionType", state.connectionType.name)
                put(SatelliteAnomalyKeys.PLATFORM_CONFIRMED, state.platformConfirmed)
                put(SatelliteAnomalyKeys.EXPECTED_SERVICE, state.expectedService)
                if (abrupt) put(SatelliteAnomalyKeys.TERRESTRIAL_LOSS, SatelliteAnomalyKeys.LOSS_ABRUPT)
            }
            val lostAbruptly = if (abrupt) " that was then lost abruptly" else ""
            add(
                SatelliteAnomaly(
                    type = SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
                    severity = if (state.expectedService) AnomalySeverity.LOW else AnomalySeverity.MEDIUM,
                    timestamp = nowMs,
                    description = "Switched to satellite ($network) ${lastGoodAgeMs / 1000} s after a usable " +
                        "terrestrial signal ($lastGoodDbm dBm)$lostAbruptly" +
                        if (state.expectedService) "; this is the satellite service you said you have" else "",
                    technicalDetails = terrestrialDetails,
                    recommendations = listOf(
                        "A phone normally leaves terrestrial service only after the signal is lost",
                        "Jamming of the terrestrial bands can force a phone onto satellite",
                        "Check whether satellite mode was switched on by hand",
                        "Watch for cellular anomalies reported at the same time"
                    )
                )
            )

            if (baseline.sustainedStrong) {
                add(
                    SatelliteAnomaly(
                        type = SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA,
                        severity = AnomalySeverity.MEDIUM,
                        timestamp = nowMs,
                        description = "Switched to satellite ($network) from steady, strong terrestrial coverage " +
                            "(${baseline.strongSamples} readings, last $lastGoodDbm dBm$lostAbruptly)",
                        technicalDetails = terrestrialDetails + mapOf<String, Any>(
                            "strongSamples" to baseline.strongSamples,
                            "lookbackSeconds" to TerrestrialBaseline.COVERAGE_LOOKBACK_MS / 1000
                        ),
                        recommendations = listOf(
                            "The terrestrial signal was strong and not fading before the switch",
                            "This is expected only if you started a satellite session yourself",
                            "Otherwise it is consistent with terrestrial service being blocked or jammed",
                            "Moving a few hundred metres and comparing is a useful check"
                        )
                    )
                )
            }
        }

        when (unknownVerdict) {
            SatelliteClassification.UnknownNetworkVerdict.UNKNOWN -> add(
                SatelliteAnomaly(
                    type = SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
                    severity = AnomalySeverity.HIGH,
                    timestamp = nowMs,
                    description = "Network name claims satellite service but matches no known provider: $network",
                    technicalDetails = unknownNetworkDetails(state, homeCarrier = false),
                    recommendations = listOf(
                        if (state.platformConfirmed) {
                            "Android reports a satellite link on this phone but did not confirm that this network is it"
                        } else {
                            "The satellite claim rests on the network name alone; Android did not confirm it"
                        },
                        "Known services identify as Starlink / T-Satellite, Skylo and similar",
                        "Treat calls and texts on this network as unprotected until it is identified"
                    )
                )
            )
            SatelliteClassification.UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER -> if (!state.expectedService) add(
                SatelliteAnomaly(
                    type = SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
                    severity = AnomalySeverity.MEDIUM,
                    timestamp = nowMs,
                    description = "Your carrier's network name indicates satellite service ($network); " +
                        "this Android version cannot confirm it",
                    technicalDetails = unknownNetworkDetails(state, homeCarrier = true),
                    recommendations = listOf(
                        "This is most likely your carrier's own satellite service",
                        "Android 15 and later report satellite registrations directly"
                    )
                )
            )
            SatelliteClassification.UnknownNetworkVerdict.NONE -> {}
        }

        if (recent.size >= thresholds.rapidSwitchCount) {
            add(
                SatelliteAnomaly(
                    type = SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING,
                    severity = AnomalySeverity.MEDIUM,
                    timestamp = nowMs,
                    description = "${recent.size} switches to satellite in the last " +
                        "${thresholds.rapidSwitchWindowMs / 1000} s",
                    technicalDetails = mapOf(
                        SatelliteAnomalyKeys.EVENT_COUNT to recent.size,
                        "windowSeconds" to thresholds.rapidSwitchWindowMs / 1000,
                        "events" to recent.map { "${it.connectionType}@${it.timestamp}" }
                    ),
                    recommendations = listOf(
                        "Repeated switching happens at the edge of terrestrial coverage",
                        "It can also be caused by intermittent interference with terrestrial service",
                        "Staying in one place shows whether the pattern continues"
                    )
                )
            )
        }
    }

    private fun unknownNetworkDetails(state: SatelliteConnectionState, homeCarrier: Boolean): Map<String, Any> =
        buildMap<String, Any> {
            put("networkName", state.networkName.orEmpty())
            put("radioTechnology", state.radioTechnology)
            put(SatelliteAnomalyKeys.PLATFORM_CONFIRMED, state.platformConfirmed)
            put(SatelliteAnomalyKeys.NETWORK_CONFIRMED, false)
            put(SatelliteAnomalyKeys.HOME_CARRIER, homeCarrier)
            state.nrarfcn?.let { put(SatelliteAnomalyKeys.NRARFCN, it) }
        }

    /**
     * NR cell on a terrestrial frequency under a satellite name; null when there is nothing
     * to report (see [SatelliteClassification.shouldReportTerrestrialBand]).
     */
    fun bandAnomaly(state: SatelliteConnectionState, nrarfcn: Int, nowMs: Long): SatelliteAnomaly? {
        if (!state.isConnected) return null
        if (!SatelliteClassification.shouldReportTerrestrialBand(
                nrarfcn, state.provider, state.connectionType, state.networkConfirmed
            )
        ) return null
        val mhz = SatelliteClassification.nrArfcnToMHz(nrarfcn)
        val provider = if (state.provider == SatelliteProvider.UNKNOWN) "an unidentified provider" else state.provider.name
        return SatelliteAnomaly(
            type = SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID,
            severity = AnomalySeverity.MEDIUM,
            timestamp = nowMs,
            description = "Network named as satellite ($provider) but the registered 5G cell is on a " +
                "terrestrial frequency (NR-ARFCN $nrarfcn" + (mhz?.let { ", about ${it.toInt()} MHz" } ?: "") + ")",
            technicalDetails = mapOf(
                SatelliteAnomalyKeys.NRARFCN to nrarfcn,
                SatelliteAnomalyKeys.PLATFORM_CONFIRMED to state.platformConfirmed,
                SatelliteAnomalyKeys.NETWORK_CONFIRMED to false,
                "provider" to state.provider.name,
                "expected_l_band_range" to "${NTNBands.NRARFCN_NTN_L_BAND_LOW}-${NTNBands.NRARFCN_NTN_L_BAND_HIGH}",
                "expected_s_band_range" to "${NTNBands.NRARFCN_NTN_S_BAND_LOW}-${NTNBands.NRARFCN_NTN_S_BAND_HIGH}",
                "expected_n254_range" to "${NTNBands.NRARFCN_NTN_N254_LOW}-${NTNBands.NRARFCN_NTN_N254_HIGH}"
            ),
            recommendations = listOf(
                "Services in dedicated satellite spectrum use the L-band (n253/n255) or S-band (n254/n256)",
                "Direct-to-cell services in carrier spectrum are not reported here",
                if (state.platformConfirmed) {
                    "Android reports a satellite link on this phone but did not confirm that this network is it"
                } else {
                    "The satellite claim rests on the network name alone; Android did not confirm it"
                }
            )
        )
    }
}
