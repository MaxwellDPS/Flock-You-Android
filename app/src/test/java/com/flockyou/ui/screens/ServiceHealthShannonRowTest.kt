package com.flockyou.ui.screens

import com.flockyou.service.SubsystemStatus
import com.flockyou.shannon.ShannonStatusReport
import com.flockyou.ui.components.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceHealthShannonRowTest {

    private fun inputs(report: ShannonStatusReport?) = HealthSensorInputs(
        detectorHealth = emptyMap(),
        bleStatus = SubsystemStatus.Active,
        wifiStatus = SubsystemStatus.Active,
        locationStatus = SubsystemStatus.Active,
        cellularStatus = SubsystemStatus.Active,
        satelliteStatus = SubsystemStatus.Active,
        gnssMonitorStatus = SubsystemStatus.Active,
        shannonDiagStatus = SubsystemStatus.Idle,
        shannonReport = report
    )

    private val noOptional = HealthSensorFeatures(ultrasonic = false, rf = false, shannon = false, oemBuild = false)

    @Test
    fun `feature disabled report is shown in a neutral tone and not counted`() {
        val rows = healthSensorRows(inputs(ShannonStatusReport(ShannonStatusReport.State.FEATURE_DISABLED)), noOptional)
        val row = rows.single { it.key == "shannon" }
        assertEquals("Not available on this build", row.statusWord)
        assertEquals(StatusTone.INACTIVE, row.tone)
        assertFalse(row.countsInSummary)
        val counted = rows.count { it.countsInSummary }
        assertTrue(healthSummaryTitle(rows).endsWith("of $counted sensors running"))
    }

    @Test
    fun `problem states keep their label and detail and need attention`() {
        val row = shannonReportRow(
            ShannonStatusReport(ShannonStatusReport.State.NO_DATA, "no frames for 30 s"),
            SubsystemStatus.Idle
        )
        assertEquals("No data from modem", row.statusWord)
        assertEquals("no frames for 30 s", row.detail)
        assertEquals(StatusTone.ERROR, row.tone)
        assertTrue(row.needsAttention)
    }

    @Test
    fun `active report counts as running`() {
        val row = shannonReportRow(ShannonStatusReport(ShannonStatusReport.State.ACTIVE), SubsystemStatus.Active)
        assertEquals("Active", row.statusWord)
        assertTrue(row.running)
        assertTrue(row.countsInSummary)
    }

    @Test
    fun `without a report the old subsystem row rules apply`() {
        val rows = healthSensorRows(inputs(null), noOptional)
        assertFalse(rows.any { it.key == "shannon" })
    }
}
