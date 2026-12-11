package com.flockyou.service

import android.util.Log
import com.flockyou.data.WifiPattern

/**
 * Start/stop of the joined-network monitor, called from start/stopRogueWifiMonitoring()
 * (SubsystemManager.kt): its findings are reported through the rogue WiFi monitor's anomaly
 * list, so it shares that subsystem's collectors, storage path and settings gate.
 */

private const val TAG = "ScanningService"

internal fun ScanningService.startJoinedNetworkMonitoring() {
    val rogue = rogueWifiMonitor ?: return
    val monitor = joinedNetworkMonitor ?: JoinedNetworkMonitor(
        applicationContext,
        rogue,
        privileged = scannerModeHelper.privilegeMode.isPrivileged
    ).also { joinedNetworkMonitor = it }
    // The settings collectors may have emitted before the monitor existed
    monitor.setWritesHeld(storagePrivacyAssumed)
    monitor.setEphemeralMode(currentPrivacySettings.ephemeralModeEnabled)
    monitor.enabled = WifiPattern.JOINED_NETWORK_MITM in currentDetectionSettings.enabledWifiPatterns
    monitor.start()
    Log.d(TAG, "Joined-network monitoring started")
}

internal fun ScanningService.stopJoinedNetworkMonitoring() {
    joinedNetworkMonitor?.stop()
}
