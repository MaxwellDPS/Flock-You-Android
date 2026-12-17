package com.flockyou.ai

import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.detection.handler.SatelliteDetectionHandler
import com.flockyou.monitoring.ForcedSatelliteCorrelation
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The forced-to-satellite LLM guidance is built from the signs found and claims nothing more. */
class SatelliteForcedGuidanceTest {

    private val attach = 1_700_000_000_000L
    private val handler = SatelliteDetectionHandler(mockk<DetectionSettingsRepository>(relaxed = true))
    private val state = SatelliteConnectionState(
        isConnected = true, connectionType = SatelliteConnectionType.T_MOBILE_STARLINK,
        networkName = "T-Mobile SpaceX", provider = SatelliteProvider.STARLINK
    )

    private fun guidance(evidence: ForcedSatelliteCorrelation.Evidence): String {
        val finding = ForcedSatelliteCorrelation.assess(attach, evidence)!!
        val anomaly = ForcedSatelliteCorrelation.anomaly(state, finding, attach, attach)
        return EnrichedPromptTemplates.forcedToSatelliteGuidance(handler.buildEnrichedData(anomaly, state).metadata)
    }

    @Test
    fun `one abrupt loss is described as one weak sign, with what was not found`() {
        val g = guidance(
            ForcedSatelliteCorrelation.Evidence(
                abruptLoss = ForcedSatelliteCorrelation.Event("usable terrestrial signal (-92 dBm) lost abruptly", attach - 35_000)
            )
        )
        assertTrue(g, "1 of 4" in g)
        assertTrue(g, "lost abruptly" in g)
        assertTrue(g, "weak" in g)
        assertTrue(g, "no jamming was reported" in g)
        assertFalse(g, "trusted mobile cell" in g)
        assertTrue(g, "nothing about the satellite link itself was measured" in g)
    }

    @Test
    fun `several signs are listed by name`() {
        val g = guidance(
            ForcedSatelliteCorrelation.Evidence(
                cellularAnomalies = listOf(ForcedSatelliteCorrelation.Event("Downgrade to 2G", attach - 30_000)),
                jamming = listOf(ForcedSatelliteCorrelation.Event("GNSS Jamming", attach - 10_000)),
                trustedCellsNearby = 2
            )
        )
        assertTrue(g, "3 of 4" in g)
        assertTrue(g, "Downgrade to 2G" in g)
        assertTrue(g, "GNSS Jamming" in g)
        assertTrue(g, "2 trusted mobile cell" in g)
        assertFalse(g, "no jamming" in g)
        for (unmeasured in listOf("orbit", "doppler", "latency", "cipher")) assertFalse(unmeasured, unmeasured in g.lowercase())
    }
}
