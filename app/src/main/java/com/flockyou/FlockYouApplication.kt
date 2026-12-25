package com.flockyou

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.data.AiSettingsRepository
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.OuiSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.OuiRepository
import com.flockyou.service.BootReceiver
import com.flockyou.service.ScanningService
import com.flockyou.service.nuke.NukeTriggerMonitor
import com.flockyou.security.SecureFileWiper
import com.flockyou.update.AppUpdateSettingsRepository
import com.flockyou.update.AppUpdateWorker
import com.flockyou.util.NotificationChannelIds
import com.flockyou.worker.BackgroundAnalysisWorker
import com.flockyou.worker.DataRetentionWorker
import com.flockyou.worker.DeadManSwitchWorker
import com.flockyou.worker.OuiUpdateWorker
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class FlockYouApplication : Application(), Configuration.Provider {

    companion object {
        private const val TAG = "FlockYouApplication"
    }

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var ouiSettingsRepository: OuiSettingsRepository

    @Inject
    lateinit var ouiRepository: OuiRepository

    @Inject
    lateinit var appUpdateSettingsRepository: AppUpdateSettingsRepository

    @Inject
    lateinit var aiSettingsRepository: AiSettingsRepository

    @Inject
    lateinit var detectionAnalyzer: DetectionAnalyzer

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var privacySettingsRepository: PrivacySettingsRepository

    // Startup work must never take the process down: an uncaught exception here (DataStore /
    // database / WorkManager failure) would crash every process of this always-on OEM app on
    // each start, and the service watchdog would keep restarting it.
    private val startupExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Startup task failed", throwable)
    }

    private val applicationScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default + startupExceptionHandler)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()

        // Create all notification channels at app startup
        createNotificationChannels()

        // Wipe triggers that need runtime registration (connectivity, USB state).
        // Wanted in every process so they keep working while only :scanning is alive.
        NukeTriggerMonitor.start(this)

        // Everything below belongs to the main process. Application.onCreate also runs
        // in the :scanning service process, where loading the AI model wastes memory
        // and where two processes would race to (re)schedule the same WorkManager jobs.
        if (!isMainProcess()) {
            Log.d(TAG, "Secondary process - skipping main-process initialization")
            return
        }

        // OEM first-run defaults and auto-start. Main process only: run from the :scanning
        // process this started the service from inside itself on every (re)start.
        initializeOemBackground()

        // Initialize OUI database updates
        applicationScope.launch {
            initializeOuiUpdates()
        }

        // Daily self-update check (OEM and sideload builds, opt-in): scheduled while on, cancelled otherwise
        applicationScope.launch {
            AppUpdateWorker.applySetting(this@FlockYouApplication, appUpdateSettingsRepository.settings.first())
        }

        // Initialize AI model if enabled
        applicationScope.launch {
            initializeAiModel()
        }

        // Initialize dead man's switch if enabled
        applicationScope.launch {
            initializeDeadManSwitch()
        }

        // Move duress PIN hash and danger zones stored in plaintext by older versions
        // into their Keystore-encrypted fields (one-time, idempotent)
        applicationScope.launch {
            nukeSettingsRepository.migrateSensitiveFields()
        }

        // Enforce the detection retention period: schedule the cleanup from the stored
        // period now and reschedule whenever it changes, wherever it is written
        applicationScope.launch {
            privacySettingsRepository.settings
                .map { it.retentionPeriod }
                .distinctUntilChanged()
                .collect { period ->
                    DataRetentionWorker.schedulePeriodicCleanupHours(this@FlockYouApplication, period.hours)
                }
        }

        // Builds before database encryption left an unencrypted copy of the history behind
        applicationScope.launch(Dispatchers.IO) {
            SecureFileWiper.deleteLegacyUnencryptedDatabase(this@FlockYouApplication)
        }

        // Plaintext export copies left in the cache by a previous run (share sheet). Main
        // process only: this process writes them, and a restart of :scanning must not delete
        // a copy that is being shared right now.
        applicationScope.launch(Dispatchers.IO) {
            try {
                com.flockyou.export.ExportShareFiles.wipe(cacheDir)
            } catch (e: Exception) {
                Log.w(TAG, "Could not wipe export copies: ${e.message}")
            }
        }
    }

    private fun isMainProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            val pid = android.os.Process.myPid()
            (getSystemService(ACTIVITY_SERVICE) as? android.app.ActivityManager)
                ?.runningAppProcesses
                ?.firstOrNull { it.pid == pid }
                ?.processName
        }
        // Unknown name: behave as before rather than skip initialization
        return processName == null || processName == packageName
    }

    /**
     * Initialize OEM-specific background scanning behavior.
     * For OEM builds, this ensures the scanning service starts automatically
     * and runs continuously in the background.
     */
    private fun initializeOemBackground() {
        // Set OEM defaults on first run
        BootReceiver.initializeOemDefaults(this)

        // For OEM builds, auto-start the scanning service - but only while it is enabled.
        // The enabled flag defaults to true on OEM (one-time defaults above) and is cleared
        // when the user stops scanning; starting unconditionally here overrode that stop
        // every time the app process was created.
        if (BuildConfig.IS_OEM_BUILD) {
            if (BootReceiver.isServiceEnabled(this)) {
                Log.i(TAG, "OEM build, service enabled - starting background scanning service")
                startScanningService()
            } else {
                Log.i(TAG, "OEM build, scanning stopped by user - not auto-starting")
            }
            // Watch the :scanning process and restart it as soon as it dies
            com.flockyou.service.OemScanSupervisor.start(this)
        }
    }

    /**
     * Start the scanning service as a foreground service.
     */
    private fun startScanningService() {
        try {
            val serviceIntent = Intent(this, ScanningService::class.java).apply {
                action = "com.flockyou.START_SCANNING"
            }

            ContextCompat.startForegroundService(this, serviceIntent)

            // The enabled flag is not written here: it is owned by the service (start/stop
            // commands) and by the one-time OEM defaults.
            Log.i(TAG, "Scanning service start requested")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start scanning service", e)
        }
    }

    private fun createNotificationChannels() {
        val notificationManager = getSystemService(NotificationManager::class.java)

        // Scanning service channel (low priority, always-on)
        val scanningChannel = NotificationChannel(
            NotificationChannelIds.SCANNING,
            "Scanning Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Background surveillance device detection service"
            setShowBadge(false)
        }

        // Detection alerts channel (high priority, bypasses DND). No channel vibration: the
        // service vibrates itself according to the vibrate setting and chosen pattern
        // (DetectionProcessor.alertUser). A channel's vibration is fixed once created, so
        // with it on, vibration could not be turned off and the phone vibrated twice.
        val detectionAlertsChannel = NotificationChannel(
            NotificationChannelIds.DETECTION_ALERTS,
            "Detection Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when surveillance devices are detected"
            enableVibration(false)
            vibrationPattern = null
            setShowBadge(true)
            setBypassDnd(true)
        }

        // Dead man's switch warning channel (high priority, bypasses DND)
        val deadManSwitchChannel = NotificationChannel(
            NotificationChannelIds.DEAD_MAN_SWITCH,
            "Dead Man's Switch Warning",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Warning before automatic data wipe"
            enableVibration(true)
            setShowBadge(true)
            setBypassDnd(true)
        }

        // Critical alerts channel (max priority, bypasses DND)
        val criticalAlertsChannel = NotificationChannel(
            NotificationChannelIds.CRITICAL_ALERTS,
            "Critical Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Critical security alerts requiring immediate attention"
            // See detectionAlertsChannel: vibration is done by the app
            enableVibration(false)
            vibrationPattern = null
            setShowBadge(true)
            setBypassDnd(true)
        }

        // Updates channel (default priority)
        val updatesChannel = NotificationChannel(
            NotificationChannelIds.UPDATES,
            "App Updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifications about app updates and new features"
            setShowBadge(false)
        }

        // Scanning stopped and could not be restarted from the background
        val serviceStatusChannel = NotificationChannel(
            NotificationChannelIds.SERVICE_STATUS,
            "Scanning Status",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Tells you when background scanning stopped and needs the app opened"
            setShowBadge(false)
        }

        notificationManager.createNotificationChannels(
            listOf(
                scanningChannel,
                detectionAlertsChannel,
                deadManSwitchChannel,
                criticalAlertsChannel,
                updatesChannel,
                serviceStatusChannel
            )
        )

        // The pre-v2 alert channels had vibration fixed on; remove them
        for (legacyId in NotificationChannelIds.LEGACY_ALERT_CHANNELS) {
            try {
                notificationManager.deleteNotificationChannel(legacyId)
            } catch (e: Exception) {
                Log.w(TAG, "Could not delete legacy channel $legacyId: ${e.message}")
            }
        }
    }

    private suspend fun initializeOuiUpdates() {
        val settings = ouiSettingsRepository.settings.first()

        // NETWORK: automatic OUI updates are opt-in (off by default). Nothing here touches the
        // network unless the user turned them on: with the setting off the periodic job is
        // cancelled (also one left over from a version where it defaulted to on). When on,
        // OuiUpdateWorker downloads NetworkConfig.OUI_DATABASE_URL through TorAwareHttpClient.
        OuiUpdateWorker.applyAutoUpdateSetting(this, settings)

        // If the table is empty (first launch, or after the database was reset), load the
        // bundled assets/oui.csv. This run never downloads.
        if (!ouiRepository.hasData()) {
            OuiUpdateWorker.seedFromBundledAssets(this)
        }
    }

    private suspend fun initializeAiModel() {
        val settings = aiSettingsRepository.settings.first()

        // Initialize the AI model if AI analysis is enabled
        if (settings.enabled) {
            detectionAnalyzer.initializeModel()

            // Schedule background analysis if FP filtering is enabled
            if (settings.enableFalsePositiveFiltering) {
                BackgroundAnalysisWorker.schedule(this)
                // Also schedule the pending analysis worker to catch unanalyzed detections
                // This runs more frequently (every 15 min) to ensure detections get analyzed
                // even when screen is locked during background scanning
                BackgroundAnalysisWorker.schedulePendingAnalysis(this)
            }
        } else {
            // Cancel background analysis if AI is disabled
            BackgroundAnalysisWorker.cancel(this)
        }
    }

    private suspend fun initializeDeadManSwitch() {
        val settings = nukeSettingsRepository.settings.first()

        // Schedule or cancel the dead man's switch based on settings
        if (settings.nukeEnabled && settings.deadManSwitchEnabled) {
            // Schedule periodic checks (every 30 minutes) first: a failure to open the
            // encrypted prefs below must not leave the switch unscheduled
            DeadManSwitchWorker.schedule(this, checkIntervalMinutes = 30)
            // Initialize the last auth time if this is the first run
            try {
                DeadManSwitchWorker.initializeIfNeeded(this)
            } catch (e: Exception) {
                Log.e(TAG, "Dead man's switch state unavailable", e)
            }
        } else {
            // Cancel if disabled
            DeadManSwitchWorker.cancel(this)
        }
    }
}
