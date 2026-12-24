package com.flockyou.monitoring

import com.flockyou.data.SatelliteThresholds
import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production evaluation of SatelliteMonitor after the telephony reads ([SatelliteTracker]),
 * driven poll by poll the way the monitor drives it.
 */
class SatelliteTrackerTest {

    private val t0Wall = 1_700_000_000_000L
    private val t0Elapsed = 50_000_000L
    private val interval = 5_000L
    private val defaults = ThresholdMapping.satellite(SatelliteThresholds())

    private fun terrestrial(sub: Int = 1, dbm: Int? = -85, readable: Boolean = true) = SubscriptionSnapshot(
        subscriptionId = sub, telephony = null, operatorName = "T-Mobile", simOperatorName = "T-Mobile",
        plmn = "310260", simPlmn = "310260", ntnFlag = null, registrationFlagInText = false,
        connectionType = SatelliteConnectionType.NONE, radioTechnology = SatelliteMonitor.Companion.NTRadioTechnology.LTE,
        legacyRadio = false, signalDbm = dbm, signalLevel = 3, signalReadable = readable
    )

    private fun noService(sub: Int = 1, radioOff: Boolean = false, outOfService: Boolean = false) = SubscriptionSnapshot(
        subscriptionId = sub, telephony = null, operatorName = "", simOperatorName = "T-Mobile",
        plmn = "", simPlmn = "310260", ntnFlag = null, registrationFlagInText = false,
        connectionType = SatelliteConnectionType.NONE, radioTechnology = SatelliteMonitor.Companion.NTRadioTechnology.UNKNOWN,
        legacyRadio = false, signalDbm = null, signalLevel = 0, signalReadable = true, radioUnknown = true,
        radioOff = radioOff, outOfService = outOfService
    )

    private fun starlink(sub: Int = 1, radioUnknown: Boolean = false) = SubscriptionSnapshot(
        subscriptionId = sub, telephony = null, operatorName = "T-Mobile SpaceX", simOperatorName = "T-Mobile",
        plmn = "310260", simPlmn = "310260", ntnFlag = null, registrationFlagInText = false,
        connectionType = SatelliteConnectionType.T_MOBILE_STARLINK, radioTechnology = SatelliteMonitor.Companion.NTRadioTechnology.LTE,
        legacyRadio = false, signalDbm = null, signalLevel = 1, signalReadable = true, radioUnknown = radioUnknown
    )

    /** A name-only network nobody identifies, on its own (not the SIM's) PLMN. */
    private fun acmeSat(sub: Int) = SubscriptionSnapshot(
        subscriptionId = sub, telephony = null, operatorName = "Acme SAT", simOperatorName = "Vodafone",
        plmn = "00101", simPlmn = "26202", ntnFlag = null, registrationFlagInText = false,
        connectionType = SatelliteConnectionType.GENERIC_NTN, radioTechnology = SatelliteMonitor.Companion.NTRadioTechnology.LTE,
        legacyRadio = false, signalDbm = null, signalLevel = 1, signalReadable = true
    )

    /** Drives a tracker with a clock; [published] mirrors the monitor's state flow. */
    private inner class Driver {
        val tracker = SatelliteTracker()
        var published = SatelliteConnectionState(lastUpdate = 0L)
        var offset = 0L
        val raised = mutableListOf<SatelliteAnomaly>()
        var lastStep: SatelliteTracker.Step? = null

        fun poll(
            atMs: Long,
            vararg snaps: SubscriptionSnapshot,
            transport: Boolean = false,
            serviceExpected: Boolean = false,
            modemLink: Boolean = false,
            sessionOpen: Boolean = false,
            force: Boolean = false,
            evidence: ForcedSatelliteCorrelation.Evidence? = ForcedSatelliteCorrelation.Evidence()
        ): List<SatelliteAnomaly> {
            offset = atMs
            val step = tracker.step(
                published,
                SatelliteTracker.Poll(
                    snapshots = snaps.toList(), transportActive = transport, serviceExpected = serviceExpected,
                    modemLinkActive = modemLink, sessionOpen = sessionOpen, force = force,
                    nowWall = t0Wall + atMs, nowElapsed = t0Elapsed + atMs,
                    thresholds = defaults, intervalMs = interval
                )
            ) { null }
            published = step.state
            lastStep = step
            val out = step.anomalies.toMutableList()
            step.forcedRequests.forEach { r -> tracker.completeForced(r, evidence, t0Wall + atMs)?.let { out += it } }
            raised += out
            return out
        }
    }

    private fun List<SatelliteAnomaly>.types() = map { it.type }.toSet()

    // ---------- Polls: baseline, connected, unexpected ----------

    @Test
    fun `baseline polls, then a satellite attach right after a usable signal is unexpected`() {
        val d = Driver()
        for (i in 0..4) assertTrue(d.poll(i * interval, terrestrial(dbm = -95)).isEmpty())
        assertFalse(d.published.isConnected)

        val attach = d.poll(5 * interval, starlink())
        assertTrue(d.published.isConnected)
        assertEquals(
            setOf(SatelliteAnomalyType.SATELLITE_SWITCHOVER, SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION),
            attach.types()
        )
        val episode = attach.first().episodeKey
        assertNotNull(episode)
        assertTrue("every anomaly of the attach carries the same connection", attach.all { it.episodeKey == episode })
        assertEquals(1, attach.first().connection!!.subscriptionId)

        // Same connection on the next polls: an update, nothing new
        assertTrue(d.poll(6 * interval, starlink()).isEmpty())
        assertEquals(1, d.tracker.history.size)

        // Back on terrestrial ends it and closes the history entry
        assertTrue(d.poll(7 * interval, terrestrial()).isEmpty())
        assertFalse(d.published.isConnected)
        assertEquals(2 * interval, d.tracker.history.single().duration)
    }

    @Test
    fun `steady strong coverage lost abruptly 40 s before the attach is reported`() {
        val d = Driver()
        for (i in 0..4) d.poll(i * interval, terrestrial(dbm = -80))
        // Jammed into no service: no usable reading for 35 s
        for (i in 5..11) assertTrue(d.poll(i * interval, noService()).isEmpty())
        val attach = d.poll(12 * interval, starlink())
        val types = attach.types()
        assertTrue(types.toString(), SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in types)
        assertTrue(types.toString(), SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA in types)
        val unexpected = attach.single { it.type == SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION }
        assertEquals(SatelliteAnomalyKeys.LOSS_ABRUPT, unexpected.technicalDetails[SatelliteAnomalyKeys.TERRESTRIAL_LOSS])
        assertTrue(unexpected.description, "lost abruptly" in unexpected.description)
    }

    @Test
    fun `the 40 s case at -92 dBm fires unexpected and a forced sign, a gradual fade does not`() {
        // Last good sample at t=0 at -92 dBm, no service until the attach at t=40 s
        val jammed = Driver()
        jammed.poll(0, terrestrial(dbm = -92))
        for (i in 1..7) jammed.poll(i * interval, noService())
        val attach = jammed.poll(8 * interval, starlink())
        val unexpected = attach.singleOrNull { it.type == SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION }
        assertNotNull(attach.types().toString(), unexpected)
        assertEquals(-92, unexpected!!.technicalDetails[SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL])
        assertEquals(40_000L, unexpected.technicalDetails[SatelliteAnomalyKeys.TIME_SINCE_TERRESTRIAL_MS])
        // Default settings: no GNSS / RF jamming, no other detector's evidence. The abrupt
        // loss is the forced rule's own sign: one sign, LOW.
        val forced = attach.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }
        assertEquals(AnomalySeverity.LOW, forced.severity)
        assertEquals(1, forced.technicalDetails[SatelliteAnomalyKeys.FORCED_SIGNS])
        assertNotNull(forced.technicalDetails[SatelliteAnomalyKeys.FORCED_ABRUPT_LOSS])

        // Gradual fade out of coverage, then no service, then satellite at the same moment
        val fade = Driver()
        listOf(-85, -90, -95, -99).forEachIndexed { i, dbm -> fade.poll(i * interval - 15_000, terrestrial(dbm = dbm)) }
        for (i in 1..7) fade.poll(i * interval, noService())
        val fadeAttach = fade.poll(8 * interval, starlink())
        assertEquals(setOf(SatelliteAnomalyType.SATELLITE_SWITCHOVER), fadeAttach.types())
    }

    // ---------- Forced re-check ----------

    @Test
    fun `the forced re-check raises only when more signs agree, and not inside the store throttle`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -80))
        for (i in 1..3) d.poll(i * interval, noService())
        val near = ForcedSatelliteCorrelation.Evidence(trustedCellsNearby = 2)
        val attach = d.poll(4 * interval, starlink(), evidence = near)
        val first = attach.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }
        assertEquals("abrupt loss + cells working here just now", AnomalySeverity.HIGH, first.severity)

        // Same signs on later polls: nothing
        assertTrue(d.poll(5 * interval, starlink(), evidence = near).none { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE })

        // Jamming reported a little late: a third sign, raised once
        val jam = near.copy(jamming = listOf(ForcedSatelliteCorrelation.Event("GNSS Jamming", t0Wall + 6 * interval)))
        val raised = d.poll(6 * interval, starlink(), evidence = jam).single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }
        assertEquals(AnomalySeverity.CRITICAL, raised.severity)
        assertEquals("same connection, same row", first.episodeKey, raised.episodeKey)
        assertTrue(d.poll(7 * interval, starlink(), evidence = jam).none { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE })
    }

    @Test
    fun `a raise inside the throttle window waits for the next poll`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -80))
        d.poll(interval, noService())
        d.poll(2 * interval, starlink()) // abrupt loss: 1 sign raised at 10 s
        val two = ForcedSatelliteCorrelation.Evidence(trustedCellsNearby = 1)
        // A callback-driven poll 2 s later with a new sign: held back
        assertTrue(d.poll(2 * interval + 2_000, starlink(), evidence = two).none { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE })
        // Next poll: raised
        val later = d.poll(3 * interval + 2_000, starlink(), evidence = two)
        assertEquals(2, later.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }.technicalDetails[SatelliteAnomalyKeys.FORCED_SIGNS])
    }

    @Test
    fun `a cellular row first seen after the last terrestrial poll is not counted`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -98))
        d.poll(interval, terrestrial(dbm = -98)) // last poll off satellite at 5 s
        // The cellular detector flagged the satellite cell at 8 s, before the attach poll at 10 s
        val satCell = ForcedSatelliteCorrelation.Event("Unexpected Cell Change", t0Wall + 8_000)
        val before = ForcedSatelliteCorrelation.Event("Downgrade to 2G", t0Wall + 3_000)
        val onlySatCell = d.poll(2 * interval, starlink(), evidence = ForcedSatelliteCorrelation.Evidence(cellularAnomalies = listOf(satCell)))
        assertTrue(onlySatCell.none { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE })
        val withBefore = d.poll(
            3 * interval + 2_000, starlink(),
            evidence = ForcedSatelliteCorrelation.Evidence(cellularAnomalies = listOf(satCell, before))
        )
        val forced = withBefore.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }
        assertEquals("Downgrade to 2G", forced.technicalDetails[SatelliteAnomalyKeys.FORCED_CELLULAR])
    }

    // ---------- The user's own satellite session ----------

    private val cellsHere = ForcedSatelliteCorrelation.Evidence(trustedCellsNearby = 2)

    @Test
    fun `cellular going down for the user's own session is not an abrupt loss`() {
        val d = Driver()
        for (i in 0..4) d.poll(i * interval, terrestrial(dbm = -80))
        // Satellite switched on: cellular is off while the modem searches, then it links
        for (i in 5..10) d.poll(i * interval, noService(outOfService = true), sessionOpen = true)
        val linked = d.poll(11 * interval, noService(), modemLink = true, sessionOpen = true, evidence = cellsHere)
        assertTrue(d.published.isConnected)
        assertFalse(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in linked.types())
        assertFalse(SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA in linked.types())
        val forced = linked.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }
        assertEquals("the recently used cells only", AnomalySeverity.LOW, forced.severity)
    }

    @Test
    fun `a loss before the session was opened still counts`() {
        val d = Driver()
        for (i in 0..4) d.poll(i * interval, terrestrial(dbm = -80))
        d.poll(5 * interval, noService()) // jammed, then the user opens a session
        d.poll(6 * interval, noService(), sessionOpen = true)
        val linked = d.poll(7 * interval, noService(), modemLink = true, sessionOpen = true, evidence = cellsHere)
        assertEquals(
            AnomalySeverity.HIGH, linked.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }.severity
        )
    }

    @Test
    fun `losses count again once cellular is back after a session, or the settling time is over`() {
        val d = Driver()
        d.poll(0, noService(), modemLink = true, sessionOpen = true)
        d.poll(interval, noService(), force = true)
        assertFalse(d.published.isConnected)
        d.poll(2 * interval, terrestrial(dbm = -80))
        d.poll(3 * interval, noService())
        val attach = d.poll(5 * interval, starlink(), evidence = cellsHere)
        assertEquals(
            AnomalySeverity.HIGH, attach.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }.severity
        )

        val late = Driver()
        late.poll(0, terrestrial(dbm = -80))
        late.poll(interval, noService(), sessionOpen = true)
        late.poll(interval + SatelliteTracker.SESSION_SETTLE_MS + 1, noService())
        val lateAttach = late.poll(interval + SatelliteTracker.SESSION_SETTLE_MS + interval, starlink(), evidence = cellsHere)
        assertEquals(
            AnomalySeverity.HIGH, lateAttach.single { it.type == SatelliteAnomalyType.FORCED_TO_SATELLITE }.severity
        )
    }

    @Test
    fun `link drops inside one session are one connection, the session closing ends it`() {
        val d = Driver()
        d.poll(0, noService(), modemLink = true, sessionOpen = true)
        for (i in 1..6) {
            val a = d.poll(i * interval, noService(outOfService = true), modemLink = i % 2 == 0, sessionOpen = true, force = i % 2 == 1)
            assertTrue(a.types().toString(), a.isEmpty())
            assertTrue(d.published.isConnected)
        }
        assertEquals(1, d.tracker.history.size)
        d.poll(7 * interval, noService(), force = true)
        assertFalse(d.published.isConnected)
    }

    @Test
    fun `an open session does not hold a connection once the phone is on a ground network`() {
        val d = Driver()
        d.poll(0, noService(), modemLink = true, sessionOpen = true)
        d.poll(interval, terrestrial(), sessionOpen = true)
        assertFalse(d.published.isConnected)
        // Nor does it hide a carrier attach
        assertTrue(SatelliteAnomalyType.SATELLITE_SWITCHOVER in d.poll(2 * interval, starlink(), sessionOpen = true).types())
    }

    @Test
    fun `the satellite modem's level is shown during its session, not the cellular one`() {
        val d = Driver()
        d.poll(0, noService(), modemLink = true, sessionOpen = true)
        d.published = d.published.copy(ntnSignalStrength = SatelliteMonitor.NtnSignalStrength(level = 3, dbm = null))
        d.poll(interval, noService(), modemLink = true, sessionOpen = true)
        assertEquals(3, d.published.signalStrength)
        // A carrier link: the cellular level is the link's own
        val carrier = Driver()
        carrier.poll(0, starlink())
        carrier.published = carrier.published.copy(ntnSignalStrength = SatelliteMonitor.NtnSignalStrength(level = 3, dbm = null))
        carrier.poll(interval, starlink())
        assertEquals(1, carrier.published.signalStrength)
    }

    // ---------- No service after satellite ----------

    @Test
    fun `airplane mode ends the connection at once`() {
        val d = Driver()
        d.poll(0, starlink())
        d.poll(interval, noService(radioOff = true))
        assertFalse(d.published.isConnected)
        assertTrue(SatelliteAnomalyType.SATELLITE_SWITCHOVER in d.poll(2 * interval, starlink()).types())
    }

    @Test
    fun `lasting no service ends the connection, a blank reading or a short burst does not`() {
        val d = Driver()
        d.poll(0, starlink())
        d.poll(interval, noService()) // blank, service state unknown
        assertTrue(d.published.isConnected)
        for (i in 0..3) d.poll(2 * interval + i * 1_000, noService(outOfService = true))
        assertTrue("four polls in 3 s", d.published.isConnected)
        d.poll(3 * interval, starlink())
        for (i in 4..5) d.poll(i * interval, noService(outOfService = true))
        assertTrue(d.published.isConnected)
        d.poll(6 * interval, noService(outOfService = true))
        assertFalse(d.published.isConnected)
    }

    @Test
    fun `the end of a link reaches the SIM that held it, and the other SIM does not take it over`() {
        val d = Driver()
        d.poll(0, noService(sub = 1), noService(sub = 2), modemLink = true, sessionOpen = true)
        assertEquals(setOf(1), d.tracker.connectedKeys)
        d.poll(interval, noService(sub = 1), terrestrial(sub = 2), modemLink = true, sessionOpen = true)
        assertEquals(setOf(1), d.tracker.connectedKeys)
        assertEquals(1, d.tracker.history.size)
        d.poll(2 * interval, noService(sub = 1), terrestrial(sub = 2), force = true)
        assertTrue(d.tracker.connectedKeys.isEmpty())
        assertFalse(d.published.isConnected)
    }

    // ---------- Stop ----------

    @Test
    fun `reset forgets the connection, so the next attach after a restart is a new connection`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -85))
        assertTrue(d.poll(interval, starlink()).isNotEmpty())
        // stopMonitoring: tracker reset and the published state cleared
        d.tracker.reset()
        d.published = SatelliteConnectionState(lastUpdate = 0L)
        assertTrue(d.tracker.history.isEmpty())
        assertTrue(d.tracker.connectedKeys.isEmpty())

        d.poll(2 * interval, terrestrial(dbm = -85))
        val again = d.poll(3 * interval, starlink())
        assertTrue(again.types().toString(), SatelliteAnomalyType.SATELLITE_SWITCHOVER in again.types())
        assertTrue(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in again.types())
        assertNotEquals(d.raised.first().episodeKey, again.first().episodeKey)
    }

    @Test
    fun `a forced request from before a reset is dropped`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -80))
        d.poll(interval, noService())
        d.tracker.step(
            d.published,
            SatelliteTracker.Poll(listOf(starlink()), nowWall = t0Wall + 2 * interval, nowElapsed = t0Elapsed + 2 * interval,
                thresholds = defaults, intervalMs = interval)
        ) { null }.forcedRequests.single().let { stale ->
            d.tracker.reset()
            assertNull(d.tracker.completeForced(stale, ForcedSatelliteCorrelation.Evidence(trustedCellsNearby = 3), t0Wall + 2 * interval))
        }
    }

    // ---------- Two SIMs ----------

    @Test
    fun `two SIMs on satellite at once are two connections, each evaluated`() {
        val d = Driver()
        d.poll(0, terrestrial(sub = 1, dbm = -85), terrestrial(sub = 2, dbm = -85))
        val both = d.poll(interval, starlink(sub = 1), acmeSat(sub = 2))
        assertEquals(setOf(1, 2), d.tracker.connectedKeys)
        val bySub = both.groupBy { it.connection!!.subscriptionId }
        assertTrue(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in bySub.getValue(1).types())
        assertTrue(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION in bySub.getValue(2).types())
        assertTrue("the second SIM's unknown network", SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK in bySub.getValue(2).types())
        assertNotEquals(bySub.getValue(1).first().episodeKey, bySub.getValue(2).first().episodeKey)
        assertEquals("the first one stays published", 1, d.published.subscriptionId)

        // SIM 1 back on terrestrial, SIM 2 stays: SIM 2 is now published, not reconnected
        val next = d.poll(2 * interval, terrestrial(sub = 1), acmeSat(sub = 2))
        assertTrue(next.isEmpty())
        assertEquals(setOf(2), d.tracker.connectedKeys)
        assertEquals(2, d.published.subscriptionId)
    }

    @Test
    fun `chooseSnapshot keeps the tracked satellite SIM and falls back to a serving one`() {
        val a = starlink(sub = 1)
        val b = acmeSat(sub = 2)
        assertEquals(1, chooseSnapshot(listOf(a, b), null)!!.subscriptionId)
        assertEquals(2, chooseSnapshot(listOf(a, b), 2)!!.subscriptionId)
        assertEquals(2, chooseSnapshot(listOf(terrestrial(sub = 1), b), 1)!!.subscriptionId)
        assertEquals(1, chooseSnapshot(listOf(terrestrial(sub = 1), noService(sub = 2)), 2)!!.subscriptionId)
    }

    // ---------- Device-level evidence and the lowering ----------

    @Test
    fun `a satellite transport does not vouch for a named unknown network`() {
        val d = Driver()
        d.poll(0, terrestrial(sub = 2, dbm = -120))
        val a = d.poll(interval, acmeSat(sub = 2), transport = true)
        assertTrue(d.published.platformConfirmed)
        assertFalse(d.published.networkConfirmed)
        assertTrue(a.types().toString(), SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK in a.types())
    }

    @Test
    fun `an unknown radio type is not eligible for the home-carrier lowering`() {
        val known = Driver()
        known.poll(0, terrestrial(dbm = -95))
        known.poll(interval, starlink(), serviceExpected = true)
        assertTrue(known.published.expectedService)

        val unknown = Driver()
        unknown.poll(0, terrestrial(dbm = -95))
        val a = unknown.poll(interval, starlink(radioUnknown = true), serviceExpected = true)
        assertFalse(unknown.published.expectedService)
        assertEquals(
            AnomalySeverity.MEDIUM,
            a.single { it.type == SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION }.severity
        )
    }

    // ---------- What the capability panel says ----------

    @Test
    fun `the panel says why the transport callback is missing on Android 15+`() {
        fun row(o: SatelliteMonitor.SatelliteObservation) = com.flockyou.ui.screens.satObservationRows(
            SatelliteConnectionState(observation = o)
        ).associate { it.label to it.value }["Satellite network callback"]
        val base = SatelliteMonitor.SatelliteObservation(evaluated = true)
        assertEquals("Not available (needs Android 15)", row(base))
        assertEquals(
            "Not registered: Android refused the callback (SecurityException)",
            row(base.copy(transportCallbackProblem = "Android refused the callback (SecurityException)"))
        )
        assertTrue(base.nameOnly)
    }

    // ---------- Display fields: connected since, ground network ----------

    @Test
    fun `connected since is the attach time, kept for the whole connection and cleared after it`() {
        val d = Driver()
        d.poll(0, terrestrial())
        assertNull(d.published.connectedSince)
        d.poll(interval, starlink())
        assertEquals(t0Wall + interval, d.published.connectedSince)
        d.poll(2 * interval, starlink())
        d.poll(3 * interval, starlink())
        assertEquals(t0Wall + interval, d.published.connectedSince)
        // The open history event is found by this time
        assertEquals(d.published.connectedSince, d.tracker.history.last().timestamp)
        d.poll(4 * interval, terrestrial())
        assertFalse(d.published.isConnected)
        assertNull(d.published.connectedSince)
    }

    @Test
    fun `the ground network is shown between connections and not during one`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -95))
        assertEquals(SatelliteMonitor.TerrestrialLink("T-Mobile", "310260", -95), d.published.terrestrial)
        d.poll(interval, starlink())
        assertNull(d.published.terrestrial)
        d.poll(2 * interval, terrestrial(dbm = -90))
        assertEquals(-90, d.published.terrestrial?.signalDbm)
    }

    @Test
    fun `signal jitter does not change the shown ground network, a real move does`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -95))
        val first = d.published
        d.poll(interval, terrestrial(dbm = -96))
        d.poll(2 * interval, terrestrial(dbm = -93))
        assertEquals(first, d.published)
        d.poll(3 * interval, terrestrial(dbm = -92))
        assertEquals(-92, d.published.terrestrial?.signalDbm)
    }

    @Test
    fun `no service shows no ground network`() {
        val d = Driver()
        d.poll(0, terrestrial(dbm = -95))
        d.poll(interval, noService())
        assertNull(d.published.terrestrial)
    }
}
