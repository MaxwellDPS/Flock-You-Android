package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages
import com.flockyou.scanner.probes.passive.analyzers.PendingAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.ThermalMapAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.TpmsListenerAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.UnavailableProbeAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubGhzPassiveProbesTest {

    private fun spec(id: String) = SubGhzPassiveProbes.specs.single { it.probeId == id }

    @Test
    fun `probe types are the contract's numbers`() {
        // passive-probes contract: 0 TPMS, 1 P25, 2 LoJack, 3 Pager, 4 PowerGrid, 5 Crane, 6 ESL,
        // 7 Thermal, 8 LoRaWAN, 9 BlindSpotter, 10 MicCheck
        val expected = mapOf(
            "tpms_listener" to 0, "p25_roar" to 1, "pager_snoops" to 3, "power_grid_map" to 4,
            "crane_operator" to 5, "esl_audit" to 6, "thermal_map" to 7, "lorawan_map" to 8,
            "blind_spotter" to 9, "mic_check" to 10
        )
        assertEquals(expected, SubGhzPassiveProbes.specs.filter { it.subGhzProbeType != null }.associate { it.probeId to it.subGhzProbeType })
        assertEquals(expected.keys + "the_chirper", SubGhzPassiveProbes.specs.map { it.probeId }.toSet())
        assertEquals(2, SubGhzProbeType.LOJACK)
    }

    @Test
    fun `every probe has its own real analyzer`() {
        val classes = SubGhzPassiveProbes.specs.map { it.analyzerFactory()::class }
        assertFalse(PendingAnalyzer::class in classes)
        assertEquals(classes.size, classes.toSet().size)
        for (spec in SubGhzPassiveProbes.specs) {
            assertTrue(spec.probeId, spec.analyzerFactory() !== spec.analyzerFactory())
        }
    }

    @Test
    fun `analyzers report under their own probe id`() {
        val messages = listOf(
            AnalyzerTestMessages.decoded("Schrader\nId:1A2B3C4D\nPSI:33", name = "Schrader", frequency = 315_000_000L),
            AnalyzerTestMessages.decoded("POCSAG\nRIC:1\nMsg:x"),
            AnalyzerTestMessages.decoded("ERT-SCM\nID:1\nConsumption:1"),
            AnalyzerTestMessages.decoded("Acurite\nId:1\nTemp:20.0C")
        ) + (0..10).flatMap { type ->
            List(6) { AnalyzerTestMessages.activity(type, 868_300_000L, duty = if (type in listOf(1, 10)) 100 else 10, bursts = 3, periodMs = 200) }
        }
        for (spec in SubGhzPassiveProbes.specs) {
            val analyzer = spec.analyzerFactory().also { it.reset() }
            val hits = messages.flatMapIndexed { index, message -> analyzer.onMessage(message, index * 1_000L) }
            assertTrue(spec.probeId, hits.all { it.probeId == spec.probeId })
            if (spec.unavailableReason == null) assertTrue(spec.probeId, hits.isNotEmpty())
        }
    }

    @Test
    fun `the chirper cannot be started and cannot produce hits`() {
        val chirper = spec("the_chirper")
        assertEquals(PassiveProbeBackend.NONE, chirper.backend)
        assertNull(chirper.subGhzProbeType)
        assertTrue(chirper.unavailableReason!!.contains("173.075 MHz"))
        assertTrue(chirper.unavailableReason!!.contains("300-348, 387-464 and 779-928 MHz"))
        val analyzer = chirper.analyzerFactory()
        assertTrue(analyzer is UnavailableProbeAnalyzer)
        val messages = AnalyzerTestMessages.unrelated + listOf(
            AnalyzerTestMessages.decoded("LoJack\nId:1A2B3C4D\nPSI:33"),
            AnalyzerTestMessages.scanResult("LoJack", frequency = 173_075_000L),
            AnalyzerTestMessages.activity(SubGhzProbeType.LOJACK, 173_075_000L, duty = 100, bursts = 5, periodMs = 100)
        )
        repeat(10) { round -> messages.forEach { assertTrue(analyzer.onMessage(it, round * 1_000L).isEmpty()) } }
    }

    @Test
    fun `limitations tell the truth of the hardware table`() {
        fun limitation(id: String) = spec(id).limitation!!
        assertTrue(limitation("tpms_listener").contains("315 and 433.92 MHz"))
        assertTrue(limitation("pager_snoops").contains("929-932 MHz"))
        assertTrue(limitation("pager_snoops").contains("387-464 MHz"))
        assertTrue(limitation("power_grid_map").contains("902-928 MHz"))
        assertTrue(limitation("power_grid_map").contains("carrier activity"))
        assertTrue(limitation("blind_spotter").contains("315 / 319.5 / 345 / 433.92 MHz"))
        assertTrue(limitation("p25_roar").contains("764-776 MHz"))
        assertTrue(limitation("p25_roar").contains("nothing is decoded"))
        assertTrue(limitation("lorawan_map").contains("no SNR"))
        assertTrue(limitation("crane_operator").contains("not decoded"))
        assertTrue(limitation("esl_audit").contains("2.4 GHz or infrared"))
        assertTrue(limitation("mic_check").contains("No audio is demodulated"))
        assertTrue(limitation("mic_check").contains("470-698 MHz"))
        assertNull(spec("the_chirper").limitation)
    }

    @Test
    fun `limitations quote the analyzers' thresholds`() {
        assertTrue(spec("tpms_listener").limitation!!.contains("above ${TpmsListenerAnalyzer.HIGH_PRESSURE_PSI.toInt()} PSI"))
        assertTrue(spec("thermal_map").limitation!!.contains("${ThermalMapAnalyzer.HOT_SPOT_C.toInt()} °C"))
    }
}
