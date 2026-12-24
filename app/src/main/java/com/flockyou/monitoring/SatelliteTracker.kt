package com.flockyou.monitoring

import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteObservation

/**
 * The evaluation of [SatelliteMonitor] after the telephony reads: per-subscription connection
 * state, terrestrial baselines, connection history, the connection anomalies and the
 * forced-to-satellite re-checks. No Android types and no suspension, so a whole sequence of
 * polls can be driven in a unit test; the monitor only reads the platform and publishes.
 *
 * Every subscription is evaluated on its own: two SIMs on satellite at once are two
 * connections, each with its own anomalies. The device-level signals (modem link, satellite
 * transport, satellite radio on) say nothing about which subscription they belong to; they go
 * with the primary subscription ([chooseSnapshot]), whose state is the one published.
 *
 * Not thread-safe: the monitor calls it under its lifecycle lock.
 */
internal class SatelliteTracker {

    /** Everything one poll read, plus the settings in force. */
    class Poll(
        val snapshots: List<SubscriptionSnapshot>,
        val modemLinkActive: Boolean = false,
        val transportActive: Boolean = false,
        val sessionEnabled: Boolean = false,
        /** The user's satellite session is open, linked or not (modem in any state but off). */
        val sessionOpen: Boolean = false,
        val modemSessionType: SatelliteConnectionType = SatelliteConnectionType.GENERIC_NTN,
        val serviceExpected: Boolean = false,
        /** The platform said the satellite link ended: clear even with no service. */
        val force: Boolean = false,
        val nowWall: Long,
        val nowElapsed: Long,
        val thresholds: ThresholdMapping.SatelliteEffective,
        val intervalMs: Long,
        val observation: SatelliteObservation = SatelliteObservation(evaluated = true)
    ) {
        val platformSession: Boolean get() = modemLinkActive || transportActive || sessionEnabled

        /** A session of the device itself, as opposed to a carrier's satellite attach. */
        val deviceSession: Boolean get() = sessionOpen || modemLinkActive || sessionEnabled
    }

    /** The forced-to-satellite state of one connection. */
    class ForcedCheck(
        val attachWallMs: Long,
        /** Last poll that still saw the subscription off satellite (see [ForcedSatelliteCorrelation.assess]). */
        val cellularUntilMs: Long,
        /** This monitor's own sign: a usable terrestrial signal lost abruptly before the attach. */
        val abruptLoss: ForcedSatelliteCorrelation.Event?,
        var reportedSigns: Int = 0,
        var lastRaisedWallMs: Long? = null
    )

    /** One followed connection: a subscription (key = its id). */
    class Track(val key: Int) {
        var state: SatelliteConnectionState = SatelliteConnectionState(lastUpdate = 0L)
        var episodeKey: String? = null
        var historyTimestamp: Long? = null
        var lastReportedInvalidNrarfcn: Int? = null
        var forced: ForcedCheck? = null
        /** Wall time of the last poll after which this track was not connected. */
        var lastNotConnectedWall: Long? = null
        /** Polls in a row, and since when, that Android said "no service" while connected. */
        var outOfServicePolls: Int = 0
        var outOfServiceSince: Long = 0L
    }

    /** A forced-to-satellite re-check to run with the other detectors' evidence. */
    class ForcedRequest(internal val track: Track, internal val check: ForcedCheck) {
        val attachWallMs: Long get() = check.attachWallMs
    }

    /** Result of one poll. */
    class Step(
        /** The state to publish (the primary subscription's). */
        val state: SatelliteConnectionState,
        val anomalies: List<SatelliteAnomaly>,
        val forcedRequests: List<ForcedRequest>
    )

    private val tracks = LinkedHashMap<Int, Track>()
    private var primaryKey: Int? = null

    /** Terrestrial signal record per subscription id ([DEFAULT_SUBSCRIPTION] when unknown). */
    private val baselines = HashMap<Int, TerrestrialBaseline>()

    /** Until when a missing signal of a subscription is put down to the satellite session. */
    private val sessionLossUntil = HashMap<Int, Long>()

    /** Satellite connections seen since monitoring started, oldest first. */
    var history: List<SatelliteConnectionEvent> = emptyList()
        private set

    /** Subscriptions currently followed as connected (test / diagnostics). */
    val connectedKeys: Set<Int> get() = tracks.values.filter { it.state.isConnected }.map { it.key }.toSet()

    /** Forget everything (monitoring stopped). */
    fun reset() {
        tracks.clear()
        primaryKey = null
        baselines.clear()
        sessionLossUntil.clear()
        history = emptyList()
    }

    /**
     * Evaluate one poll.
     *
     * @param published the state currently published (carries the modem state and NTN signal
     *   level the SatelliteManager callbacks wrote between polls)
     * @param cellInfoFor reads the registered NR cell of a subscription
     */
    fun step(
        published: SatelliteConnectionState,
        poll: Poll,
        cellInfoFor: (SubscriptionSnapshot) -> SatelliteCellInfo?
    ): Step {
        val anomalies = mutableListOf<SatelliteAnomaly>()

        // Terrestrial baseline of every subscription that is not on satellite, refreshed on
        // every poll. A readable signal with no usable reading is recorded as a loss, so an
        // abrupt loss followed by a satellite attach can be told from a fade. A loss during the
        // user's own satellite session is not recorded: switching satellite on takes cellular
        // down, and it needs a moment to come back afterwards.
        for (snap in poll.snapshots) {
            val usable = snap.signalDbm.let { it != null && it > poll.thresholds.minTerrestrialDbm }
            when {
                poll.deviceSession -> sessionLossUntil[snap.subscriptionId] = poll.nowElapsed + SESSION_SETTLE_MS
                usable || poll.nowElapsed > (sessionLossUntil[snap.subscriptionId] ?: 0L) ->
                    sessionLossUntil.remove(snap.subscriptionId)
            }
        }
        if (!poll.platformSession) {
            for (snap in poll.snapshots) {
                if (snap.connectionType != SatelliteConnectionType.NONE) continue
                val dbm = snap.signalDbm
                if (snap.subscriptionId in sessionLossUntil &&
                    (dbm == null || dbm <= poll.thresholds.minTerrestrialDbm)
                ) continue
                when {
                    dbm != null -> baselines.getOrPut(snap.subscriptionId) { TerrestrialBaseline() }.record(poll.nowElapsed, dbm)
                    snap.signalReadable -> baselines.getOrPut(snap.subscriptionId) { TerrestrialBaseline() }.recordLoss(poll.nowElapsed)
                }
            }
        }

        val chosen = chooseWithSession(poll)
        val present = poll.snapshots.map { it.subscriptionId }.toSet()

        // A subscription that went away (SIM removed, permission lost) ends its connection
        val gone = tracks.values.filter { it.key !in present }
        for (t in gone) {
            if (t.state.isConnected) {
                t.state = SatelliteDetermination.disconnected(t.state, poll.nowWall)
                onDisconnected(t, poll.nowWall)
            }
            tracks.remove(t.key)
        }

        var publishedState = published
        for (snap in poll.snapshots) {
            val isChosen = snap === chosen
            val t = tracks.getOrPut(snap.subscriptionId) { Track(snap.subscriptionId) }
            val base = if (t.key == primaryKey) {
                published
            } else {
                t.state.copy(
                    modemState = published.modemState,
                    satelliteManagerSupported = published.satelliteManagerSupported
                )
            }
            val onSatellite = snap.connectionType != SatelliteConnectionType.NONE
            val deviceSession = isChosen && poll.platformSession
            val input = SatelliteDetermination.Input(
                connectionType = snap.connectionType,
                networkName = snap.operatorName,
                simOperatorName = snap.simOperatorName,
                plmn = snap.plmn,
                ntnFlag = snap.ntnFlag,
                radioTechnology = snap.radioTechnology.takeIf { onSatellite },
                // Device-level signals belong to no subscription: only the primary gets them
                modemLinkActive = isChosen && poll.modemLinkActive,
                modemSessionType = poll.modemSessionType,
                satelliteTransportActive = isChosen && poll.transportActive,
                sessionEnabled = isChosen && poll.sessionEnabled,
                serviceExpected = poll.serviceExpected,
                homeCarrier = onSatellite && SatelliteClassification.isHomeCarrier(
                    snap.operatorName, snap.plmn, snap.simPlmn, snap.simOperatorName
                ),
                legacyRadio = onSatellite && snap.nameUnauthenticated,
                subscriptionId = snap.subscriptionId.takeIf { onSatellite },
                cellInfo = if (onSatellite || deviceSession) cellInfoFor(snap) else null,
                force = (isChosen && poll.force) || linkEnded(t, isChosen, poll) || serviceEnded(t, snap, poll),
                nowMs = poll.nowWall
            )
            val r = if (heldBySession(t, snap, isChosen, poll)) {
                SatelliteDetermination.Result(base, SatelliteDetermination.Transition.UNCHANGED)
            } else {
                SatelliteDetermination.reduce(base, input)
            }
            var state = r.state
            if (isChosen) {
                state = state.copy(
                    observation = poll.observation,
                    signalStrength = if (state.isConnected) {
                        // The cellular level says nothing about a link of the satellite modem
                        state.ntnSignalStrength?.level?.takeIf { SatelliteDetermination.isSessionOnly(state) }
                            ?: snap.signalLevel ?: state.signalStrength
                    } else null,
                    terrestrial = if (state.isConnected) null else terrestrialLink(state.terrestrial, snap)
                )
            }
            t.state = state

            when (r.transition) {
                SatelliteDetermination.Transition.CONNECTED -> onConnected(t, snap, poll, anomalies)
                SatelliteDetermination.Transition.DISCONNECTED -> onDisconnected(t, poll.nowWall)
                SatelliteDetermination.Transition.UPDATED, SatelliteDetermination.Transition.UNCHANGED -> {}
            }

            // Band check: once per NR-ARFCN per connection
            val nrarfcn = t.state.nrarfcn
            if (t.state.isConnected && nrarfcn != null && nrarfcn != t.lastReportedInvalidNrarfcn) {
                SatelliteAnomalyRules.bandAnomaly(t.state, nrarfcn, poll.nowWall)?.let {
                    t.lastReportedInvalidNrarfcn = nrarfcn
                    anomalies += stamp(it, t)
                }
            }

            if (!t.state.isConnected) t.lastNotConnectedWall = poll.nowWall
            if (isChosen) publishedState = t.state
        }
        primaryKey = chosen?.subscriptionId
        if (chosen == null) publishedState = published.copy(observation = poll.observation)

        // Forced-to-satellite: at the attach, and again on later polls until the grace
        // period for late jamming reports is over
        val requests = mutableListOf<ForcedRequest>()
        for (t in tracks.values) {
            val check = t.forced ?: continue
            if (!t.state.isConnected ||
                poll.nowWall - check.attachWallMs > ForcedSatelliteCorrelation.JAMMING_GRACE_MS + poll.intervalMs
            ) {
                t.forced = null
                continue
            }
            requests += ForcedRequest(t, check)
        }

        return Step(publishedState, anomalies, requests)
    }

    /**
     * [chooseSnapshot], except that a link known only from device-level signals stays with the
     * subscription it was given to while they last: the other SIM finding a network would
     * otherwise take the link over as a second connection.
     */
    private fun chooseWithSession(poll: Poll): SubscriptionSnapshot? {
        val preferred = chooseSnapshot(poll.snapshots, primaryKey)
        if (preferred == null || preferred.connectionType != SatelliteConnectionType.NONE) return preferred
        if (!poll.platformSession && !poll.sessionOpen) return preferred
        val holder = tracks.values.firstOrNull { SatelliteDetermination.isDeviceOnly(it.state) } ?: return preferred
        return poll.snapshots.firstOrNull { it.subscriptionId == holder.key } ?: preferred
    }

    /**
     * The link of a session comes and goes with the view of the sky. While the session stays
     * open and the phone is on no ground network, that is one connection.
     */
    private fun heldBySession(t: Track, snap: SubscriptionSnapshot, isChosen: Boolean, poll: Poll): Boolean =
        isChosen && poll.sessionOpen && !poll.platformSession &&
            SatelliteDetermination.isSessionOnly(t.state) &&
            snap.connectionType == SatelliteConnectionType.NONE &&
            snap.operatorName.isBlank() && snap.plmn.isBlank()

    /** The device-level signal behind [t]'s connection ended, whichever subscription is primary now. */
    private fun linkEnded(t: Track, isChosen: Boolean, poll: Poll): Boolean =
        (poll.force && SatelliteDetermination.hasDeviceEvidence(t.state)) ||
            (!(isChosen && poll.platformSession) && SatelliteDetermination.isDeviceOnly(t.state))

    /**
     * Android says [t]'s subscription has no service: at once with the radio off, otherwise
     * only when it lasts, since a single blank reading happens during a handover.
     */
    private fun serviceEnded(t: Track, snap: SubscriptionSnapshot, poll: Poll): Boolean {
        if (!t.state.isConnected || !snap.noServingEvidence || !(snap.radioOff || snap.outOfService)) {
            t.outOfServicePolls = 0
            return false
        }
        if (snap.radioOff) return true
        if (t.outOfServicePolls++ == 0) t.outOfServiceSince = poll.nowElapsed
        return t.outOfServicePolls >= OUT_OF_SERVICE_POLLS &&
            poll.nowElapsed - t.outOfServiceSince >= OUT_OF_SERVICE_MS
    }

    /**
     * The forced-to-satellite finding for [request] with the other detectors' [evidence]
     * (null when it could not be read: only this monitor's own sign is used then), or null
     * when there is nothing new to report. Raised only when the number of agreeing signs
     * grows, so a connection reports each level once, and never sooner than
     * [FORCED_RAISE_SPACING_MS] after the previous raise: the store's rapid-detection
     * throttle (5 s, keyed by row and method) would otherwise drop the escalation, and the
     * signs stay pending for the next poll instead.
     */
    fun completeForced(
        request: ForcedRequest,
        evidence: ForcedSatelliteCorrelation.Evidence?,
        nowWall: Long
    ): SatelliteAnomaly? {
        val t = request.track
        val check = request.check
        if (tracks[t.key] !== t || t.forced !== check || !t.state.isConnected) return null
        val all = (evidence ?: ForcedSatelliteCorrelation.Evidence()).copy(abruptLoss = check.abruptLoss)
        val finding = ForcedSatelliteCorrelation.assess(check.attachWallMs, all, check.cellularUntilMs) ?: return null
        if (finding.agreeing <= check.reportedSigns) return null
        val last = check.lastRaisedWallMs
        if (last != null && nowWall - last < FORCED_RAISE_SPACING_MS) return null
        check.reportedSigns = finding.agreeing
        check.lastRaisedWallMs = nowWall
        return stamp(ForcedSatelliteCorrelation.anomaly(t.state, finding, check.attachWallMs, nowWall), t)
    }

    private fun onConnected(t: Track, snap: SubscriptionSnapshot, poll: Poll, out: MutableList<SatelliteAnomaly>) {
        val state = t.state
        t.lastReportedInvalidNrarfcn = null
        t.episodeKey = "${t.key}@${poll.nowWall}"
        val effective = poll.thresholds

        // A sample is at most one evaluation interval old even in continuous coverage, so
        // the window is measured from the last evaluation rather than from the switch.
        val window = effective.unexpectedWindowMs + poll.intervalMs
        val subscriptionId = state.subscriptionId
        val assessment = (
            if (subscriptionId != null) {
                baselines[subscriptionId]?.assess(poll.nowElapsed, effective.minTerrestrialDbm, window)
            } else {
                // Session known only from device-level signals: any subscription's record is relevant
                baselines.values
                    .map { it.assess(poll.nowElapsed, effective.minTerrestrialDbm, window) }
                    .filter { it.lastGoodAgeMs != null }
                    .minByOrNull { it.lastGoodAgeMs ?: Long.MAX_VALUE }
            }
            ) ?: TerrestrialBaseline.Assessment()

        val event = SatelliteConnectionEvent(
            timestamp = poll.nowWall,
            connectionType = state.connectionType,
            networkName = state.networkName,
            wasExpected = !assessment.terrestrialBeforeSwitch,
            terrestrialSignalAtSwitch = assessment.lastGoodDbm
        )
        history = (history + event).takeLast(SatelliteMonitor.MAX_HISTORY_SIZE)
        t.historyTimestamp = poll.nowWall

        val verdict = SatelliteClassification.unknownNetworkVerdict(
            provider = state.provider,
            networkName = state.networkName,
            platformConfirmed = state.networkConfirmed,
            servingPlmn = snap.plmn,
            simPlmn = snap.simPlmn,
            simOperatorName = snap.simOperatorName,
            legacyRadio = snap.nameUnauthenticated
        )
        val recent = SatelliteAnomalyRules.recentConnections(history, poll.nowWall, effective.rapidSwitchWindowMs)
        SatelliteAnomalyRules.onConnection(state, assessment, verdict, recent, effective, poll.nowWall)
            .forEach { out += stamp(it, t) }

        val lossAge = assessment.lossAgeMs
        val abruptLoss = if (assessment.abruptLoss && lossAge != null) {
            ForcedSatelliteCorrelation.Event(
                label = "usable terrestrial signal (${assessment.lastGoodDbm} dBm) lost abruptly",
                firstSeenMs = poll.nowWall - lossAge
            )
        } else {
            null
        }
        t.forced = ForcedCheck(
            attachWallMs = poll.nowWall,
            cellularUntilMs = t.lastNotConnectedWall ?: (poll.nowWall - poll.intervalMs),
            abruptLoss = abruptLoss
        )
    }

    private fun onDisconnected(t: Track, nowWall: Long) {
        t.lastReportedInvalidNrarfcn = null
        t.forced = null
        t.episodeKey = null
        val ts = t.historyTimestamp
        t.historyTimestamp = null
        if (ts != null) {
            val i = history.indexOfLast { it.timestamp == ts && it.duration == null }
            if (i >= 0) {
                history = history.toMutableList().also {
                    it[i] = it[i].copy(duration = (nowWall - ts).coerceAtLeast(0L))
                }
            }
        }
    }

    private fun stamp(a: SatelliteAnomaly, t: Track) = a.copy(episodeKey = t.episodeKey, connection = t.state)

    companion object {
        /** Longer than the store's rapid-detection throttle (DetectionDeduplicator, 5 s). */
        const val FORCED_RAISE_SPACING_MS = 6_000L

        /** How long after a satellite session a missing cellular signal is still put down to it. */
        const val SESSION_SETTLE_MS = 30_000L

        /** "No service" ends a satellite connection after this many polls over at least [OUT_OF_SERVICE_MS]. */
        const val OUT_OF_SERVICE_POLLS = 3
        const val OUT_OF_SERVICE_MS = 10_000L

        /** A shown terrestrial signal is replaced only when it moved at least this far. */
        const val TERRESTRIAL_DISPLAY_STEP_DB = 3

        /**
         * The ground network to show for [snap] while it is not on satellite. The signal
         * jitters by a dB or two on every reading and each new state is sent to the UI
         * process, so [previous] is kept until the network changes or the signal has moved
         * [TERRESTRIAL_DISPLAY_STEP_DB]. Null when nothing about the network was read.
         */
        fun terrestrialLink(
            previous: SatelliteMonitor.TerrestrialLink?,
            snap: SubscriptionSnapshot
        ): SatelliteMonitor.TerrestrialLink? {
            val name = snap.operatorName.takeIf { it.isNotBlank() }
            val plmn = snap.plmn.takeIf { it.isNotBlank() }
            val dbm = snap.signalDbm
            if (name == null && plmn == null && dbm == null) return null
            val before = previous?.signalDbm
            val steady = previous != null && previous.networkName == name && previous.plmn == plmn &&
                before != null && dbm != null && kotlin.math.abs(dbm - before) < TERRESTRIAL_DISPLAY_STEP_DB
            return if (steady) previous else SatelliteMonitor.TerrestrialLink(name, plmn, dbm)
        }
    }
}
