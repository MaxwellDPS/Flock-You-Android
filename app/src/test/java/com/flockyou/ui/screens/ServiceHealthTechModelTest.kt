package com.flockyou.ui.screens

import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.ScanStatistics
import com.flockyou.service.ScanStatus
import com.flockyou.service.SeenDevice
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.TechContract.assertLine
import com.flockyou.ui.TechContract.assertRows
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row the advanced Service health technical details showed as key/value rows is still in the groups. */
class ServiceHealthTechModelTest {

    private val now = 1_700_000_000_000L
    private fun t(ms: Long) = UiTimeFormat.format(ms, "HH:mm:ss")

    private val scanner = ScannerThreadingMonitor.ScannerThreadState(
        scannerId = "ble_scanner",
        activeThreadCount = 2,
        activeJobCount = 1,
        totalJobsStarted = 40,
        currentQueueDepth = 3,
        maxQueueDepth = 9,
        avgExecutionTimeMs = 15.6,
        maxExecutionTimeMs = 80,
        minExecutionTimeMs = 4,
        executionsPerMinute = 2.25,
        successRate = 0.75,
        totalExecutions = 120,
        totalSuccesses = 90,
        totalFailures = 30,
        totalItemsProcessed = 900,
        lastExecutionTime = now - 5_000,
        lastErrorTime = now - 9_000,
        lastErrorMessage = "GATT busy",
        recentErrors = listOf(ScannerThreadingMonitor.ErrorRecord(now - 9_000, "IllegalState", "GATT busy")),
        isStalled = true,
        stalledDurationMs = 125_000,
        threadNames = listOf("ble-1", "ble-2"),
        activeJobs = listOf(ScannerThreadingMonitor.ActiveJobRecord("j1", "scan", now - 2_000)),
        recentExecutions = listOf(
            ScannerThreadingMonitor.ExecutionRecord(now - 6_000, 12, true, 7),
            ScannerThreadingMonitor.ExecutionRecord(now - 3_000, 40, false, 0)
        )
    )

    private val sys = ScannerThreadingMonitor.SystemThreadingState(
        timestamp = now - 1_000,
        totalActiveThreads = 5,
        totalActiveJobs = 2,
        processThreadCount = 61,
        averageSuccessRate = 0.934,
        totalExecutionsPerMinute = 12.4,
        heapUsedMb = 120,
        heapMaxMb = 512,
        nativeHeapMb = 64,
        ipcMessagesSentPerMinute = 30.0,
        ipcMessagesReceivedPerMinute = 4.5,
        ipcAverageLatencyMs = 1.25,
        ipcConnectedClients = 2,
        stalledScanners = listOf("ble_scanner"),
        healthScore = 72.5f
    )

    private val alert = ScannerThreadingMonitor.ThreadingAlert(
        ScannerThreadingMonitor.AlertSeverity.WARNING, "ble_scanner", "Slow scans", "Average over 50 ms", now - 4_000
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
        threadingScannerStates = mapOf("ble_scanner" to scanner),
        threadingAlerts = listOf(alert),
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
                "Threads" to "61 · 1 stalled",
                "Heap" to "120 / 512 MB · native 64 MB",
                "Shannon" to shannonStatusPresentation(SubsystemStatus.Idle, false).oneLine(),
                "GNSS monitor" to SubsystemStatus.Paused("device idle").presentation().oneLine(),
                "IPC clients" to "2 · sent 30.0/min · received 4.5/min · 1.3 ms",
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
                // Threading
                "Health score" to "72%",
                "Active jobs" to "2",
                "Executions / min" to "12",
                "Average success" to "93%",
                "Active scanner threads" to "5",
                "Stalled scanners" to "ble_scanner",
                "Sampled at" to t(now - 1_000),
                // Alert (advanced adds the scanner id)
                "Warning · Slow scans" to "${t(now - 4_000)} · ble_scanner · Average over 50 ms",
                // Scanner summary
                "Ble Scanner" to "Stalled · 120 runs (2.3/min) · 75% ok · 15 ms",
                // Scanner details
                "Scanner id" to "ble_scanner",
                "Active threads / jobs" to "2 / 1",
                "Jobs started" to "40",
                "Queue depth (now / max)" to "3 / 9",
                "Execution ms (min / avg / max)" to "4 / 15 / 80",
                "Successes / failures / items" to "90 / 30 / 900",
                "Last execution" to t(now - 5_000),
                "Last error at" to t(now - 9_000),
                "Last error" to "GATT busy",
                "Stalled for" to healthDuration(125_000),
                "Thread names" to "ble-1, ble-2",
                "Active jobs" to "1",
                "Recent executions" to "2"
            )
        )
        // The threading block's own "Threads" row (the count alone) is the first figure of the "Threads" tile
        assertTrue(g.entries().any { it.first == "Threads" && it.second.startsWith("61 ·") })
        // Numbered rows are lines of their list, in order
        assertLine(g, "Recent errors", 0, "${t(now - 9_000)} · IllegalState · GATT busy")
        assertLine(g, "Running jobs", 0, "scan · started ${t(now - 2_000)} · id j1")
        assertLine(g, "Execution log", 0, "${t(now - 6_000)} · 12 ms · ok · 7 items")
        assertLine(g, "Execution log", 1, "${t(now - 3_000)} · 40 ms · failed · 0 items")
    }

    @Test
    fun `connected process, no threading yet`() {
        val g = groups(bound = true, h = health.copy(threadingSystemState = null, threadingScannerStates = emptyMap()))
        assertRows(g, listOf("Process" to ":scanning · connected", "Threading" to "Start scanning to see threading metrics"))
        assertTrue(g.none { it.title == "Memory and IPC" })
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
        assertTrue(blocks.filterIsInstance<TechBlock.Gauge>().any { it.label == "Health score" })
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
