package com.flockyou.shannon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShannonStatusReportTest {

    @Test
    fun `every state survives the IPC string, with and without a detail`() {
        for (state in ShannonStatusReport.State.values()) {
            val bare = ShannonStatusReport(state)
            assertEquals(bare, ShannonStatusReport.fromIpcString(bare.toIpcString()))
            val detailed = ShannonStatusReport(state, "invented reason for ${state.name}")
            assertEquals(detailed, ShannonStatusReport.fromIpcString(detailed.toIpcString()))
        }
    }

    @Test
    fun `a detail containing the separator and colons is kept whole`() {
        val report = ShannonStatusReport(
            ShannonStatusReport.State.RECONNECTING,
            "read failed: EIO (I/O error) | retrying: 5s"
        )
        assertEquals(report, ShannonStatusReport.fromIpcString(report.toIpcString()))
    }

    @Test
    fun `blank detail is sent as no detail`() {
        assertEquals("NO_DATA", ShannonStatusReport(ShannonStatusReport.State.NO_DATA, "  ").toIpcString())
        assertEquals(
            ShannonStatusReport(ShannonStatusReport.State.NO_DATA),
            ShannonStatusReport.fromIpcString("NO_DATA|")
        )
    }

    @Test
    fun `missing or unknown values are not a status`() {
        assertNull(ShannonStatusReport.fromIpcString(null))
        assertNull(ShannonStatusReport.fromIpcString(""))
        assertNull(ShannonStatusReport.fromIpcString("SOMETHING_ELSE|text"))
        assertNull(ShannonStatusReport.fromIpcString("Idle"))
    }

    @Test
    fun `flag off is not available on this build and not a problem`() {
        val report = ShannonStatusReport.initial(featureEnabled = false)
        assertEquals(ShannonStatusReport.State.FEATURE_DISABLED, report.state)
        assertEquals("Not available on this build", report.state.label)
        assertEquals(ShannonStatusReport.Tone.NEUTRAL, report.state.tone)
        assertEquals(report, ShannonStatusReport.stopped(featureEnabled = false, cellularEnabled = true))
        assertEquals(report, ShannonStatusReport.stopped(featureEnabled = false, cellularEnabled = false))
        assertEquals(
            report,
            ShannonStatusReport.fromCapability(ShannonCapabilityDetector.ShannonStatus.FEATURE_DISABLED)
        )
    }

    @Test
    fun `flag on starts idle and names cellular off`() {
        assertEquals(ShannonStatusReport.State.IDLE, ShannonStatusReport.initial(featureEnabled = true).state)
        assertEquals(
            ShannonStatusReport.State.CELLULAR_OFF,
            ShannonStatusReport.stopped(featureEnabled = true, cellularEnabled = false).state
        )
        assertEquals(
            ShannonStatusReport.State.IDLE,
            ShannonStatusReport.stopped(featureEnabled = true, cellularEnabled = true).state
        )
    }

    @Test
    fun `capability results map to their own states`() {
        fun state(c: ShannonCapabilityDetector.ShannonStatus) = ShannonStatusReport.fromCapability(c).state
        assertEquals(ShannonStatusReport.State.NO_SHANNON_MODEM, state(ShannonCapabilityDetector.ShannonStatus.NO_SHANNON_MODEM))
        assertEquals(ShannonStatusReport.State.NO_DEVICE_NODE, state(ShannonCapabilityDetector.ShannonStatus.NO_DEVICE_NODE))
        assertEquals(ShannonStatusReport.State.ACCESS_DENIED, state(ShannonCapabilityDetector.ShannonStatus.ACCESS_DENIED))
        assertEquals(ShannonStatusReport.State.STARTING, state(ShannonCapabilityDetector.ShannonStatus.AVAILABLE))
    }

    @Test
    fun `monitor states map with their reason`() {
        val noData = ShannonStatusReport.fromMonitor(ShannonDiagStatus.NO_DATA, "invented: modem silent")
        assertEquals(ShannonStatusReport.State.NO_DATA, noData.state)
        assertEquals("No data from modem", noData.state.label)
        assertEquals("invented: modem silent", noData.detail)
        assertEquals(ShannonStatusReport.Tone.PROBLEM, noData.state.tone)

        // The monitor's own open of the node was refused
        assertEquals(
            ShannonStatusReport.State.ACCESS_DENIED,
            ShannonStatusReport.fromMonitor(ShannonDiagStatus.UNAVAILABLE, "invented: permission denied").state
        )
        assertEquals(ShannonStatusReport.State.NO_WRITE_ACCESS, ShannonStatusReport.fromMonitor(ShannonDiagStatus.NO_WRITE_ACCESS, null).state)
        assertEquals(ShannonStatusReport.State.RECONNECTING, ShannonStatusReport.fromMonitor(ShannonDiagStatus.RECONNECTING, null).state)
        assertEquals(ShannonStatusReport.State.READ_ONLY, ShannonStatusReport.fromMonitor(ShannonDiagStatus.READ_ONLY, null).state)
        assertEquals(ShannonStatusReport.State.ERROR, ShannonStatusReport.fromMonitor(ShannonDiagStatus.ERROR, null).state)
        val active = ShannonStatusReport.fromMonitor(ShannonDiagStatus.ACTIVE, null)
        assertEquals(ShannonStatusReport.State.ACTIVE, active.state)
        assertEquals(ShannonStatusReport.Tone.ACTIVE, active.state.tone)
        assertNull(active.detail)
    }
}
