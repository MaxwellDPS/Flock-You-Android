package com.flockyou.ui.screens

import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CellInfoFormatTest {

    private val lteCell: Map<String, Any?> = linkedMapOf(
        "rat" to "LTE",
        "operatorName" to "T-Mobile",
        "mcc" to "310",
        "mnc" to "260",
        "tac" to 12345,
        "cellId" to 123456789L,
        "pci" to 101,
        "arfcn" to 5230,
        "bands" to listOf("B13"),
        "bandwidthKhz" to 10000,
        "rsrp" to -95,
        "rsrq" to -11,
        "sinr" to 8,
        "isRoaming" to false,
        "sightings" to 7,
        "isTrusted" to true
    )

    private val allNull: Map<String, Any?> = linkedMapOf(
        "rat" to null, "operatorName" to null, "mcc" to null, "mnc" to null, "cellId" to null,
        "pci" to null, "arfcn" to null, "bandwidthKhz" to null, "rsrp" to null
    )

    private fun value(fields: List<CellField>, label: String): String =
        fields.first { it.label == label }.value

    @Test
    fun `null fields render Unknown in both modes and are never omitted`() {
        val simple = cellFieldsOf(allNull, advanced = false)
        val advanced = cellFieldsOf(allNull, advanced = true)
        listOf("Operator", "MCC-MNC", "Bandwidth", "Signal", "Band", "Roaming", "Channel").forEach { label ->
            assertEquals(label, CELL_UNKNOWN, value(simple, label))
            assertEquals(label, CELL_UNKNOWN, value(advanced, label))
        }
        listOf("RSRQ", "SINR / RSSNR", "RSSI", "ASU", "CQI", "Timing advance", "Subscription id").forEach { label ->
            assertEquals(label, CELL_UNKNOWN, value(advanced, label))
        }
        // An empty map (property missing altogether) also keeps every row.
        assertEquals(simple.map { it.label }, cellFieldsOf(emptyMap(), advanced = false).map { it.label })
        assertTrue(simple.none { it.value.isBlank() })
        assertTrue(advanced.none { it.value.isBlank() })
    }

    @Test
    fun `advanced is a superset of simple`() {
        for (cell in listOf(lteCell, allNull, emptyMap(), mapOf("rat" to "GSM"), mapOf("rat" to "NR"))) {
            val simple = cellFieldsOf(cell, advanced = false)
            val advanced = cellFieldsOf(cell, advanced = true)
            assertTrue(advanced.size > simple.size)
            assertTrue(advanced.containsAll(simple))
            assertEquals(simple, advanced.take(simple.size))
        }
    }

    @Test
    fun `kind labels per RAT`() {
        fun labels(rat: String) = cellFieldsOf(mapOf("rat" to rat, "arfcn" to 100), advanced = false).map { it.label }
        assertTrue(labels("LTE").containsAll(listOf("ECI", "TAC", "PCI")))
        assertTrue(labels("NR").containsAll(listOf("NCI", "TAC", "PCI")))
        assertTrue(labels("WCDMA").containsAll(listOf("CID", "LAC", "PSC")))
        assertTrue(labels("GSM").containsAll(listOf("CID", "LAC", "BSIC")))

        fun channel(rat: String) = value(cellFieldsOf(mapOf("rat" to rat, "arfcn" to 100), false), "Channel")
        assertEquals("EARFCN 100", channel("LTE"))
        assertEquals("NR-ARFCN 100", channel("NR"))
        assertEquals("UARFCN 100", channel("WCDMA"))
        assertEquals("ARFCN 100", channel("GSM"))
        assertEquals(CellRat.NR, CellRat.from("CellInfoNr"))
        assertEquals(CellRat.TDSCDMA, CellRat.from("TD_SCDMA"))
    }

    @Test
    fun `kHz to MHz`() {
        assertEquals("20 MHz", formatBandwidthMhz(20000))
        assertEquals("1.4 MHz", formatBandwidthMhz(1400))
        assertEquals(CELL_UNKNOWN, formatBandwidthMhz(null))
        assertEquals("10 MHz", value(cellFieldsOf(lteCell, false), "Bandwidth"))
    }

    @Test
    fun `lte simple values`() {
        val f = cellFieldsOf(lteCell, advanced = false)
        assertEquals("4G · LTE", value(f, "Network"))
        assertEquals("310-260", value(f, "MCC-MNC"))
        assertEquals("12345", value(f, "TAC"))
        assertEquals("123456789", value(f, "ECI"))
        assertEquals("RSRP -95 dBm (Fair)", value(f, "Signal"))
        assertEquals("Expected on (inferred from network type)", value(f, "Encryption"))
        assertTrue(value(f, "Trust").startsWith("Trusted · seen 7 times"))
        val adv = cellFieldsOf(lteCell, advanced = true)
        assertEquals("-11 dB", value(adv, "RSRQ"))
    }

    @Test
    fun `encryption reported by modem`() {
        val f = cellFieldsOf(mapOf("rat" to "GSM", "encryption" to "A5/0 (none)"), false)
        assertEquals("A5/0 (none) (reported by modem)", value(f, "Encryption"))
    }

    @Test
    fun `trust words`() {
        assertEquals(CELL_UNKNOWN, trustWord(null, null))
        assertEquals("New", trustWord(null, 1))
        assertEquals("Known", trustWord(null, 3))
        assertEquals("Trusted", trustWord(null, 5))
        assertEquals("Known", trustWord(false, 9))
        assertEquals("Trusted", trustWord(true, 1))
    }

    @Test
    fun `sim title and serving labels`() {
        val sim = mapOf("slotIndex" to 0, "carrierName" to "T-Mobile", "isDefaultData" to true, "isDefaultVoice" to true)
        assertEquals("SIM 1, T-Mobile · default data · default voice", simTitleOf(sim))
        assertEquals("SIM 2, Unknown", simTitleOf(mapOf("slotIndex" to 1)))
        val nsa = listOf(mapOf("rat" to "LTE"), mapOf("rat" to "NR"))
        assertEquals("LTE anchor", servingCellLabel(nsa, 0))
        assertEquals("5G NR", servingCellLabel(nsa, 1))
        assertEquals("Serving cell", servingCellLabel(listOf(mapOf("rat" to "LTE")), 0))
    }

    @Test
    fun `neighbour key and summary`() {
        assertEquals("nb-0-LTE-123456789-5230-3", neighbourKey(0, lteCell, 3))
        assertEquals("LTE · PCI 101 · EARFCN 5230 · -95 dBm · Trusted", neighbourSummary(lteCell))
    }

    @Test
    fun `shannon idle on non-OEM build is not available`() {
        assertEquals("Not available on this build", shannonStatusPresentation(SubsystemStatus.Idle, false).label)
        assertEquals("Idle", shannonStatusPresentation(SubsystemStatus.Idle, true).label)
        val paused = shannonStatusPresentation(SubsystemStatus.Paused("modem busy"), false)
        assertEquals("modem busy", paused.detail)
        assertEquals(StatusTone.PAUSED, paused.tone)
    }

    @Test
    fun `object properties are read through reflection`() {
        data class Fake(val rat: String, val pci: Int?, val bandwidthKhz: Int?)
        val props = cellPropsOf(Fake("NR", 7, 100000))
        assertEquals(mapOf("rat" to "NR", "pci" to 7, "bandwidthKhz" to 100000), props)
        assertEquals("100 MHz", value(cellFieldsOf(props, false), "Bandwidth"))
    }

    @Test
    fun `shannon last signalling message age`() {
        assertEquals("None yet", shannonLastNasText(null, 1_000_000L))
        assertEquals("12 s ago", shannonLastNasText(1_000_000L, 1_012_000L))
        assertEquals("5 min ago", shannonLastNasText(1_000_000L, 1_000_000L + 5 * 60_000L + 30_000L))
        assertEquals("1 h 2 min ago", shannonLastNasText(1_000_000L, 1_000_000L + 62 * 60_000L))
        // a clock step backwards never shows a negative age
        assertEquals("0 s ago", shannonLastNasText(1_000_000L, 999_000L))
    }

    @Test
    fun `shannon signalling counts by family`() {
        val stats = com.flockyou.shannon.ShannonDiagStatistics(lteNasPdus = 6, nrNasPdus = 6, gsmUmtsPdus = 0)
        assertEquals("LTE 6 · 5G 6 · 2G/3G 0 · LTE RRC 0", shannonPduCountsText(stats))
    }
}
