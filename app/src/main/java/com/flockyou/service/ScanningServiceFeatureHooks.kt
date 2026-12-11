package com.flockyou.service

/**
 * Lifecycle wiring of [ScanningService], extracted for file-size management: creation and
 * teardown of the detectors, and the per-feature hooks (widget / tile surface updater, scan
 * capture controller, mic / camera monitor, joined-network monitor) that run from
 * `onCreate()` / `onDestroy()`.
 *
 * The lifecycle overrides themselves stay in the class and call these in a fixed order; the
 * statements inside each function keep the order they had there. A new feature adds its
 * create / destroy lines here, not to the class.
 */

/** Detectors created in `onCreate()`; none of them starts until scanning does. */
internal fun ScanningService.createDetectors() {
    // Initialize Cellular Monitor
    cellularMonitor = CellularMonitor(applicationContext, detectorCallbackImpl).also {
        // Set ephemeral mode from current privacy settings (will be updated by settings collector)
        it.setEphemeralMode(currentPrivacySettings.ephemeralModeEnabled)
    }

    // Initialize Satellite Monitor with error callback
    satelliteMonitor = com.flockyou.monitoring.SatelliteMonitor(applicationContext, detectorCallbackImpl)

    // Initialize Rogue WiFi Monitor with error callback
    rogueWifiMonitor = RogueWifiMonitor(applicationContext, detectorCallbackImpl)

    // Initialize RF Signal Analyzer with error callback
    rfSignalAnalyzer = RfSignalAnalyzer(applicationContext, detectorCallbackImpl)

    // Initialize Ultrasonic Detector with error callback. Not built when the feature is
    // compiled out: startUltrasonicDetection() returns on the same flag, and every other
    // use of the field is null-safe.
    if (com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
        ultrasonicDetector = UltrasonicDetector(applicationContext, detectorCallbackImpl)
    }

    // Initialize GNSS Satellite Monitor with error callback
    gnssSatelliteMonitor = com.flockyou.monitoring.GnssSatelliteMonitor(applicationContext, detectorCallbackImpl)

    // Initialize Shannon SDM Diagnostic Monitor (OEM only)
    if (com.flockyou.config.OemFeatureFlags.SHANNON_DIAG_ENABLED) {
        shannonDiagMonitor = com.flockyou.shannon.ShannonDiagMonitor(applicationContext) { name, error ->
            detectorCallbackImpl.onError(name, error, true)
        }
    }
}

/** Tail of `onCreate()`: features that follow the service rather than the scan loop. */
internal fun ScanningService.startServiceFeatureHooks() {
    // Widget and Quick Settings tiles follow the scanning state from this process
    com.flockyou.surface.SurfaceUpdater.ensureStarted(applicationContext)
    com.flockyou.surface.SurfaceUpdater.onDetectionStoreChanged = {
        broadcastEphemeralDetections(force = true)
        broadcastDetectionRefresh()
    }
    captureController = com.flockyou.capture.ServiceCaptureController(this).also { it.start() }
    // WiFi presence check: inert unless the build has monitor mode (ActiveConfirmController.kt)
    activeConfirmController = ActiveConfirmController(this).also { it.start() }
}

/** First step of `onDestroy()`, before the wake lock is released and scanning stops. */
internal fun ScanningService.stopCaptureFeatureHook() {
    captureController?.shutdown()
    captureController = null
    activeConfirmController?.shutdown()
    activeConfirmController = null
}

/** `onDestroy()`, after `stopScanning()`: release every detector. */
internal fun ScanningService.destroyDetectors() {
    com.flockyou.integrity.MicCameraMonitor.stop()
    cellularMonitor?.destroy()
    cellularMonitor = null
    satelliteMonitor?.stopMonitoring()
    satelliteMonitor = null
    joinedNetworkMonitor?.stop()
    joinedNetworkMonitor = null
    rogueWifiMonitor?.destroy()
    rogueWifiMonitor = null
    rfSignalAnalyzer?.destroy()
    rfSignalAnalyzer = null
    ultrasonicDetector?.destroy()
    ultrasonicDetector = null
    gnssSatelliteMonitor?.stopMonitoring()
    gnssSatelliteMonitor = null
    shannonDiagMonitor?.destroy()
    shannonDiagMonitor = null
}

/** `onDestroy()`, after `serviceScope` is cancelled. */
internal fun ScanningService.releaseSurfaceFeatureHook() {
    // Widget / tiles must show "not scanning" even though the collectors are gone
    com.flockyou.surface.SurfaceUpdater.onDetectionStoreChanged = null
    com.flockyou.surface.SurfaceUpdater.requestUpdate(applicationContext)
}
