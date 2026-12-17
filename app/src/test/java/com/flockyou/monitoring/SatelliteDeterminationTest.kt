package com.flockyou.monitoring

import com.flockyou.data.ProtectionPreset
import com.flockyou.data.SatelliteThresholds
import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.monitoring.SatelliteClassification.UnknownNetworkVerdict
import com.flockyou.monitoring.SatelliteDetermination.Input
import com.flockyou.monitoring.SatelliteDetermination.Transition
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteEvidence
import com.flockyou.monitoring.SatelliteMonitor.SatelliteModemState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production state machine, baseline and anomaly rules of SatelliteMonitor
 * (SatelliteDetermination.kt), driven the way the monitor drives them.
 */
class SatelliteDeterminationTest {

    private val now = 1_700_000_000_000L
    private val idle = SatelliteConnectionState(lastUpdate = 0L, satelliteManagerSupported = true)
    private val defaults = ThresholdMapping.satellite(SatelliteThresholds())

    private fun starlink(nowMs: Long = now) = Input(
        connectionType = SatelliteConnectionType.T_MOBILE_STARLINK,
        networkName = "T-Mobile SpaceX",
        simOperatorName = "T-Mobile",
        plmn = "310260",
        subscriptionId = 2,
        nowMs = nowMs
    )

    private fun terrestrial(nowMs: Long = now) = Input(
        connectionType = SatelliteConnectionType.NONE, networkName = "T-Mobile", plmn = "310260", nowMs = nowMs
    )

    private fun noService(nowMs: Long = now, force: Boolean = false) =
        Input(connectionType = SatelliteConnectionType.NONE, force = force, nowMs = nowMs)

    // ---------- State machine ----------

    @Test
    fun `terrestrial or no service while disconnected changes nothing`() {
        for (input in listOf(terrestrial(), noService(), noService(force = true))) {
            val r = SatelliteDetermination.reduce(idle, input)
            assertEquals(Transition.UNCHANGED, r.transition)
            assertSame(idle, r.state)
        }
    }

    @Test
    fun `a satellite registration connects`() {
        val r = SatelliteDetermination.reduce(idle, starlink())
        assertEquals(Transition.CONNECTED, r.transition)
        assertTrue(r.state.isConnected)
        assertEquals(SatelliteConnectionType.T_MOBILE_STARLINK, r.state.connectionType)
        assertEquals(SatelliteProvider.STARLINK, r.state.provider)
        assertEquals("T-Mobile SpaceX", r.state.networkName)
        assertEquals("310260", r.state.operatorName)
        assertEquals(2, r.state.subscriptionId)
        assertEquals(now, r.state.lastUpdate)
        assertFalse("a name alone is not platform confirmation", r.state.platformConfirmed)
        assertTrue("device facts survive", r.state.satelliteManagerSupported)
    }

    @Test
    fun `the registration flag or the modem link confirm the session`() {
        val byFlag = SatelliteDetermination.reduce(
            idle,
            Input(SatelliteConnectionType.GENERIC_NTN, networkName = "Verizon", plmn = "311480", ntnFlag = true, nowMs = now)
        )
        assertEquals(Transition.CONNECTED, byFlag.transition)
        assertTrue(byFlag.state.platformConfirmed)

        // Only the modem says satellite: names say nothing
        val byModem = SatelliteDetermination.reduce(
            idle,
            Input(
                SatelliteConnectionType.NONE, modemLinkActive = true,
                modemSessionType = SatelliteConnectionType.SKYLO_NTN, nowMs = now
            )
        )
        assertEquals(Transition.CONNECTED, byModem.transition)
        assertEquals(SatelliteConnectionType.SKYLO_NTN, byModem.state.connectionType)
        assertEquals(SatelliteProvider.SKYLO, byModem.state.provider)
        assertTrue(byModem.state.platformConfirmed)
        assertEquals(setOf(SatelliteEvidence.REGISTRATION_FLAG), byFlag.state.evidence)
        assertEquals(setOf(SatelliteEvidence.MODEM_STATE), byModem.state.evidence)
    }

    // ---------- Platform transport and the session signal ----------

    @Test
    fun `a satellite network transport alone connects and confirms`() {
        // Ordinary carrier name, no flag: only the network transport says satellite
        val input = Input(
            SatelliteConnectionType.NONE, networkName = "Verizon", plmn = "311480", ntnFlag = null,
            satelliteTransportActive = true, nowMs = now
        )
        val r = SatelliteDetermination.reduce(idle, input)
        assertEquals(Transition.CONNECTED, r.transition)
        assertEquals(SatelliteConnectionType.GENERIC_NTN, r.state.connectionType)
        assertTrue(r.state.platformConfirmed)
        assertEquals(setOf(SatelliteEvidence.NETWORK_TRANSPORT), r.state.evidence)

        // It is not cleared by terrestrial-looking names while the transport is there
        val still = SatelliteDetermination.reduce(r.state, input.copy(ntnFlag = false, nowMs = now + 5_000))
        assertEquals(Transition.UPDATED, still.transition)
        // The transport going away with a terrestrial registration ends it
        val gone = SatelliteDetermination.reduce(
            still.state, input.copy(satelliteTransportActive = false, ntnFlag = false, force = true, nowMs = now + 9_000)
        )
        assertEquals(Transition.DISCONNECTED, gone.transition)
        assertTrue(gone.state.evidence.isEmpty())
    }

    @Test
    fun `the transport adds to a name-only link as independent confirmation`() {
        val nameOnly = SatelliteDetermination.reduce(idle, starlink())
        assertEquals(setOf(SatelliteEvidence.NETWORK_NAME), nameOnly.state.evidence)
        assertFalse(nameOnly.state.platformConfirmed)

        val confirmed = SatelliteDetermination.reduce(
            nameOnly.state, starlink(now + 5_000).copy(satelliteTransportActive = true)
        )
        assertEquals(Transition.UPDATED, confirmed.transition)
        assertEquals(SatelliteConnectionType.T_MOBILE_STARLINK, confirmed.state.connectionType)
        assertTrue(confirmed.state.platformConfirmed)
        assertFalse("the transport is device-level: it does not confirm which network", confirmed.state.networkConfirmed)
        assertEquals(
            setOf(SatelliteEvidence.NETWORK_NAME, SatelliteEvidence.NETWORK_TRANSPORT), confirmed.state.evidence
        )
    }

    @Test
    fun `the satellite radio being switched on is a session, and switching it off ends it`() {
        val on = Input(
            SatelliteConnectionType.NONE, sessionEnabled = true,
            modemSessionType = SatelliteConnectionType.SKYLO_NTN, nowMs = now
        )
        val r = SatelliteDetermination.reduce(idle, on)
        assertEquals(Transition.CONNECTED, r.transition)
        assertEquals(SatelliteConnectionType.SKYLO_NTN, r.state.connectionType)
        assertTrue(r.state.platformConfirmed)
        assertEquals(setOf(SatelliteEvidence.SESSION_ENABLED), r.state.evidence)
        assertNull("no subscription carries a session-only link", r.state.subscriptionId)

        // No service while the session is on does not clear it
        assertEquals(Transition.UPDATED, SatelliteDetermination.reduce(r.state, on.copy(nowMs = now + 5_000)).transition)
        val off = SatelliteDetermination.reduce(r.state, noService(now + 9_000, force = true))
        assertEquals(Transition.DISCONNECTED, off.transition)
    }

    // ---------- Expected service ----------

    @Test
    fun `service is expected on the user's word, pre-filled from the phone until chosen`() {
        assertTrue(SatelliteExpectation.serviceExpected(userChoice = null, deviceDeclaresSatellite = true))
        assertFalse(SatelliteExpectation.serviceExpected(userChoice = null, deviceDeclaresSatellite = false))
        assertFalse("the user's off wins over the phone", SatelliteExpectation.serviceExpected(false, true))
        assertTrue(SatelliteExpectation.serviceExpected(true, false))
    }

    @Test
    fun `a link is expected only when confirmed or on the home carrier, never on 2G or without the setting`() {
        fun expected(service: Boolean, confirmed: Boolean, home: Boolean, legacy: Boolean = false) =
            SatelliteExpectation.linkExpected(service, confirmed, home, legacy)
        assertTrue(expected(service = true, confirmed = true, home = false))
        assertTrue(expected(service = true, confirmed = false, home = true))
        assertFalse("unknown non-home network", expected(service = true, confirmed = false, home = false))
        assertFalse("setting off", expected(service = false, confirmed = true, home = true))
        assertFalse("2G names are not authenticated", expected(true, confirmed = true, home = true, legacy = true))

        // Through the state machine
        val home = SatelliteDetermination.reduce(idle, starlink().copy(serviceExpected = true, homeCarrier = true))
        assertTrue(home.state.expectedService)
        val foreign = SatelliteDetermination.reduce(
            idle,
            Input(SatelliteConnectionType.GENERIC_NTN, networkName = "Acme SAT", plmn = "99999", serviceExpected = true, nowMs = now)
        )
        assertFalse("an unknown non-home network stays reportable", foreign.state.expectedService)
        val off = SatelliteDetermination.reduce(idle, starlink().copy(serviceExpected = false, homeCarrier = true))
        assertFalse(off.state.expectedService)
        assertFalse(SatelliteDetermination.reduce(home.state, terrestrial(now + 1)).state.expectedService)
    }

    @Test
    fun `home carrier is the SIM's PLMN or brand`() {
        assertTrue(SatelliteClassification.isHomeCarrier("T-Mobile SpaceX", "310260", "310260", "T-Mobile"))
        assertTrue(SatelliteClassification.isHomeCarrier("Rogers Satellite", "302720", "302721", "Rogers"))
        assertFalse(SatelliteClassification.isHomeCarrier("Acme SAT", "99999", "310260", "T-Mobile"))
        assertFalse(SatelliteClassification.isHomeCarrier("Acme SAT", "", "", ""))
    }

    @Test
    fun `a repeated determination updates and does not reconnect`() {
        val connected = SatelliteDetermination.reduce(idle, starlink()).state
        val cell = SatelliteCellInfo(nrarfcn = 630_000, ssRsrp = -112)
        val r = SatelliteDetermination.reduce(connected, starlink(now + 5_000).copy(cellInfo = cell))
        assertEquals(Transition.UPDATED, r.transition)
        assertTrue(r.state.isConnected)
        assertEquals(630_000, r.state.nrarfcn)
        assertEquals(now + 5_000, r.state.lastUpdate)

        // A later poll without cell info keeps what was read
        val later = SatelliteDetermination.reduce(r.state, starlink(now + 10_000))
        assertEquals(630_000, later.state.nrarfcn)
        assertSame(cell, later.state.cellInfo)
    }

    @Test
    fun `going back to a terrestrial network disconnects`() {
        val connected = SatelliteDetermination.reduce(idle, starlink()).state
            .copy(modemState = SatelliteModemState.IDLE)
        val r = SatelliteDetermination.reduce(connected, terrestrial(now + 60_000))
        assertEquals(Transition.DISCONNECTED, r.transition)
        assertFalse(r.state.isConnected)
        assertEquals(SatelliteConnectionType.NONE, r.state.connectionType)
        assertNull(r.state.networkName)
        assertNull(r.state.nrarfcn)
        assertEquals(now + 60_000, r.state.lastUpdate)
        assertTrue(r.state.satelliteManagerSupported)
        assertEquals(SatelliteModemState.IDLE, r.state.modemState)
    }

    @Test
    fun `losing service does not end the session unless the platform says so`() {
        val connected = SatelliteDetermination.reduce(idle, starlink()).state
        val lost = SatelliteDetermination.reduce(connected, noService(now + 1_000))
        assertEquals(Transition.UNCHANGED, lost.transition)
        assertTrue(lost.state.isConnected)

        val forced = SatelliteDetermination.reduce(connected, noService(now + 1_000, force = true))
        assertEquals(Transition.DISCONNECTED, forced.transition)

        // An explicit "terrestrial" registration is knowledge even without a name
        val flagged = SatelliteDetermination.reduce(
            connected, Input(SatelliteConnectionType.NONE, ntnFlag = false, nowMs = now + 1_000)
        )
        assertEquals(Transition.DISCONNECTED, flagged.transition)
    }

    @Test
    fun `a live modem link is not cleared by terrestrial names`() {
        val modem = Input(
            SatelliteConnectionType.NONE, networkName = "T-Mobile", plmn = "310260", modemLinkActive = true, nowMs = now
        )
        val connected = SatelliteDetermination.reduce(idle, modem)
        assertEquals(Transition.CONNECTED, connected.transition)
        val again = SatelliteDetermination.reduce(connected.state, modem.copy(nowMs = now + 5_000))
        assertEquals(Transition.UPDATED, again.transition)
        val ended = SatelliteDetermination.reduce(again.state, modem.copy(modemLinkActive = false, nowMs = now + 9_000))
        assertEquals(Transition.DISCONNECTED, ended.transition)
    }

    @Test
    fun `connect, update, disconnect, reconnect`() {
        var state = idle
        val seen = listOf(terrestrial(now), starlink(now + 1), starlink(now + 2), terrestrial(now + 3), starlink(now + 4))
            .map { input -> SatelliteDetermination.reduce(state, input).also { state = it.state }.transition }
        assertEquals(
            listOf(
                Transition.UNCHANGED, Transition.CONNECTED, Transition.UPDATED,
                Transition.DISCONNECTED, Transition.CONNECTED
            ),
            seen
        )
    }

    // ---------- Terrestrial baseline ----------

    private fun baseline(vararg dbm: Int, stepMs: Long = 5_000L) = TerrestrialBaseline().also { b ->
        dbm.forEachIndexed { i, v -> b.record(now + i * stepMs, v) }
    }

    @Test
    fun `no usable sample means nothing to compare against`() {
        assertEquals(TerrestrialBaseline.Assessment(), TerrestrialBaseline().assess(now, -100, 10_000))
        assertEquals(TerrestrialBaseline.Assessment(), baseline(-110, -105, -100).assess(now + 12_000, -100, 10_000))
    }

    @Test
    fun `a recent usable sample is inside the window, an old one is not`() {
        val b = baseline(-95)
        val recent = b.assess(now + 3_000, -100, 10_000)
        assertEquals(-95, recent.lastGoodDbm)
        assertEquals(3_000L, recent.lastGoodAgeMs)
        assertTrue(recent.goodSignalWithinWindow)
        assertFalse("one sample is not sustained coverage", recent.sustainedStrong)

        val old = b.assess(now + 10_000, -100, 10_000)
        assertFalse(old.goodSignalWithinWindow)
        assertEquals(-95, old.lastGoodDbm)
    }

    @Test
    fun `steady strong coverage is sustained`() {
        val a = baseline(-80, -82, -79, -85).assess(now + 17_000, -100, 10_000)
        assertTrue(a.goodSignalWithinWindow)
        assertTrue(a.sustainedStrong)
        assertEquals(4, a.strongSamples)
    }

    @Test
    fun `a fading signal is usable but not sustained`() {
        val a = baseline(-80, -85, -95, -99).assess(now + 17_000, -100, 10_000)
        assertTrue(a.goodSignalWithinWindow)
        assertFalse(a.sustainedStrong)
        assertEquals(0, a.strongSamples)
    }

    @Test
    fun `strong coverage lost in one step before the switch is sustained and abrupt`() {
        // Four strong readings, then the signal was gone at the last poll: not a walk out of
        // coverage (that passes through the levels between), the jammed-off pattern
        val a = baseline(-80, -80, -80, -80, -115).assess(now + 21_000, -100, 10_000)
        assertEquals(-80, a.lastGoodDbm)
        assertTrue(a.goodSignalWithinWindow)
        assertTrue(a.abruptLoss)
        assertTrue(a.sustainedStrong)
    }

    @Test
    fun `a gradual fade ending in no service is neither abrupt nor sustained`() {
        val b = baseline(-85, -90, -95, -99)
        b.recordLoss(now + 20_000)
        val a = b.assess(now + 40_000, -100, 10_000)
        assertEquals(-99, a.lastGoodDbm)
        assertFalse(a.abruptLoss)
        assertFalse(a.sustainedStrong)
        assertFalse(a.terrestrialBeforeSwitch)
    }

    @Test
    fun `too few readings are not sustained and old readings are dropped`() {
        assertFalse(baseline(-80, -80, -80).assess(now + 11_000, -100, 10_000).sustainedStrong)

        val short = TerrestrialBaseline(retentionMs = 1_000)
        short.record(now, -80)
        short.record(now + 5_000, -80)
        assertEquals(1, short.size())
        short.clear()
        assertEquals(0, short.size())
    }

    // ---------- Thresholds ----------

    @Test
    fun `default sliders reproduce the built-in thresholds`() {
        assertEquals(
            ThresholdMapping.SatelliteEffective(
                unexpectedWindowMs = ThresholdMapping.SATELLITE_BUILTIN_UNEXPECTED_WINDOW_MS,
                minTerrestrialDbm = ThresholdMapping.SATELLITE_BUILTIN_MIN_TERRESTRIAL_DBM,
                rapidSwitchWindowMs = ThresholdMapping.SATELLITE_BUILTIN_RAPID_SWITCH_WINDOW_MS,
                rapidSwitchCount = ThresholdMapping.SATELLITE_BUILTIN_RAPID_SWITCH_COUNT
            ),
            defaults
        )
        assertEquals(ThresholdMapping.SatelliteEffective(5_000L, -100, 60_000L, 3), defaults)
    }

    @Test
    fun `every slider moves its threshold`() {
        val e = ThresholdMapping.satellite(
            SatelliteThresholds(
                unexpectedSatelliteThresholdMs = 10_000L,
                minSignalForTerrestrial = -90,
                rapidSwitchingWindowMs = 120_000L,
                rapidSwitchingCount = 5
            )
        )
        assertEquals(ThresholdMapping.SatelliteEffective(10_000L, -90, 120_000L, 5), e)
    }

    @Test
    fun `PARANOID is at least as sensitive as BALANCED, ESSENTIAL never more`() {
        fun of(p: ProtectionPreset) = ThresholdMapping.satellite(p.getSatelliteThresholds())
        val paranoid = of(ProtectionPreset.PARANOID)
        val balanced = of(ProtectionPreset.BALANCED)
        val essential = of(ProtectionPreset.ESSENTIAL)
        assertTrue(paranoid.unexpectedWindowMs >= balanced.unexpectedWindowMs)
        assertTrue(balanced.unexpectedWindowMs >= essential.unexpectedWindowMs)
        assertTrue(paranoid.rapidSwitchCount <= balanced.rapidSwitchCount)
        assertTrue(balanced.rapidSwitchCount <= essential.rapidSwitchCount)
        assertTrue(paranoid.minTerrestrialDbm <= balanced.minTerrestrialDbm)
        assertTrue(balanced.minTerrestrialDbm <= essential.minTerrestrialDbm)
    }

    // ---------- Anomaly rules ----------

    private val unknownLink = SatelliteConnectionState(
        isConnected = true,
        connectionType = SatelliteConnectionType.GENERIC_NTN,
        networkName = "Acme SAT",
        provider = SatelliteProvider.UNKNOWN,
        lastUpdate = now
    )

    private fun event(t: Long) =
        SatelliteConnectionEvent(t, SatelliteConnectionType.GENERIC_NTN, "Acme SAT", true, null)

    private fun rules(
        baseline: TerrestrialBaseline.Assessment = TerrestrialBaseline.Assessment(),
        verdict: UnknownNetworkVerdict = UnknownNetworkVerdict.NONE,
        recent: List<SatelliteConnectionEvent> = listOf(event(now)),
        thresholds: ThresholdMapping.SatelliteEffective = defaults
    ) = SatelliteAnomalyRules.onConnection(unknownLink, baseline, verdict, recent, thresholds, now)

    @Test
    fun `an ordinary connection raises only the informational switchover`() {
        val anomalies = rules()
        assertEquals(listOf(SatelliteAnomalyType.SATELLITE_SWITCHOVER), anomalies.map { it.type })
        assertEquals(AnomalySeverity.INFO, anomalies.single().severity)
        assertEquals(now, anomalies.single().timestamp)
    }

    @Test
    fun `usable terrestrial signal just before the switch is unexpected`() {
        val a = baseline(-95).assess(now + 3_000, defaults.minTerrestrialDbm, defaults.unexpectedWindowMs)
        val anomalies = rules(baseline = a)
        assertEquals(
            listOf(SatelliteAnomalyType.SATELLITE_SWITCHOVER, SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION),
            anomalies.map { it.type }
        )
        val unexpected = anomalies.last()
        assertEquals(AnomalySeverity.MEDIUM, unexpected.severity)
        assertEquals(-95, unexpected.technicalDetails[SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL])
        assertEquals(3_000L, unexpected.technicalDetails[SatelliteAnomalyKeys.TIME_SINCE_TERRESTRIAL_MS])
    }

    @Test
    fun `the unexpected-satellite slider decides whether the same switch is reported`() {
        // Last usable sample 6 s before the switch: outside the default 5 s window
        val b = baseline(-95)
        fun types(t: ThresholdMapping.SatelliteEffective) =
            rules(baseline = b.assess(now + 6_000, t.minTerrestrialDbm, t.unexpectedWindowMs), thresholds = t).map { it.type }

        assertFalse(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in types(defaults))
        val wide = ThresholdMapping.satellite(SatelliteThresholds(unexpectedSatelliteThresholdMs = 10_000L))
        assertTrue(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in types(wide))
        // ... and the signal slider: -95 dBm is not usable when -90 is required
        val strict = ThresholdMapping.satellite(
            SatelliteThresholds(unexpectedSatelliteThresholdMs = 10_000L, minSignalForTerrestrial = -90)
        )
        assertFalse(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in types(strict))
    }

    @Test
    fun `leaving steady strong coverage also raises satellite in covered area`() {
        val a = baseline(-80, -82, -79, -85).assess(now + 17_000, -100, 5_000)
        val anomalies = rules(baseline = a)
        assertEquals(
            listOf(
                SatelliteAnomalyType.SATELLITE_SWITCHOVER,
                SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
                SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA
            ),
            anomalies.map { it.type }
        )
        assertEquals(4, anomalies.last().technicalDetails["strongSamples"])
    }

    @Test
    fun `unknown network is HIGH, the SIM's own carrier MEDIUM`() {
        val unknown = rules(verdict = UnknownNetworkVerdict.UNKNOWN)
            .single { it.type == SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK }
        assertEquals(AnomalySeverity.HIGH, unknown.severity)
        assertEquals(false, unknown.technicalDetails[SatelliteAnomalyKeys.HOME_CARRIER])
        assertEquals("Acme SAT", unknown.technicalDetails["networkName"])

        val home = rules(verdict = UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER)
            .single { it.type == SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK }
        assertEquals(AnomalySeverity.MEDIUM, home.severity)
        assertEquals(true, home.technicalDetails[SatelliteAnomalyKeys.HOME_CARRIER])
    }

    @Test
    fun `expected service lowers only the unexpected switch and the unconfirmed home-carrier name`() {
        val expectedLink = unknownLink.copy(expectedService = true)
        val strong = baseline(-80, -80, -80, -80).assess(now + 16_000, defaults.minTerrestrialDbm, defaults.unexpectedWindowMs)
        val three = listOf(event(now - 20_000), event(now - 10_000), event(now))
        fun on(state: SatelliteConnectionState, verdict: UnknownNetworkVerdict) =
            SatelliteAnomalyRules.onConnection(state, strong, verdict, three, defaults, now).associateBy { it.type }

        val plain = on(unknownLink, UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER)
        val expected = on(expectedLink, UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER)

        // Lowered
        assertEquals(AnomalySeverity.MEDIUM, plain.getValue(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION).severity)
        assertEquals(AnomalySeverity.LOW, expected.getValue(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION).severity)
        assertEquals(AnomalySeverity.MEDIUM, plain.getValue(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK).severity)
        assertFalse(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK in expected)

        // Untouched: what a forced fallback looks like, and a network nobody vouches for
        for (type in listOf(SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA, SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING)) {
            assertEquals(type.name, plain.getValue(type).severity, expected.getValue(type).severity)
            assertEquals(type.name, AnomalySeverity.MEDIUM, expected.getValue(type).severity)
        }
        assertEquals(
            AnomalySeverity.HIGH,
            on(expectedLink, UnknownNetworkVerdict.UNKNOWN).getValue(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK).severity
        )
        assertEquals(true, expected.getValue(SatelliteAnomalyType.SATELLITE_SWITCHOVER).technicalDetails[SatelliteAnomalyKeys.EXPECTED_SERVICE])
    }

    @Test
    fun `rapid switching follows the count and window sliders`() {
        val history = listOf(event(now - 70_000), event(now - 40_000), event(now - 10_000), event(now))
        val inWindow = SatelliteAnomalyRules.recentConnections(history, now, defaults.rapidSwitchWindowMs)
        assertEquals(3, inWindow.size)
        val rapid = rules(recent = inWindow).single { it.type == SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING }
        assertEquals(3, rapid.technicalDetails[SatelliteAnomalyKeys.EVENT_COUNT])

        val two = SatelliteAnomalyRules.recentConnections(history, now, 30_000L)
        assertEquals(2, two.size)
        assertTrue(rules(recent = two).none { it.type == SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING })

        val needsFive = ThresholdMapping.satellite(SatelliteThresholds(rapidSwitchingCount = 5))
        assertTrue(rules(recent = inWindow, thresholds = needsFive).none { it.type == SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING })
        // Events in the future (clock change) are not counted
        assertTrue(SatelliteAnomalyRules.recentConnections(listOf(event(now + 1)), now, 60_000L).isEmpty())
    }

    @Test
    fun `band anomaly only for a connected name-only link outside the direct-to-cell providers`() {
        val a = SatelliteAnomalyRules.bandAnomaly(unknownLink, 630_000, now)
        assertNotNull(a)
        assertEquals(SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID, a!!.type)
        assertEquals(AnomalySeverity.MEDIUM, a.severity)
        assertEquals(630_000, a.technicalDetails[SatelliteAnomalyKeys.NRARFCN])

        assertNull(SatelliteAnomalyRules.bandAnomaly(unknownLink, 305_000, now))
        assertNull(SatelliteAnomalyRules.bandAnomaly(unknownLink.copy(isConnected = false), 630_000, now))
        assertNull(
            "the network's own registration flag vouches for its cell",
            SatelliteAnomalyRules.bandAnomaly(unknownLink.copy(platformConfirmed = true, networkConfirmed = true), 630_000, now)
        )
        assertNotNull(
            "a device-level signal (modem, transport, radio on) does not vouch for the named network",
            SatelliteAnomalyRules.bandAnomaly(unknownLink.copy(platformConfirmed = true), 630_000, now)
        )
        assertNull(
            SatelliteAnomalyRules.bandAnomaly(
                unknownLink.copy(
                    connectionType = SatelliteConnectionType.T_MOBILE_STARLINK, provider = SatelliteProvider.STARLINK
                ),
                630_000, now
            )
        )
    }
}
