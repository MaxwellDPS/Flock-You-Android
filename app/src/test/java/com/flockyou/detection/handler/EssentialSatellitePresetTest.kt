package com.flockyou.detection.handler

import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.PatternStateCodec
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.SatellitePattern
import com.flockyou.monitoring.SatelliteAnomalyKeys
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The ESSENTIAL preset must enable the satellite patterns the monitor can actually raise. It
 * used to enable only FORCED_HANDOFF and DOWNGRADE_TO_SATELLITE, which no live check produces,
 * so an ESSENTIAL user was never told about any satellite anomaly.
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

    private val session = SatelliteConnectionState(
        isConnected = true,
        connectionType = SatelliteConnectionType.GENERIC_NTN,
        networkName = "SAT",
        provider = SatelliteProvider.UNKNOWN
    )

    private fun handlerWith(settings: DetectionSettings): SatelliteDetectionHandler {
        val repo = mockk<DetectionSettingsRepository>()
        every { repo.settings } returns flowOf(settings)
        return SatelliteDetectionHandler(repo)
    }

    private fun anomaly(type: SatelliteAnomalyType, severity: AnomalySeverity, details: Map<String, Any> = emptyMap()) =
        SatelliteAnomaly(type = type, severity = severity, description = type.name, technicalDetails = details)

    /** The anomalies SatelliteMonitor raises today (SatelliteMonitorAnomalyChecks.kt), as it raises them. */
    private val unexpected = anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM,
        mapOf("lastTerrestrialSignal" to -70, "timeSinceSwitch" to 1_000L))
    private val unknownNetwork = anomaly(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK, AnomalySeverity.HIGH,
        mapOf("networkName" to "SAT", SatelliteAnomalyKeys.PLATFORM_CONFIRMED to false))
    private val invalidBand = anomaly(SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID, AnomalySeverity.MEDIUM,
        mapOf(SatelliteAnomalyKeys.NRARFCN to 630000))
    private val rapidSwitching = anomaly(SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING, AnomalySeverity.MEDIUM,
        mapOf("eventCount" to 9))

    @Test
    fun `ESSENTIAL reports the live satellite anomalies`() = runBlocking {
        val h = handlerWith(DetectionSettings().withPreset(ProtectionPreset.ESSENTIAL))
        assertNotNull(h.handleAnomaly(unexpected, session))
        assertNotNull(h.handleAnomaly(unknownNetwork, session))
        assertNotNull(h.handleAnomaly(invalidBand, session))
    }

    @Test
    fun `ESSENTIAL still leaves rapid satellite switching out`() = runBlocking {
        val essential = handlerWith(DetectionSettings().withPreset(ProtectionPreset.ESSENTIAL))
        assertNull(essential.handleAnomaly(rapidSwitching, session))
        // ... which BALANCED reports
        assertNotNull(handlerWith(DetectionSettings()).handleAnomaly(rapidSwitching, session))
    }

    @Test
    fun `the old ESSENTIAL selection reported none of them`() = runBlocking {
        val old = DetectionSettings().withPreset(ProtectionPreset.ESSENTIAL).copy(
            enabledSatellitePatterns = setOf(SatellitePattern.FORCED_HANDOFF, SatellitePattern.DOWNGRADE_TO_SATELLITE)
        )
        val h = handlerWith(old)
        assertNull(h.handleAnomaly(unexpected, session))
        assertNull(h.handleAnomaly(unknownNetwork, session))
        assertNull(h.handleAnomaly(invalidBand, session))
        assertNull(h.handleAnomaly(rapidSwitching, session))
    }

    @Test
    fun `every preset keeps the patterns ESSENTIAL has`() {
        val essential = ProtectionPreset.ESSENTIAL.getEnabledSatellitePatterns()
        assertTrue(ProtectionPreset.BALANCED.getEnabledSatellitePatterns().containsAll(essential))
        assertTrue(ProtectionPreset.PARANOID.getEnabledSatellitePatterns().containsAll(essential))
    }

    // ---------- Stored ESSENTIAL settings written before the change ----------

    private val repo = DetectionSettingsRepository
    private val legacy = setOf(SatellitePattern.FORCED_HANDOFF, SatellitePattern.DOWNGRADE_TO_SATELLITE)

    /** Writes the satellite pattern lists the way the repository stores them (PatternStateCodec). */
    private fun writeSatellitePatterns(prefs: MutablePreferences, enabled: Set<SatellitePattern>) {
        prefs[stringPreferencesKey("disabled_satellite_patterns")] =
            PatternStateCodec.encodeDisabled(SatellitePattern.values(), enabled)
        prefs[stringPreferencesKey("known_satellite_patterns")] = PatternStateCodec.encodeKnown(SatellitePattern.values())
    }

    /** A store as an older version wrote it for ESSENTIAL: satellite list with the two old patterns. */
    private fun legacyEssentialStore() = mutablePreferencesOf().also { prefs ->
        repo.applyPresetTo(prefs, ProtectionPreset.ESSENTIAL)
        writeSatellitePatterns(prefs, legacy)
    }

    @Test
    fun `stored unmodified ESSENTIAL gains the live patterns once`() {
        val prefs = legacyEssentialStore()
        assertEquals(legacy, repo.parse(prefs).enabledSatellitePatterns)

        repo.migrateEssentialSatellitePatterns(prefs)

        val after = repo.parse(prefs)
        assertEquals(ProtectionPreset.ESSENTIAL.getEnabledSatellitePatterns(), after.enabledSatellitePatterns)
        assertEquals(ProtectionPreset.ESSENTIAL, after.currentPreset)
        assertTrue("still matches its preset", after.matchesCurrentPreset())

        // One-time: a later hand edit back to the old pair is the user's choice
        writeSatellitePatterns(prefs, legacy)
        repo.migrateEssentialSatellitePatterns(prefs)
        assertEquals(legacy, repo.parse(prefs).enabledSatellitePatterns)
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
        val own = legacy + SatellitePattern.TIMING_ANOMALY
        val edited = legacyEssentialStore().also { writeSatellitePatterns(it, own) }
        repo.migrateEssentialSatellitePatterns(edited)
        assertEquals(own, repo.parse(edited).enabledSatellitePatterns)

        // A custom configuration that happens to hold the old pair
        val custom = legacyEssentialStore().also { repo.applyPresetTo(it, ProtectionPreset.CUSTOM) }
        repo.migrateEssentialSatellitePatterns(custom)
        assertEquals(legacy, repo.parse(custom).enabledSatellitePatterns)

        // Fresh install: nothing stored, nothing written but the marker
        val fresh = mutablePreferencesOf()
        repo.migrateEssentialSatellitePatterns(fresh)
        assertEquals(DetectionSettings().enabledSatellitePatterns, repo.parse(fresh).enabledSatellitePatterns)
        assertEquals(true, fresh[booleanPreferencesKey("migration_essential_satellite_patterns_v1")])
    }
}
