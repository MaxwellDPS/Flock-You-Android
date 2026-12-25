package com.flockyou.detection.handler

import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.SatellitePattern
import com.flockyou.data.SatelliteThresholds
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.ThresholdMapping
import com.flockyou.monitoring.ForcedSatelliteCorrelation
import com.flockyou.monitoring.SatelliteAnomalyKeys
import com.flockyou.monitoring.SatelliteAnomalyRules
import com.flockyou.monitoring.SatelliteClassification.UnknownNetworkVerdict
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteEvidence
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import com.flockyou.monitoring.TerrestrialBaseline
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Every satellite pattern toggle, preset choice and detection method has a real producer: the
 * anomalies here are the ones the production rules (SatelliteAnomalyRules) raise, passed
 * through the production handler.
 */
class EssentialSatellitePresetTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private val now = 1_700_000_000_000L
    private val terrestrialArfcn = 630_000

    /** Name-only link to an unidentified "satellite" network. */
    private val session = SatelliteConnectionState(
        isConnected = true,
        connectionType = SatelliteConnectionType.GENERIC_NTN,
        networkName = "Acme SAT",
        provider = SatelliteProvider.UNKNOWN,
        lastUpdate = now
    )

    private fun handlerWith(settings: DetectionSettings): SatelliteDetectionHandler {
        val repo = mockk<DetectionSettingsRepository>()
        every { repo.settings } returns flowOf(settings)
        return SatelliteDetectionHandler(repo)
    }

    /** One connection out of steady strong coverage, to an unknown network, the third in a minute. */
    private val raised: List<SatelliteAnomaly> = run {
        val thresholds = ThresholdMapping.satellite(SatelliteThresholds())
        val baseline = TerrestrialBaseline().also { b -> repeat(4) { b.record(now - 16_000 + it * 5_000L, -80) } }
        val events = List(3) {
            SatelliteConnectionEvent(now - it * 10_000L, SatelliteConnectionType.GENERIC_NTN, "Acme SAT", false, -80)
        }
        SatelliteAnomalyRules.onConnection(
            state = session,
            baseline = baseline.assess(now, thresholds.minTerrestrialDbm, thresholds.unexpectedWindowMs),
            unknownVerdict = UnknownNetworkVerdict.UNKNOWN,
            recent = events,
            thresholds = thresholds,
            nowMs = now
        ) + listOfNotNull(SatelliteAnomalyRules.bandAnomaly(session, terrestrialArfcn, now)) + forced(
            ForcedSatelliteCorrelation.Evidence(
                cellularAnomalies = listOf(ForcedSatelliteCorrelation.Event("Downgrade to 2G", now - 40_000)),
                trustedCellsNearby = 2
            )
        )
    }

    /** The forced-to-satellite finding the production correlation raises for [evidence] at this attach. */
    private fun forced(evidence: ForcedSatelliteCorrelation.Evidence): SatelliteAnomaly =
        ForcedSatelliteCorrelation.anomaly(session, ForcedSatelliteCorrelation.assess(now, evidence)!!, now, now)

    private fun raised(type: SatelliteAnomalyType) = raised.single { it.type == type }

    // ---------- Every toggle and method has a producer ----------

    @Test
    fun `the rules raise every anomaly type`() {
        assertEquals(SatelliteAnomalyType.entries.toSet(), raised.map { it.type }.toSet())
    }

    @Test
    fun `every pattern toggle governs an anomaly the rules raise`() {
        val governed = raised.mapNotNull { SatelliteDetectionHandler.patternFor(it.type) }.toSet()
        assertEquals(SatellitePattern.entries.toSet(), governed)
        // Only the informational switchover has no toggle
        assertEquals(
            listOf(SatelliteAnomalyType.SATELLITE_SWITCHOVER),
            SatelliteAnomalyType.entries.filter { SatelliteDetectionHandler.patternFor(it) == null }
        )
    }

    @Test
    fun `detection methods produced are satellite methods and timing is not among them`() {
        val methods = SatelliteAnomalyType.entries.map { SatelliteDetectionHandler.methodFor(it) }.toSet()
        assertEquals(
            setOf(
                DetectionMethod.SAT_UNEXPECTED_CONNECTION, DetectionMethod.SAT_DOWNGRADE,
                DetectionMethod.SAT_SUSPICIOUS_NTN, DetectionMethod.SAT_FORCED_HANDOFF,
                DetectionMethod.SAT_FORCED_FALLBACK
            ),
            methods
        )
        assertFalse("link timing is not measured", DetectionMethod.SAT_TIMING_ANOMALY in methods)
    }

    @Test
    fun `with every pattern on, each raised anomaly but the switchover is stored`() = runBlocking {
        val h = handlerWith(DetectionSettings().withPreset(ProtectionPreset.PARANOID))
        for (anomaly in raised) {
            val d = h.handleAnomaly(anomaly, session, 1.0, 2.0)
            if (anomaly.type == SatelliteAnomalyType.SATELLITE_SWITCHOVER) {
                assertNull(d)
                continue
            }
            assertNotNull(anomaly.type.name, d)
            assertEquals(DetectionProtocol.SATELLITE, d!!.protocol)
            assertEquals(SatelliteDetectionHandler.methodFor(anomaly.type), d.detectionMethod)
            assertEquals(SatelliteDetectionHandler.titleFor(anomaly.type), d.deviceName)
            assertEquals(now, d.timestamp)
            assertEquals(1.0, d.latitude!!, 0.0)
            assertTrue(SatelliteDetectionHandler.detectionMatchesAnomalyType(d, anomaly.type))
            assertTrue(d.threatLevel.severity >= ThreatLevel.MEDIUM.severity)
        }
    }

    // ---------- Presets and the master toggle ----------

    @Test
    fun `ESSENTIAL reports the forced-to-satellite, unknown network and band anomalies`() = runBlocking {
        val h = handlerWith(DetectionSettings().withPreset(ProtectionPreset.ESSENTIAL))
        assertNotNull(h.handleAnomaly(raised(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION), session))
        assertNotNull(h.handleAnomaly(raised(SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA), session))
        assertNotNull(h.handleAnomaly(raised(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK), session))
        assertNotNull(h.handleAnomaly(raised(SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID), session))
        assertNotNull(h.handleAnomaly(raised(SatelliteAnomalyType.FORCED_TO_SATELLITE), session))
    }

    // ---------- Forced to satellite, and the LOW level ----------

    @Test
    fun `a forced-to-satellite finding is stored at the level of its agreeing signs`() = runBlocking {
        val h = handlerWith(DetectionSettings())
        val event = ForcedSatelliteCorrelation.Event("GNSS Jamming", now - 20_000)
        val skylo = session.copy(
            connectionType = SatelliteConnectionType.SKYLO_NTN, networkName = "Skylo", provider = SatelliteProvider.SKYLO,
            platformConfirmed = true
        )
        val byCount = listOf(
            ForcedSatelliteCorrelation.Evidence(trustedCellsNearby = 1) to ThreatLevel.LOW,
            ForcedSatelliteCorrelation.Evidence(jamming = listOf(event)) to ThreatLevel.MEDIUM,
            ForcedSatelliteCorrelation.Evidence(jamming = listOf(event), trustedCellsNearby = 1) to ThreatLevel.HIGH,
            ForcedSatelliteCorrelation.Evidence(listOf(event), listOf(event), 3) to ThreatLevel.CRITICAL
        )
        for ((evidence, level) in byCount) {
            val anomaly = ForcedSatelliteCorrelation.anomaly(skylo, ForcedSatelliteCorrelation.assess(now, evidence)!!, now, now)
            val d = h.handleAnomaly(anomaly, skylo)
            assertNotNull("one weak sign is still stored", d)
            assertEquals(level, d!!.threatLevel)
            assertEquals(DetectionMethod.SAT_FORCED_FALLBACK, d.detectionMethod)
            assertEquals(DeviceType.SATELLITE_NTN, d.deviceType)
            assertEquals("Forced to Satellite", d.deviceName)
            assertTrue(SatelliteDetectionHandler.detectionMatchesAnomalyType(d, SatelliteAnomalyType.FORCED_TO_SATELLITE))
        }
        // Its own toggle
        val off = DetectionSettings().let {
            it.copy(enabledSatellitePatterns = it.enabledSatellitePatterns - SatellitePattern.FORCED_TO_SATELLITE)
        }
        assertNull(handlerWith(off).handleAnomaly(raised(SatelliteAnomalyType.FORCED_TO_SATELLITE), session))
    }

    @Test
    fun `an unexpected connection on the expected service is stored at LOW, the switchover never`() = runBlocking {
        val h = handlerWith(DetectionSettings())
        val expected = session.copy(
            connectionType = SatelliteConnectionType.T_MOBILE_STARLINK, networkName = "T-Mobile SpaceX",
            provider = SatelliteProvider.STARLINK, platformConfirmed = true, expectedService = true
        )
        val thresholds = ThresholdMapping.satellite(SatelliteThresholds())
        val baseline = TerrestrialBaseline().also { it.record(now - 2_000, -97) }
        val anomalies = SatelliteAnomalyRules.onConnection(
            expected, baseline.assess(now, thresholds.minTerrestrialDbm, thresholds.unexpectedWindowMs),
            UnknownNetworkVerdict.NONE, emptyList(), thresholds, now
        )
        val unexpected = anomalies.single { it.type == SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION }
        assertEquals(AnomalySeverity.LOW, unexpected.severity)
        val stored = h.handleAnomaly(unexpected, expected)
        assertNotNull(stored)
        assertEquals(ThreatLevel.LOW, stored!!.threatLevel)
        assertNull(h.handleAnomaly(anomalies.single { it.type == SatelliteAnomalyType.SATELLITE_SWITCHOVER }, expected))

        val enriched = h.buildEnrichedData(unexpected, expected.copy(evidence = setOf(SatelliteEvidence.REGISTRATION_FLAG)))
        assertEquals("Android registration flag", enriched.metadata["identifiedBy"])
        assertTrue(enriched.metadata.containsKey("expectedService"))
    }

    @Test
    fun `the expected-service setting is unset by default, stored as chosen and reset with the sensor`() {
        val key = booleanPreferencesKey("satellite_service_expected")
        assertNull(DetectionSettings().satelliteServiceExpected)
        val prefs = mutablePreferencesOf()
        assertNull(repo.parse(prefs).satelliteServiceExpected)
        prefs[key] = false
        assertEquals(false, repo.parse(prefs).satelliteServiceExpected)
        prefs[key] = true
        assertEquals(true, repo.parse(prefs).satelliteServiceExpected)
        // In no preset: applying one neither sets nor clears it
        for (preset in ProtectionPreset.entries) {
            repo.applyPresetTo(prefs, preset)
            assertEquals(preset.name, true, repo.parse(prefs).satelliteServiceExpected)
            assertEquals(true, DetectionSettings(satelliteServiceExpected = true).withPreset(preset).satelliteServiceExpected)
        }
        repo.applyProtocolReset(prefs, DetectionSettingsRepository.ProtocolReset.SATELLITE)
        assertNull("reset returns it to automatic", repo.parse(prefs).satelliteServiceExpected)
    }

    @Test
    fun `ESSENTIAL leaves rapid satellite switching out, BALANCED reports it`() = runBlocking {
        val rapid = raised(SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING)
        assertNull(handlerWith(DetectionSettings().withPreset(ProtectionPreset.ESSENTIAL)).handleAnomaly(rapid, session))
        assertNotNull(handlerWith(DetectionSettings()).handleAnomaly(rapid, session))
    }

    @Test
    fun `every preset enables only patterns that exist and keeps what ESSENTIAL has`() {
        val essential = ProtectionPreset.ESSENTIAL.getEnabledSatellitePatterns()
        assertTrue(essential.isNotEmpty())
        assertTrue(ProtectionPreset.BALANCED.getEnabledSatellitePatterns().containsAll(essential))
        assertTrue(ProtectionPreset.PARANOID.getEnabledSatellitePatterns().containsAll(essential))
        assertEquals(SatellitePattern.entries.toSet(), ProtectionPreset.PARANOID.getEnabledSatellitePatterns())
    }

    @Test
    fun `master toggle and pattern toggles switch detections off`() = runBlocking {
        val unexpected = raised(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION)
        assertNull(handlerWith(DetectionSettings(enableSatelliteDetection = false)).handleAnomaly(unexpected, session))
        val without = DetectionSettings().let {
            it.copy(enabledSatellitePatterns = it.enabledSatellitePatterns - SatellitePattern.UNEXPECTED_SATELLITE)
        }
        assertNull(handlerWith(without).handleAnomaly(unexpected, session))
        assertNotNull(
            handlerWith(without).handleAnomaly(raised(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK), session)
        )
    }

    // ---------- Classification of the stored detection ----------

    private val handler by lazy { handlerWith(DetectionSettings()) }

    @Test
    fun `a cell outside the NTN bands is not an IMSI catcher by itself`() {
        val band = raised(SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID)
        val skylo = session.copy(
            connectionType = SatelliteConnectionType.SKYLO_NTN, networkName = "Skylo", provider = SatelliteProvider.SKYLO,
            nrarfcn = terrestrialArfcn
        )
        assertEquals(DeviceType.SATELLITE_NTN, handler.determineDeviceType(band, skylo))
        assertEquals(ThreatLevel.MEDIUM, handler.calculateThreatLevel(band, skylo))
        assertEquals(55, handler.calculateThreatScore(band, skylo))
    }

    @Test
    fun `unknown network on a terrestrial cell is the IMSI catcher case`() {
        val unknown = raised(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK)
        val onTerrestrialCell = session.copy(
            nrarfcn = terrestrialArfcn, cellInfo = SatelliteCellInfo(nrarfcn = terrestrialArfcn)
        )
        assertEquals(DeviceType.STINGRAY_IMSI, handler.determineDeviceType(unknown, onTerrestrialCell))
        assertEquals(ThreatLevel.CRITICAL, handler.calculateThreatLevel(unknown, onTerrestrialCell))

        // No cell read: nothing but the name
        assertEquals(DeviceType.SATELLITE_NTN, handler.determineDeviceType(unknown, session))
        assertEquals(ThreatLevel.HIGH, handler.calculateThreatLevel(unknown, session))

        // The SIM's own carrier is not an unknown network
        val home = unknown.copy(
            severity = AnomalySeverity.MEDIUM,
            technicalDetails = unknown.technicalDetails + (SatelliteAnomalyKeys.HOME_CARRIER to true)
        )
        assertEquals(DeviceType.SATELLITE_NTN, handler.determineDeviceType(home, onTerrestrialCell))
    }

    @Test
    fun `strong terrestrial signal before the switch raises the score`() {
        val unexpected = raised(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION)
        // MEDIUM 55 + terrestrial stronger than -90 dBm 10 + unidentified provider 10
        assertEquals(75, handler.calculateThreatScore(unexpected, session))
        assertEquals(ThreatLevel.HIGH, handler.calculateThreatLevel(unexpected, session))
        val weak = unexpected.copy(
            technicalDetails = unexpected.technicalDetails + (SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL to -98)
        )
        assertEquals(65, handler.calculateThreatScore(weak, session))
        // Android's own flag on the network: no unidentified-provider points. A modem link beside it is not enough.
        val flagged = session.copy(evidence = setOf(SatelliteEvidence.REGISTRATION_FLAG))
        assertEquals(65, handler.calculateThreatScore(unexpected, flagged))
        val deviceOnly = session.copy(evidence = setOf(SatelliteEvidence.NETWORK_NAME, SatelliteEvidence.MODEM_STATE))
        assertEquals(75, handler.calculateThreatScore(unexpected, deviceOnly))
    }

    @Test
    fun `the phone's own satellite session is not scored as an unidentified provider`() {
        val unexpected = raised(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION)
        for (evidence in listOf(
            setOf(SatelliteEvidence.SESSION_ENABLED),
            setOf(SatelliteEvidence.MODEM_STATE),
            setOf(SatelliteEvidence.MODEM_STATE, SatelliteEvidence.SESSION_ENABLED)
        )) {
            val own = session.copy(networkName = "", evidence = evidence)
            // MEDIUM 55 + strong terrestrial signal 10
            assertEquals("$evidence", 65, handler.calculateThreatScore(unexpected, own))
            assertEquals("$evidence", ThreatLevel.MEDIUM, handler.calculateThreatLevel(unexpected, own))
        }
        // A satellite data network, or a satellite name beside the session, is a claimed network
        for (evidence in listOf(
            setOf(SatelliteEvidence.SESSION_ENABLED, SatelliteEvidence.NETWORK_TRANSPORT),
            setOf(SatelliteEvidence.SESSION_ENABLED, SatelliteEvidence.NETWORK_NAME)
        )) {
            val claimed = session.copy(evidence = evidence)
            assertEquals("$evidence", 75, handler.calculateThreatScore(unexpected, claimed))
            assertEquals("$evidence", ThreatLevel.HIGH, handler.calculateThreatLevel(unexpected, claimed))
        }
        // An unknown-network finding keeps its points whatever the session says by now
        val unknown = raised(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK)
        val sessionNow = session.copy(evidence = setOf(SatelliteEvidence.SESSION_ENABLED))
        assertEquals(handler.calculateThreatScore(unknown, session), handler.calculateThreatScore(unknown, sessionNow))
    }

    @Test
    fun `raw data is valid JSON and enrichment states only what was observed`() {
        val odd = raised(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK).let {
            it.copy(technicalDetails = it.technicalDetails + ("networkName" to "Evil \"SAT\" \\ net\n"))
        }
        val json = JsonParser.parseString(handler.buildRawData(odd, session)).asJsonObject
        assertEquals("UNKNOWN_SATELLITE_NETWORK", json.get("anomalyType").asString)
        assertEquals("Evil \"SAT\" \\ net\n", json.getAsJsonObject("technicalDetails").get("networkName").asString)
        assertFalse(json.get("platformConfirmed").asBoolean)

        val enriched = handler.buildEnrichedData(raised(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION), session)
        assertEquals("network name only", enriched.metadata["identifiedBy"])
        assertEquals("-80 dBm", enriched.metadata["lastTerrestrialSignalDbm"])
        val text = (enriched.metadata.keys + enriched.metadata.values + enriched.signalCharacteristics.keys +
            enriched.riskIndicators).joinToString(" ").lowercase()
        for (unmeasured in listOf("rtt", "orbit", "doppler", "elevation", "latency", "cipher")) {
            assertFalse(unmeasured, unmeasured in text)
        }
    }

    // ---------- Stored ESSENTIAL settings written before the change ----------

    private val repo = DetectionSettingsRepository

    /** The pattern names of the version that still had the four patterns nothing raised. */
    private val oldNames = listOf(
        "UNEXPECTED_SATELLITE", "FORCED_HANDOFF", "SUSPICIOUS_NTN_PARAMS", "UNKNOWN_SATELLITE_NETWORK",
        "SATELLITE_IN_COVERAGE", "RAPID_SATELLITE_SWITCHING", "NTN_BAND_MISMATCH", "TIMING_ANOMALY",
        "DOWNGRADE_TO_SATELLITE"
    )
    private val legacyEnabled = setOf("FORCED_HANDOFF", "DOWNGRADE_TO_SATELLITE")
    private val disabledKey = stringPreferencesKey("disabled_satellite_patterns")
    private val knownKey = stringPreferencesKey("known_satellite_patterns")

    /** Writes the satellite pattern lists as that version stored them (see PatternStateCodec). */
    private fun writeOldSatellitePatterns(prefs: MutablePreferences, enabled: Set<String>) {
        prefs[disabledKey] = oldNames.filter { it !in enabled }.joinToString(",")
        prefs[knownKey] = oldNames.joinToString(",")
    }

    private fun legacyEssentialStore() = mutablePreferencesOf().also { prefs ->
        repo.applyPresetTo(prefs, ProtectionPreset.ESSENTIAL)
        writeOldSatellitePatterns(prefs, legacyEnabled)
    }

    @Test
    fun `stored lists naming removed patterns are read without error`() {
        // Every pattern that existed then was switched off in that store. A pattern added
        // since (not in its known list) takes the store's preset: ESSENTIAL includes it.
        assertEquals(
            setOf(SatellitePattern.FORCED_TO_SATELLITE), repo.parse(legacyEssentialStore()).enabledSatellitePatterns
        )
    }

    @Test
    fun `stored unmodified ESSENTIAL gains the live patterns once`() {
        val prefs = legacyEssentialStore()
        repo.migrateEssentialSatellitePatterns(prefs)

        val after = repo.parse(prefs)
        assertEquals(ProtectionPreset.ESSENTIAL.getEnabledSatellitePatterns(), after.enabledSatellitePatterns)
        assertEquals(ProtectionPreset.ESSENTIAL, after.currentPreset)
        assertTrue("still matches its preset", after.matchesCurrentPreset())

        // One-time: a later hand edit is the user's choice
        writeOldSatellitePatterns(prefs, legacyEnabled)
        val stored = prefs[disabledKey]
        repo.migrateEssentialSatellitePatterns(prefs)
        assertEquals(stored, prefs[disabledKey])
    }

    @Test
    fun `other presets and hand-edited selections are not touched`() {
        for (preset in listOf(ProtectionPreset.BALANCED, ProtectionPreset.PARANOID)) {
            val prefs = mutablePreferencesOf().also { repo.applyPresetTo(it, preset) }
            val before = repo.parse(prefs)
            repo.migrateEssentialSatellitePatterns(prefs)
            assertEquals(before, repo.parse(prefs))
        }

        // ESSENTIAL label, but the user's own satellite selection
        val edited = legacyEssentialStore().also { writeOldSatellitePatterns(it, legacyEnabled + "UNEXPECTED_SATELLITE") }
        val storedEdited = edited[disabledKey]
        repo.migrateEssentialSatellitePatterns(edited)
        assertEquals(storedEdited, edited[disabledKey])
        // (plus the pattern added since, which the stored list could not name)
        assertEquals(
            setOf(SatellitePattern.UNEXPECTED_SATELLITE, SatellitePattern.FORCED_TO_SATELLITE),
            repo.parse(edited).enabledSatellitePatterns
        )

        // Fresh install: nothing stored, nothing written but the marker
        val fresh = mutablePreferencesOf()
        repo.migrateEssentialSatellitePatterns(fresh)
        assertEquals(DetectionSettings().enabledSatellitePatterns, repo.parse(fresh).enabledSatellitePatterns)
        assertEquals(true, fresh[booleanPreferencesKey("migration_essential_satellite_patterns_v1")])
    }
}
