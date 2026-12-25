package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.cellularDetectionAlerts
import com.flockyou.service.DowngradeReports.Decision
import com.flockyou.service.DowngradeReports.PhysicalId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a change to 2G updates an earlier row and when it is a new one. Identifiers are made up. */
class CellularDowngradeReportsTest {

    private val reports = DowngradeReports()
    private val radio = PhysicalId(11, 62)
    private val signs = setOf(DowngradeSign.NEW_TOWER)

    private fun decide(
        key: String? = "cell-a", level: ThreatLevel = ThreatLevel.HIGH, with: Set<DowngradeSign> = signs,
        at: Long = 1_000L, physicalId: PhysicalId = radio
    ) = reports.decide(key, physicalId, level, with, at)

    @Test
    fun `the same cell with the same or fewer signs is a re-sighting`() {
        assertEquals(Decision.Report, decide(at = 0L))
        reports.reported("cell-a", radio, "row-1", ThreatLevel.HIGH, signs, 0L)
        assertEquals(Decision.Resight("row-1"), decide())
        assertEquals(Decision.Resight("row-1"), decide(level = ThreatLevel.MEDIUM, with = emptySet()))
        assertEquals(Decision.Resight("row-1"), decide(physicalId = PhysicalId(null, null)))
        assertEquals(Decision.Resight("row-1"), decide(at = DowngradeReports.REALERT_MS))
    }

    @Test
    fun `a higher level is a new report and alerts`() {
        reports.reported("cell-a", radio, "row-1", ThreatLevel.MEDIUM, signs, 0L)
        val decision = decide(level = ThreatLevel.HIGH)
        assertEquals(Decision.Report, decision)
        assertTrue(cellularDetectionAlerts(isNew = decision is Decision.Report, level = ThreatLevel.HIGH))
        reports.reported("cell-a", radio, "row-2", ThreatLevel.HIGH, signs, 1_000L)
        assertEquals(Decision.Report, decide(level = ThreatLevel.CRITICAL))
        assertEquals(Decision.Resight("row-2"), decide(level = ThreatLevel.HIGH))
    }

    @Test
    fun `a new sign, another cell, another channel or a day later is a new report`() {
        reports.reported("cell-a", radio, "row-1", ThreatLevel.HIGH, signs, 0L)
        assertEquals(Decision.Report, decide(with = signs + DowngradeSign.NO_NEIGHBOURS))
        assertEquals(Decision.Report, decide(key = "cell-b"))
        assertEquals(Decision.Report, decide(key = null))
        assertEquals(Decision.Report, decide(physicalId = PhysicalId(11, 63)))
        assertEquals(Decision.Report, decide(physicalId = PhysicalId(12, 62)))
        assertEquals(Decision.Report, decide(at = DowngradeReports.REALERT_MS + 1))
    }

    private fun cell(cellId: Long? = 7_002L, lac: Int? = 4100, mcc: String? = "734", mnc: String? = "56") =
        CellularMonitor.CellSnapshot(
            timestamp = 0L, cellId = cellId, lac = lac, tac = null, mcc = mcc, mnc = mnc, signalStrength = -80,
            networkType = android.telephony.TelephonyManager.NETWORK_TYPE_GSM, latitude = null, longitude = null
        )

    @Test
    fun `only a full, real identity makes a key`() {
        assertNotNull(DowngradeReports.cellKey(cell()))
        val without = listOf(
            cell(cellId = null), cell(cellId = 0L), cell(cellId = 65_535L), cell(lac = null), cell(lac = 0),
            cell(lac = 0xFFFE), cell(lac = 0xFFFF), cell(mcc = null), cell(mcc = "000"), cell(mnc = null), cell(mnc = ""),
            cell(cellId = 1L), cell(lac = 1) // typical of test equipment
        )
        without.forEach { assertNull(it.toString(), DowngradeReports.cellKey(it)) }
    }
}
