package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Rows and advanced-mode visual groups of the Flipper "Scanner counters" (MainScreenFlipperStatus.kt) and the FAP
 * install state of the raw Flipper section (FlipperSensorTechnical.kt). Pure; a unit test checks that every row is in
 * the groups.
 */

/** "Scanner counters" rows; the last four only in advanced mode. */
internal fun flipperCounterRows(status: FlipperStatusResponse, advanced: Boolean): List<Pair<String, String>> = buildList {
    add("WiFi scans" to status.wifiScanCount.toString())
    add("Sub-GHz detections" to status.subGhzDetectionCount.toString())
    add("BLE scans" to status.bleScanCount.toString())
    add("NFC detections" to status.nfcDetectionCount.toString())
    if (advanced) {
        add("IR detections" to status.irDetectionCount.toString())
        add("WIPS alerts (device)" to status.wipsAlertCount.toString())
        add("Uptime (raw)" to "${status.uptimeSeconds}s")
        add("Protocol version" to "v${status.protocolVersion}")
    }
}

/** Advanced: what each scanner has done (tile coloured when its radio is ready), then the device facts. */
internal fun flipperCounterTechGroups(status: FlipperStatusResponse): List<TechGroup> {
    val rows = flipperCounterRows(status, advanced = true).toMap()
    fun counter(label: String, ready: Boolean) =
        TechStat(label, rows.getValue(label), if (ready) TechTone.GOOD else TechTone.NEUTRAL)
    return listOf(
        TechGroup(
            "What each scanner has done",
            listOf(
                TechBlock.Stats(
                    listOf(
                        counter("WiFi scans", status.wifiBoardConnected),
                        counter("Sub-GHz detections", status.subGhzReady),
                        counter("BLE scans", status.bleReady),
                        counter("NFC detections", status.nfcReady),
                        counter("IR detections", status.irReady)
                    )
                )
            )
        ),
        TechGroup(
            "Device",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "WIPS alerts (device)",
                            rows.getValue("WIPS alerts (device)"),
                            if (status.wipsAlertCount > 0) TechTone.HIGH else TechTone.NEUTRAL
                        ),
                        TechStat("Uptime (raw)", rows.getValue("Uptime (raw)")),
                        TechStat("Protocol version", rows.getValue("Protocol version"))
                    )
                )
            )
        )
    )
}

/** FAP install rows of the raw Flipper section. */
internal fun flipperInstallRows(isInstalling: Boolean, installProgress: String?): List<Pair<String, String?>> = listOf(
    "FAP installing" to if (isInstalling) "Yes" else "No",
    "FAP install progress" to installProgress
)

internal fun flipperInstallTechGroup(isInstalling: Boolean, installProgress: String?): TechGroup = TechGroup(
    "FAP install",
    listOf(
        TechBlock.Flags(listOf(TechFlag("FAP installing", isInstalling, TechTone.INFO))),
        TechBlock.Stats(listOf(radioStat("FAP install progress", installProgress)))
    )
)
