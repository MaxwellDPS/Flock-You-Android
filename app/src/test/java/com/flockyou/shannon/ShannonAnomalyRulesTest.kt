package com.flockyou.shannon

import com.flockyou.shannon.sdm.AuthType
import com.flockyou.shannon.sdm.CipherAlgorithm
import com.flockyou.shannon.sdm.IdentityType
import com.flockyou.shannon.sdm.IntegrityAlgorithm
import com.flockyou.shannon.sdm.LteServingCell
import com.flockyou.shannon.sdm.NasSignalingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShannonAnomalyRulesTest {

    private val rules = ShannonAnomalyRules(newId = { "id" })

    private fun identity(type: IdentityType, rat: AuthType = AuthType.LTE, protected: Boolean = false, at: Long = 1_000L) =
        NasSignalingEvent.IdentityRequest(0L, at, type, rat, isDownlink = true, securityProtected = protected)

    private fun reject(type: String, cause: Int, at: Long) =
        NasSignalingEvent.RegistrationReject(0L, at, type, cause, isDownlink = true)

    private fun smc(cipher: CipherAlgorithm, integrity: IntegrityAlgorithm?, rat: AuthType = AuthType.LTE) =
        NasSignalingEvent.SecurityModeCommand(0L, 1_000L, cipher, integrity, rat, isDownlink = true)

    private fun eval(event: NasSignalingEvent) = rules.evaluate(event).anomalies
    private fun one(event: NasSignalingEvent) = eval(event).single()
    private fun established(at: Long) = NasSignalingEvent.SecurityEstablished(0L, at, AuthType.LTE, isDownlink = false)
    private val hold = ShannonAnomalyRules.OUTCOME_HOLD_MS

    // ---- plain LTE IMSI request: held for its outcome

    @Test
    fun `a plain LTE IMSI request is held, then reported at its full rating when nothing follows`() {
        assertTrue(eval(identity(IdentityType.IMSI, at = 10_000L)).isEmpty())
        assertNull(rules.flush(10_000L + hold))
        val anomaly = rules.flush(10_000L + hold + 1)!!
        assertEquals(ShannonAnomalyType.IMSI_PAGING, anomaly.type)
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(0.85f, anomaly.confidence, 0.0001f)
        assertEquals(10_000L, anomaly.timestamp)
        assertNull(rules.flush(10_000L + hold + 2))
    }

    @Test
    fun `a plain LTE IMSI request followed by the phone's security mode complete is lowered`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val anomaly = one(established(12_000L))
        assertEquals(ShannonAnomalyType.IMSI_PAGING, anomaly.type)
        assertEquals(ShannonSeverity.LOW, anomaly.severity)
        assertEquals("secured connection established", anomaly.details["outcome"])
        assertEquals(10_000L, anomaly.timestamp)
        assertNull(rules.flush(10_000L + hold + 1))
        // the network proved itself: a later reject is not tied to the request
        assertTrue(eval(reject("TAU_REJECT", 7, 13_000L)).isEmpty())
    }

    @Test
    fun `nothing the network sends lowers the rating`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        // a normal-looking security mode command is downlink: anyone can send it
        assertTrue(eval(smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA2)).isEmpty())
        assertEquals(ShannonSeverity.CRITICAL, rules.flush(10_000L + hold + 1)!!.severity)
    }

    @Test
    fun `security mode complete after the hold does not lower the rating`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val anomaly = one(established(10_000L + hold + 1))
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
    }

    @Test
    fun `security mode complete with no request held is not an anomaly`() {
        assertTrue(eval(established(1_000L)).isEmpty())
    }

    @Test
    fun `a second IMSI request releases the first and both keep the full rating`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val both = eval(identity(IdentityType.IMSI, at = 11_000L))
        assertEquals(2, both.size)
        assertTrue(both.all { it.severity == ShannonSeverity.CRITICAL && it.confidence == 0.85f })
        // nothing left to lower
        assertTrue(eval(established(12_000L)).isEmpty())
    }

    @Test
    fun `a null cipher after the request releases it at its full rating`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val found = eval(smc(CipherAlgorithm.EEA0, IntegrityAlgorithm.EIA0))
        assertEquals(listOf(ShannonAnomalyType.IMSI_PAGING, ShannonAnomalyType.NULL_CIPHER), found.map { it.type })
        assertEquals(ShannonSeverity.CRITICAL, found[0].severity)
        assertTrue(eval(established(11_000L)).isEmpty())
    }

    @Test
    fun `reset releases a held request at its full rating`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        assertEquals(ShannonSeverity.CRITICAL, rules.reset()!!.severity)
        assertNull(rules.reset())
        assertTrue(eval(reject(NasSignalingEvent.REJECT_ATTACH, 7, 11_000L)).isEmpty())
    }

    @Test
    fun `a plain GSM IMSI request is reported at once and never lowered`() {
        val anomaly = one(identity(IdentityType.IMSI, AuthType.GSM, at = 10_000L))
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(0.85f, anomaly.confidence, 0.0001f)
        assertTrue(eval(established(11_000L)).isEmpty())
    }

    @Test
    fun `an IMSI request after authentication is rated higher, at once`() {
        val anomaly = one(identity(IdentityType.IMSI, protected = true))
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(0.95f, anomaly.confidence, 0.0001f)
    }

    // ---- device identity

    @Test
    fun `a plain IMEI request on LTE or 5G is a low anomaly`() {
        for (rat in listOf(AuthType.LTE, AuthType.NR_5G)) {
            for (type in listOf(IdentityType.IMEI, IdentityType.IMEISV)) {
                val anomaly = one(identity(type, rat))
                assertEquals(ShannonAnomalyType.DEVICE_IDENTITY_REQUEST, anomaly.type)
                assertEquals(ShannonSeverity.LOW, anomaly.severity)
            }
        }
    }

    @Test
    fun `a protected IMEI request and a GSM one are not anomalies`() {
        assertTrue(eval(identity(IdentityType.IMEISV, protected = true)).isEmpty())
        assertTrue(eval(identity(IdentityType.IMEI, AuthType.GSM)).isEmpty())
    }

    // ---- identity taken, then connection refused

    @Test
    fun `a reject on its own is not an anomaly`() {
        assertTrue(eval(reject(NasSignalingEvent.REJECT_ATTACH, 7, 1_000L)).isEmpty())
        assertTrue(eval(reject(NasSignalingEvent.REJECT_SERVICE, 9, 2_000L)).isEmpty())
    }

    @Test
    fun `IMSI request followed by a reject reports the request in full and the follow-up`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val found = eval(reject("TAU_REJECT", 7, 15_000L))
        assertEquals(2, found.size)
        assertEquals(ShannonSeverity.CRITICAL, found[0].severity)
        assertEquals(0.85f, found[0].confidence, 0.0001f)
        val followUp = found[1]
        assertEquals(ShannonSeverity.HIGH, followUp.severity)
        assertEquals("TAU_REJECT", followUp.details["followUp"])
        assertEquals("5", followUp.details["secondsAfterIdentityRequest"])
        assertTrue(followUp.description.contains("cause #7"))
        // Reported once
        assertTrue(eval(reject("TAU_REJECT", 7, 16_000L)).isEmpty())
        assertNull(rules.flush(10_000L + hold + 1))
    }

    private fun imsiFrom(home: Boolean?, rat: AuthType = AuthType.LTE) =
        identity(IdentityType.IMSI, rat, at = 10_000L).copy(homeNetwork = home)

    @Test
    fun `refusal by a foreign network is low, the IMSI request before it keeps its rating`() {
        eval(imsiFrom(home = false))
        val found = eval(reject("TAU_REJECT", 11, 12_000L))
        assertEquals(listOf(ShannonSeverity.CRITICAL, ShannonSeverity.LOW), found.map { it.severity })
        assertEquals(0.85f, found[0].confidence, 0.0001f)
        assertEquals("not the home network", found[1].details["towerNetwork"])
    }

    @Test
    fun `refusal on the home network, or on one that is not known, stays high`() {
        for (home in listOf(true, null)) {
            eval(imsiFrom(home))
            val found = eval(reject(NasSignalingEvent.REJECT_ATTACH, 7, 12_000L))
            assertEquals(listOf(ShannonSeverity.CRITICAL, ShannonSeverity.HIGH), found.map { it.severity })
        }
    }

    @Test
    fun `a foreign tower lowers nothing when no refusal follows, on GSM, or for a 5G refusal`() {
        eval(imsiFrom(home = false))
        assertEquals(ShannonSeverity.CRITICAL, rules.flush(10_000L + hold + 1)!!.severity)
        assertEquals(ShannonSeverity.HIGH, eval(reject(NasSignalingEvent.REJECT_5G_SERVICE, 7, 27_000L)).single().severity)

        eval(imsiFrom(home = false, rat = AuthType.GSM))
        assertEquals(ShannonSeverity.HIGH, one(reject(NasSignalingEvent.REJECT_LOCATION_UPDATING, 11, 12_000L)).severity)
    }

    @Test
    fun `a reject after the hold but inside the window still raises the follow-up`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        assertNotNull(rules.flush(10_000L + hold + 1))
        val followUp = one(reject(NasSignalingEvent.NETWORK_DETACH, 0, 10_000L + hold + 2_000L))
        assertEquals(ShannonSeverity.HIGH, followUp.severity)
        assertEquals("0", followUp.details["cause"])
        assertTrue(!followUp.description.contains("cause #"))
    }

    @Test
    fun `a reject after the window is not tied to the IMSI request`() {
        eval(identity(IdentityType.IMSI, AuthType.GSM, at = 10_000L))
        val late = 10_000L + ShannonAnomalyRules.IDENTITY_THEN_DROP_WINDOW_MS + 1
        assertTrue(eval(reject(NasSignalingEvent.REJECT_ATTACH, 7, late)).isEmpty())
        assertTrue(eval(reject(NasSignalingEvent.REJECT_ATTACH, 7, late + 1)).isEmpty())
    }

    @Test
    fun `attach reject cause 8 releases the request in full but adds no follow-up`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val found = eval(reject(NasSignalingEvent.REJECT_ATTACH, 8, 11_000L))
        assertEquals(1, found.size)
        assertEquals(ShannonSeverity.CRITICAL, found[0].severity)
        // a different refusal straight after still counts
        assertEquals(ShannonSeverity.HIGH, one(reject(NasSignalingEvent.REJECT_SERVICE, 9, 12_000L)).severity)
    }

    @Test
    fun `an IMEI request does not arm the follow-up rule`() {
        eval(identity(IdentityType.IMEI, at = 10_000L))
        assertTrue(eval(reject(NasSignalingEvent.REJECT_ATTACH, 7, 11_000L)).isEmpty())
    }

    @Test
    fun `every verdict carries a reason and every event a summary`() {
        val events = listOf(
            identity(IdentityType.IMSI), identity(IdentityType.IMEI), smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA2),
            established(2_000L), reject(NasSignalingEvent.REJECT_SERVICE, 9, 3_000L),
            NasSignalingEvent.SilentSms(0L, 1L, isDownlink = true)
        )
        for (event in events) {
            assertTrue(rules.evaluate(event).reason.isNotBlank())
            assertTrue(ShannonAnomalyRules.summary(event).isNotBlank())
        }
        assertEquals("Identity request: IMSI, plain, LTE/4G", ShannonAnomalyRules.summary(identity(IdentityType.IMSI)))
        assertEquals("Service reject #9, plain", ShannonAnomalyRules.summary(reject(NasSignalingEvent.REJECT_SERVICE, 9, 1L)))
    }

    // ---- LTE RRC

    private fun redirect(cause: String?, at: Long = 1_000L) =
        NasSignalingEvent.Forced2gRedirect(0L, at, "LTE/4G", isDownlink = true, releaseCause = cause)

    @Test
    fun `redirect to 2G is high whatever release cause the network gives`() {
        val forced = one(redirect("other"))
        assertEquals(ShannonAnomalyType.FORCED_2G, forced.type)
        assertEquals(ShannonSeverity.HIGH, forced.severity)
        assertEquals("other", forced.details["releaseCause"])

        // Defined for a redirect to 3G only (TS 36.331), and chosen by the network
        val marked = one(redirect(com.flockyou.shannon.sdm.LteRrcParser.RELEASE_CAUSE_CS_FALLBACK))
        assertEquals(ShannonSeverity.HIGH, marked.severity)
        assertEquals(ShannonSeverity.HIGH, one(redirect(null)).severity)
    }

    private fun callRequested(at: Long) = NasSignalingEvent.CsFallbackRequested(0L, at, isDownlink = false)

    @Test
    fun `redirect to 2G is medium after the phone itself asked for call fallback`() {
        val window = ShannonAnomalyRules.CS_FALLBACK_WINDOW_MS
        assertTrue(eval(callRequested(10_000L)).isEmpty())
        val fallback = one(redirect("other", at = 10_000L + window))
        assertEquals(ShannonSeverity.MEDIUM, fallback.severity)
        assertEquals("true", fallback.details["phoneAskedForCallFallback"])
        // One request explains one move
        assertEquals(ShannonSeverity.HIGH, one(redirect("other", at = 10_001L + window)).severity)

        eval(callRequested(100_000L))
        assertEquals(ShannonSeverity.HIGH, one(redirect("other", at = 100_001L + window)).severity)
        eval(callRequested(200_000L))
        rules.reset()
        assertEquals(ShannonSeverity.HIGH, one(redirect("other", at = 200_100L)).severity)
    }

    @Test
    fun `call fallback of one SIM does not explain a redirect on the other`() {
        val set = ShannonRuleSet(newId = { "id" })
        set.evaluate(callRequested(10_000L).apply { radioId = 1 })
        assertEquals(ShannonSeverity.HIGH, set.evaluate(redirect("other", at = 10_100L)).anomalies.single().severity)
        assertEquals(
            ShannonSeverity.MEDIUM,
            set.evaluate(redirect("other", at = 10_200L).apply { radioId = 1 }).anomalies.single().severity
        )
    }

    // ---- two SIMs

    @Test
    fun `secured connection of one SIM does not lower the other SIM's IMSI request`() {
        val set = ShannonRuleSet(newId = { "id" })
        set.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        assertTrue(set.evaluate(established(11_000L).apply { radioId = 1 }).anomalies.isEmpty())
        assertTrue(set.evaluate(reject(NasSignalingEvent.REJECT_SERVICE, 9, 12_000L).apply { radioId = 1 }).anomalies.isEmpty())
        assertTrue(set.flush(10_000L + hold).isEmpty())
        assertEquals(ShannonSeverity.CRITICAL, set.flush(10_001L + hold).single().severity)
    }

    @Test
    fun `without a radio index the rule set behaves like one set of rules`() {
        val set = ShannonRuleSet(newId = { "id" })
        set.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        assertEquals(ShannonSeverity.LOW, set.evaluate(established(11_000L)).anomalies.single().severity)
        set.evaluate(identity(IdentityType.IMSI, at = 20_000L))
        assertEquals(ShannonSeverity.CRITICAL, set.reset().single().severity)
        assertTrue(set.reset().isEmpty())
    }

    @Test
    fun `redirect to 2G releases a held IMSI request at its full rating`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val found = eval(redirect("other", at = 11_000L))
        assertEquals(listOf(ShannonAnomalyType.IMSI_PAGING, ShannonAnomalyType.FORCED_2G), found.map { it.type })
        assertEquals(ShannonSeverity.CRITICAL, found[0].severity)
    }

    @Test
    fun `cell ranking 2G above itself is high, 3G medium, and leaves a held request alone`() {
        fun ranked(rat: String) = NasSignalingEvent.LegacyReselectionPriority(0L, 11_000L, true, rat, 7, 6)
        eval(identity(IdentityType.IMSI, at = 10_000L))
        val to2g = eval(ranked("2G")).single() // broadcast: says nothing about this phone's connection
        assertEquals(ShannonAnomalyType.LEGACY_PRIORITY, to2g.type)
        assertEquals(ShannonSeverity.HIGH, to2g.severity)
        assertEquals("7", to2g.details["legacyPriority"])
        assertEquals("6", to2g.details["servingPriority"])
        assertEquals(ShannonSeverity.MEDIUM, eval(ranked("3G")).single().severity)
        assertTrue(ShannonAnomalyRules.summary(ranked("2G")).contains("2G priority 7"))
    }

    @Test
    fun `no reselection settings is a weak finding`() {
        val anomaly = one(NasSignalingEvent.NoReselectionInfo(0L, 1_000L, true))
        assertEquals(ShannonAnomalyType.NO_RESELECTION_INFO, anomaly.type)
        assertEquals(ShannonSeverity.LOW, anomaly.severity)
    }

    @Test
    fun `handover to 2G and handover null cipher`() {
        val handover = NasSignalingEvent.Forced2gRedirect(0L, 1_000L, "LTE/4G", true, "handover")
        assertEquals(ShannonSeverity.HIGH, one(handover).severity)
        assertTrue(ShannonAnomalyRules.summary(handover).startsWith("Handover to 2G"))
        // In a handover command the fallback indicator is a real field for 2G targets
        assertEquals(ShannonSeverity.MEDIUM, one(handover.copy(csFallbackIndicated = true)).severity)
        val nullCipher = one(
            NasSignalingEvent.SecurityModeCommand(
                0L, 1_000L, CipherAlgorithm.EEA0, IntegrityAlgorithm.EIA2, AuthType.LTE, true,
                com.flockyou.shannon.sdm.SecurityLayer.RRC_HANDOVER
            )
        )
        assertEquals(ShannonSeverity.CRITICAL, nullCipher.severity)
        assertTrue(nullCipher.description.contains("after a handover"))
    }

    @Test
    fun `null cipher for a secondary cell group is critical, a normal one is nothing`() {
        fun scg(cipher: CipherAlgorithm) = NasSignalingEvent.SecurityModeCommand(
            0L, 1_000L, cipher, null, AuthType.LTE, true, com.flockyou.shannon.sdm.SecurityLayer.RRC_SECONDARY
        )
        val anomaly = one(scg(CipherAlgorithm.EEA0))
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertTrue(anomaly.description.contains("second base station"))
        assertTrue(eval(scg(CipherAlgorithm.EEA2)).isEmpty())
    }

    @Test
    fun `radio link null cipher is critical and says which layer`() {
        val event = NasSignalingEvent.SecurityModeCommand(
            0L, 1_000L, CipherAlgorithm.EEA0, IntegrityAlgorithm.EIA2, AuthType.LTE, isDownlink = true,
            layer = com.flockyou.shannon.sdm.SecurityLayer.RRC
        )
        val anomaly = one(event)
        assertEquals(ShannonAnomalyType.NULL_CIPHER, anomaly.type)
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals("RRC", anomaly.details["layer"])
        assertTrue(anomaly.description.contains("radio link"))
        assertTrue(ShannonAnomalyRules.summary(event).startsWith("RRC security mode command"))
    }

    @Test
    fun `null cipher stays critical at full confidence`() {
        val anomaly = one(smc(CipherAlgorithm.EEA0, IntegrityAlgorithm.EIA0))
        assertEquals(ShannonAnomalyType.NULL_CIPHER, anomaly.type)
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(1.0f, anomaly.confidence, 0.0001f)
    }

    @Test
    fun `null integrity with a real cipher is a high anomaly`() {
        val lte = one(smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA0))
        assertEquals(ShannonAnomalyType.NULL_INTEGRITY, lte.type)
        assertEquals(ShannonSeverity.HIGH, lte.severity)
        val nr = one(smc(CipherAlgorithm.NEA2, IntegrityAlgorithm.NIA0, AuthType.NR_5G))
        assertEquals(ShannonAnomalyType.NULL_INTEGRITY, nr.type)
    }

    @Test
    fun `normal security mode commands are not anomalies`() {
        assertTrue(eval(smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA2)).isEmpty())
        assertTrue(eval(smc(CipherAlgorithm.A5_3, null, AuthType.GSM)).isEmpty())
    }

    @Test
    fun `silent SMS and bad authentication parameters are rated as before`() {
        val sms = one(NasSignalingEvent.SilentSms(0L, 1L, isDownlink = true))
        assertEquals(ShannonSeverity.HIGH, sms.severity)
        assertEquals(0.85f, sms.confidence, 0.0001f)
        val auth = one(
            NasSignalingEvent.AuthenticationRequest(0L, 1L, AuthType.LTE, isRandValid = false, isAutnValid = true, isDownlink = true)
        )
        assertEquals(ShannonSeverity.MEDIUM, auth.severity)
        assertEquals(0.6f, auth.confidence, 0.0001f)
        assertTrue(
            eval(
                NasSignalingEvent.AuthenticationRequest(0L, 1L, AuthType.LTE, isRandValid = true, isAutnValid = true, isDownlink = true)
            ).isEmpty()
        )
    }

    // ---- the secured connection has to belong to the request

    private fun started(kind: String, at: Long) = NasSignalingEvent.RegistrationStarted(0L, at, kind, isDownlink = false)
    private val cellA = LteServingCell("cell-a", setOf("73456"))
    private val cellB = LteServingCell("cell-b", setOf("73456"))

    @Test
    fun `an ordinary re-identification stays low - the attach request comes before the identity request`() {
        rules.servingCell(cellA)
        assertTrue(eval(started(NasSignalingEvent.START_ATTACH, 9_800L)).isEmpty())
        eval(identity(IdentityType.IMSI, at = 10_000L))
        rules.servingCell(cellA) // system information of the same cell again
        eval(smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA2))
        assertEquals(ShannonSeverity.LOW, one(established(12_000L)).severity)
    }

    @Test
    fun `a new registration between the request and the secured connection keeps the full rating`() {
        for (kind in listOf(
            NasSignalingEvent.START_ATTACH, NasSignalingEvent.START_TAU, NasSignalingEvent.START_5G_REGISTRATION
        )) {
            eval(identity(IdentityType.IMSI, at = 10_000L))
            assertTrue(eval(started(kind, 11_000L)).isEmpty())
            val anomaly = one(established(12_000L))
            assertEquals(kind, ShannonSeverity.CRITICAL, anomaly.severity)
            assertEquals(0.85f, anomaly.confidence, 0.0001f)
            assertTrue(anomaly.details["outcome"]!!.contains(kind))
            assertNull(rules.flush(10_000L + hold + 1))
        }
    }

    @Test
    fun `another cell or a handover before the secured connection keeps the full rating`() {
        rules.servingCell(cellA)
        eval(identity(IdentityType.IMSI, at = 10_000L))
        rules.servingCell(cellB)
        rules.servingCell(cellA) // back again: it was still left
        assertEquals(ShannonSeverity.CRITICAL, one(established(12_000L)).severity)

        eval(identity(IdentityType.IMSI, at = 20_000L))
        eval(
            NasSignalingEvent.SecurityModeCommand(
                0L, 21_000L, CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA2, AuthType.LTE, true,
                com.flockyou.shannon.sdm.SecurityLayer.RRC_HANDOVER
            )
        )
        assertEquals(ShannonSeverity.CRITICAL, one(established(22_000L)).severity)
    }

    @Test
    fun `the first system information read after the request is no cell change, the next cell is`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        rules.servingCell(cellA)
        assertEquals(ShannonSeverity.LOW, one(established(11_000L)).severity)
        rules.reset()
        eval(identity(IdentityType.IMSI, at = 20_000L))
        rules.servingCell(cellA)
        rules.servingCell(cellB)
        assertEquals(ShannonSeverity.CRITICAL, one(established(21_000L)).severity)
    }

    @Test
    fun `a second request after a new registration still reports both in full`() {
        eval(identity(IdentityType.IMSI, at = 10_000L))
        eval(started(NasSignalingEvent.START_ATTACH, 11_000L))
        val both = eval(identity(IdentityType.IMSI, at = 11_500L))
        assertEquals(listOf(ShannonSeverity.CRITICAL, ShannonSeverity.CRITICAL), both.map { it.severity })
    }

    @Test
    fun `a registration of the other SIM says nothing about this one`() {
        val set = ShannonRuleSet(newId = { "id" })
        set.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        set.evaluate(started(NasSignalingEvent.START_ATTACH, 10_500L).apply { radioId = 1 })
        set.servingCell(1, cellB)
        assertEquals(ShannonSeverity.LOW, set.evaluate(established(11_000L)).anomalies.single().severity)
    }

    // ---- gaps in the modem's stream

    private fun establishedLate(at: Long, modemSeconds: Long) =
        NasSignalingEvent.SecurityEstablished(modemSeconds * 1_000_000L, at, AuthType.LTE, isDownlink = false)

    /** The request arrives at 10 s and nothing after it. */
    private fun silentAfterRequest() = ShannonRuleSet(newId = { "id" }).also {
        it.streamData(10_000L)
        it.evaluate(identity(IdentityType.IMSI, at = 10_000L))
    }

    @Test
    fun `silence decides nothing, and the secured connection after it still explains the request`() {
        val set = silentAfterRequest()
        assertTrue(set.flush(10_000L + hold + 10_000L).isEmpty())
        set.streamData(40_000L)
        assertTrue(set.flush(40_000L).isEmpty())
        val anomaly = set.evaluate(establishedLate(41_000L, modemSeconds = 3)).anomalies.single()
        assertEquals(ShannonSeverity.LOW, anomaly.severity)
        assertEquals("3", anomaly.details["secondsToSecuredConnection"])
        assertTrue(set.flush(60_000L).isEmpty())
    }

    @Test
    fun `data without a secured connection after a gap releases the request in full`() {
        val set = silentAfterRequest()
        set.streamData(40_000L)
        assertTrue(set.flush(40_000L + ShannonAnomalyRules.RESUME_SETTLE_MS).isEmpty())
        val released = set.flush(40_001L + ShannonAnomalyRules.RESUME_SETTLE_MS).single()
        assertEquals(ShannonSeverity.CRITICAL, released.severity)
        assertTrue(set.evaluate(establishedLate(43_000L, modemSeconds = 3)).anomalies.isEmpty())
    }

    @Test
    fun `after a gap the modem's time stamps must put the two messages close together`() {
        val set = silentAfterRequest()
        set.streamData(40_000L)
        assertEquals(
            ShannonSeverity.CRITICAL, set.evaluate(establishedLate(40_000L, modemSeconds = 25)).anomalies.single().severity
        )
        // Over the wrap of the modem's 32-bit counter
        assertEquals(2_000L, ShannonAnomalyRules.modemAgeMs(0xFFFF_FFFFL - 999_999L, 1_000_000L))
    }

    @Test
    fun `a new registration after a gap keeps the full rating`() {
        val set = silentAfterRequest()
        set.streamData(40_000L)
        set.evaluate(started(NasSignalingEvent.START_TAU, 40_000L))
        assertEquals(
            ShannonSeverity.CRITICAL, set.evaluate(establishedLate(40_000L, modemSeconds = 5)).anomalies.single().severity
        )
    }

    @Test
    fun `endless silence has an upper limit and a session end releases at once`() {
        val limit = 10_000L + ShannonAnomalyRules.MAX_HOLD_MS
        val set = silentAfterRequest()
        assertTrue(set.flush(limit).isEmpty())
        assertEquals(ShannonSeverity.CRITICAL, set.flush(limit + 1).single().severity)
        assertEquals(ShannonSeverity.CRITICAL, silentAfterRequest().reset().single().severity)
        // Data after the limit explains nothing any more
        val late = silentAfterRequest()
        late.streamData(limit + 1)
        assertEquals(ShannonSeverity.CRITICAL, late.evaluate(establishedLate(limit + 1, 3)).anomalies.single().severity)
    }

    @Test
    fun `the wait is not longer while the stream flows, or when it only trickles`() {
        val end = 10_000L + hold
        val flowing = silentAfterRequest()
        for (t in 10_500L..end step 500L) flowing.streamData(t)
        assertEquals(ShannonSeverity.CRITICAL, flowing.flush(end + 1).single().severity)

        val lateAnswer = silentAfterRequest()
        for (t in 10_500L..(end + 500L) step 500L) lateAnswer.streamData(t)
        assertEquals(
            ShannonSeverity.CRITICAL, lateAnswer.evaluate(establishedLate(end + 500L, 3)).anomalies.single().severity
        )

        val trickle = silentAfterRequest()
        for (t in 13_000L..28_000L step 3_000L) trickle.streamData(t)
        assertEquals(ShannonSeverity.CRITICAL, trickle.flush(28_000L).single().severity)
    }
}
