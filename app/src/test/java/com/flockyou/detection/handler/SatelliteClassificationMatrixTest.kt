package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.SatelliteAnomalyKeys
import com.flockyou.monitoring.SatelliteClassification
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.OrbitType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Classification matrix for satellite sessions: a legitimate session must not become a
 * CRITICAL IMSI-catcher alert because its provider has no name we know, and a ground-based
 * fake "satellite" (terrestrial timing or a non-NTN band) must.
 */
class SatelliteClassificationMatrixTest {

    private lateinit var handler: SatelliteDetectionHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        handler = SatelliteDetectionHandler(mockk(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private val unknownNtnSession = SatelliteConnectionState(
        isConnected = true,
        connectionType = SatelliteConnectionType.GENERIC_NTN,
        networkName = "SAT",
        provider = SatelliteProvider.UNKNOWN
    )

    private fun anomaly(
        type: SatelliteAnomalyType,
        severity: AnomalySeverity,
        details: Map<String, Any> = emptyMap()
    ) = SatelliteAnomaly(type = type, severity = severity, description = type.name, technicalDetails = details)

    private fun detect(a: SatelliteAnomaly, state: SatelliteConnectionState = unknownNtnSession) =
        handler.handle(handler.createContext(a, state))

    // ---------- Monitor-side gate for UNKNOWN_SATELLITE_NETWORK ----------

    @Test
    fun `platform-confirmed session with unknown provider is not flagged as unknown network`() {
        // e.g. carrier roaming NTN on Android 15: explicit NTN flag, operator name is the carrier's
        assertFalse(
            SatelliteClassification.shouldFlagUnknownSatelliteNetwork(
                SatelliteProvider.UNKNOWN, "Verizon", platformConfirmed = true
            )
        )
    }

    @Test
    fun `blank network name is not flagged`() {
        assertFalse(SatelliteClassification.shouldFlagUnknownSatelliteNetwork(SatelliteProvider.UNKNOWN, "", false))
        assertFalse(SatelliteClassification.shouldFlagUnknownSatelliteNetwork(SatelliteProvider.UNKNOWN, "  ", false))
        assertFalse(SatelliteClassification.shouldFlagUnknownSatelliteNetwork(SatelliteProvider.UNKNOWN, null, false))
    }

    @Test
    fun `name-only unconfirmed connection with unknown provider is flagged`() {
        assertTrue(SatelliteClassification.shouldFlagUnknownSatelliteNetwork(SatelliteProvider.UNKNOWN, "SAT", false))
    }

    @Test
    fun `known provider is never flagged as unknown network`() {
        assertFalse(SatelliteClassification.shouldFlagUnknownSatelliteNetwork(SatelliteProvider.SKYLO, "SAT", false))
    }

    // ---------- Handler classification ----------

    @Test
    fun `unknown network without independent evidence is not an IMSI catcher and not CRITICAL`() {
        val d = detect(anomaly(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK, AnomalySeverity.HIGH,
            mapOf("networkName" to "SAT", SatelliteAnomalyKeys.PLATFORM_CONFIRMED to false)))

        assertEquals(DeviceType.SATELLITE_NTN, d.deviceType)
        assertNotEquals(ThreatLevel.CRITICAL, d.threatLevel)
    }

    @Test
    fun `ground-based low-RTT fake satellite is a CRITICAL IMSI catcher`() {
        val d = detect(anomaly(SatelliteAnomalyType.RTT_ORBIT_MISMATCH, AnomalySeverity.HIGH,
            mapOf(
                SatelliteAnomalyKeys.MEASURED_RTT_MS to 4L,
                SatelliteAnomalyKeys.ESTIMATED_ORBIT_TYPE to OrbitType.SPOOFED.name
            )))

        assertEquals(DeviceType.STINGRAY_IMSI, d.deviceType)
        assertEquals(ThreatLevel.CRITICAL, d.threatLevel)
    }

    @Test
    fun `RTT key written by the monitor reaches the handler context`() {
        val ctx = handler.createContext(
            anomaly(SatelliteAnomalyType.RTT_ORBIT_MISMATCH, AnomalySeverity.HIGH,
                mapOf(SatelliteAnomalyKeys.MEASURED_RTT_MS to 12L)),
            unknownNtnSession
        )
        assertEquals(12L, ctx.ntnParameters?.measuredRttMs)
    }

    @Test
    fun `spoofed orbit estimate alone marks an RTT mismatch as ground based`() {
        val d = detect(anomaly(SatelliteAnomalyType.RTT_ORBIT_MISMATCH, AnomalySeverity.HIGH,
            mapOf(
                SatelliteAnomalyKeys.MEASURED_RTT_MS to 13L,
                SatelliteAnomalyKeys.ESTIMATED_ORBIT_TYPE to OrbitType.SPOOFED.name
            )))
        assertEquals(DeviceType.STINGRAY_IMSI, d.deviceType)
    }

    @Test
    fun `invalid NTN band is an IMSI catcher indicator and the band check fires`() {
        // 428000 = 2140 MHz, terrestrial n1/n66 downlink
        val a = anomaly(SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID, AnomalySeverity.MEDIUM,
            mapOf(SatelliteAnomalyKeys.NRARFCN to 428000))
        val ctx = handler.createContext(a, unknownNtnSession)

        assertFalse(ctx.isValidNtnBand)
        assertEquals(2140, ctx.frequencyMHz)
        val d = handler.handle(ctx)
        assertEquals(DeviceType.STINGRAY_IMSI, d.deviceType)
        assertTrue(d.threatLevel.severity >= ThreatLevel.HIGH.severity)
    }

    @Test
    fun `NTN band ARFCN is valid`() {
        // 435000 = 2175 MHz, n256 downlink
        val ctx = handler.createContext(
            anomaly(SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS, AnomalySeverity.HIGH,
                mapOf(SatelliteAnomalyKeys.NRARFCN to 435000)),
            unknownNtnSession
        )
        assertTrue(ctx.isValidNtnBand)
        assertEquals(2175, ctx.frequencyMHz)
    }

    @Test
    fun `unknown name-only network on a terrestrial band is a CRITICAL IMSI catcher`() {
        val d = detect(anomaly(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK, AnomalySeverity.HIGH,
            mapOf("networkName" to "SAT", SatelliteAnomalyKeys.NRARFCN to 428000)))

        assertEquals(DeviceType.STINGRAY_IMSI, d.deviceType)
        assertEquals(ThreatLevel.CRITICAL, d.threatLevel)
    }

    @Test
    fun `threat level follows the context-boosted score`() {
        // MEDIUM base 55 + good terrestrial 10 + unknown provider 10 = 75 -> HIGH
        val d = handler.handle(handler.createContext(
            anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM),
            unknownNtnSession,
            lastTerrestrialSignalDbm = -70
        ))
        assertEquals(75, d.threatScore)
        assertEquals(ThreatLevel.HIGH, d.threatLevel)
    }

    @Test
    fun `raw data stays valid JSON when values contain quotes and backslashes`() {
        val d = detect(anomaly(SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK, AnomalySeverity.HIGH,
            mapOf("networkName" to "Evil \"SAT\" \\ net\n")))
        val json = JsonParser.parseString(d.rawData).asJsonObject
        assertEquals("Evil \"SAT\" \\ net\n",
            json.getAsJsonObject("technicalDetails").get("networkName").asString)
        assertTrue(SatelliteDetectionHandler.detectionMatchesAnomalyType(d, SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK))
    }

    @Test
    fun `NR-ARFCN conversion follows the global raster`() {
        assertEquals(2170.0, SatelliteClassification.nrArfcnToMHz(434000)!!, 1e-6)
        assertEquals(1518.0, SatelliteClassification.nrArfcnToMHz(303600)!!, 1e-6)
        assertEquals(3000.0, SatelliteClassification.nrArfcnToMHz(600000)!!, 1e-6)
        assertEquals(3500.01, SatelliteClassification.nrArfcnToMHz(633334)!!, 1e-6)
        assertNull(SatelliteClassification.nrArfcnToMHz(-1))
    }

    @Test
    fun `registration string fallback matches the boolean NTN flag but not the field name`() {
        assertTrue(SatelliteClassification.regInfoStringIndicatesNtn(
            "NetworkRegistrationInfo{ domain=PS transportType=WWAN isNonTerrestrialNetwork=true }"))
        assertTrue(SatelliteClassification.regInfoStringIndicatesNtn("accessNetworkTechnology=NTN"))
        assertFalse(SatelliteClassification.regInfoStringIndicatesNtn(
            "NetworkRegistrationInfo{ domain=PS isNonTerrestrialNetwork=false satelliteTechnology=0 }"))
        assertFalse(SatelliteClassification.regInfoStringIndicatesNtn("registrationState=HOME accessNetworkTechnology=LTE"))
    }

    // ---------- handleAnomaly gating ----------

    private fun handlerWith(settings: DetectionSettings): SatelliteDetectionHandler {
        val repo = mockk<DetectionSettingsRepository>()
        every { repo.settings } returns flowOf(settings)
        return SatelliteDetectionHandler(repo)
    }

    @Test
    fun `satellite switchover is informational and not stored`() = runBlocking {
        val h = handlerWith(DetectionSettings())
        assertNull(h.handleAnomaly(anomaly(SatelliteAnomalyType.SATELLITE_SWITCHOVER, AnomalySeverity.INFO), unknownNtnSession))
    }

    @Test
    fun `PARANOID passes an unexpected-satellite anomaly that BALANCED filters and ESSENTIAL never passes more`() = runBlocking {
        // 6 s since good terrestrial signal: outside BALANCED's 5 s window
        val a = anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM,
            mapOf("lastTerrestrialSignal" to -70, "timeSinceSwitch" to 6_000L))

        fun run(p: ProtectionPreset) = runBlocking {
            handlerWith(DetectionSettings(satelliteThresholds = p.getSatelliteThresholds()))
                .handleAnomaly(a, unknownNtnSession)
        }
        assertNotNull(run(ProtectionPreset.PARANOID))
        assertNull(run(ProtectionPreset.BALANCED))
        assertNull(run(ProtectionPreset.ESSENTIAL))
    }
}
