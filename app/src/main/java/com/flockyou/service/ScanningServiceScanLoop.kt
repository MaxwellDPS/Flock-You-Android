package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.service.ScanningService.Companion.bleStatus
import com.flockyou.service.ScanningService.Companion.currentBatteryMode
import com.flockyou.service.ScanningService.Companion.currentSettings
import com.flockyou.service.ScanningService.Companion.isDatabaseAvailable
import kotlinx.coroutines.*

/**
 * The core scan loop of [ScanningService], extracted for file-size management.
 *
 * `startScanning()` / `stopScanning()` stay in the class (`@Synchronized` on the service
 * instance) and own `scanJob`; this only builds the loop coroutine.
 */

private const val TAG = "ScanningService"

/**
 * Launch the continuous scan loop on `serviceScope`: BLE burst pattern (scan, then cooldown),
 * heartbeat, location registration keep-alive, inactive / seen-device cleanup, notification
 * and IPC refresh. Runs until the returned job is cancelled.
 */
internal fun ScanningService.launchScanLoop(): Job = serviceScope.launch {
    var scanCycleCount = 0
    var consecutiveBleErrors = 0

    while (isActive) {
        val scanConfig = currentSettings.value // Re-read in case settings changed

        // Get battery-adaptive multipliers
        val (batteryIntervalMultiplier, batteryDurationMultiplier) = getBatteryMultipliers()
        val batteryMode = currentBatteryMode.value

        // Boost mode reduces intervals by ~40% for faster detection on Android Auto
        // Battery mode adjusts based on battery level (higher multiplier = longer intervals)
        // Boost takes priority over battery mode
        val boostMultiplier = if (isBoostModeActive) 0.6f else 1.0f

        // Combine boost and battery multipliers:
        // - For duration: boost reduces, battery mode may also reduce (0.5x-1.2x)
        // - For intervals: boost reduces, battery mode increases (0.7x-2.5x)
        val effectiveDurationMultiplier = boostMultiplier * batteryDurationMultiplier
        val effectiveIntervalMultiplier = if (isBoostModeActive) boostMultiplier else batteryIntervalMultiplier

        // Privileged (system/OEM) builds are not subject to the BLE duty-cycle the
        // burst pattern works around: scan longer with a minimal gap. Only ever
        // lengthens the scan / shortens the gap, so detection coverage never drops.
        val continuousBle = scannerModeHelper.privilegeMode.hasContinuousBleScan
        val baseBleScanDuration = if (continuousBle) {
            maxOf(scanConfig.bleScanDuration, scannerModeHelper.getRecommendedBleScanDuration())
        } else scanConfig.bleScanDuration
        val baseBleCooldown = if (continuousBle) {
            minOf(scanConfig.bleCooldown, scannerModeHelper.getRecommendedBleCooldown())
        } else scanConfig.bleCooldown

        // Apply multipliers to BLE scan duration
        val effectiveBleScanDuration = (baseBleScanDuration * effectiveDurationMultiplier).toLong()
            .coerceAtLeast(5_000L) // Minimum 5 seconds

        // Apply multipliers to BLE cooldown
        val effectiveBleCooldown = (baseBleCooldown * effectiveIntervalMultiplier).toLong()
            .coerceAtLeast(if (continuousBle) 1_000L else 2_000L)

        if (isBoostModeActive) {
            Log.d(TAG, "Boost mode active - using ${effectiveBleScanDuration}ms scan, ${effectiveBleCooldown}ms cooldown")
        } else if (batteryMode != com.flockyou.data.BatteryAdaptiveMode.BALANCED) {
            Log.d(TAG, "Battery mode: ${batteryMode.displayName} (${currentBatteryPercent}%) - " +
                    "${effectiveBleScanDuration}ms scan, ${effectiveBleCooldown}ms cooldown")
        }

        // Refresh wake lock to prevent timeout
        acquireWakeLock()

        try {
            // === HEARTBEAT ===
            // Send heartbeat every cycle to prove we're alive
            ServiceRestartReceiver.recordHeartbeat(this@launchScanLoop)

            // === BLE BURST SCAN ===
            if (scanConfig.enableBle) {
                try {
                    try {
                        startBleScan(scanConfig.aggressiveBleMode)
                        delay(effectiveBleScanDuration)
                    } finally {
                        // Also on cancellation/error: never leave a scan running
                        stopBleScan()
                    }
                    consecutiveBleErrors = 0 // Reset on success

                    // Thermal cooldown period
                    Log.d(TAG, "BLE cooldown: ${effectiveBleCooldown}ms")
                    delay(effectiveBleCooldown)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    consecutiveBleErrors++
                    Log.e(TAG, "BLE scan error (consecutive: $consecutiveBleErrors)", e)
                    logError("BLE", -1, "Scan error: ${e.message}", recoverable = true)

                    if (consecutiveBleErrors >= 3) {
                        Log.w(TAG, "Too many BLE errors, pausing BLE for this cycle")
                        bleStatus.value = SubsystemStatus.Error(-1, "Paused due to errors")
                        delay(effectiveBleCooldown * 2) // Extended cooldown
                    } else {
                        // Always pace the loop: an immediate failure must not spin
                        delay(effectiveBleCooldown)
                    }
                }
            } else {
                // BLE disabled: nothing above suspends, so pace the cycle on the
                // configured WiFi scan interval instead of spinning flat out.
                val wifiInterval = (scanConfig.wifiScanInterval * effectiveIntervalMultiplier).toLong()
                    .coerceAtLeast(5_000L)
                delay(wifiInterval)
            }

            // WiFi scans are requested by wifiScanController on its own loop.

            // Keep the location update request registered (no-op when it already is)
            try {
                locationUpdates.ensureStarted()
            } catch (e: Exception) {
                Log.e(TAG, "Location update error", e)
            }

            // Mark old detections as inactive
            try {
                val inactiveThreshold = System.currentTimeMillis() - scanConfig.inactiveTimeout
                if (isDatabaseAvailable.value) {
                    repository.markOldInactive(inactiveThreshold)
                }
                ephemeralRepository.markOldInactive(inactiveThreshold)
                // Retention period also applies to in-memory detections (ServiceDataPurge.kt)
                enforceEphemeralRetention()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error marking old detections inactive", e)
            }

            // Clean up old seen devices
            if (scanConfig.trackSeenDevices) {
                try {
                    cleanupSeenDevices(scanConfig.seenDeviceTimeout)
                } catch (e: Exception) {
                    Log.e(TAG, "Error cleaning up seen devices", e)
                }
            }

            // Update notification with status
            try {
                val statusText = buildStatusText()
                updateNotification(statusText)
            } catch (e: Exception) {
                Log.e(TAG, "Error updating notification", e)
            }

            // Broadcast all data to IPC clients every scan cycle
            try {
                broadcastAllDataToClients()
            } catch (e: Exception) {
                Log.e(TAG, "Error broadcasting to IPC clients", e)
            }

            scanCycleCount++

            // Every 10 cycles, re-schedule the watchdog to ensure it stays active
            if (scanCycleCount % 10 == 0) {
                ServiceRestartReceiver.scheduleWatchdog(this@launchScanLoop)
                Log.d(TAG, "Completed $scanCycleCount scan cycles")
            }

        } catch (e: CancellationException) {
            // Never swallow cancellation - stopScanning() relies on it to end the loop
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Scanning error", e)
            logError("Scanner", -1, "Scan cycle error: ${e.message}", recoverable = true)
            // Don't let any error kill the loop - just continue to next cycle
            delay(1000) // Brief pause before retrying
        }
    }
}
