package com.flockyou.service

import android.util.Log
import com.flockyou.config.OemFeatureFlags
import com.flockyou.shannon.ShannonCapabilityDetector
import com.flockyou.shannon.ShannonSwitchPolicy

/**
 * The user's "Modem diagnostics (Shannon)" switch in the `:scanning` process.
 *
 * The switch is `DetectionSettings.enableShannonDiagnostics`; the detection settings
 * collector (ServiceSettingsCollectors.kt) hands every change to [applyShannonUserSwitch].
 * Start and stop themselves are `startShannonDiagMonitoring` / `stopShannonDiagMonitoring`
 * (SubsystemManager.kt), which ask [ShannonSwitchPolicy] whether the monitor may run.
 */

private const val TAG = "ScanningService"

/**
 * True between a start that was allowed to run and the next stop. The status collector
 * ignores monitor emissions while it is false, so a late one cannot replace "Off".
 */
@Volatile
internal var shannonSessionWanted = false

/**
 * Record the switch and bring the running monitor in line with it. Stops the session (SDM
 * stop sequence, node closed) when switched off and starts it again when switched on, both
 * while cellular monitoring stays on. No-op when nothing changed.
 */
internal fun ScanningService.applyShannonUserSwitch(enabled: Boolean) {
    val previous = ScanningServiceState.shannonUserEnabled
    ScanningServiceState.shannonUserEnabled = enabled
    if (!OemFeatureFlags.SHANNON_DIAG_ENABLED || previous == enabled) return
    // Not scanning: startScanning() reads the recorded switch when it starts the monitor
    if (!ScanningServiceState.isScanning.value) {
        if (!enabled) shannonDiagMonitor?.releaseModemLogDaemon()
        return
    }
    Log.i(TAG, "Modem diagnostics (Shannon) switched ${if (enabled) "on" else "off"} in settings")
    if (enabled) startShannonDiagMonitoring() else stopShannonDiagMonitoring()
}

/**
 * The generic subsystem status (ServiceFlags.shannonDiagStatus) while the monitor is not
 * started for [decision]. A switch the user turned off is [SubsystemStatus.Disabled] ("Off"),
 * never an error; a modem or node this build cannot use keeps the error it had before.
 */
internal fun shannonSubsystemStatusFor(
    decision: ShannonSwitchPolicy.Decision,
    capability: ShannonCapabilityDetector.ShannonStatus
): SubsystemStatus = when (decision) {
    ShannonSwitchPolicy.Decision.RUN -> SubsystemStatus.Active
    ShannonSwitchPolicy.Decision.USER_OFF -> SubsystemStatus.Disabled
    ShannonSwitchPolicy.Decision.FEATURE_DISABLED,
    ShannonSwitchPolicy.Decision.CELLULAR_OFF,
    ShannonSwitchPolicy.Decision.SETTINGS_PENDING -> SubsystemStatus.Idle
    ShannonSwitchPolicy.Decision.NO_SHANNON_MODEM,
    ShannonSwitchPolicy.Decision.NODE_UNAVAILABLE ->
        SubsystemStatus.Error(-1, "Shannon: ${capability.displayName}")
}
