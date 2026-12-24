package com.flockyou.service

import android.util.Log

// The user's cellular master switch in the scanning service.
//
// ScanConfig.enableCellular is not stored: it is true in every new process. Starting cellular
// monitoring from it ran the monitor for a moment after each service start although the user
// had switched it off (issue #211). The start now waits for the stored switch, as satellite,
// GNSS and RF do.
//
// Fallback: if the stored settings cannot be read, the watchdog (checkAndRestartCriticalJobs,
// every 30 s) finds no cellular job and starts the monitor on the default, so a broken
// settings store does not silently leave IMSI catcher detection off.

private const val TAG = "CellularServiceSwitch"

internal enum class CellularSwitchAction { NONE, START, STOP }

/**
 * What to do with the monitor when the stored switch is read.
 *
 * @param firstRead the stored switch had not been read yet since scanning started
 * @param running cellular monitoring is already running (watchdog fallback, IPC message)
 * @param wasEnabled the value the scan config held before
 */
internal fun cellularSwitchAction(
    scanning: Boolean,
    firstRead: Boolean,
    running: Boolean,
    wasEnabled: Boolean,
    enabled: Boolean
): CellularSwitchAction = when {
    !scanning -> CellularSwitchAction.NONE
    !firstRead && wasEnabled == enabled -> CellularSwitchAction.NONE
    !enabled -> CellularSwitchAction.STOP
    firstRead && running -> CellularSwitchAction.NONE
    else -> CellularSwitchAction.START
}

/** Bring the running monitor in line with the stored switch, already copied to the scan config. */
internal fun ScanningService.applyPersistedCellularSwitch(wasEnabled: Boolean, enabled: Boolean) {
    val action = cellularSwitchAction(
        scanning = ScanningServiceState.isScanning.value,
        firstRead = !cellularSwitchRead,
        running = cellularAnomalyJob?.isActive == true,
        wasEnabled = wasEnabled,
        enabled = enabled
    )
    cellularSwitchRead = true
    when (action) {
        CellularSwitchAction.NONE -> return
        CellularSwitchAction.START -> {
            startCellularMonitoring()
            // Shannon SDM diagnostics (OEM only) after cellular
            startShannonDiagMonitoring()
            // Scanning stopped while this was starting: stopScanning() may have run already
            if (!ScanningServiceState.isScanning.value) {
                stopCellularMonitoring()
                stopShannonDiagMonitoring()
            }
        }
        CellularSwitchAction.STOP -> {
            stopCellularMonitoring()
            stopShannonDiagMonitoring()
            ScanningServiceState.cellularStatus.value = SubsystemStatus.Idle
            broadcastSubsystemStatus()
        }
    }
    Log.i(TAG, "Cellular monitoring: $action from the stored setting")
}
