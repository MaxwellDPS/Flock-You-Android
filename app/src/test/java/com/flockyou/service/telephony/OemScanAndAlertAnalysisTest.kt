package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OemScanAndAlertAnalysisTest {

    private val home = "310260"

    private fun cell(gen: String, plmn: String?, dbm: Int?, registered: Boolean = false, id: Long? = null) =
        ScannedCell(gen, plmn, dbm, registered, id)

    // ---- network scan ----

    @Test
    fun `test PLMN detection`() {
        assertTrue(NetworkScanAnalysis.isTestPlmn("00101"))
        assertTrue(NetworkScanAnalysis.isTestPlmn("001001"))
        assertTrue(NetworkScanAnalysis.isTestPlmn("99999"))
        assertFalse(NetworkScanAnalysis.isTestPlmn("310260"))
        assertFalse(NetworkScanAnalysis.isTestPlmn(null))
        assertFalse(NetworkScanAnalysis.isTestPlmn("001"))
    }

    @Test
    fun `empty scan adds nothing`() {
        assertNull(NetworkScanAnalysis.analyse(emptyList(), home, "4G", -60).severity)
    }

    @Test
    fun `healthy neighbourhood adds nothing`() {
        val cells = listOf(
            cell("4G", home, -85, registered = true, id = 1),
            cell("4G", home, -95, id = 2),
            cell("4G", home, -101, id = 3),
            cell("5G", home, -99, id = 4),
            cell("4G", "310410", -97, id = 5)
        )
        val finding = NetworkScanAnalysis.analyse(cells, home, "4G", -85)
        assertNull(finding.severity)
        assertTrue(finding.factors.isEmpty())
    }

    @Test
    fun `test network on air is high`() {
        val cells = listOf(cell("4G", home, -85, id = 1), cell("4G", home, -90, id = 2), cell("2G", "00101", -55, id = 9))
        val finding = NetworkScanAnalysis.analyse(cells, home, "4G", -85)
        assertEquals(ThreatLevel.HIGH, finding.severity)
    }

    @Test
    fun `strong lone serving cell is a single low factor`() {
        val cells = listOf(cell("4G", home, -55, registered = true, id = 1), cell("4G", "310410", -100, id = 2))
        val finding = NetworkScanAnalysis.analyse(cells, home, "4G", -55)
        assertEquals(ThreatLevel.LOW, finding.severity)
        assertEquals(1, finding.factors.size)
    }

    @Test
    fun `weak lone serving cell is just poor coverage`() {
        val cells = listOf(cell("4G", home, -112, registered = true, id = 1))
        assertNull(NetworkScanAnalysis.analyse(cells, home, "4G", -112).severity)
    }

    @Test
    fun `loud 2G cell over quiet LTE plus lone cell is medium`() {
        val cells = listOf(
            cell("2G", home, -50, registered = true, id = 1),
            cell("4G", "310410", -98, id = 2)
        )
        val finding = NetworkScanAnalysis.analyse(cells, home, "2G", -50)
        assertEquals(ThreatLevel.MEDIUM, finding.severity)
        assertEquals(2, finding.factors.size)
    }

    @Test
    fun `serving network missing from the scan is a factor`() {
        val cells = listOf(cell("4G", "310410", -90, id = 1), cell("4G", "311480", -95, id = 2))
        val finding = NetworkScanAnalysis.analyse(cells, home, "4G", -90)
        assertTrue(finding.factors.any { it.contains("not found") })
    }

    @Test
    fun `describe lists strongest first and truncates`() {
        val cells = (1..15).map { cell("4G", home, -60 - it, id = it.toLong()) }
        val text = NetworkScanAnalysis.describe(cells, limit = 3)
        assertTrue(text.lines().first().contains("-61 dBm"))
        assertTrue(text.contains("12 more"))
    }

    // ---- emergency alerts ----

    private fun alert(plmn: String? = home, category: Int? = 4371, body: String? = "Flash flood warning in this area until 6 PM.") =
        ReceivedAlert(id = 1, plmn = plmn, serviceCategory = category, body = body, receivedTimeMs = 0)

    private fun assess(
        alert: ReceivedAlert,
        serving: String? = home,
        is2g: Boolean = false,
        trusted: Boolean? = true,
        corroboratedBy: String? = null
    ) = EmergencyAlertAnalysis.assess(alert, serving, home, is2g, trusted, corroboratedBy)

    @Test
    fun `ordinary alert on the normal network is ignored`() {
        val a = assess(alert())
        assertNull(a.severity)
        assertEquals(0, a.score)
    }

    @Test
    fun `alert with unknown network details is ignored`() {
        assertNull(assess(alert(plmn = null, category = null, body = null), serving = null, trusted = null).severity)
    }

    @Test
    fun `single weak signal does not alert`() {
        assertNull(assess(alert(), is2g = true).severity)
        assertNull(assess(alert(body = "Info: https://example.com/alert")).severity)
        assertNull(assess(alert(category = 4370)).severity)
    }

    @Test
    fun `network mismatch alone is low`() {
        assertEquals(ThreatLevel.LOW, assess(alert(plmn = "310410")).severity)
    }

    @Test
    fun `alert from the home network while roaming is not a mismatch`() {
        assertNull(assess(alert(plmn = home), serving = "310410").severity)
    }

    @Test
    fun `alert following a cellular anomaly on an unknown cell is medium`() {
        val a = assess(alert(), trusted = false, corroboratedBy = "Encryption Downgrade")
        assertEquals(ThreatLevel.MEDIUM, a.severity)
    }

    @Test
    fun `stacked signals reach high`() {
        val a = assess(
            alert(plmn = "00101", body = "Call +1 555 010 9999 now"),
            is2g = true, trusted = false, corroboratedBy = "Encryption Downgrade"
        )
        assertEquals(ThreatLevel.HIGH, a.severity)
        assertTrue(a.factors.size >= 4)
    }
}
