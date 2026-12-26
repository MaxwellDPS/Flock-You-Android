package com.flockyou.ui.components.sensor

import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.TechContract.assertRows
import com.flockyou.ui.components.RawField
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row the "Sensor diagnostics" section and the Hardware card summary showed is still in the groups. */
class SensorDiagnosticsTechModelTest {

    private val now = 1_700_000_000_000L

    private val health = DetectorHealthStatus(
        name = DetectorHealthStatus.DETECTOR_ROGUE_WIFI,
        isRunning = true,
        lastSuccessfulScan = now - 30_000,
        consecutiveFailures = 1,
        lastError = "Scan throttled",
        lastErrorTime = now - 90_000,
        restartCount = 2,
        isHealthy = false,
        lastRestartTime = now - 100_000
    )

    @Test
    fun `every diagnostics row is shown`() {
        val groups = sensorDiagnosticsTechGroups(
            SubsystemStatus.Paused("device idle"), health, listOf(RawField("throttleWindow", "4 scans / 2 min"))
        )
        assertRows(
            groups,
            listOf(
                "Status" to "Paused",
                "Paused because" to "device idle",
                "Running" to "Yes",
                "Healthy" to "No",
                "Last success" to diagnosticsTime(now - 30_000),
                "Consecutive failures" to "1",
                "Restarts" to "2",
                "Last restart" to diagnosticsTime(now - 100_000),
                "Last error" to "Scan throttled",
                "Last error time" to diagnosticsTime(now - 90_000),
                "throttleWindow" to "4 scans / 2 min"
            )
        )
    }

    @Test
    fun `status detail labels`() {
        assertRows(
            sensorDiagnosticsTechGroups(SubsystemStatus.Error(3, "busy"), null, emptyList()),
            listOf("Status" to "Error", "Error" to "busy (code 3)")
        )
        assertRows(
            sensorDiagnosticsTechGroups(SubsystemStatus.PermissionDenied("BLUETOOTH_SCAN"), null, emptyList()),
            listOf("Status" to "Permission needed", "Missing permission" to "BLUETOOTH_SCAN")
        )
        assertTrue(sensorDiagnosticsTechGroups(null, null, emptyList()).isEmpty())
    }

    @Test
    fun `hardware card summary rows`() {
        val status = EspSnifferStatus(
            running = true,
            boards = listOf(EspBoardStatus("/dev/usb/2", "ESP32-S3", "fw", "WiFi 2.4 GHz", true, 5, 0)),
            waitingForPermission = false
        )
        assertRows(
            listOf(sensorHardwareSummaryTechGroup(status)),
            // No "waiting" flag while nothing waits: drawn, it read as waiting next to a running sniffer
            listOf("Sniffer running" to "Yes", "Boards" to "1")
        )
        assertRows(
            listOf(sensorHardwareSummaryTechGroup(status.copy(waitingForPermission = true))),
            listOf("Sniffer running" to "Yes", "Waiting for USB permission" to "Yes", "Boards" to "1")
        )
    }
}
