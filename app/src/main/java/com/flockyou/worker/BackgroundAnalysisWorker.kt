package com.flockyou.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.flockyou.BuildConfig
import com.flockyou.R
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ai.EngineStatus
import com.flockyou.ai.FalsePositiveAnalyzer
import com.flockyou.ai.FalsePositiveResult
import com.flockyou.ai.FpAnalysisMethod
import com.flockyou.ai.LlmEngine
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.AiModel
import com.flockyou.data.AiSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Background worker that pre-processes detections with LLM analysis during idle time.
 *
 * This worker runs periodically to analyze detections that haven't been processed yet,
 * computing false positive scores and caching results for immediate display when the
 * user views detections.
 *
 * Benefits:
 * - Detections are pre-analyzed before user views them
 * - LLM analysis happens during device idle time, saving battery
 * - Results are cached for instant display
 * - Reduces UI latency when viewing detection details
 */
@HiltWorker
class BackgroundAnalysisWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val detectionRepository: DetectionRepository,
    private val detectionAnalyzer: DetectionAnalyzer,
    private val falsePositiveAnalyzer: FalsePositiveAnalyzer,
    private val llmEngineManager: LlmEngineManager,
    private val aiSettingsRepository: AiSettingsRepository
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val TAG = "BackgroundAnalysisWorker"
        const val WORK_NAME = "background_analysis"
        const val HIGH_PRIORITY_WORK_NAME = "high_priority_analysis"
        const val PENDING_ANALYSIS_WORK_NAME = "pending_analysis"
        // Tag on the per-detection requests, which are not unique work, so cancel() reaches them
        const val SPECIFIC_DETECTIONS_TAG = "specific_detections"

        // Batch processing limits
        const val DEFAULT_BATCH_SIZE = 15
        const val MIN_BATCH_SIZE = 5
        const val MAX_BATCH_SIZE = 25

        // Priority-based batch sizes
        const val HIGH_PRIORITY_BATCH_SIZE = 3  // Analyze fewer but faster
        const val LOW_PRIORITY_BATCH_SIZE = 20  // Analyze more during idle

        // Input data keys
        const val KEY_BATCH_SIZE = "batch_size"
        const val KEY_FORCE_REANALYZE = "force_reanalyze"
        const val KEY_PRIORITY_MODE = "priority_mode"
        const val KEY_DETECTION_IDS = "detection_ids"

        // Priority modes
        const val PRIORITY_HIGH = "high"      // High-threat detections - run immediately
        const val PRIORITY_NORMAL = "normal"  // Normal batch processing
        const val PRIORITY_LOW = "low"        // Low-threat only - run during idle
        const val PRIORITY_PENDING = "pending" // Unanalyzed detections only - runs frequently

        // Foreground notification ID (unique to avoid conflicts with other notifications)
        private const val FOREGROUND_NOTIFICATION_ID = 9001

        // Upper bound on an LLM description stored in Detection.analysisText (its own column
        // since schema 18; the former 600-character cut lost the actions and context sections)
        private const val MAX_DESCRIPTION_CHARS = 8_000

        // Analysis age threshold - re-analyze detections older than this
        internal const val ANALYSIS_STALE_THRESHOLD_MS = 24 * 60 * 60 * 1000L // 24 hours

        // Repeat interval
        private const val REPEAT_INTERVAL_MINUTES = 45L
        private const val FLEX_INTERVAL_MINUTES = 15L

        /**
         * Schedule periodic background analysis.
         * Runs every 45 minutes with a 15-minute flex window, preferring when device is idle.
         */
        fun schedule(context: Context, batchSize: Int = DEFAULT_BATCH_SIZE) {
            val actualBatchSize = batchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)

            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, actualBatchSize)
                .build()

            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                // Prefer idle time but don't require it - analysis is lightweight
                .setRequiresDeviceIdle(false)
                .build()

            val workRequest = PeriodicWorkRequestBuilder<BackgroundAnalysisWorker>(
                REPEAT_INTERVAL_MINUTES, TimeUnit.MINUTES,
                FLEX_INTERVAL_MINUTES, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setInputData(inputData)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Scheduled periodic background analysis (batch: $actualBatchSize, interval: ${REPEAT_INTERVAL_MINUTES}min)")
            }
        }

        /**
         * Schedule periodic background analysis that only runs when device is idle.
         * More battery-efficient but may run less frequently.
         */
        fun scheduleIdleOnly(context: Context, batchSize: Int = DEFAULT_BATCH_SIZE) {
            val actualBatchSize = batchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)

            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, actualBatchSize)
                .build()

            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(true)
                .build()

            val workRequest = PeriodicWorkRequestBuilder<BackgroundAnalysisWorker>(
                60, TimeUnit.MINUTES,  // Longer interval for idle-only
                30, TimeUnit.MINUTES   // Wider flex window
            )
                .setConstraints(constraints)
                .setInputData(inputData)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Scheduled idle-only background analysis (batch: $actualBatchSize)")
            }
        }

        /**
         * Trigger immediate analysis run.
         */
        fun triggerImmediate(
            context: Context,
            batchSize: Int = DEFAULT_BATCH_SIZE,
            forceReanalyze: Boolean = false
        ): java.util.UUID {
            val actualBatchSize = batchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)

            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, actualBatchSize)
                .putBoolean(KEY_FORCE_REANALYZE, forceReanalyze)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<BackgroundAnalysisWorker>()
                .setInputData(inputData)
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "${WORK_NAME}_immediate",
                ExistingWorkPolicy.REPLACE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Triggered immediate background analysis (batch: $actualBatchSize, force: $forceReanalyze)")
            }
            return workRequest.id
        }

        /**
         * Cancel background analysis work.
         */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork("${WORK_NAME}_immediate")
            WorkManager.getInstance(context).cancelUniqueWork("${WORK_NAME}_low_priority")
            WorkManager.getInstance(context).cancelUniqueWork(HIGH_PRIORITY_WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork(PENDING_ANALYSIS_WORK_NAME)
            // triggerForDetections() enqueues non-unique requests: cancel them by tag
            WorkManager.getInstance(context).cancelAllWorkByTag(SPECIFIC_DETECTIONS_TAG)
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Cancelled background analysis work")
            }
        }

        /**
         * Trigger high-priority analysis for critical detections.
         * This runs immediately without constraints, analyzing only high-threat detections.
         * Use this when a new high-threat detection is found.
         */
        fun triggerHighPriority(context: Context): java.util.UUID {
            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, HIGH_PRIORITY_BATCH_SIZE)
                .putString(KEY_PRIORITY_MODE, PRIORITY_HIGH)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<BackgroundAnalysisWorker>()
                .setInputData(inputData)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .addTag("high_priority")
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                HIGH_PRIORITY_WORK_NAME,
                ExistingWorkPolicy.KEEP,  // Don't replace if already running
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Triggered HIGH PRIORITY analysis (expedited)")
            }
            return workRequest.id
        }

        /**
         * Trigger high-priority analysis for specific detections by ID.
         * Use this when you have specific detections that need immediate analysis.
         */
        fun triggerForDetections(
            context: Context,
            detectionIds: List<String>
        ): java.util.UUID {
            if (detectionIds.isEmpty()) {
                throw IllegalArgumentException("detectionIds cannot be empty")
            }

            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, detectionIds.size.coerceAtMost(MAX_BATCH_SIZE))
                .putString(KEY_PRIORITY_MODE, PRIORITY_HIGH)
                .putStringArray(KEY_DETECTION_IDS, detectionIds.toTypedArray())
                .build()

            val workRequest = OneTimeWorkRequestBuilder<BackgroundAnalysisWorker>()
                .setInputData(inputData)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .addTag(SPECIFIC_DETECTIONS_TAG)
                .build()

            // Not unique work (several may run in parallel); cancel() reaches it by tag
            WorkManager.getInstance(context).enqueue(workRequest)

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Triggered analysis for ${detectionIds.size} specific detections")
            }
            return workRequest.id
        }

        /**
         * Schedule low-priority analysis for low-threat detections.
         * Only runs when device is idle and battery is not low.
         * Processes larger batches since there's no urgency.
         */
        fun scheduleLowPriority(context: Context) {
            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, LOW_PRIORITY_BATCH_SIZE)
                .putString(KEY_PRIORITY_MODE, PRIORITY_LOW)
                .build()

            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(true)  // Only when truly idle
                .build()

            val workRequest = PeriodicWorkRequestBuilder<BackgroundAnalysisWorker>(
                90, TimeUnit.MINUTES,  // Less frequent for low priority
                45, TimeUnit.MINUTES   // Wide flex window
            )
                .setConstraints(constraints)
                .setInputData(inputData)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG)
                .addTag("low_priority")
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "${WORK_NAME}_low_priority",
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Scheduled low-priority background analysis (idle-only, batch: $LOW_PRIORITY_BATCH_SIZE)")
            }
        }

        /**
         * Schedule periodic analysis specifically for unanalyzed detections.
         * This runs more frequently (every 15 minutes) with minimal constraints
         * to ensure detections get analyzed even when the screen is locked.
         *
         * This is important because:
         * - Scanning continues in background when screen is locked
         * - New detections need analysis to show accurate threat assessments
         * - Users may unlock phone to check and expect results to be ready
         */
        fun schedulePendingAnalysis(context: Context, batchSize: Int = DEFAULT_BATCH_SIZE) {
            val actualBatchSize = batchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)

            val inputData = Data.Builder()
                .putInt(KEY_BATCH_SIZE, actualBatchSize)
                .putString(KEY_PRIORITY_MODE, PRIORITY_PENDING)
                .build()

            // Minimal constraints - we want this to run even when screen is locked
            // Only require battery not critically low
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(false)  // Run even when device is active
                .setRequiresCharging(false)    // Don't require charging
                .build()

            val workRequest = PeriodicWorkRequestBuilder<BackgroundAnalysisWorker>(
                15, TimeUnit.MINUTES,  // Run every 15 minutes
                5, TimeUnit.MINUTES    // 5-minute flex window
            )
                .setConstraints(constraints)
                .setInputData(inputData)
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,  // Linear backoff for faster retry
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG)
                .addTag("pending_analysis")
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PENDING_ANALYSIS_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Scheduled pending analysis worker (batch: $actualBatchSize, interval: 15min)")
            }
        }

        /**
         * Cancel the pending analysis worker.
         */
        fun cancelPendingAnalysis(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PENDING_ANALYSIS_WORK_NAME)
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Cancelled pending analysis work")
            }
        }
    }

    /** Selection logic, kept free of WorkManager so it can be unit tested. */
    internal object Selection {
        /**
         * Detections a periodic run should (re)analyse, highest threat and most recent first.
         *
         * A detection whose analysis result was stored less than [ANALYSIS_STALE_THRESHOLD_MS]
         * ago is skipped, so successive runs move on to the rest instead of re-analysing the
         * same top-N every time. A detection with only a rule-based result (`llmAnalyzed`
         * false) stays a candidate while an LLM is wanted ([llmWanted]), so the filter is
         * also correct when the scanner stamps `analyzedAt` at insert (rule-based score).
         *
         * Priority modes:
         * - HIGH: Only HIGH and CRITICAL threat detections (analyze immediately)
         * - NORMAL: All detections, prioritized by threat level
         * - LOW: Only LOW and INFO threat detections (defer to idle time)
         */
        fun selectDetectionsForAnalysis(
            allDetections: List<Detection>,
            batchSize: Int,
            forceReanalyze: Boolean,
            priorityMode: String = PRIORITY_NORMAL,
            llmWanted: Boolean = false,
            now: Long = System.currentTimeMillis()
        ): List<Detection> {
            val staleThreshold = now - ANALYSIS_STALE_THRESHOLD_MS

            // Filter by priority mode
            val byPriority = when (priorityMode) {
                PRIORITY_HIGH -> allDetections.filter {
                    it.threatLevel == com.flockyou.data.model.ThreatLevel.HIGH ||
                        it.threatLevel == com.flockyou.data.model.ThreatLevel.CRITICAL
                }
                PRIORITY_LOW -> allDetections.filter {
                    it.threatLevel == com.flockyou.data.model.ThreatLevel.LOW ||
                        it.threatLevel == com.flockyou.data.model.ThreatLevel.INFO
                }
                else -> allDetections  // PRIORITY_NORMAL - all detections
            }

            // Skip detections analysed more recently than the stale threshold
            val filteredDetections = if (forceReanalyze) {
                byPriority
            } else {
                byPriority.filter { isStale(it, staleThreshold) || (llmWanted && !it.llmAnalyzed) }
            }

            if (filteredDetections.isEmpty()) {
                return emptyList()
            }

            val order = compareByDescending<Detection> { it.threatLevel.severity }
                .thenByDescending { it.lastSeenTimestamp }

            if (forceReanalyze) {
                return filteredDetections.sortedWith(order).take(batchSize)
            }
            // Normal mode: active detections first; if none, all filtered ones
            val sortedActive = filteredDetections.filter { it.isActive }.sortedWith(order).take(batchSize)
            return sortedActive.ifEmpty { filteredDetections.sortedWith(order).take(batchSize) }
        }

        /** True if no analysis result was stored, or it was stored before [staleThreshold]. */
        fun isStale(detection: Detection, staleThreshold: Long): Boolean {
            val analyzedAt = detection.analyzedAt ?: return true
            return analyzedAt < staleThreshold
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val batchSize = inputData.getInt(KEY_BATCH_SIZE, DEFAULT_BATCH_SIZE)
        val forceReanalyze = inputData.getBoolean(KEY_FORCE_REANALYZE, false)
        val priorityMode = inputData.getString(KEY_PRIORITY_MODE) ?: PRIORITY_NORMAL
        val specificDetectionIds = inputData.getStringArray(KEY_DETECTION_IDS)?.toList()

        // No setForeground() here. The high-priority and specific-detection requests are
        // expedited: on Android 12+ WorkManager runs them as expedited jobs, and below it
        // puts them in its foreground service itself through getForegroundInfo(). Calling
        // setForeground() from the worker started SystemForegroundService from the background
        // on a busy main thread; when startForeground() missed the platform's deadline the
        // main process died with ForegroundServiceDidNotStartInTimeException (seen on a
        // drive). The periodic and pending-only runs are ordinary jobs and need no service.

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Starting background analysis (batch: $batchSize, priority: $priorityMode, " +
                    "force: $forceReanalyze, specific: ${specificDetectionIds?.size ?: 0})")
        }

        try {
            // Check if AI analysis is enabled.
            // Specific detection triggers still run with AI off, but only the rule-based
            // false-positive scoring: no LLM is loaded or used (see analyzeDetections).
            val aiSettings = aiSettingsRepository.settings.first()
            val isSpecificDetectionTrigger = !specificDetectionIds.isNullOrEmpty()
            val llmAllowed = aiSettings.enabled && aiSettings.selectedModel != AiModel.RULE_BASED.id

            if (!aiSettings.enabled && !isSpecificDetectionTrigger) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "AI analysis is disabled, skipping background analysis")
                }
                return@withContext Result.success()
            }

            // Check if FP filtering is enabled (but allow specific triggers to proceed)
            if (!aiSettings.enableFalsePositiveFiltering && !isSpecificDetectionTrigger) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "False positive filtering is disabled, skipping background analysis")
                }
                return@withContext Result.success()
            }

            // Get all detections
            val allDetections = detectionRepository.getAllDetectionsSnapshot()

            if (allDetections.isEmpty()) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "No detections to analyze")
                }
                return@withContext Result.success()
            }

            // Select detections based on priority mode
            val detectionsToAnalyze = when {
                // If specific detection IDs are provided, analyze those
                !specificDetectionIds.isNullOrEmpty() -> {
                    val idSet = specificDetectionIds.toSet()
                    allDetections.filter { it.id in idSet }
                }
                // For PRIORITY_PENDING, query specifically for unanalyzed detections
                priorityMode == PRIORITY_PENDING -> {
                    val pendingDetections = detectionRepository.getDetectionsPendingFpAnalysis(batchSize)
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "Found ${pendingDetections.size} detections pending analysis")
                    }
                    pendingDetections
                }
                // Otherwise use priority-based selection
                else -> Selection.selectDetectionsForAnalysis(
                    allDetections,
                    batchSize,
                    forceReanalyze,
                    priorityMode,
                    llmWanted = llmAllowed
                )
            }

            if (detectionsToAnalyze.isEmpty()) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "No detections to analyze for priority: $priorityMode")
                }
                return@withContext Result.success()
            }

            if (BuildConfig.DEBUG) {
                val threatBreakdown = detectionsToAnalyze.groupBy { it.threatLevel }.mapValues { it.value.size }
                Log.d(TAG, "Analyzing ${detectionsToAnalyze.size} detections (priority: $priorityMode, threats: $threatBreakdown)")
            }

            // Analyze detections and cache results
            val results = analyzeDetections(detectionsToAnalyze, llmAllowed)

            if (BuildConfig.DEBUG) {
                val successCount = results.count { it.value != null }
                Log.d(TAG, "Background analysis complete: $successCount/${detectionsToAnalyze.size} successful (priority: $priorityMode)")
            }

            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // worker stopped (e.g. cancel() after AI was turned off)
        } catch (e: Exception) {
            Log.e(TAG, "Background analysis failed", e)

            // Retry on transient failures
            if (isTransientFailure(e)) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "Will retry due to transient failure")
                }
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    /** Used by WorkManager for expedited work on Android 11 and below (see doWork). */
    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo()

    /** The notification WorkManager shows when it runs this worker in its foreground service. */
    private fun createForegroundInfo(): ForegroundInfo {
        val channelId = "background_analysis_channel"
        val channelName = "Background Analysis"

        // Create notification channel for Android O and above
        val channel = NotificationChannel(
            channelId,
            channelName,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Analyzing detections in background"
            setShowBadge(false)
        }
        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.drawable.ic_radar)
            .setContentTitle("Analyzing detections")
            .setContentText("Processing surveillance detection data")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    /**
     * Check if a detection should trigger high-priority analysis.
     * Call this from detection handlers when a new detection is created.
     */
    fun shouldTriggerHighPriority(detection: Detection): Boolean {
        return detection.threatLevel == com.flockyou.data.model.ThreatLevel.HIGH ||
               detection.threatLevel == com.flockyou.data.model.ThreatLevel.CRITICAL
    }

    /**
     * Analyze detections using the FalsePositiveAnalyzer.
     * Results are saved to the database for persistence.
     */
    private suspend fun analyzeDetections(
        detections: List<Detection>,
        llmAllowed: Boolean
    ): Map<String, FalsePositiveResult?> {
        val results = mutableMapOf<String, FalsePositiveResult?>()

        // WorkManager can start this worker in a fresh process where engine selection has
        // not run yet. Without this the worker saw "rule-based" and never used the model.
        // (Not when AI is off: then only rule-based scoring runs.)
        if (llmAllowed && llmEngineManager.engineStatus.value is EngineStatus.NotInitialized) {
            try {
                detectionAnalyzer.initializeModel()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Engine initialization failed, continuing rule-based: ${e.message}")
            }
        }
        llmEngineManager.syncActiveEngine()

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "LLM engine status: ${llmEngineManager.activeEngine.value}, ready: ${isLlmActive()}")
        }

        for (detection in detections) {
            try {
                // The user's own verdict (reviewed / false positive / confirmed threat) is
                // final: never replace it with an automatic score.
                if (hasUserVerdict(detection.fpCategory)) {
                    results[detection.id] = null
                    continue
                }

                // Analyze for false positive, with real context (user-marked safe area)
                val fpResult = falsePositiveAnalyzer.analyzeForFalsePositive(
                    detection = detection,
                    contextInfo = falsePositiveAnalyzer.contextFor(detection),
                    tryLazyInit = llmAllowed  // Lazy LLM initialization only with AI on
                )

                results[detection.id] = fpResult

                var llmAnalyzed = fpResult.analysisMethod == FpAnalysisMethod.LLM_ENHANCED
                // The FP reason stays the FP reason; a description goes to analysisText
                var analysisText: String? = null

                // Known-surveillance / attack-tool / HIGH+ detections are never sent to the
                // LLM for a false-positive verdict (it must not be able to dismiss them).
                // They still get a descriptive LLM analysis when an LLM is active, so they
                // are not left looking permanently un-analysed.
                if (llmAllowed && !llmAnalyzed && falsePositiveAnalyzer.isExcludedFromFpAnalysis(detection) && isLlmActive()) {
                    describeWithLlm(detection)?.let { description ->
                        llmAnalyzed = true
                        analysisText = description
                    }
                }

                // Persist ONLY the analysis columns. The detection was read as a snapshot before
                // a potentially minutes-long LLM run; writing the whole row back (the previous
                // @Update of detection.copy(...)) reverted everything the scanner or user had
                // changed since: seenCount, lastSeen, rssi, location, isActive, notes, and
                // resurrected rows the user had dismissed.
                // The LLM run can take minutes: if the user gave a verdict meanwhile, keep it.
                if (hasUserVerdict(detectionRepository.getDetectionById(detection.id)?.fpCategory)) {
                    continue
                }
                detectionRepository.updateFpAnalysis(
                    detectionId = detection.id,
                    // null when the detection is not scored at all (excluded), never 0.0
                    fpScore = fpResult.storedScore,
                    fpReason = fpResult.primaryReason,
                    fpCategory = fpResult.allReasons.firstOrNull()?.category?.name,
                    llmAnalyzed = llmAnalyzed,
                    analysisText = analysisText
                )

                if (BuildConfig.DEBUG) {
                    Log.v(TAG, "Analyzed ${detection.id}: FP=${fpResult.isFalsePositive}, " +
                            "confidence=${(fpResult.confidence * 100).toInt()}%, " +
                            "method=${fpResult.analysisMethod} - saved to DB")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // worker stopped - do not swallow
            } catch (e: Exception) {
                Log.w(TAG, "Failed to analyze detection ${detection.id}: ${e.message}")
                results[detection.id] = null
            }
        }

        return results
    }

    /** `fpCategory` values written by the user's own actions all start with "USER_". */
    private fun hasUserVerdict(fpCategory: String?): Boolean =
        com.flockyou.ai.EnrichmentStatus.hasUserVerdict(fpCategory)

    /** True when an LLM engine (not rule-based) is the active engine and is loaded. */
    private fun isLlmActive(): Boolean {
        val engine = llmEngineManager.activeEngine.value
        return engine != LlmEngine.RULE_BASED && llmEngineManager.isEngineReady(engine)
    }

    /**
     * Descriptive LLM analysis for a detection that is excluded from false-positive
     * scoring. Returns the text only if an LLM actually produced it; null otherwise
     * (analysis disabled, engine busy, or it fell back to rule-based), in which case the
     * detection keeps its rule-based result and is retried on a later run.
     */
    private suspend fun describeWithLlm(detection: Detection): String? {
        val result = detectionAnalyzer.analyzeDetection(detection)
        val text = result.analysis?.trim()
        if (!result.success || text.isNullOrEmpty()) return null

        val fromLlmModel = AiModel.entries.any { it != AiModel.RULE_BASED && it.id == result.modelUsed }
        // "cached_pattern" is the analyzer's fast-path cache; with an LLM active its
        // entries are LLM results (rule-based fallbacks are not put in that cache).
        val fromLlmCache = result.modelUsed == "cached_pattern"
        if (!fromLlmModel && !fromLlmCache) return null

        return if (text.length > MAX_DESCRIPTION_CHARS) {
            text.take(MAX_DESCRIPTION_CHARS).trimEnd() + "…"
        } else {
            text
        }
    }

    /**
     * Determine if an exception is a transient failure that should be retried.
     */
    private fun isTransientFailure(e: Exception): Boolean {
        return when {
            e is java.io.IOException -> true
            e.message?.contains("timeout", ignoreCase = true) == true -> true
            e.message?.contains("memory", ignoreCase = true) == true -> true
            e.message?.contains("resource", ignoreCase = true) == true -> true
            else -> false
        }
    }
}
