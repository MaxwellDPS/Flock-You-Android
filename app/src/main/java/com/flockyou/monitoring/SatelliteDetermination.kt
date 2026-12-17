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
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider

// Pure parts of SatelliteMonitor: the terrestrial signal baseline, the connection state
// machine and the anomaly rules. No Android types; unit tested directly.

/**
 * Rolling record of the terrestrial signal of one subscription, sampled on every poll (and by
 * the signal-strength callback) while that subscription is NOT on satellite.
 *
 * The record answers the two questions the connection anomalies ask at the moment a satellite
 * connection appears: was there a usable terrestrial signal just before, and had coverage
 * been steadily strong.
 */
internal class TerrestrialBaseline(private val retentionMs: Long = RETENTION_MS) {

    data class Sample(val timestampMs: Long, val dbm: Int)

    /**
     * @property lastGoodDbm most recent sample stronger than the "usable" level, if any
     * @property lastGoodAgeMs its age
     * @property goodSignalWithinWindow that sample is recent enough to call the switch unexpected
     * @property sustainedStrong coverage was steadily strong up to the switch (see [assess])
     * @property strongSamples number of samples behind [sustainedStrong]
     */
    data class Assessment(
        val lastGoodDbm: Int? = null,
        val lastGoodAgeMs: Long? = null,
        val goodSignalWithinWindow: Boolean = false,
        val sustainedStrong: Boolean = false,
        val strongSamples: Int = 0
    )

    private val samples = ArrayDeque<Sample>()

    @Synchronized
    fun record(nowMs: Long, dbm: Int) {
        samples.addLast(Sample(nowMs, dbm))
        prune(nowMs)
    }

    @Synchronized
    fun clear() = samples.clear()

    @Synchronized
    fun size(): Int = samples.size

    /**
     * @param minGoodDbm a sample must be stronger than this to count as usable terrestrial signal
     * @param windowMs how old the last usable sample may be
     *
     * "Sustained strong": every sample of the last [COVERAGE_LOOKBACK_MS] before the newest
     * one is at least [STRONG_MARGIN_DB] above the usable level, there are at least
     * [COVERAGE_MIN_SAMPLES] of them, and the newest is inside the window. A phone walking
     * out of coverage shows falling samples and does not qualify; a phone sitting in good
     * coverage that is suddenly on satellite does.
     */
    @Synchronized
    fun assess(nowMs: Long, minGoodDbm: Int, windowMs: Long): Assessment {
        prune(nowMs)
        val lastGood = samples.lastOrNull { it.dbm > minGoodDbm } ?: return Assessment()
        val age = (nowMs - lastGood.timestampMs).coerceAtLeast(0L)
        val within = age < windowMs

        val newest = samples.last()
        val recent = samples.filter { newest.timestampMs - it.timestampMs <= COVERAGE_LOOKBACK_MS }
        val strongLevel = minGoodDbm + STRONG_MARGIN_DB
        val sustained = within &&
            newest === lastGood &&
            recent.size >= COVERAGE_MIN_SAMPLES &&
            recent.all { it.dbm >= strongLevel }

        return Assessment(
            lastGoodDbm = lastGood.dbm,
            lastGoodAgeMs = age,
            goodSignalWithinWindow = within,
            sustainedStrong = sustained,
            strongSamples = if (sustained) recent.size else 0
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
        /** Connection type to use when only the modem link says "on satellite". */
        val modemSessionType: SatelliteConnectionType = SatelliteConnectionType.GENERIC_NTN,
        val subscriptionId: Int? = null,
        val cellInfo: SatelliteCellInfo? = null,
        /** The platform said the satellite link is gone: clear even with no service at all. */
        val force: Boolean = false,
        val nowMs: Long = System.currentTimeMillis()
    )

    enum class Transition { UNCHANGED, CONNECTED, UPDATED, DISCONNECTED }

    data class Result(val state: SatelliteConnectionState, val transition: Transition)

    fun reduce(cur: SatelliteConnectionState, input: Input): Result {
        // The modem link is authoritative when live: name / registration heuristics saying
        // "not satellite" must not clear the state (and make it flap) meanwhile.
        val type = if (input.connectionType == SatelliteConnectionType.NONE && input.modemLinkActive) {
            input.modemSessionType
        } else {
            input.connectionType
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
        val platformConfirmed = input.ntnFlag == true || input.modemLinkActive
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
                subscriptionId = input.subscriptionId,
                nrarfcn = cellInfo?.nrarfcn,
                ntnSignalStrength = cellInfo?.signalStrength,
                cellInfo = cellInfo,
                lastUpdate = input.nowMs
            ),
            Transition.CONNECTED
        )
    }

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
                    SatelliteAnomalyKeys.PLATFORM_CONFIRMED to state.platformConfirmed
                ),
                recommendations = listOf(
                    "Your device is now using a satellite connection instead of terrestrial cellular",
                    "This is normal in areas with poor cellular coverage"
                )
            )
        )

        val lastGoodDbm = baseline.lastGoodDbm
        val lastGoodAgeMs = baseline.lastGoodAgeMs
        if (baseline.goodSignalWithinWindow && lastGoodDbm != null && lastGoodAgeMs != null) {
            val terrestrialDetails = mapOf<String, Any>(
                SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL to lastGoodDbm,
                SatelliteAnomalyKeys.TIME_SINCE_TERRESTRIAL_MS to lastGoodAgeMs,
                "satelliteNetwork" to network,
                "connectionType" to state.connectionType.name,
                SatelliteAnomalyKeys.PLATFORM_CONFIRMED to state.platformConfirmed
            )
            add(
                SatelliteAnomaly(
                    type = SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
                    severity = AnomalySeverity.MEDIUM,
                    timestamp = nowMs,
                    description = "Switched to satellite ($network) ${lastGoodAgeMs / 1000} s after a usable " +
                        "terrestrial signal ($lastGoodDbm dBm)",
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
                            "(${baseline.strongSamples} readings, last $lastGoodDbm dBm)",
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
                        "The satellite claim rests on the network name alone; Android did not confirm it",
                        "Known services identify as Starlink / T-Satellite, Skylo and similar",
                        "Treat calls and texts on this network as unprotected until it is identified"
                    )
                )
            )
            SatelliteClassification.UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER -> add(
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
            put(SatelliteAnomalyKeys.PLATFORM_CONFIRMED, false)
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
                nrarfcn, state.provider, state.connectionType, state.platformConfirmed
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
                SatelliteAnomalyKeys.PLATFORM_CONFIRMED to false,
                "provider" to state.provider.name,
                "expected_l_band_range" to "${NTNBands.NRARFCN_NTN_L_BAND_LOW}-${NTNBands.NRARFCN_NTN_L_BAND_HIGH}",
                "expected_s_band_range" to "${NTNBands.NRARFCN_NTN_S_BAND_LOW}-${NTNBands.NRARFCN_NTN_S_BAND_HIGH}",
                "expected_n254_range" to "${NTNBands.NRARFCN_NTN_N254_LOW}-${NTNBands.NRARFCN_NTN_N254_HIGH}"
            ),
            recommendations = listOf(
                "Services in dedicated satellite spectrum use the L-band (n253/n255) or S-band (n254/n256)",
                "Direct-to-cell services in carrier spectrum are not reported here",
                "The satellite claim rests on the network name alone; Android did not confirm it"
            )
        )
    }
}
