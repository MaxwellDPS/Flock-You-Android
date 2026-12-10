package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.ModemSecurityEvents.AlgorithmUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelephonyAuditFixesTest {

    private val home = "310260"

    // ---- 2G vs LTE/NR power comparison ----

    @Test
    fun `GSM RSSI is not compared with raw LTE RSRP`() {
        // Same coverage: GSM RSSI -75 dBm vs LTE RSRP -100 dBm (RSSI around -72). Not dominant.
        val cells = listOf(
            ScannedCell("2G", home, -75, false, 1),
            ScannedCell("4G", home, -100, true, 2),
            ScannedCell("4G", home, -104, false, 3)
        )
        val finding = NetworkScanAnalysis.analyse(cells, home, "4G", -100)
        assertFalse(finding.factors.any { it.contains("louder") })
    }

    @Test
    fun `genuinely dominant 2G cell is still reported`() {
        val cells = listOf(
            ScannedCell("2G", home, -45, false, 1),
            ScannedCell("4G", home, -100, true, 2),
            ScannedCell("4G", home, -104, false, 3)
        )
        val finding = NetworkScanAnalysis.analyse(cells, home, "4G", -100)
        assertTrue(finding.factors.any { it.contains("louder") })
    }

    @Test
    fun `reported LTE RSSI is preferred over the RSRP estimate`() {
        val lte = ScannedCell("4G", home, -100, true, 2, rssiDbm = -60)
        assertEquals(-60, NetworkScanAnalysis.rssiEquivalentDbm(lte))
        assertEquals(-100 + NetworkScanAnalysis.RSRP_TO_RSSI_OFFSET_DB,
            NetworkScanAnalysis.rssiEquivalentDbm(lte.copy(rssiDbm = null)))
        assertEquals(-70, NetworkScanAnalysis.rssiEquivalentDbm(ScannedCell("2G", home, -70, false)))
    }

    // ---- Null integrity ----

    @Test
    fun `null integrity with a strong cipher raises its own finding`() {
        val a = ModemSecurityEvents.assess(AlgorithmUpdate("PS_SIGNALLING_LTE", "EEA2", "EIA0", false), false)
        assertEquals(ThreatLevel.MEDIUM, a.severity)
        assertTrue(a.factors.contains("No integrity protection"))
        val c = ModemSecurityEvents.assess(AlgorithmUpdate("NAS_SIGNALLING_5G", "NEA2", "NIA0", false), true)
        assertEquals(ThreatLevel.HIGH, c.severity)
    }

    @Test
    fun `null integrity on an emergency connection is expected`() {
        val a = ModemSecurityEvents.assess(AlgorithmUpdate("PS_SIGNALLING_LTE", "EEA2", "EIA0", true), false)
        assertNull(a.severity)
    }

    @Test
    fun `strong cipher with real integrity stays silent`() {
        val a = ModemSecurityEvents.assess(AlgorithmUpdate("PS_SIGNALLING_LTE", "EEA2", "EIA2", false), false)
        assertNull(a.severity)
    }

    // ---- CellularIdentifier fallback table (AOSP CellularIdentifier.aidl) ----

    @Test
    fun `identifier fallback table matches the HAL numbering`() {
        assertEquals(
            mapOf(0 to "UNKNOWN", 1 to "IMSI", 2 to "IMEI", 3 to "SUCI"),
            ModemSecurityEvents.FALLBACK_IDENTIFIER_NAMES
        )
    }
}
