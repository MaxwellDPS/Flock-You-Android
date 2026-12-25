package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeType
import com.flockyou.scanner.probes.execution.GhostCarInputs
import com.flockyou.scanner.probes.execution.TireKickerInputs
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
        val probe = ProbeCatalog.getById("honey_potter")!!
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
        val probe = ProbeCatalog.getById("honey_potter")!!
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
        val absentRadioWithoutInfo = probeAvailability(probe, true, status().copy(
            wifiBoardConnected = false, externalProtocolVersion = 0, externalCapabilities = 0u
        ))
        assertFalse(absentRadioWithoutInfo.enabled)
        assertTrue(absentRadioWithoutInfo.reason!!.contains("not connected"))
        val disconnected = probeAvailability(probe, false, null)
        assertFalse(disconnected.enabled)
        assertTrue(disconnected.reason!!.contains("disconnected"))
    }

    @Test
    fun `radio probes are not runnable when the flipper reports no external radio`() {
        // No board attached: the Flipper reports it as not connected, with version and
        // capabilities 0 because no board ever answered
        val noBoard = status().copy(wifiBoardConnected = false, externalProtocolVersion = 0, externalCapabilities = 0u)
        for (id in listOf("honey_potter", "blueforce_handshake")) {
            val availability = probeAvailability(ProbeCatalog.getById(id)!!, true, noBoard)
            assertFalse(id, availability.enabled)
            assertEquals(id, "Required external radio is not connected", availability.reason)
        }
        // A board that dropped out after it had reported itself
        val dropped = status().copy(wifiBoardConnected = false)
        assertFalse(probeAvailability(ProbeCatalog.getById("honey_potter")!!, true, dropped).enabled)
        // Probes that need no external radio are not affected
        assertTrue(probeAvailability(ProbeCatalog.getById("tire_kicker")!!, true, noBoard).enabled)
        // Old firmware without the status tail stays "unknown", as before
        val old = noBoard.copy(hasProbeStatusTail = false, probeSchemaVersion = 0, implementedProbes = 0u)
        assertTrue(probeAvailability(ProbeCatalog.getById("honey_potter")!!, true, old).enabled)
    }

    @Test
    fun `probes that cannot run on any supported setup say so`() {
        val zigbee = ProbeCatalog.getById("zigbee_knocker")!!
        val withoutZigbee = status().copy(externalCapabilities = (1u shl 11).inv())
        for ((connected, status) in listOf(false to null, true to null, true to withoutZigbee)) {
            val row = probeRowAvailability(zigbee, connected, status)
            assertFalse(row.enabled)
            assertTrue(row.reason!!, row.reason!!.startsWith("Unavailable:") && row.reason!!.contains("802.15.4"))
        }
        // A board that reports the radio is believed
        assertTrue(probeAvailability(zigbee, true, status()).enabled)

        val masterKey = probeAvailability(ProbeCatalog.getById("master_key")!!, true, status())
        assertFalse(masterKey.enabled)
        assertTrue(masterKey.reason!!, masterKey.reason!!.startsWith("Unavailable:") && masterKey.reason!!.contains("iButton"))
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
    fun `passive rows stay enabled and open their listener without flipper, master toggle or arm`() {
        val passives = ProbeCatalog.ALL_PROBES.filter { it.type == ProbeType.PASSIVE }
        assertTrue(passives.isNotEmpty())
        for (probe in passives) {
            // never runnable as a transmission...
            assertFalse(probe.id, probeAvailability(probe, true, status()).enabled)
            // ...but its row is a listener: no Flipper, no status, disarmed, master toggle off
            for (row in listOf(
                probeRowAvailability(probe, flipperConnected = false, status = null),
                probeRowAvailability(probe, true, status().copy(probesArmed = false)),
                probeRowAvailability(probe, true, status().copy(implementedProbes = 0u))
            )) {
                assertTrue(probe.id, row.enabled)
                assertTrue(probe.id, probeRowEnabled(probe, categoryEnabled = true, transmitEnabled = false, availability = row))
                assertFalse(probe.id, probeRowEnabled(probe, categoryEnabled = false, transmitEnabled = true, availability = row))
                assertFalse(probe.id, row.reason.orEmpty().contains("Passive catalog entry"))
            }
        }
        // A probe that can never work still opens its sheet, and says why on the row
        val chirper = probeRowAvailability(ProbeCatalog.getById("the_chirper")!!, true, status())
        assertTrue(chirper.enabled)
        assertTrue(chirper.reason!!.startsWith("Unavailable:"))
        assertTrue(chirper.reason!!.contains("173.075 MHz"))
        // A startable listener has no reason line
        assertEquals(null, probeRowAvailability(ProbeCatalog.getById("tpms_listener")!!, false, null).reason)
        // A passive probe without a listener spec is not offered
        val orphan = probeRowAvailability(passives.first(), true, status(), passiveSpec = null)
        assertFalse(orphan.enabled)
    }

    @Test
    fun `transmitting rows need category, master toggle and availability`() {
        val lf = ProbeCatalog.getById("tire_kicker")!!
        val available = probeRowAvailability(lf, true, status())
        assertEquals(probeAvailability(lf, true, status()), available)
        assertTrue(available.enabled)
        assertTrue(probeRowEnabled(lf, true, true, available))
        assertFalse(probeRowEnabled(lf, true, false, available))
        assertFalse(probeRowEnabled(lf, false, true, available))
        assertFalse(probeRowEnabled(lf, true, true, probeRowAvailability(lf, false, status())))
    }

    @Test
    fun `correlated flag requires fresh tail schema and implemented bit`() {
        assertFalse(supportsCorrelatedProbe(null, FlipperProtocol.MSG_LF_PROBE_TX))
        assertTrue(supportsCorrelatedProbe(status(), FlipperProtocol.MSG_LF_PROBE_TX))
        assertFalse(supportsCorrelatedProbe(status().copy(hasProbeStatusTail = false), 0x0e))
        assertFalse(supportsCorrelatedProbe(status().copy(probeSchemaVersion = 0), 0x0e))
        assertFalse(supportsCorrelatedProbe(status().copy(implementedProbes = 0u), 0x0e))
    }

    @Test
    fun `schema 2 is selected only for Tire on current version 2 tail`() {
        val tire = TireKickerInputs()
        assertNull(requestedProbeSchema(null, tire))
        assertNull(requestedProbeSchema(status().copy(hasProbeStatusTail = false), tire))
        assertEquals(1, requestedProbeSchema(status(), tire))
        assertEquals(1, requestedProbeSchema(status().copy(probeSchemaVersion = 2), GhostCarInputs()))
        assertEquals(2, requestedProbeSchema(status().copy(probeSchemaVersion = 2), tire))
        // A future tail remains schema 1 until explicit Tire schema support is allocated here.
        assertEquals(1, requestedProbeSchema(status().copy(probeSchemaVersion = 3), tire))
    }
}
