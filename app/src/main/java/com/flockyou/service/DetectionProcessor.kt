package com.flockyou.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.flockyou.BuildConfig
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.ui.EmergencyAlertActivity
import com.flockyou.ui.buildEmergencyAlertExtras
import com.flockyou.data.repository.UpsertResult
import com.flockyou.data.model.*
import com.flockyou.detection.handler.BleDetectionContext
import com.flockyou.detection.handler.BleDetectionResult
import com.flockyou.worker.BackgroundAnalysisWorker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Detection result handling and database storage for ScanningService.
 *
 * Contains:
 * - Detection processing pipeline (handleDetection, applyPrivacySettings)
 * - User alerts (alertUser, showEmergencyPopup, sendDetectionNotification)
 * - Automation broadcasts (sendDetectionBroadcast, send*AnomalyBroadcast)
 * - Handler delegation methods (processBleWithHandler, processWifiWithHandler, etc.)
 * - LLM warm-up and analysis triggers
 * - Cross-domain correlation alerts
 * - Database error handling
 *
 * All functions here are extension functions on [ScanningService].
 *
 * Related files:
 * - ScanningService.kt: Service lifecycle, core scan loop
 * - ScanningServiceBroadcaster.kt: IPC broadcast methods
 * - SubsystemManager.kt: Subsystem start/stop logic
 */

private const val TAG = "ScanningService"

// ==================== Detection Handling ====================

/**
 * Apply privacy settings to a detection before storing.
 * - Strips location data if storeLocationWithDetections is disabled (Priority 4)
 */
internal fun ScanningService.applyPrivacySettings(detection: Detection): Detection {
    return if (!currentPrivacySettings.storeLocationWithDetections) {
        // Strip location data for privacy
        detection.copy(latitude = null, longitude = null, firstLatitude = null, firstLongitude = null)
    } else {
        detection
    }
}

/**
 * True when detections must be kept in memory only: the user enabled ephemeral mode, or the
 * encrypted database is unavailable (wiped / closed / corrupted). In the second case we keep
 * detecting and alerting from RAM instead of silently dropping every detection.
 */
internal val ScanningService.useEphemeralStorage: Boolean
    get() = currentPrivacySettings.ephemeralModeEnabled || storagePrivacyAssumed ||
        !ScanningServiceState.isDatabaseAvailable.value

/** Look up an already-stored detection in whichever store is currently in use. */
internal suspend fun ScanningService.findStoredDetection(macAddress: String?, ssid: String?): Detection? {
    return if (useEphemeralStorage) {
        macAddress?.let { ephemeralRepository.getDetectionByMacAddress(it) }
            ?: ssid?.let { ephemeralRepository.getDetectionBySsid(it) }
    } else {
        macAddress?.let { repository.getDetectionByMacAddress(it) }
            ?: ssid?.let { repository.getDetectionBySsid(it) }
    }
}

/** Total detection count from whichever store is currently in use. */
internal suspend fun ScanningService.storedDetectionCount(): Int {
    return if (useEphemeralStorage) {
        ephemeralRepository.getTotalDetectionCount()
    } else {
        repository.getTotalDetectionCount()
    }
}

/**
 * @param readings the detector's readings for this sighting, kept under the id of the row it is
 *   stored in (DetectorReadingsHooks.kt)
 * @param onStored called with the row as actually stored (its id may be an existing row's,
 *   not [detection]'s) and the outcome, for every sighting that was not throttled; used to key
 *   per-row data such as enrichment by the stored row
 */
internal suspend fun ScanningService.handleDetection(
    detection: Detection,
    readings: com.flockyou.ai.EnrichedDetectorData? = null,
    onStored: (suspend (stored: Detection, outcome: UpsertResult.Outcome) -> Unit)? = null
) {
    // Pattern toggles and built-in rule categories (DetectionSettingsGate)
    if (!patternAllows(detection)) return
    // Decide the store once so a mid-call flip cannot send one detection down both paths
    val storeInMemory = useEphemeralStorage

    try {
        // Apply privacy settings (strip location if disabled)
        // A live Flock / ALPR detection at a mapped camera location is annotated and its
        // score raised (KnownCameraHooks.kt); everything else passes through unchanged.
        // Level and score agree before anything stores, alerts or broadcasts it
        // (ThreatScoring.reconcile: the level is authoritative, the score is kept in its band).
        val privacyAwareDetection = com.flockyou.detection.ThreatScoring.reconcile(
            applyPrivacySettings(corroborateWithKnownCameras(detection))
        )

        // Run quick false positive check before storage. Its score gates alerting, but it is
        // a pre-filter, not the stored analysis: analyzedAt means "an analysis result was
        // stored at this time" and is left null so the pending-analysis worker (analyzedAt IS
        // NULL) picks the detection up. In-memory detections never reach that worker, so for
        // them the quick check is the only analysis and is stamped.
        // Place profiles: is this identity part of the normal environment of the place the
        // device is at right now? Only evidence for the FP check here; the alert decision is
        // made again below on the stored row. Never changes the detection or its score.
        val baselineEvidence = assessPlaceBaseline(privacyAwareDetection)
            .takeIf { it.suppressible }?.placeName
        val detectionWithFp = try {
            val quickFpResult = falsePositiveAnalyzer.quickCheckWithContext(privacyAwareDetection, baselineEvidence)
            privacyAwareDetection.copy(
                fpScore = quickFpResult.storedScore, // null when not scored, never 0.0
                fpReason = quickFpResult.primaryReason,
                fpCategory = quickFpResult.category?.name,
                analyzedAt = if (storeInMemory) System.currentTimeMillis() else null,
                llmAnalyzed = false
            )
        } catch (e: Exception) {
            Log.w(TAG, "FP analysis failed, proceeding without FP score: ${e.message}")
            privacyAwareDetection
        }

        // Choose storage based on ephemeral mode (Priority 1)
        val upsert = if (storeInMemory) {
            // Ephemeral mode (or database unavailable): store in RAM only
            ephemeralRepository.upsertDetectionWithResult(detectionWithFp).also { broadcastEphemeralDetections() }
        } else {
            // Normal mode: persist to encrypted database
            repository.upsertDetectionWithResult(detectionWithFp)
        }
        // New row, or an existing row raised to a more serious level/method (e.g. a known
        // tracker now following the user). `stored` keeps the existing row's id on escalation.
        val stored = upsert.detection
        if (onStored != null && upsert.outcome != UpsertResult.Outcome.THROTTLED) onStored(stored, upsert.outcome)
        // Before the analysis below is queued: it runs in the other process and reads them there
        if (upsert.outcome != UpsertResult.Outcome.THROTTLED) {
            keepReadings(detectionWithFp.id, stored, upsert.outcome, readings)
        }
        // Replayed captures (and any other test-mode data) are stored and shown like real
        // detections but must not alert, trigger automations or feed the following/correlation
        // history, which would mix recorded devices into the live picture.
        val isTestData = com.flockyou.data.repository.DetectionUpsertPolicy.isTestMode(detection)
        // Tracker / following detection of a device the user marked as theirs (exact address, or
        // the live tracker key of this sighting: OwnDeviceTrackingGate.kt): stored and shown, but
        // no alert and no following card.
        val ownTracked = isOwnTrackedDevice(stored, incoming = detectionWithFp)
        // Every real sighting feeds the per-device history used for following detection
        if (upsert.outcome != UpsertResult.Outcome.THROTTLED && !isTestData) {
            // The accuracy only when the held fix is the one this sighting was placed at
            val fix = currentLocation?.takeIf {
                it.hasAccuracy() && it.latitude == detectionWithFp.latitude && it.longitude == detectionWithFp.longitude
            }
            crossDomainAnalyzer.recordSighting(
                stored, detectionWithFp, isOwnDevice = ownTracked,
                accuracyMeters = fix?.accuracy,
                lastMotionAt = com.flockyou.detection.framework.DeviceMotionMonitor.lastMotionAtOrNull()
            )
        }
        // The series of sightings of the row, for the detail screen (memory only)
        if (upsert.outcome != UpsertResult.Outcome.THROTTLED) {
            recordSightingOf(stored.id, detectionWithFp)
        }
        // Assess before learning from this sighting, so a device's first appearance at a
        // mature place is still "new" for its own alert.
        val baseline = assessPlaceBaseline(
            stored,
            isEscalation = upsert.outcome == UpsertResult.Outcome.ESCALATED
        )
        if (upsert.outcome != UpsertResult.Outcome.THROTTLED) {
            observeForPlaceBaseline(stored)
        }

        if (upsert.shouldAlert) {
            if (upsert.isNew) {
                // New detection (atomic updates - detections arrive concurrently)
                ScanningServiceState.detectionCount.update { it + 1 }
                ScanningServiceState.scanStats.update { it.copy(detectionsCreated = it.detectionsCreated + 1) }
            }
            ScanningServiceState.lastDetection.value = stored
            broadcastLastDetection()
            broadcastStateToClients()

            // Register with cross-domain analyzer for correlation analysis
            try {
                if (!isTestData) crossDomainAnalyzer.registerDetection(stored)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register detection with correlation analyzer: ${e.message}")
            }

            Log.d(TAG, "New detection: ${stored.logLabel()} (FP score: ${detectionWithFp.fpScore ?: "N/A"})")

            // Queue for enhanced LLM analysis if not in ephemeral mode
            // This runs in background and will enhance the quick rule-based analysis
            if (!storeInMemory && ImmediateAnalysisPolicy.wantsImmediateAnalysis(stored, autoAnalyzeLevel())) {
                try {
                    BackgroundAnalysisWorker.triggerForDetections(
                        this@handleDetection,
                        listOf(stored.id)
                    )
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "Queued detection for LLM analysis: ${detectionWithFp.id}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to queue detection for LLM analysis: ${e.message}")
                }
            }

            // Only alert user if FP score is below HIGH_CONFIDENCE_FP_THRESHOLD (0.8f)
            // High FP confidence means it's likely a false positive - suppress the alert
            val fpScore = detectionWithFp.fpScore
            if (isTestData) {
                Log.d(TAG, "Test/replay detection stored without alert: ${detectionWithFp.deviceType}")
            } else if (ownTracked) {
                Log.i(TAG, "Own device, tracking alert not raised: ${stored.logLabel()}")
            } else if (fpScore == null || fpScore < com.flockyou.ai.FalsePositiveAnalyzer.HIGH_CONFIDENCE_FP_THRESHOLD) {
                // Widget / tiles: counted whether or not a notification is allowed
                // (not a quieted tracker: QuietTrackerGate.kt)
                if (!isQuietedTrackerNow(stored)) com.flockyou.surface.SurfaceUpdater.onDetection(this, stored)
                // "This is my device" lowers alerting only (never for behavioural detections).
                // Per-device-type alert overrides are applied inside alertUser().
                // A detection that is baseline at the current place may be silenced or not
                // notified, per the user's setting (never CRITICAL, cellular, forensics, ...).
                alertUser(
                    stored,
                    isOwnDevice = isOwnDeviceForAlerting(stored),
                    baseline = baseline,
                    // The quick check of THIS sighting (the stored row's fpScore may be older)
                    fpScore = fpScore
                )
            } else {
                // The category, not fpReason: the reason is free text and can name a place or network
                Log.i(TAG, "Alert suppressed due to high FP confidence: ${stored.logLabel()} " +
                        "(FP score: $fpScore, category: ${detectionWithFp.fpCategory ?: "-"})")
            }
        } else {
            // Existing detection - update lastDetection to refresh UI
            ScanningServiceState.lastDetection.value = detectionWithFp
            // A re-sighting: coalesced, several arrive per second in a crowd
            broadcastLastDetection(force = false)
            Log.d(TAG, "Updated detection: ${stored.logLabel()}")
        }

        // Emit refresh event to ensure UI updates even if Room Flow doesn't trigger
        // (coalesced: this runs for every sighting)
        broadcastDetectionRefresh(force = false)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: android.database.sqlite.SQLiteException) {
        // Database error - likely corrupted or wiped
        Log.e(TAG, "SQLite error handling detection: ${e.message}", e)
        handleDatabaseError(e)
        // Do not lose this detection: retry once against the in-memory store
        if (!storeInMemory) handleDetection(detection, readings, onStored)
    } catch (e: Exception) {
        // Check for wrapped database errors
        if (isDatabaseError(e)) {
            Log.e(TAG, "Database error handling detection: ${e.message}", e)
            handleDatabaseError(e)
            // Do not lose this detection: retry once against the in-memory store
            if (!storeInMemory) handleDetection(detection, readings, onStored)
        } else {
            Log.e(TAG, "Error handling detection: ${e.message}", e)
            logError("Detection", 1001, "Failed to save detection: ${e.message}")
        }
    }
}

/**
 * Check if an exception is a database-related error.
 */
internal fun isDatabaseError(e: Exception): Boolean {
    val message = e.message?.lowercase() ?: ""
    return message.contains("database") ||
            message.contains("sqlite") ||
            message.contains("sqlcipher") ||
            message.contains("file is not a database") ||
            message.contains("out of memory") ||
            e.cause is android.database.sqlite.SQLiteException
}

/**
 * Handle database errors gracefully.
 * This typically happens when the database is wiped during a nuke operation.
 */
internal fun ScanningService.handleDatabaseError(e: Exception) {
    // Mark database as unavailable
    ScanningServiceState.isDatabaseAvailable.value = false

    // Log the error
    logError("Database", 26, "Database error: ${e.message}", recoverable = false)

    // Switch to ephemeral mode to continue operation without persistent storage
    Log.w(TAG, "Switching to ephemeral storage due to database error")

    // Update scan status to indicate degraded operation
    ScanningServiceState.scanStatus.value = ScanStatus.Error("Database unavailable - using memory storage", recoverable = true)
}

/**
 * The user's "Auto-analyze new detections" severity, read when a detection is stored so a
 * change applies to the next one. Falls back to the default if the store cannot be read.
 */
private suspend fun ScanningService.autoAnalyzeLevel(): com.flockyou.data.AutoAnalyzeLevel =
    try {
        aiSettingsRepository.autoAnalyzeLevel.first()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not read the auto-analyze severity: ${e.message}")
        com.flockyou.data.AutoAnalyzeLevel.DEFAULT
    }

/**
 * Insert a detection and trigger immediate LLM analysis.
 * This ensures detections are enriched as they come in rather than waiting for batch processing.
 */
internal suspend fun ScanningService.insertDetectionWithAnalysis(detection: Detection) {
    // Subsystem detections (cellular, satellite, rogue WiFi, RF, ultrasonic, GNSS, Shannon) all
    // come through here. They must honour the same privacy rules as handleDetection():
    // strip location when the user disabled location storage, and never touch the database in
    // ephemeral mode. Previously this wrote straight to the encrypted database.
    val privacyAware = com.flockyou.detection.ThreatScoring.reconcile(applyPrivacySettings(detection))
    // Widget / tiles (memory only, so this is safe in ephemeral mode too)
    com.flockyou.surface.SurfaceUpdater.onDetection(this, privacyAware)
    // Place profiles learn recurring sources (e.g. an ultrasonic carrier) from these too
    observeForPlaceBaseline(detection)

    recordSightingOf(privacyAware.id, privacyAware)
    if (useEphemeralStorage) {
        ephemeralRepository.insertDetection(withQuickAnalysisForMemory(privacyAware))
        broadcastEphemeralDetections()
        return
    }

    try {
        repository.insertDetection(privacyAware)
        // Before the analysis below is queued: it runs in the other process and reads them there
        persistReadings(privacyAware.id)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is android.database.sqlite.SQLiteException || isDatabaseError(e)) {
            // Database gone (nuke / corruption): keep the detection in memory instead
            Log.e(TAG, "Database error inserting subsystem detection: ${e.message}", e)
            handleDatabaseError(e)
            ephemeralRepository.insertDetection(withQuickAnalysisForMemory(privacyAware))
            broadcastEphemeralDetections()
            return
        }
        throw e
    }

    // Trigger immediate LLM analysis for this detection (at or above the user's auto-analyze
    // severity, ImmediateAnalysisPolicy)
    if (!ImmediateAnalysisPolicy.wantsImmediateAnalysis(privacyAware, autoAnalyzeLevel())) return
    try {
        BackgroundAnalysisWorker.triggerForDetections(
            this@insertDetectionWithAnalysis,
            listOf(detection.id)
        )
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Triggered immediate LLM analysis for detection: ${detection.id}")
        }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to trigger immediate LLM analysis: ${e.message}")
    }
}

/**
 * A subsystem detection that is kept in memory only never reaches the analysis worker, which
 * reads the database. The quick rule-based check is therefore its analysis, stamped the way
 * [handleDetection] stamps its in-memory rows; without it the row read "Pending analysis" for
 * the whole session. Only the analysis fields are set: level, score and alerting are untouched.
 */
internal suspend fun ScanningService.withQuickAnalysisForMemory(detection: Detection): Detection =
    try {
        stampQuickAnalysis(detection, falsePositiveAnalyzer.quickCheckWithContext(detection), System.currentTimeMillis())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "FP analysis failed for a subsystem detection, storing it without: ${e.message}")
        detection
    }

/** [withQuickAnalysisForMemory] for a raised row whose analysis was reset; any other row, and the user's verdict, stay. */
internal suspend fun ScanningService.withQuickAnalysisIfNone(row: Detection): Detection =
    if (row.analyzedAt == null && row.fpCategory == null) withQuickAnalysisForMemory(row) else row

/** The quick check's result as the stored analysis of an in-memory row. Pure. */
internal fun stampQuickAnalysis(
    detection: Detection,
    result: com.flockyou.ai.QuickFpResult,
    now: Long
): Detection = detection.copy(
    fpScore = result.storedScore,
    fpReason = result.primaryReason,
    fpCategory = result.category?.name,
    analyzedAt = now,
    llmAnalyzed = false
)

/**
 * A subsystem detection (rogue WiFi, ...) found an already stored row for the same finding:
 * record the re-sighting so last seen, the seen count and refreshed patterns follow it.
 * Previously such a re-sighting was dropped, leaving "First Seen = Last Seen" and seen count 1
 * on a network reported as following the user at many places.
 */
internal suspend fun ScanningService.recordSubsystemResighting(existing: Detection, incoming: Detection) {
    val privacyAware = applyPrivacySettings(incoming)
    recordSightingOf(existing.id, privacyAware)
    try {
        val updated = if (useEphemeralStorage) {
            ephemeralRepository.recordResighting(existing, privacyAware).also { broadcastEphemeralDetections() }
        } else {
            repository.recordResighting(existing, privacyAware)
        }
        ScanningServiceState.lastDetection.value = updated
        broadcastLastDetection(force = false)
        broadcastDetectionRefresh(force = false)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not record re-sighting of ${existing.id}: ${e.message}")
    }
}

// ==================== User Alerts ====================

/**
 * Alert the user about a detection.
 *
 * @param isOwnDevice the user marked the device behind this detection as their own. Only
 *   lowers alerting (silent notification, no popup); callers must not pass true for
 *   behavioural detections (see [com.flockyou.data.repository.OwnDeviceMatcher]).
 * @param baseline where the detection stands at the current place; assessed here when the
 *   caller did not (subsystem detections). See [com.flockyou.baseline.PlaceBaselinePolicy].
 */
internal fun ScanningService.alertUser(
    alerted: Detection,
    isOwnDevice: Boolean = false,
    baseline: com.flockyou.baseline.BaselineAssessment? = null,
    // The app's own false-positive estimate at alert time (quick rule-based check); null when
    // none was made. Used by AlertPrecisionPolicy only.
    fpScore: Float? = alerted.fpScore,
    // Wording of the notification when the generic "<device type> / <level> threat" would not say
    // what happened (drone flight patterns); never shown on a redacted alert
    alertText: AlertTextOverride? = null
) {
    // Same level/score rule as storage, so a broadcast never carries a contradicting score
    val detection = com.flockyou.detection.ThreatScoring.reconcile(alerted)
    val notifSettings = currentNotificationSettings
    val placeBaseline = baseline ?: assessPlaceBaseline(detection)

    // Automation broadcasts have their own settings and are independent of notifications
    sendDetectionBroadcast(detection)

    // Quiet trackers (QuietTrackerGate.kt): an ordinary nearby tracker of a brand the user
    // switched to quiet raises no alert at all.
    // Never a following / behavioural, HIGH+, correlated or user-confirmed one.
    val quietedTracker = isQuietedTrackerNow(detection)
    if (quietedTracker) {
        // Warning level (release builds strip lower ones): the only way to see on a device
        // that the setting reached this process and held an alert back. Type only, no address.
        // Once per device per QuietedTrackerLedger.LOG_INTERVAL_MS: this runs for every sighting.
        if (QuietedTrackerLedger.markQuieted(detection.id)) {
            Log.w("ScanningService", "Alert held back: quiet tracker ${detection.deviceType.name} (${detection.threatLevel.name})")
        }
    } else {
        QuietedTrackerLedger.takeIfQuieted(detection.id)
    }

    // All notification settings (master switch, per-level toggles, per-device-type overrides,
    // own devices, Do Not Disturb, quiet hours, emergency popup rules) are evaluated in one
    // pure function. The detection itself is always stored and shown in the app regardless.
    val policyDecision = com.flockyou.data.AlertPolicy.decide(
        settings = notifSettings,
        threatLevel = detection.threatLevel,
        deviceTypeName = detection.deviceType.name,
        protocolName = detection.protocol.name,
        isOwnDevice = isOwnDevice,
        inQuietHours = isInQuietHours(notifSettings),
        dndActive = isDoNotDisturbActive(),
        canShowPopup = Settings.canDrawOverlays(this),
        baselineEffect = placeBaselineAlertEffect(detection, placeBaseline)
    )
    // Alert precision (AlertPrecisionPolicy): low-impact infrastructure matches and matches the
    // app itself rates as likely false positives are posted quietly instead of as a heads-up.
    // Never affects CRITICAL, behavioural, cellular/GNSS/RF/ultrasonic or high-impact types.
    val decision = com.flockyou.data.QuietTrackerPolicy.gate(
        AlertPrecisionPolicy.apply(
            policyDecision,
            AlertPrecisionPolicy.assess(detection, fpScore)
        ),
        quieted = quietedTracker
    )

    if (!decision.notify) {
        Log.d(TAG, "Alert suppressed (${decision.reason}) for ${detection.deviceType} ${detection.threatLevel}")
        return
    }

    // Per-level vibration channels (surface settings): the notification channel vibrates
    fun channelVibrates(silent: Boolean) = com.flockyou.surface.AlertNotificationPlanner
        .usesLevelVibrationChannel(alertSurfaceContext().settings, notifSettings, silent)

    if (decision.popup) {
        val launched = try {
            showEmergencyPopup(detection)
        } catch (e: Exception) {
            Log.e(TAG, "Emergency popup failed, falling back to notification", e)
            false
        }
        // Always post the notification too, carrying the popup as its full-screen intent: a
        // background activity start can be refused without any exception, and then this
        // notification is the alert. When the popup was launched it plays its own alarm and
        // vibration, so the notification is posted silently.
        if (!launched && decision.vibrate && !channelVibrates(silent = false)) {
            vibrateForAlert(com.flockyou.data.AlertPolicy.vibrationPattern(notifSettings, decision.alertLevel))
        }
        sendDetectionNotification(
            detection,
            silent = launched,
            alertLevel = decision.alertLevel,
            fullScreenIntent = emergencyPopupPendingIntent(detection),
            placeTag = placeBaseline.tag,
            alertText = alertText
        )
        return
    }

    if (decision.vibrate && !channelVibrates(decision.silent)) {
        vibrateForAlert(com.flockyou.data.AlertPolicy.vibrationPattern(notifSettings, decision.alertLevel))
    }

    // Send notification. The standard alert channels have no vibration of their own (the app
    // vibrates above, honouring the setting and pattern). With per-level vibration channels on
    // the channel vibrates instead and the app does not, so it never vibrates twice.
    sendDetectionNotification(
        detection,
        silent = decision.silent, alertLevel = decision.alertLevel,
        placeTag = placeBaseline.tag,
        alertText = alertText
    )
}

/** Vibrate once with [pattern]; never throws. */
internal fun ScanningService.vibrateForAlert(pattern: LongArray) {
    try {
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
    } catch (e: Exception) {
        Log.w(TAG, "Vibration failed: ${e.message}")
    }
}

/** True when the system is in any Do Not Disturb mode. */
internal fun ScanningService.isDoNotDisturbActive(): Boolean {
    return try {
        val filter = getSystemService(NotificationManager::class.java).currentInterruptionFilter
        filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    } catch (e: Exception) {
        false
    }
}

/**
 * Whether the device behind [detection] was marked "This is mine" and the detection is one
 * that may have its alert lowered. Any failure (database wiped, locked, unavailable) answers
 * false so the alert is delivered normally.
 */
internal suspend fun ScanningService.isOwnDeviceForAlerting(detection: Detection): Boolean {
    if (!com.flockyou.data.repository.OwnDeviceMatcher.canMark(detection)) return false
    if (!ScanningServiceState.isDatabaseAvailable.value) return false
    return try {
        val own = com.flockyou.data.repository.FlockYouDatabase.getDatabase(this).ownDeviceDao().getAll()
        own.isNotEmpty() && com.flockyou.data.repository.OwnDeviceMatcher.shouldLowerAlert(
            detection,
            com.flockyou.data.repository.OwnDeviceMatcher.keySet(own)
        )
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Own-device lookup failed, alerting normally: ${e.message}")
        false
    }
}

/**
 * Whether the current local time falls inside the user's quiet-hours window.
 * Handles windows that wrap past midnight (e.g. 22 -> 7).
 */
internal fun isInQuietHours(
    settings: com.flockyou.data.NotificationSettings,
    hourOfDay: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
): Boolean = com.flockyou.data.AlertPolicy.isInQuietHours(settings, hourOfDay)

/**
 * Intent for the full-screen CMAS/WEA-style emergency alert for [detection]. The extras
 * (plain-language message, identity fields, signal, score, detection id) are built by
 * [buildEmergencyAlertExtras] so the alert and its tests share one definition.
 */
private fun ScanningService.emergencyPopupIntent(detection: Detection): Intent {
    val notifSettings = currentNotificationSettings
    val extras = buildEmergencyAlertExtras(
        detection = detection,
        playSound = notifSettings.sound,
        vibrate = notifSettings.vibrate
    )
    return EmergencyAlertActivity.createIntent(context = this, extras = extras)
}

private fun ScanningService.emergencyPopupPendingIntent(detection: Detection): PendingIntent =
    PendingIntent.getActivity(
        this,
        detection.id.hashCode(),
        emergencyPopupIntent(detection),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

/**
 * Shows the full-screen emergency alert popup for critical threats (above the lock screen,
 * with an alarm sound).
 *
 * Android 10+ blocks activity starts from the background unless the app is exempt. The
 * exemptions that apply here are the overlay permission (AlertPolicy only chooses the popup
 * when it is granted) and START_ACTIVITIES_FROM_BACKGROUND on the platform-signed OEM build.
 * A refused start throws nothing, so the caller always posts a notification as well.
 *
 * @return false if the activity was certainly not started
 */
internal fun ScanningService.showEmergencyPopup(detection: Detection): Boolean {
    Log.d(TAG, "Showing emergency popup for CRITICAL detection: ${detection.deviceType}")
    val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        Settings.canDrawOverlays(this) ||
        checkSelfPermission("android.permission.START_ACTIVITIES_FROM_BACKGROUND") ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    if (!allowed) return false
    startActivity(emergencyPopupIntent(detection))
    return true
}

internal fun ScanningService.sendDetectionNotification(
    detection: Detection,
    silent: Boolean = false,
    alertLevel: ThreatLevel = detection.threatLevel,
    // Shown full screen only if USE_FULL_SCREEN_INTENT is granted; otherwise a heads-up
    fullScreenIntent: PendingIntent? = null,
    // "new at Home" / "baseline at Home" (place profiles), appended to the text
    placeTag: String? = null,
    alertText: AlertTextOverride? = null
) {
    // Text, channel, grouping, buttons and watch behaviour: DetectionAlertNotifications.kt
    postDetectionAlert(detection, silent, alertLevel, fullScreenIntent, placeTag, alertText)
}

// ==================== Automation Broadcasts ====================

/**
 * Send a broadcast for a detection event to automation apps (Tasker, Automate, etc.)
 */
internal fun ScanningService.sendDetectionBroadcast(detection: Detection) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnDetection) return

    // Check minimum threat level
    if (!meetsMinThreatLevel(detection.threatLevel, settings.minThreatLevel)) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_DETECTION).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_DETECTION_ID, detection.id)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_DEVICE_TYPE, detection.deviceType.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_DEVICE_NAME, detection.deviceName)
        // A row key that is not a hardware address is not handed out as one
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_MAC_ADDRESS, com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(detection.macAddress))
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_SSID, detection.ssid)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, detection.threatLevel.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_SCORE, detection.threatScore)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_PROTOCOL, detection.protocol.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_DETECTION_METHOD, detection.detectionMethod.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_SIGNAL_STRENGTH, detection.signalStrength.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_RSSI, detection.rssi)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, detection.timestamp)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_MANUFACTURER, detection.manufacturer)

        if (settings.includeLocation) {
            detection.latitude?.let { putExtra(com.flockyou.data.BroadcastSettings.EXTRA_LATITUDE, it) }
            detection.longitude?.let { putExtra(com.flockyou.data.BroadcastSettings.EXTRA_LONGITUDE, it) }
        }

        // Allow explicit receivers
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_DETECTION} for ${detection.deviceType}")
}

/**
 * Send a broadcast for cellular anomaly events
 */
internal fun ScanningService.sendCellularAnomalyBroadcast(anomaly: CellularMonitor.CellularAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnCellularAnomaly) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_CELLULAR_ANOMALY).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_CELLULAR_ANOMALY}")
}

/**
 * Send a broadcast for Shannon SDM anomaly events.
 * Reuses the broadcastOnCellularAnomaly settings gate since SDM anomalies
 * are cellular-layer detections.
 */
internal fun ScanningService.broadcastShannonAnomaly(anomaly: com.flockyou.shannon.ShannonAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnCellularAnomaly) return

    val intent = Intent("com.flockyou.SHANNON_SDM_ANOMALY").apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        putExtra("confidence", anomaly.confidence)
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: com.flockyou.SHANNON_SDM_ANOMALY (${anomaly.type.name})")
}

/**
 * Send a broadcast for satellite anomaly events
 */
internal fun ScanningService.sendSatelliteAnomalyBroadcast(anomaly: com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnSatelliteAnomaly) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_SATELLITE_ANOMALY).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_SATELLITE_ANOMALY}")
}

/**
 * Send a broadcast for WiFi anomaly events
 */
internal fun ScanningService.sendWifiAnomalyBroadcast(anomaly: RogueWifiMonitor.WifiAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnWifiAnomaly) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_WIFI_ANOMALY).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_SSID, anomaly.ssid)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_MAC_ADDRESS, anomaly.bssid)
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_WIFI_ANOMALY}")
}

/**
 * Send a broadcast for RF anomaly events
 */
internal fun ScanningService.sendRfAnomalyBroadcast(anomaly: RfSignalAnalyzer.RfAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnRfAnomaly) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_RF_ANOMALY).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_RF_ANOMALY}")
}

/**
 * Send a broadcast for ultrasonic anomaly events
 */
internal fun ScanningService.sendUltrasonicAnomalyBroadcast(anomaly: UltrasonicDetector.UltrasonicAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnUltrasonic) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_ULTRASONIC).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_ULTRASONIC}")
}

/**
 * Send a broadcast for GNSS anomaly events (spoofing/jamming detection)
 */
internal fun ScanningService.sendGnssAnomalyBroadcast(anomaly: com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnGnssAnomaly) return

    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_GNSS_ANOMALY).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, anomaly.type.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, anomaly.description)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, anomaly.severity.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, anomaly.timestamp)
        putExtra("technical_details", anomaly.technicalDetails)
        putExtra("affected_constellations", anomaly.affectedConstellations.joinToString(",") { it.code })
        putExtra("confidence", anomaly.confidence.name)
        if (settings.includeLocation) {
            anomaly.latitude?.let { putExtra(com.flockyou.data.BroadcastSettings.EXTRA_LATITUDE, it) }
            anomaly.longitude?.let { putExtra(com.flockyou.data.BroadcastSettings.EXTRA_LONGITUDE, it) }
        }
        setPackage(settings.targetPackageOrNull)
    }

    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_GNSS_ANOMALY}")
}

/**
 * Check if a threat level meets the minimum threshold
 */
internal fun meetsMinThreatLevel(actual: ThreatLevel, minimum: String): Boolean {
    val levels = listOf("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL")
    val actualIndex = levels.indexOf(actual.name)
    val minIndex = levels.indexOf(minimum)
    return actualIndex >= minIndex
}

// ==================== Detection Handler Delegation ====================
//
// These helper methods delegate detection analysis to the standardized
// DetectionHandler system. This allows:
// - Consistent detection logic across all protocols
// - Better testability and separation of concerns
// - Extensibility through the DetectionRegistry
// - AI prompt generation for detected devices

/**
 * Process a BLE scan result using the BleDetectionHandler.
 *
 * Converts the ScanResult to a BleDetectionContext and delegates to the
 * handler for pattern matching and detection generation.
 *
 * @param scanResult The raw BLE scan result from Android
 * @return BleDetectionResult if a detection was made, null otherwise
 */
@SuppressLint("MissingPermission")
internal fun ScanningService.processBleWithHandler(
    scanResult: android.bluetooth.le.ScanResult,
    advertisingRate: Float
): BleDetectionResult? {
    val device = scanResult.device
    val macAddress = device.address ?: return null
    // The advertised name of this scan record (BleDetectionHandler.advertisedName): the
    // stack's cached device.name does not follow a device that changes its name, so the
    // name-impersonation check never saw the changes.
    val deviceName = com.flockyou.detection.handler.BleDetectionHandler.advertisedName(
        scanResult.scanRecord?.deviceName, device.name
    )
    val rssi = scanResult.rssi

    // Extract service UUIDs
    val serviceUuids = scanResult.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()

    // Extract manufacturer data
    val manufacturerData = mutableMapOf<Int, String>()
    scanResult.scanRecord?.manufacturerSpecificData?.let { data ->
        for (i in 0 until data.size()) {
            val key = data.keyAt(i)
            val value = data.valueAt(i)
            manufacturerData[key] = value.joinToString("") { "%02X".format(it) }
        }
    }

    // advertisingRate is supplied by the caller (processBleScanResult), which makes the single
    // ScanningServiceState.trackPacket() call for this advertisement. Tracking it again here
    // counted every packet twice and doubled the rate used for Signal-trigger spike detection.

    // Build the detection context. One read of the location, so position, accuracy and age
    // belong to the same fix.
    val location = currentLocation
    val context = BleDetectionContext(
        macAddress = macAddress,
        deviceName = deviceName,
        rssi = rssi,
        serviceUuids = serviceUuids,
        manufacturerData = manufacturerData,
        advertisingRate = advertisingRate,
        timestamp = System.currentTimeMillis(),
        latitude = location?.latitude,
        longitude = location?.longitude,
        locationAccuracyMeters = location?.takeIf { it.hasAccuracy() }?.accuracy,
        // Age of the fix: a tracker sighting is only placed at a recent position
        locationAgeMs = location?.let {
            (android.os.SystemClock.elapsedRealtime() - it.fixElapsedRealtimeMs()).coerceAtLeast(0L)
        },
        lastMotionAtMs = com.flockyou.detection.framework.DeviceMotionMonitor.run {
            ensureStarted(this@processBleWithHandler)
            lastMotionAtOrNull()
        },
        motionMonitoredSinceMs = com.flockyou.detection.framework.DeviceMotionMonitor.monitoringSinceOrNull(),
        fastPairServiceData = com.flockyou.detection.handler.BleDetectionHandler.fastPairServiceDataHex(scanResult.scanRecord),
        serviceData16 = com.flockyou.detection.handler.BleDetectionHandler.serviceData16Hex(scanResult.scanRecord),
        serviceData128 = com.flockyou.detection.handler.BleDetectionHandler.serviceData128Hex(scanResult.scanRecord),
        isConnectable = scanResult.isConnectable, // API 26+, minSdk is 26
        advertiseFlags = scanResult.scanRecord?.advertiseFlags?.takeIf { it >= 0 } // -1: no Flags field
    )

    // Delegate to the handler
    return bleDetectionHandler.handleDetection(context)
}

/**
 * Process WiFi scan results using the RogueWifiMonitor and RfSignalAnalyzer.
 *
 * This method handles the legacy RogueWifiMonitor integration for advanced
 * detection (evil twins, deauth attacks, following networks). The primary
 * SSID/MAC pattern matching is now handled by WifiDetectionHandler.processData()
 * which is called separately in processWifiScanResults().
 *
 * @param scanResults The list of WiFi scan results
 */
internal fun ScanningService.processWifiWithHandler(
    scanResults: List<android.net.wifi.ScanResult>,
    // Set for a monitor-mode batch: RfSignalAnalyzer.analyzeMonitorBatch
    monitorPlan: MonitorPlan? = null
) {
    // Feed results to Rogue WiFi Monitor for evil twin/rogue AP detection (the signature
    // matching of the same scan is done by WifiDetectionHandler in ScanningServiceScanResults.kt)
    rogueWifiMonitor?.let { monitor ->
        // Privacy state for the monitor's place memory, then its stored part (WifiPlacePersistence.kt)
        prepareWifiPlaceMemory(monitor)
        monitor.processScanResults(scanResults)
        syncWifiPlaceMemory(monitor, scanResults)
    }

    // Feed results to RF Signal Analyzer for spectrum analysis (only if RF detection enabled)
    if (currentDetectionSettings?.enableRfDetection == true) {
        if (monitorPlan != null) rfSignalAnalyzer?.analyzeMonitorBatch(scanResults, monitorPlan)
        else rfSignalAnalyzer?.analyzeWifiScan(scanResults)
    }
}

/**
 * Process a satellite anomaly using the SatelliteDetectionHandler.
 *
 * Converts the SatelliteAnomaly to a detection with appropriate threat
 * levels and NTN-specific analysis.
 *
 * @param anomaly The satellite anomaly from SatelliteMonitor
 * @param connectionState Current satellite connection state
 * @return Detection if the anomaly meets severity thresholds, null otherwise
 */
internal suspend fun ScanningService.processSatelliteWithHandler(
    anomaly: com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly,
    connectionState: com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
): Detection? {
    return satelliteDetectionHandler.handleAnomaly(
        anomaly = anomaly,
        connectionState = connectionState,
        latitude = currentLocation?.latitude,
        longitude = currentLocation?.longitude
    )
}

// ==================== LLM Warm-up ====================

/**
 * Warm up the LLM engine in the background.
 * This pre-initializes the engine and runs a simple test inference to ensure
 * the first real FP analysis is fast.
 *
 * Runs asynchronously in serviceScope so it doesn't block scanning startup.
 * Failures are logged but don't crash the service - we fall back to rule-based.
 */
internal fun ScanningService.warmUpLlmEngine() {
    serviceScope.launch {
        try {
            Log.i(TAG, "Starting LLM warm-up in background...")
            val startTime = System.currentTimeMillis()

            // Check if LLM engine is available
            val activeEngine = llmEngineManager.activeEngine.value
            if (activeEngine == com.flockyou.ai.LlmEngine.RULE_BASED) {
                Log.d(TAG, "LLM warm-up skipped - using rule-based engine only")
                return@launch
            }

            // Run a simple test prompt to warm up the model
            // This forces the model to load into memory and JIT compile
            val warmupPrompt = "Classify: Is a device named 'TestDevice' a surveillance device? Answer YES or NO."
            val response = llmEngineManager.generateResponse(warmupPrompt)

            val elapsed = System.currentTimeMillis() - startTime
            if (response != null) {
                Log.i(TAG, "LLM warm-up completed in ${elapsed}ms (engine: ${llmEngineManager.activeEngine.value})")
            } else {
                Log.w(TAG, "LLM warm-up completed but returned null response (engine may fall back to rule-based)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "LLM warm-up failed (will use rule-based FP analysis): ${e.message}")
            // Don't rethrow - warm-up failure is not critical
        }
    }
}

// ==================== Cross-Domain Correlation Alerts ====================

/**
 * Alert user of a critical correlated threat.
 */
internal fun ScanningService.alertUserOfCorrelation(correlation: com.flockyou.ai.correlation.CorrelatedThreat) {
    // Create an alert notification for critical correlations
    val notifSettings = currentNotificationSettings
    if (!notifSettings.enabled || !notifSettings.criticalAlertsEnabled) return

    // Correlations are CRITICAL: quiet hours do not silence them, but Do Not Disturb does
    // unless the user allowed critical alerts to bypass it. Sound/vibrate switches apply.
    val dndSilenced = isDoNotDisturbActive() && !notifSettings.bypassDnd
    val audible = notifSettings.sound && !dndSilenced
    val vibrateNow = notifSettings.vibrate && !dndSilenced

    try {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager

        // Create high-priority alert channel if needed
        // The original channel was created with a fixed vibration pattern, which Android
        // does not let an app change afterwards. Replace it.
        notificationManager.deleteNotificationChannel("flockyou_correlation_alert")
        val alertChannel = NotificationChannel(
            "flockyou_correlation_alert_v2",
            "Correlation Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Critical cross-domain surveillance correlation alerts"
            // Vibration is done directly (below) so the user's vibrate switch and pattern
            // are honoured; a channel-level pattern cannot be changed after creation.
            enableVibration(false)
        }
        notificationManager.createNotificationChannel(alertChannel)

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("correlation_id", correlation.id)
        }
        // One notification per correlation type, replaced in place: a new alert of the same
        // type updates it (and its deep link) instead of stacking another one
        val notificationId = com.flockyou.util.NotificationIds.correlationAlert(correlation.correlationType.ordinal)
        val pendingIntent = PendingIntent.getActivity(
            this, notificationId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, "flockyou_correlation_alert_v2")
            .setSmallIcon(R.drawable.ic_warning)
            .setContentTitle("CRITICAL: ${correlation.correlationType.displayName}")
            .setContentText(correlation.primaryThreatIndicator)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "${correlation.primaryThreatIndicator}\n\n" +
                "Domains: ${correlation.involvedDomains.joinToString(", ")}\n" +
                "Confidence: ${(correlation.correlationScore * 100).toInt()}%\n\n" +
                "Tap for details and recommendations."
            ))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVisibility(
                if (notifSettings.showOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC
                else NotificationCompat.VISIBILITY_SECRET
            )
            .setSilent(!audible)
            .build()

        notificationManager.notify(notificationId, notification)
        if (vibrateNow) {
            vibrateForAlert(com.flockyou.data.AlertPolicy.vibrationPattern(notifSettings, ThreatLevel.CRITICAL))
        }
        Log.i(TAG, "Sent correlation alert notification: ${correlation.correlationType.displayName}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to send correlation alert: ${e.message}", e)
    }
}
