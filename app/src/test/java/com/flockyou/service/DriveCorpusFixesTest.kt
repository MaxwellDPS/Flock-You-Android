package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.ModemSecurityEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure rules added after the 2026-12-20 drive corpus (cellular, RF). All identifiers and
 * coordinates are made up.
 */
class DriveCorpusFixesTest {

    // ==================== LocationFixTracker span ====================

    @Test
    fun `speed is only offered when measured over a short enough span`() {
        val tracker = LocationFixTracker(stalenessThresholdMs = 30_000)
        tracker.update(10.0, 20.0, fixTimeMs = 0)
        assertNull(tracker.speedMpsWithin(300_000))
        tracker.update(10.005, 20.0, fixTimeMs = 20_000) // ~556 m in 20 s
        assertEquals(27.8, tracker.speedMpsWithin(300_000)!!, 1.0)
        assertEquals(20_000L, tracker.speedSpanMs)
        tracker.update(10.005, 20.0, fixTimeMs = 20_000 + 600_000) // 10 minutes later
        assertNull("a 10-minute average says nothing about now", tracker.speedMpsWithin(300_000))
    }

    // ==================== Rapid-switching episodes ====================

    @Test
    fun `repeated rapid switching on one cell re-sights the first report`() {
        val episodes = RapidSwitchEpisodes()
        assertEquals(RapidSwitchEpisodes.Decision.Report, episodes.decide("cell-a", ThreatLevel.MEDIUM, 0))
        episodes.reported("cell-a", "anomaly-1", ThreatLevel.MEDIUM, 0)

        for (t in 1..10) {
            assertEquals(
                RapidSwitchEpisodes.Decision.Resight("anomaly-1"),
                episodes.decide("cell-a", ThreatLevel.MEDIUM, t * 3_000L)
            )
        }
        // Another cell is another episode
        assertEquals(RapidSwitchEpisodes.Decision.Report, episodes.decide("cell-b", ThreatLevel.MEDIUM, 31_000))
    }

    @Test
    fun `a more severe report is never merged into a lower episode`() {
        val episodes = RapidSwitchEpisodes()
        episodes.reported("cell-a", "anomaly-1", ThreatLevel.MEDIUM, 0)
        assertEquals(RapidSwitchEpisodes.Decision.Report, episodes.decide("cell-a", ThreatLevel.HIGH, 3_000))
        assertEquals(RapidSwitchEpisodes.Decision.Report, episodes.decide("cell-a", ThreatLevel.CRITICAL, 6_000))
    }

    @Test
    fun `an episode closes after a quiet spell`() {
        val episodes = RapidSwitchEpisodes()
        episodes.reported("cell-a", "anomaly-1", ThreatLevel.MEDIUM, 0)
        assertEquals(
            RapidSwitchEpisodes.Decision.Report,
            episodes.decide("cell-a", ThreatLevel.MEDIUM, RapidSwitchEpisodes.OPEN_MS + 1)
        )
        // Unknown cell: never merged
        assertEquals(RapidSwitchEpisodes.Decision.Report, episodes.decide(null, ThreatLevel.LOW, 0))
    }

    // ==================== Neighbourhood place at speed ====================

    @Test
    fun `a fix too old for the speed no longer names the place`() {
        // 100 km/h, 10 s old fix: 278 m behind
        assertFalse(NeighbourhoodRules.fixStillNamesPlace(27.8, 10_000))
        // Walking, 30 s old fix: 42 m
        assertTrue(NeighbourhoodRules.fixStillNamesPlace(1.4, 30_000))
        // Still
        assertTrue(NeighbourhoodRules.fixStillNamesPlace(0.0, 29_000))
        // Unknown speed or age keeps the fix as before
        assertTrue(NeighbourhoodRules.fixStillNamesPlace(null, 10_000))
        assertTrue(NeighbourhoodRules.fixStillNamesPlace(27.8, null))
    }

    // ==================== IMS IPsec algorithms ====================

    private fun update(encryption: String, integrity: String, event: String = "VONR_SIP") =
        ModemSecurityEvents.AlgorithmUpdate(event, encryption, integrity, isUnprotectedEmergency = false)

    @Test
    fun `legacy IMS IPsec algorithms are LOW even when another anomaly is recent`() {
        for (corroborated in listOf(false, true)) {
            val a = ModemSecurityEvents.assess(update("DES_EDE3_CBC", "HMAC_MD5_96"), corroborated)
            assertEquals(ThreatLevel.LOW, a.severity)
            assertTrue(a.factors.toString(), a.factors.any { it.contains("IMS IPsec") })
            assertFalse(a.summary.contains("2G"))
        }
    }

    @Test
    fun `2G and radio-layer ciphers are assessed as before`() {
        assertEquals(ThreatLevel.MEDIUM, ModemSecurityEvents.assess(update("A51", "", "CS_GSM"), true).severity)
        assertEquals(ThreatLevel.LOW, ModemSecurityEvents.assess(update("A51", "", "CS_GSM"), false).severity)
        assertEquals(ThreatLevel.HIGH, ModemSecurityEvents.assess(update("EEA0", "EEA0", "PS_LTE"), false).severity)
        assertEquals(ThreatLevel.CRITICAL, ModemSecurityEvents.assess(update("EEA0", "EEA0", "PS_LTE"), true).severity)
    }

    // ==================== RF: environment change, hidden networks, jammer ====================

    private fun scan(vararg pairs: Pair<String, Int>) = mapOf(*pairs)

    @Test
    fun `one remaining network is not a sustained environment change`() {
        val older = List(10) { scan("02:00:00:00:00:01" to -76, "02:00:00:00:00:02" to -80) }
        val recent = List(3) { scan("02:00:00:00:00:09" to -46) }
        assertNull(EnvironmentChangeRule.sharedSignalDelta(older, recent))
    }

    @Test
    fun `the networks heard throughout getting weaker is measured`() {
        val ids = (1..6).map { "02:00:00:00:00:0$it" }
        val older = List(10) { ids.associateWith { -50 } }
        val recent = List(3) { ids.associateWith { -75 } + ("02:00:00:00:01:00" to -30) }
        assertEquals(-25.0, EnvironmentChangeRule.sharedSignalDelta(older, recent)!!, 0.01)
    }

    @Test
    fun `sibling BSSIDs of one access point are one radio`() {
        assertEquals(hiddenRadioKey("a0:b1:c2:d3:e4:01"), hiddenRadioKey("A0:B1:C2:D3:E4:07"))
        // Locally administered variant of the same radio
        assertEquals(hiddenRadioKey("a0:b1:c2:d3:e4:01"), hiddenRadioKey("a2:b1:c2:d3:e4:05"))
        assertNotEquals(hiddenRadioKey("a0:b1:c2:d3:e4:01"), hiddenRadioKey("a0:b1:c2:d3:e5:01"))
    }

    @Test
    fun `hidden-network reports at one place share one row`() {
        val rows = HiddenNetworkRows()
        val here = rows.rowKey(10.0001, 20.0001, 0)
        assertEquals(here, rows.rowKey(10.0002, 20.0002, 180_000))
        val elsewhere = rows.rowKey(10.05, 20.05, 360_000)
        assertNotEquals(here, elsewhere)
        assertTrue("random key, no position in it", here.startsWith(HiddenNetworkRows.ROW_PREFIX) && !here.contains(":"))
        // Without a position: one row while reports keep coming
        val a = rows.rowKey(null, null, 0)
        assertEquals(a, rows.rowKey(null, null, 180_000))
        assertNotEquals(a, rows.rowKey(null, null, 180_000 + HiddenNetworkRows.NO_PLACE_GAP_MS + 1))
    }

    @Test
    fun `abrupt loss of strong networks is no jammer evidence from a moving car`() {
        val evidence = StrongBssidTracker.Evidence(lostStrong = 2, strongPresent = 1)
        assertTrue(StrongBssidTracker.indicatesJamming(JammerRule.evidenceAtSpeed(evidence, null)))
        assertTrue(StrongBssidTracker.indicatesJamming(JammerRule.evidenceAtSpeed(evidence, 1.0)))
        assertFalse(StrongBssidTracker.indicatesJamming(JammerRule.evidenceAtSpeed(evidence, 25.0)))

        // Still caught while moving: every network gone, or the survivors dragged down
        val moving = JammerRule.evidenceAtSpeed(evidence, 25.0)
        assertTrue(JammerRule.looksLikeJamming(28, -70, 0, -100, moving, signalDropDb = 25))
        assertTrue(JammerRule.looksLikeJamming(28, -60, 5, -90, moving, signalDropDb = 25))
        // The 2026-12-18 case: 28 -> 5 networks, survivors 31 dB stronger
        assertFalse(JammerRule.looksLikeJamming(28, -77, 5, -46, moving, signalDropDb = 25))
        assertNotNull(moving)
    }
}
