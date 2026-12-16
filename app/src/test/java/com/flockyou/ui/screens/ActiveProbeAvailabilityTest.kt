package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeType
import org.junit.Assert.*
import org.junit.Test

class ActiveProbeAvailabilityTest {
    private fun status() = FlipperStatusResponse(
        protocolVersion = 1, wifiBoardConnected = true, subGhzReady = true,
        bleReady = true, irReady = true, nfcReady = true, batteryPercent = 80,
        uptimeSeconds = 1, wifiScanCount = 0, subGhzDetectionCount = 0, bleScanCount = 0,
        irDetectionCount = 0, nfcDetectionCount = 0, wipsAlertCount = 0,
        probeSchemaVersion = 1, implementedProbes = 0x5ffUL,
        externalProtocolVersion = 2, externalCapabilities = 0xffffffffU,
        probesArmed = true, armRemainingMs = 1234, hasProbeStatusTail = true
    )

    @Test
    fun `known supported and disarmed states stay explicit`() {
        val probe = ProbeCatalog.getById("tire_kicker")!!
        assertTrue(probeAvailability(probe, true, status()).enabled)
        val disarmed = probeAvailability(probe, true, status().copy(probesArmed = false))
        assertTrue(disarmed.enabled)
        assertEquals("Probes are disarmed on the Flipper", disarmed.reason)
    }

    @Test
    fun `missing status or tail is unknown not unsupported`() {
        val probe = ProbeCatalog.getById("zigbee_knocker")!!
        val absent = probeAvailability(probe, true, null)
        assertTrue(absent.enabled)
        assertTrue(absent.reason!!.contains("not yet reported"))
        val old = probeAvailability(probe, true, status().copy(
            hasProbeStatusTail = false, probeSchemaVersion = 0, implementedProbes = 0u,
            externalCapabilities = 0u, externalProtocolVersion = 0
        ))
        assertTrue(old.enabled)
        assertTrue(old.reason!!.contains("capabilities unknown"))
    }

    @Test
    fun `known implemented bit and external capability failures disable with different reasons`() {
        val probe = ProbeCatalog.getById("zigbee_knocker")!!
        val noHandler = probeAvailability(probe, true, status().copy(implementedProbes = 0x20UL))
        assertFalse(noHandler.enabled)
        assertTrue(noHandler.reason!!.contains("Firmware"))
        val noRadio = probeAvailability(probe, true, status().copy(externalCapabilities = 0U))
        assertFalse(noRadio.enabled)
        assertTrue(noRadio.reason!!.contains("external radio"))
        val unknownRadio = probeAvailability(probe, true, status().copy(
            externalProtocolVersion = 0, externalCapabilities = 0u
        ))
        assertTrue(unknownRadio.enabled)
        val disconnected = probeAvailability(probe, false, null)
        assertFalse(disconnected.enabled)
        assertTrue(disconnected.reason!!.contains("disconnected"))
    }

    @Test
    fun `input missing catalog only and passive are never made runnable accidentally`() {
        val magspoof = probeAvailability(ProbeCatalog.getById("magspoof")!!, true, status())
        assertFalse(magspoof.enabled)
        assertTrue(magspoof.reason!!.contains("App input"))
        val wireTap = probeAvailability(ProbeCatalog.getById("wire_tap")!!, true, status())
        assertFalse(wireTap.enabled)
        assertTrue(wireTap.reason!!.contains("Catalog only"))
        val passive = ProbeCatalog.ALL_PROBES.first { it.type == ProbeType.PASSIVE }
        assertFalse(probeAvailability(passive, true, status()).enabled)
        val presence = probeAvailability(ProbeCatalog.WIFI_PRESENCE_CHECK, false, null)
        assertTrue(presence.reason!!.contains("OEM") || presence.enabled)
    }

    @Test
    fun `correlated flag requires fresh tail schema and implemented bit`() {
        assertFalse(supportsCorrelatedProbe(null, FlipperProtocol.MSG_LF_PROBE_TX))
        assertTrue(supportsCorrelatedProbe(status(), FlipperProtocol.MSG_LF_PROBE_TX))
        assertFalse(supportsCorrelatedProbe(status().copy(hasProbeStatusTail = false), 0x0e))
        assertFalse(supportsCorrelatedProbe(status().copy(probeSchemaVersion = 0), 0x0e))
        assertFalse(supportsCorrelatedProbe(status().copy(implementedProbes = 0u), 0x0e))
    }
}
