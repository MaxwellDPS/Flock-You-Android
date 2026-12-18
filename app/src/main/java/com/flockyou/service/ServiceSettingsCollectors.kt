package com.flockyou.service

import android.util.Log
import com.flockyou.config.OemFeatureFlags
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Settings collectors for [ScanningService], extracted for file-size management.
 *
 * One function installs all five collectors, used both by startScanning() and by the
 * watchdog restart path. (The watchdog used to install reduced collectors that only cached
 * the values, so after a restart settings changes no longer reached the detectors.)
 */

private const val TAG = "ScanningService"

/**
 * (Re)install the broadcast / privacy / scan / notification / detection settings collectors.
 *
 * @param isRestart true when the collectors are being re-installed while scanning is already
 *   running (watchdog). The first emission is then treated as an ordinary update: it is
 *   diffed against the values already applied, so nothing is wiped or restarted needlessly.
 */
internal fun ScanningService.startSettingsCollectors(isRestart: Boolean = false) {
    // Cancel any collectors left over from a previous run before launching new ones
    broadcastSettingsJob?.cancel()
    privacySettingsJob?.cancel()
    scanSettingsJob?.cancel()
    notificationSettingsJob?.cancel()
    detectionSettingsJob?.cancel()

    // Storage privacy first: nothing below may store a detection before this is known.
    // At every start of scanning: the collector is cancelled while scanning is stopped, so
    // the value in memory can be stale. (A watchdog restart re-installs running collectors.)
    if (!isRestart) loadStoragePrivacyBeforeScanning()
    // BLE tracker following history: stored sightings back into the handler's ledger
    if (!isRestart) startTrackerSightingPersistence()

    // Custom rules and built-in category switches (ServiceRuleHooks.kt)
    startRuleSettingsCollector()

    // Place profiles: places, learned baselines and the alert-behaviour setting (PlaceBaselineHooks.kt)
    startPlaceBaseline()

    // ESP32 USB sniffer boards follow their own settings store (EspSnifferSubsystem.kt)
    startEspSnifferCollector()
    startAdsbCollector()
    // Screen stays on while a USB radio is attached, so a locked port cannot drop it (UsbRadioScreenHold.kt)
    startUsbRadioScreenHold()
    // Holds the Flipper Zero link of the main process while scanning (FlipperLinkBinding.kt)
    startFlipperLinkCollector()

    // Collect broadcast settings
    broadcastSettingsJob = serviceScope.launch {
        broadcastSettingsRepository.settings.collect { settings ->
            currentBroadcastSettings = settings
        }
    }

    // Collect privacy settings for ephemeral mode, location-optional storage, and ultrasonic opt-in
    privacySettingsJob = serviceScope.launch {
        // One-time settings migrations (single source of truth for the microphone switch,
        // pattern schema markers) must land before the first emission can start a sensor.
        try {
            detectionSettingsRepository.runMigrations()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Detection settings migration failed", e)
        }
        var isFirstEmission = !isRestart
        privacySettingsRepository.settings.collect { settings ->
            val previousSettings = currentPrivacySettings
            currentPrivacySettings = settings

            // What this emission means for storage (StoragePrivacyStartup.kt). The list in
            // memory is dropped only when the mode is really switched, never because scanning
            // (re)started: Stop/Start, the tile and the watchdog's own loop recovery used to
            // wipe it here on the first emission. The one start-up case that needs a clear
            // (mode switched off while scanning was stopped) is handled before scanning
            // starts, in loadStoragePrivacyBeforeScanning().
            val heldBack = storagePrivacyAssumed
            storagePrivacyAssumed = false
            val plan = planPrivacyEmission(
                // After an unreadable start this instance's flag may still be the default
                // while the process ran in ephemeral mode before (processLastEphemeral)
                previousEphemeral = previousSettings.ephemeralModeEnabled || (heldBack && processLastEphemeral),
                ephemeral = settings.ephemeralModeEnabled,
                heldBack = heldBack
            )
            processLastEphemeral = settings.ephemeralModeEnabled
            if (heldBack) {
                // The stored settings could not be read before scanning started and the
                // service ran memory-only to be safe: with the real value here, what was
                // held back goes to the database after all
                cellularMonitor?.persistenceHeld = false
                joinedNetworkMonitor?.setWritesHeld(false)
                if (plan.storeHeldBack) storeHeldBackDetections()
                restoreTrackerSightings() // skipped at start while the setting was unknown
            }
            if (plan.dropMemory) {
                dropEphemeralSessionMemory(leavingEphemeral = !settings.ephemeralModeEnabled)
                Log.d(TAG, "Ephemeral mode ${if (settings.ephemeralModeEnabled) "active - in-memory storage only" else "disabled - in-memory data cleared"}")
                broadcastEphemeralDetections(force = true)
            }
            // Turned on while running: the app deletes the stored history when it writes the
            // setting, but a detection this process was storing at that moment lands after
            // that delete. Delete again from here, now that this process stores in memory.
            if (plan.purgeStored) {
                purgeStoredDetectionsForEphemeral()
                captureController?.onEphemeralModeEnabled()
                // Learned-place observations not yet written are dropped at the next flush
                placeBaselineEngine.clearPending()
            }

            // Update cellular monitor ephemeral mode
            cellularMonitor?.setEphemeralMode(settings.ephemeralModeEnabled)
            // Positions already held for the detail screen's track go when the setting is switched off
            if (!settings.storeLocationWithDetections) sightingLog.dropLocations()
            cellularMonitor?.storeLocation = settings.storeLocationWithDetections // stored sightings, towers and events keep the position only then
            joinedNetworkMonitor?.setEphemeralMode(settings.ephemeralModeEnabled)
            // The monitor may never have been created (rogue-WiFi monitoring off)
            if (settings.ephemeralModeEnabled && joinedNetworkMonitor == null) deleteJoinedNetworkFile()

            // Handle ultrasonic detection opt-in/opt-out changes
            // On first emission, start if enabled (handles service restart with ultrasonic already enabled)
            // On subsequent emissions, only react to actual changes
            // Builds with the ultrasonic feature compiled out never start it (nor claim the
            // microphone foreground-service type).
            val shouldStart = OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED &&
                settings.ultrasonicDetectionEnabled && settings.ultrasonicConsentAcknowledged
            // Consent revocation counts as a change too: the microphone must stop at once.
            val settingChanged = settings.ultrasonicDetectionEnabled != previousSettings.ultrasonicDetectionEnabled ||
                settings.ultrasonicConsentAcknowledged != previousSettings.ultrasonicConsentAcknowledged

            if (isFirstEmission && shouldStart) {
                Log.i(TAG, "Ultrasonic detection enabled on startup - starting monitoring")
                updateForegroundServiceType(includeMicrophone = true)
                startUltrasonicDetection()
            } else if (!isFirstEmission && settingChanged) {
                if (shouldStart) {
                    Log.i(TAG, "Ultrasonic detection enabled by user - starting monitoring")
                    updateForegroundServiceType(includeMicrophone = true)
                    startUltrasonicDetection()
                } else {
                    Log.i(TAG, "Ultrasonic detection disabled by user - stopping monitoring")
                    stopUltrasonicDetection()
                    updateForegroundServiceType(includeMicrophone = false)
                }
            }

            isFirstEmission = false
        }
    }

    // Collect scan settings and update detector timings
    scanSettingsJob = serviceScope.launch {
        scanSettingsRepository.settings.collect { settings ->
            Log.d(TAG, "Scan settings updated - applying to detectors")

            // Store current settings for battery-adaptive calculations
            currentScanSettings = settings

            // Update ultrasonic detector timing
            ultrasonicDetector?.updateScanTiming(
                intervalSeconds = settings.ultrasonicScanIntervalSeconds,
                durationSeconds = settings.ultrasonicScanDurationSeconds
            )

            // GNSS scan interval = how often the monitor asks the receiver for a fix
            gnssSatelliteMonitor?.updateScanInterval(settings.gnssScanIntervalSeconds)

            // Update satellite monitor timing
            satelliteMonitor?.updateScanTiming(settings.satelliteScanIntervalSeconds)

            // Cellular scan interval: how often the modem is asked for fresh cell info
            cellularMonitor?.updateScanTiming(settings.cellularScanIntervalSeconds)

            // Update WiFi/BLE scan config (these are used by the scan loops)
            // copy() rather than a fresh ScanConfig so fields ScanSettings does not carry
            // (enableCellular, bleCooldown, aggressiveBleMode) are not reset to defaults.
            ScanningServiceState.currentSettings.update { cfg ->
                cfg.copy(
                    wifiScanInterval = settings.wifiScanIntervalSeconds * 1000L,
                    bleScanDuration = settings.bleScanDurationSeconds * 1000L,
                    inactiveTimeout = settings.inactiveTimeoutSeconds * 1000L,
                    seenDeviceTimeout = settings.seenDeviceTimeoutMinutes * 60 * 1000L,
                    enableBle = settings.enableBleScanning,
                    enableWifi = settings.enableWifiScanning,
                    trackSeenDevices = settings.trackSeenDevices
                )
            }

            // Recalculate effective battery mode when settings change
            updateEffectiveBatteryMode()
        }
    }

    // Collect notification settings for emergency popup feature
    notificationSettingsJob = serviceScope.launch {
        notificationSettingsRepository.settings.collect { settings ->
            currentNotificationSettings = settings
            Log.d(TAG, "Notification settings updated - emergency popup: ${settings.emergencyPopupEnabled}")
        }
    }

    // Collect detection settings for RF anomaly and tracking thresholds
    detectionSettingsJob = serviceScope.launch {
        var isFirstEmission = !isRestart
        detectionSettingsRepository.settings.collect { settings ->
            val previous = currentDetectionSettings
            currentDetectionSettings = settings

            // RF and GNSS monitoring are gated on these settings, so they can only be
            // started once the settings have loaded (starting them synchronously in
            // startScanning() only ever saw the defaults, where both are off), and must
            // follow later toggles.
            if (isFirstEmission || previous.enableRfDetection != settings.enableRfDetection) {
                stopRfSignalAnalysis()
                if (settings.enableRfDetection) startRfSignalAnalysis()
            }
            // Satellite: thresholds first (the monitor is their only reader), then the master
            // switch, which starts / stops the monitor itself.
            satelliteMonitor?.applyThresholds(settings.satelliteThresholds)
            satelliteMonitor?.setServiceExpected(settings.satelliteServiceExpected)
            if (isFirstEmission || previous.enableSatelliteDetection != settings.enableSatelliteDetection) {
                stopSatelliteMonitoring()
                startSatelliteMonitoring() // sets Disabled status itself when off
            }
            // GNSS pattern toggles switch the checks themselves off inside the monitor
            gnssSatelliteMonitor?.applyEnabledPatterns(settings.enabledGnssPatterns)
            if (isFirstEmission || previous.enableGnssDetection != settings.enableGnssDetection) {
                stopGnssMonitoring()
                startGnssMonitoring() // sets Disabled status itself when off
            }
            // Modem diagnostics (Shannon) follows its own switch while cellular stays on. Also
            // applied whenever the service has not seen the switch yet (the monitor is not
            // started on a guess; see ShannonSwitchPolicy). Recorded before the cellular switch is
            // applied, which starts the monitor too and must see the current value.
            if (isFirstEmission || ScanningServiceState.shannonUserEnabled == null ||
                previous.enableShannonDiagnostics != settings.enableShannonDiagnostics) {
                applyShannonUserSwitch(settings.enableShannonDiagnostics)
            }
            // The cellular master switch is persisted here (DetectionSettings); the scan
            // config's enableCellular is not stored and defaulted to true after every
            // service restart, restarting cellular monitoring the user had switched off.
            if (isFirstEmission || previous.enableCellularDetection != settings.enableCellularDetection) {
                applyPersistedCellularEnabled(settings.enableCellularDetection)
            }
            isFirstEmission = false
            // Neighbour-collapse / timing-advance rules follow their pattern toggles at the
            // source, so a rule that is switched off adds nothing to the IMSI score either
            cellularMonitor?.setRadioWatchRules(
                neighbourCollapse = com.flockyou.data.CellularPattern.NEIGHBOUR_LIST_COLLAPSE in settings.enabledCellularPatterns,
                timingAdvance = com.flockyou.data.CellularPattern.TIMING_ADVANCE_NEAR_ZERO in settings.enabledCellularPatterns
            )
            cellularMonitor?.setNeighbourhoodRules(
                neighbourhood = com.flockyou.data.CellularPattern.CELL_NEIGHBOURHOOD_ANOMALY in settings.enabledCellularPatterns,
                timingAdvanceMismatch = com.flockyou.data.CellularPattern.TIMING_ADVANCE_MISMATCH in settings.enabledCellularPatterns
            )
            // The other weak indicators too: a disabled pattern adds nothing to a combined report
            cellularMonitor?.setEnabledCellularPatterns(settings.enabledCellularPatterns)
            // Opt-in WiFi Aware receiver for drone Remote ID follows its toggle at once
            updateRemoteIdNanScanner(settings)
            // Monitor-mode capture (OEM images with the sniffer daemon) follows its switch
            updateWifiMonitorCapture(settings)
            // The hidden-network check follows its own pattern toggle (it used to follow a
            // preset-only flag no screen could change, while the toggle did nothing)
            rfSignalAnalyzer?.hiddenNetworkCheckEnabled =
                com.flockyou.data.RfPattern.HIDDEN_NETWORK in settings.enabledRfPatterns
            // Apply the user's threshold sliders to the detectors (they were saved but never
            // read). Default sliders reproduce the built-in thresholds exactly.
            bleDetectionHandler.applyThresholds(settings.bleThresholds)
            // Tracker sightings are only kept while the trackers toggle is on
            applyTrackerHistoryToggle(com.flockyou.data.BlePattern.CONSUMER_TRACKERS in settings.enabledBlePatterns)
            wifiDetectionHandler.applyThresholds(settings.wifiThresholds)
            rogueWifiMonitor?.applyThresholds(settings.wifiThresholds)
            joinedNetworkMonitor?.enabled =
                com.flockyou.data.WifiPattern.JOINED_NETWORK_MITM in settings.enabledWifiPatterns
            cellularMonitor?.applyThresholds(settings.cellularThresholds)
            gnssSatelliteMonitor?.applyThresholds(settings.gnssThresholds)
            rfSignalAnalyzer?.applyThresholds(settings.rfThresholds)
            ultrasonicDetector?.applyThresholds(settings.ultrasonicThresholds)
            // The microphone-jammer check adds a spectrum pass per frame: it runs only while its toggle is on
            ultrasonicDetector?.jammerCheckEnabled =
                com.flockyou.data.UltrasonicPattern.MIC_JAMMER in settings.enabledUltrasonicPatterns
            Log.d(TAG, "Detection settings updated - min tracking distance: ${settings.wifiThresholds.minTrackingDistanceMeters}m")
        }
    }
}

/** Cancel and clear all settings collectors (scan stop). */
internal fun ScanningService.stopSettingsCollectors() {
    broadcastSettingsJob?.cancel()
    broadcastSettingsJob = null
    privacySettingsJob?.cancel()
    privacySettingsJob = null
    scanSettingsJob?.cancel()
    scanSettingsJob = null
    notificationSettingsJob?.cancel()
    notificationSettingsJob = null
    detectionSettingsJob?.cancel()
    detectionSettingsJob = null
    stopRuleSettingsCollector()
    stopPlaceBaseline()
}

/**
 * Bring the scan config and the running cellular monitor in line with the persisted
 * cellular switch. No-op when they already agree.
 */
private fun ScanningService.applyPersistedCellularEnabled(enabled: Boolean) {
    val wasEnabled = ScanningServiceState.currentSettings.value.enableCellular
    if (wasEnabled == enabled) return
    ScanningServiceState.currentSettings.update { it.copy(enableCellular = enabled) }
    if (!ScanningServiceState.isScanning.value) return
    if (enabled) {
        startCellularMonitoring()
        startShannonDiagMonitoring()
    } else {
        stopCellularMonitoring()
        stopShannonDiagMonitoring()
        ScanningServiceState.cellularStatus.value = SubsystemStatus.Idle
        broadcastSubsystemStatus()
    }
    Log.i(TAG, "Cellular monitoring ${if (enabled) "enabled" else "disabled"} from persisted setting")
}
