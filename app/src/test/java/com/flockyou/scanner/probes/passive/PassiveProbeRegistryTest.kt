package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassiveProbeRegistryTest {

    private val passiveIds = ProbeCatalog.ALL_PROBES.filter { it.type == ProbeType.PASSIVE }.map { it.id }

    @Test
    fun `every passive catalog probe has exactly one spec and nothing else has one`() {
        assertEquals(18, passiveIds.size)
        assertEquals(passiveIds.sorted(), PassiveProbeRegistry.specs.map { it.probeId }.sorted())
        passiveIds.forEach { assertNotNull(it, PassiveProbeRegistry.get(it)) }
        assertNull(PassiveProbeRegistry.get("tire_kicker"))
    }

    @Test
    fun `the catalog has 32 probes`() {
        assertEquals(32, ProbeCatalog.ALL_PROBES.size)
    }

    @Test
    fun `sub-ghz specs each name a distinct real probe type`() {
        val subGhz = PassiveProbeRegistry.specs.filter { it.backend == PassiveProbeBackend.FLIPPER_SUBGHZ }
        assertEquals(10, subGhz.size)
        val types = subGhz.map { it.subGhzProbeType }
        assertTrue(types.all { it != null && it in SubGhzProbeType.TPMS..SubGhzProbeType.MIC_CHECK })
        assertEquals(types.size, types.toSet().size)
        // 173.075 MHz cannot be tuned: LoJack must never be a startable Sub-GHz probe
        assertFalse(SubGhzProbeType.LOJACK in types)
    }

    @Test
    fun `the chirper is permanently unavailable and says why`() {
        val spec = PassiveProbeRegistry.get("the_chirper")!!
        assertEquals(PassiveProbeBackend.NONE, spec.backend)
        assertTrue(spec.unavailableReason!!.contains("173.075 MHz"))
    }

    @Test
    fun `unavailable is exactly the backend-less probes, and every other probe states its limitation`() {
        for (spec in PassiveProbeRegistry.specs) {
            assertEquals(spec.probeId, spec.backend == PassiveProbeBackend.NONE, spec.unavailableReason != null)
            if (spec.unavailableReason == null) {
                assertFalse(spec.probeId, spec.limitation.isNullOrBlank())
            }
        }
    }

    @Test
    fun `backends are the ones of the hardware table`() {
        fun backend(id: String) = PassiveProbeRegistry.get(id)!!.backend
        assertEquals(PassiveProbeBackend.FLIPPER_IR, backend("opticom_listener"))
        assertEquals(PassiveProbeBackend.FLIPPER_NFC, backend("vicinity_tracker"))
        assertEquals(PassiveProbeBackend.FLIPPER_GPIO, backend("inductive_loop"))
        assertEquals(PassiveProbeBackend.EXT_NRF24, backend("promiscuous_scan"))
        for (id in listOf("blue_canary", "mdt_profiler", "drone_id")) {
            assertEquals(PassiveProbeBackend.PHONE_DETECTIONS, backend(id))
        }
    }

    @Test
    fun `an analyzer factory gives a new analyzer each time`() {
        for (spec in PassiveProbeRegistry.specs) {
            assertTrue(spec.probeId, spec.analyzerFactory() !== spec.analyzerFactory())
        }
    }
}
