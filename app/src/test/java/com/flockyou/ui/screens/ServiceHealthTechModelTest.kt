package com.flockyou.ui.screens

import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.ScanStatistics
import com.flockyou.service.ScanStatus
import com.flockyou.service.SeenDevice
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.TechContract.assertRows
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row the advanced Service health technical details showed as key/value rows is still in the groups. */
class ServiceHealthTechModelTest {

    private val now = 1_700_000_000_000L
    private fun t(ms: Long) = UiTimeFormat.format(ms, "HH:mm:ss")

    private val sys = ScannerThreadingMonitor.SystemThreadingState(
        timestamp = now - 1_000,
        processThreadCount = 61,
        heapUsedMb = 120,
        heapMaxMb = 512,
        nativeHeapMb = 64,
        ipcConnectedClients = 2
    )

    private val health = ServiceHealthUiState(
        isScanning = true,
        scanStatus = ScanStatus.Error("radio off", recoverable = true),
        detectorHealth = mapOf(
            "ble" to DetectorHealthStatus("ble", restartCount = 2, lastRestartTime = now - 60_000),
            "wifi" to DetectorHealthStatus("wifi", restartCount = 1, lastRestartTime = now - 120_000)
        ),
        scanStats = ScanStatistics(
            detectionsCreated = 17,
            lastBleSuccessTime = now - 10_000,
            lastWifiSuccessTime = null,
            throttledWifiScans = 3,
            wifiScanIntervalMs = 30_000L,
            wifiDeviceIdleSinceMs = now - 300_000
        ),
        threadingSystemState = sys,
        seenBleDevices = listOf(
            SeenDevice("a", null, "BLE", -50, lastSeen = now - 1_000),
            SeenDevice("b", null, "BLE", -60, lastSeen = now - 120_000)
        )
    )

    private val hardware = HardwareState(
        espSnifferStatus = EspSnifferStatus(
            running = true,
            boards = listOf(EspBoardStatus("/dev/usb/1", "ESP32-C6", "1.4.0", "Capturing Wi-Fi", true, 10, 1)),
            zigbeeThreadDevices = 3,
            zigbeeThreadDeviceKeys = listOf("k1")
        ),
        wifiMonitorStatus = SubsystemStatus.Error(7, "daemon gone")
    )
    private val extra = HealthExtraStatus(gnssMonitorStatus = SubsystemStatus.Paused("device idle"))
    private val errors = listOf(HealthErrorItem("e", "ble", "boom", now - 1_000, true, 2, "ble"))

    private fun groups(bound: Boolean = false, h: ServiceHealthUiState = health) = serviceHealthTechGroups(
        h, extra, hardware, HardwareHealthFeatures(wifiMonitor = true, espSniffer = true), bound, errors,
        oemBuild = false, now = now
    )

    @Test
    fun `every advanced row is shown`() {
        val g = groups()
        assertRows(
            g,
            listOf(
                // Service
                "Process" to ":scanning · not connected",
                "Scan status" to "Error · radio off (recoverable)",
                "Scanning active" to "Yes",
                "Watchdog" to "3 restarts · last ${t(now - 60_000)}",
                "Device idle" to "since ${t(now - 300_000)}",
                "Scan loop" to "Wi-Fi ${wifiScanIntervalLabel(30_000L)} · 3 throttled",
                "Threads" to "61",
                "Heap" to "120 / 512 MB · native 64 MB",
                "Shannon" to shannonStatusPresentation(SubsystemStatus.Idle, false).oneLine(),
                "GNSS monitor" to SubsystemStatus.Paused("device idle").presentation().oneLine(),
                "IPC clients" to "2",
                "Errors (24 h)" to "1",
                "Last Bluetooth success" to t(now - 10_000),
                "Last Wi-Fi success" to null,
                "Detections created" to "17",
                // Hardware
                "Raw Wi-Fi capture" to "Error · daemon gone",
                "Wi-Fi monitor status" to SubsystemStatus.Error(7, "daemon gone").toIpcString(),
                "Wi-Fi monitor error code" to "7",
                "USB sniffer boards" to "1 capturing",
                "Sniffer manager" to "Running",
                "Boards" to "1 · 1 capturing",
                "Zigbee / Thread devices" to "3 · 1 keys",
                // Seen devices
                "Bluetooth devices" to "2 total · 1 active",
                "Wi-Fi networks" to "0 total · 0 active",
                "Cell towers" to "0 total · 0 active",
                "Sampled at" to t(now - 1_000)
            )
        )
    }

    @Test
    fun `connected process, nothing sampled yet`() {
        val g = groups(bound = true, h = health.copy(threadingSystemState = null))
        assertRows(g, listOf("Process" to ":scanning · connected", "Process figures" to "Start scanning to see threads, memory and clients"))
        assertTrue(g.flatMap { it.blocks }.none { it is TechBlock.Gauge })
    }

    @Test
    fun `hardware group follows the feature flags`() {
        val none = serviceHealthTechGroups(
            health, extra, hardware, HardwareHealthFeatures(false, false), true, errors, false, now
        )
        assertTrue(none.none { it.title == "Hardware" })
    }

    @Test
    fun `numbers use bands, not rows`() {
        val g = groups()
        val blocks = g.flatMap { it.blocks }
        val heap = blocks.filterIsInstance<TechBlock.Gauge>().single { it.label == "Heap" }
        assertEquals(120f / 512f * 100f, heap.value, 0.01f)
    }

    @Test
    fun `an unreadable thread count is unknown, not a number`() {
        assertEquals("Unknown", threadCountText(sys.copy(processThreadCount = null)))
    }

    @Test
    fun `sniffer summary and board groups keep every advanced row`() {
        val status = hardware.espSnifferStatus.copy(waitingForPermission = true)
        assertRows(
            listOf(snifferSummaryTechGroup(status, boardCount = 1)),
            listOf(
                "Sniffer manager" to "Running",
                "Waiting for USB permission" to "Yes",
                "Boards capturing" to "1 of 1",
                "Zigbee / Thread devices" to "3",
                "Zigbee / Thread keys" to "1"
            )
        )
        assertRows(
            listOf(espBoardTechGroup("/dev/usb/1", "1.4.0", 10, 1)),
            listOf("Port" to "/dev/usb/1", "Firmware" to "1.4.0", "Records received" to "10", "Records dropped" to "1")
        )
    }
}
