package com.flockyou.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.model.*
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.security.LegacyAudioKeySweep
import com.flockyou.security.SecureMemory
import com.flockyou.service.UltrasonicFrameAnalysis.FramePeak
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Detects near-ultrasonic carriers (17.5-22 kHz by default) with the microphone.
 *
 * What it measures: tones or band-limited energy that stand above the noise floor of that
 * band, how long they are on, their on/off pattern, whether several tones alternate, sweep
 * or sound together, and whether the same carrier is heard at several places.
 *
 * What it does not do: it does not decode a beacon, and it cannot name the company or
 * product behind a carrier. Systems that only listen (audio content recognition) emit
 * nothing and cannot be detected this way.
 *
 * Also: a fingerprint of coded signals (tone set, symbol duration, repeating sequence; see
 * [UltrasonicFingerprint]) used as the identity of a carrier, a per-bucket noise floor
 * learnt for this device's microphone ([UltrasonicMicResponse]), and a check for the
 * signature of an ultrasonic microphone jammer ([UltrasonicJammerLogic]).
 *
 * Pipeline: AudioRecord -> [UltrasonicSpectrum] per frame -> [UltrasonicFrameAnalysis] per
 * scan -> carrier tracking and reporting (UltrasonicDetectorScanProcessing.kt) -> analysis
 * (UltrasonicDetectorAnalysis.kt) -> wording (UltrasonicDetectorDescriptions.kt).
 *
 * Privacy: audio is analysed frame by frame in memory for its spectrum only. Each frame is
 * zeroed after analysis. Audio is never written to disk, logged or sent anywhere.
 */
class UltrasonicDetector(
    private val context: Context,
    private val errorCallback: DetectorCallback? = null
) {

    companion object {
        internal const val TAG = "UltrasonicDetector"

        // Bounds for the anomaly list mirrored to the service and every IPC client
        internal const val MAX_DETECTED_ANOMALIES = 50
        internal const val ANOMALY_LIST_HARD_LIMIT = 200

        // A location fix older than this is not used as a sample of where a carrier was heard
        internal const val LOCATION_STALENESS_THRESHOLD_MS = 2 * 60 * 1000L

        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BUFFER_SIZE_MULTIPLIER = 4
        internal const val FFT_SIZE = DetectionConstants.Ultrasonic.FFT_SIZE

        /** Nyquist limit assumed until a capture configuration has been opened (44.1 kHz). */
        private const val DEFAULT_NYQUIST_HZ = 22_050

        // Tracking likelihood thresholds for the reported confidence
        internal const val TRACKING_LIKELIHOOD_HIGH = 80f    // CRITICAL confidence
        internal const val TRACKING_LIKELIHOOD_MEDIUM = 60f  // HIGH confidence
        internal const val TRACKING_LIKELIHOOD_LOW = 40f     // MEDIUM confidence; below: not reported

        /** A carrier with a false-positive estimate above this is noted on the timeline only. */
        internal const val FALSE_POSITIVE_SUPPRESS = 60f
        /** Above this the reported confidence is lowered one step. */
        internal const val FALSE_POSITIVE_DOWNGRADE = 40f

        // Default timing values (can be overridden by updateScanTiming)
        private const val DEFAULT_SCAN_DURATION_MS = 5_000L
        private const val DEFAULT_SCAN_INTERVAL_MS = 20_000L

        /** A carrier and an anomaly are the same when their bucket frequencies are this close (Hz). */
        const val FREQUENCY_TOLERANCE = DetectionConstants.Ultrasonic.BUCKET_HZ

        private val legacyKeysSwept = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    // Audio recording - use volatile for thread visibility
    @Volatile private var audioRecord: AudioRecord? = null
    private val audioRecordLock = Any()
    // Only one scan may own the microphone at a time
    private val scanMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile private var isMonitoring = false
    @Volatile private var detectorJob: Job? = null
    private val detectorScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Error tracking for graceful restart
    private var consecutiveFailures = 0
    private val maxConsecutiveFailures = 3

    // Configurable timing
    @Volatile private var scanDurationMs: Long = DEFAULT_SCAN_DURATION_MS
    @Volatile private var scanIntervalMs: Long = DEFAULT_SCAN_INTERVAL_MS

    // Location (last known; for display on anomalies/events)
    @Volatile internal var currentLatitude: Double? = null
    @Volatile internal var currentLongitude: Double? = null
    // Fix time of the location above. The service re-pushes its cached fix every few
    // seconds; only a fresh fix counts as a sample of where a carrier was heard.
    private val locationFixes = LocationFixTracker(LOCATION_STALENESS_THRESHOLD_MS)
    internal var elapsedClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    // Detection state. Values are immutable snapshots: the capture thread replaces an entry,
    // it never mutates one, so the IPC broadcaster can serialise what it holds at any time.
    private val lastAnomalyTimes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // BeaconDetection.trackId -> carrier. Not keyed by frequency: two emitters with different
    // fingerprints can share a bucket.
    internal val activeBeacons = java.util.concurrent.ConcurrentHashMap<String, BeaconDetection>()
    // Places a fingerprinted signal was heard at, kept after it went quiet. Memory only;
    // wiped by clearHistory(). Keyed by fingerprint.
    internal val fingerprintMemory =
        java.util.concurrent.ConcurrentHashMap<String, UltrasonicBeaconLogic.Remembered>()
    // Noise floor in dBFS, estimated from the median level of the analysed band.
    // Starts at a placeholder and is seeded from the first analysed frame.
    @Volatile internal var noiseFloorDb = -60.0
    // Analysed frames since the floor was last (re)seeded; 0: not seeded
    @Volatile private var noiseFloorFrames = 0

    // Held for the whole of processScan / processJammerScan, by clearHistory() and by
    // pruneOlderThan(): a purge cannot interleave with a scan and leave a cleared carrier
    // (with its places) re-inserted by the scan thread. Lock order: trackLock, then
    // anomalyListLock / eventHistory.
    internal val trackLock = Any()
    // Row key -> when a carrier with that row key was last heard (wall clock). Memory only;
    // used so "silent for a long time" is measured from the last hearing, not from the last
    // report (BeaconDetection.heardBeforeAt, UltrasonicRecurrencePolicy). Entries older than
    // the recurrence gap are dropped: past that gap a return alerts again anyway.
    internal val lastHeardByRowKey = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // Capture configuration that worked last (null: probe again)
    @Volatile private var captureConfig: UltrasonicCapture.Config? = null

    // Per-bucket floor of this device's microphone. Memory only, no audio.
    internal val micResponse = UltrasonicMicResponse()
    // Capture configuration the learnt response and the jammer baselines belong to
    private var learntFor: UltrasonicCapture.Config? = null

    /**
     * Whether the microphone-jammer check runs. Follows its pattern toggle (set by the
     * service's settings collector): the check costs an extra spectrum pass per frame, so
     * it is not run for reports that would be dropped anyway.
     */
    @Volatile var jammerCheckEnabled: Boolean = true
    @Volatile internal var jammerState = UltrasonicJammerLogic.State()
    /** One line on the jammer check after the last scan, for the status. */
    @Volatile internal var jammerCheckText: String? = null

    // State flows
    private val _anomalies = MutableStateFlow<List<UltrasonicAnomaly>>(emptyList())
    val anomalies: StateFlow<List<UltrasonicAnomaly>> = _anomalies.asStateFlow()

    private val _status = MutableStateFlow<UltrasonicStatus?>(null)
    val status: StateFlow<UltrasonicStatus?> = _status.asStateFlow()

    private val _events = MutableStateFlow<List<UltrasonicEvent>>(emptyList())
    val events: StateFlow<List<UltrasonicEvent>> = _events.asStateFlow()

    internal val _activeBeacons = MutableStateFlow<List<BeaconDetection>>(emptyList())
    val beaconsDetected: StateFlow<List<BeaconDetection>> = _activeBeacons.asStateFlow()

    // Oldest first, bounded (see addDetectedAnomaly). Guarded by anomalyListLock.
    private val detectedAnomalies = java.util.concurrent.CopyOnWriteArrayList<UltrasonicAnomaly>()
    private val anomalyListLock = Any()
    // Anomalies the service has processed for good; only these may be trimmed
    private val handledAnomalyIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val eventHistory = java.util.concurrent.CopyOnWriteArrayList<UltrasonicEvent>()
    private val maxEventHistory = 100

    /**
     * One carrier being tracked. Immutable: every update is a copy, so a snapshot handed to
     * the UI or to Gson never changes underneath it.
     */
    data class BeaconDetection(
        /** Key bucket of the carrier (Hz); the lowest bucket of a multi-tone signal. */
        val frequency: Int,
        val firstDetected: Long,
        val lastDetected: Long,
        val peakAmplitudeDb: Double,
        /** Scans the carrier was heard in. */
        val detectionCount: Int = 1,
        /** Measured description of the signal, e.g. "Pulsed carrier". Never a vendor. */
        val possibleSource: String,
        val latitude: Double?,
        val longitude: Double?,
        /** Mean level of each scan it was heard in (dBFS), oldest first. */
        val amplitudeHistory: List<Double> = emptyList(),
        /** Fresh location fixes taken while it was heard, oldest first. */
        val locationHistory: List<LocationEntry> = emptyList(),
        /** Measured frequency of each scan it was heard in (Hz), oldest first. */
        val frequencyHistory: List<Int> = emptyList(),
        /** True once an anomaly has been emitted for this carrier. */
        val anomalyReported: Boolean = false,
        /** True once it has been reported as heard at several places. */
        val followingReported: Boolean = false,
        /** True once it has been reported as a continuous carrier. */
        val continuousReported: Boolean = false,
        /** True once a timeline note said why it is not being reported. */
        val notReportedNoted: Boolean = false,
        /** Confirmed: measured on for long enough inside one scan, or heard in enough scans. */
        val confirmed: Boolean = false,
        /** Confirmed on measured duration inside a single scan. */
        val confirmedInScan: Boolean = false,
        /** Measured on-time summed over all scans (ms). */
        val activeMs: Long = 0L,
        /** Longest uninterrupted on-run measured inside a scan (ms). */
        val longestBurstMs: Long = 0L,
        // Measurements of the latest scan it was heard in
        val lastDutyCycle: Float = 0f,
        val lastBurstCount: Int = 0,
        val lastMedianOnMs: Long? = null,
        val lastMedianOffMs: Long? = null,
        val lastStartedInsideScan: Boolean = false,
        val lastEndedInsideScan: Boolean = false,
        /** Spread of the per-frame level in the latest scan (dB). */
        val levelStdDb: Double = 0.0,
        /** Spread of the per-frame measured frequency in the latest scan (Hz). */
        val frameFrequencyStdHz: Double = 0.0,
        /** Share of on-frames in the latest scan whose peak was a narrow tone. */
        val tonalFraction: Float = 1f,
        /** Modulation seen across frames; kept once seen. */
        val modulation: Modulation = Modulation.NONE,
        val sweepRateHzPerSec: Double? = null,
        /** Distinct tones of the signal (Hz). One entry for a plain carrier. */
        val toneFrequenciesHz: List<Int> = emptyList(),
        /** Buckets that belong to the signal (Hz). */
        val memberFrequencies: List<Int> = emptyList(),
        /**
         * Measured coding of a multi-tone signal (tone set, symbol duration, repeating
         * sequence); null for a plain carrier. A signal shape, not a decoded identity.
         */
        val coding: UltrasonicFingerprint.Coding? = null,
        /** Fingerprint this carrier is identified by in reports and stored rows; null: by its bucket. */
        val emitterId: String? = null,
        /** [emitterId] no longer follows [coding]: it was reported, or recalled from an earlier sighting. */
        val emitterIdFixed: Boolean = false,
        /** [locationHistory] includes places recalled from earlier sightings of the same fingerprint. */
        val recalledPlaces: Boolean = false,
        /** Key of this carrier among the tracked carriers; set when tracking starts. */
        val trackId: String = "",
        /**
         * When a carrier with this carrier's row key was last heard before this track began
         * (wall clock, memory only); null when not heard before in this process.
         */
        val heardBeforeAt: Long? = null
    )

    data class LocationEntry(
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double
    )

    /** On/off shape of a carrier, measured on the frames of the latest scan. */
    enum class AmplitudeProfile(val displayName: String) {
        STEADY("Steady"),
        PULSING("Pulsing (on/off)"),
        BURST("Short burst"),
        ERRATIC("Irregular")
    }

    /**
     * Analysis of one carrier. Every field is measured or derived from measurements; the
     * three text fields at the end are wording built from them.
     */
    data class BeaconAnalysis(
        // Level
        val peakAmplitudeDb: Double,
        val avgAmplitudeDb: Double,
        /** Variance of the per-frame level in the latest scan (dB squared). */
        val amplitudeVariance: Float,
        val amplitudeProfile: AmplitudeProfile,

        // Signal
        val frequencyHz: Int,
        /** What kind of signal the measurements describe. */
        val signalType: UltrasonicAnomalyType,

        // Where and how long
        val locationsDetected: Int,
        val persistenceScore: Float,              // 0-1, from how long it has been heard
        val followingUser: Boolean,               // heard at several separate places
        val totalDetectionCount: Int,             // scans it was heard in
        val detectionDurationMs: Long,            // first heard to last heard

        // Noise
        val noiseFloorDb: Double,
        val snrDb: Double,                        // mean level above the noise floor

        // Assessment
        val trackingLikelihood: Float,            // 0-100
        val riskIndicators: List<String>,

        // False positive heuristics
        val falsePositiveLikelihood: Float = 0f,  // 0-100
        val fpIndicators: List<String> = emptyList(),
        val concurrentBeaconCount: Int = 0,       // other carriers heard in the same scan
        val isLikelyAmbientNoise: Boolean = false,
        val isLikelyDeviceArtifact: Boolean = false,

        // Frequency stability (frame level)
        val frequencyStabilityHz: Float = 0f,     // standard deviation of the measured frequency
        val isFrequencyStable: Boolean = false,

        /** Modulation seen across frames; null when none was observed. */
        val modulationPatternType: String? = null,

        // Frame-level timing
        val measuredActiveMs: Long = 0L,
        val longestBurstMs: Long = 0L,
        val dutyCycle: Float = 0f,
        val burstCount: Int = 0,
        val medianOnMs: Long? = null,
        val medianOffMs: Long? = null,
        val toneFrequenciesHz: List<Int> = emptyList(),
        val sweepRateHzPerSec: Double? = null,
        val confirmedInScan: Boolean = false,

        // Coding (UltrasonicFingerprint): a signal shape, not a decoded identity
        /** Fingerprint the carrier is identified by; null for a plain carrier. */
        val fingerprintId: String? = null,
        /** Measured symbol duration (ms); null when not resolved or not coded. */
        val symbolMs: Long? = null,
        /** Tones of the symbol sequence seen to repeat (Hz); empty when none was seen. */
        val repeatingUnitHz: List<Int> = emptyList(),
        /**
         * The separate places were linked by fingerprint across sightings (within a day),
         * not by hearing the carrier without a break while moving.
         */
        val placesByFingerprint: Boolean = false,

        // Wording
        val probableSourceDescription: String = "",
        val whatItDoes: String = "",
        val recommendedAction: String = ""
    )

    data class UltrasonicAnomaly(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: UltrasonicAnomalyType,
        val severity: ThreatLevel,
        val confidence: AnomalyConfidence,
        val description: String,
        val technicalDetails: String,
        val frequency: Int?,
        val amplitudeDb: Double?,
        val latitude: Double?,
        val longitude: Double?,
        val contributingFactors: List<String> = emptyList(),
        // Full analysis for the detail view and LLM prompts
        val analysis: BeaconAnalysis? = null,
        /**
         * Identity of what was reported, used as the stored row's key: the fingerprint of a
         * coded signal, else the carrier's bucket, or the jammer finding. Null: none (then
         * the frequency alone identifies it, as before row keys existed).
         */
        val rowKey: String? = null,
        /** When the reported carrier's track began (wall clock); null: not a carrier report. */
        val trackStartedAt: Long? = null,
        /**
         * When the same identity was last heard before that track began (wall clock); null
         * when not known in this process. With [trackStartedAt] it lets the stored-row policy
         * measure a silence from the last hearing rather than from the last report.
         */
        val heardBeforeAt: Long? = null
    )

    enum class AnomalyConfidence(val displayName: String) {
        LOW("Low - Possibly Normal"),
        MEDIUM("Medium - Suspicious"),
        HIGH("High - Likely a Beacon"),
        CRITICAL("Critical - Following");

        /** The level an anomaly of this confidence is stored and listed with (one mapping for both). */
        fun toThreatLevel(): ThreatLevel = when (this) {
            CRITICAL -> ThreatLevel.CRITICAL
            HIGH -> ThreatLevel.HIGH
            MEDIUM -> ThreatLevel.MEDIUM
            LOW -> ThreatLevel.LOW
        }
    }

    /**
     * What the measurements describe. Each type has one producer
     * (determineAnomalyType in UltrasonicDetectorDescriptions.kt):
     *  - TRACKING_BEACON: a signal with modulation seen across frames that is not a short burst
     *  - ADVERTISING_BEACON: a short burst that ended inside the scan (the form of beacons
     *    embedded in broadcast or advert audio; the source itself is not identified)
     *  - RETAIL_BEACON: a pulsed or regularly repeating carrier (the form of fixed beacons)
     *  - CONTINUOUS_ULTRASONIC: a steady carrier present for five minutes or more
     *  - CROSS_DEVICE_TRACKING: the same carrier heard at three or more separate places
     *  - UNKNOWN_ULTRASONIC: a confirmed carrier with none of the above
     *  - MICROPHONE_JAMMER: not a carrier. Energy filling the top of the capture band in
     *    several scans (UltrasonicJammerLogic); produced by processJammerScan only
     */
    enum class UltrasonicAnomalyType(
        val displayName: String,
        val baseScore: Int,
        val emoji: String
    ) {
        TRACKING_BEACON("Coded Ultrasonic Signal", 80, "📢"),
        ADVERTISING_BEACON("Short Ultrasonic Burst", 70, "📺"),
        RETAIL_BEACON("Repeating Ultrasonic Beacon", 65, "🏪"),
        CONTINUOUS_ULTRASONIC("Continuous Ultrasonic Carrier", 60, "🔊"),
        CROSS_DEVICE_TRACKING("Ultrasonic Carrier Following You", 85, "📲"),
        UNKNOWN_ULTRASONIC("Near-Ultrasonic Carrier", 60, "❓"),
        MICROPHONE_JAMMER("Possible Microphone Jammer", 45, "🔇")
    }

    enum class UltrasonicEventType(val displayName: String, val emoji: String) {
        SCAN_STARTED("Scan Started", "🎤"),
        SCAN_COMPLETED("Scan Completed", "✅"),
        BEACON_DETECTED("Carrier Detected", "📢"),
        BEACON_ENDED("Carrier Ended", "🔇"),
        ANOMALY_DETECTED("Anomaly Detected", "⚠️"),
        MONITORING_STARTED("Monitoring Started", "▶️"),
        MONITORING_STOPPED("Monitoring Stopped", "⏹️")
    }

    data class UltrasonicEvent(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: UltrasonicEventType,
        val title: String,
        val description: String,
        val frequency: Int? = null,
        val isAnomaly: Boolean = false,
        val threatLevel: ThreatLevel = ThreatLevel.INFO,
        val latitude: Double? = null,
        val longitude: Double? = null
    )

    data class UltrasonicStatus(
        val isScanning: Boolean,
        val lastScanTime: Long,
        val noiseFloorDb: Double,
        val ultrasonicActivityDetected: Boolean,
        val activeBeaconCount: Int,
        val peakFrequency: Int?,
        val peakAmplitudeDb: Double?,
        val threatLevel: ThreatLevel,
        /** False when the last scan got no usable audio (silence or a read failure). */
        val captureHealthy: Boolean = true,
        /** Why capture is unhealthy or degraded; null when fine. */
        val captureIssue: String? = null,
        /** Capture sample rate of the last scan (Hz); 0 before the first scan. */
        val sampleRateHz: Int = 0,
        /** Audio source of the last scan. */
        val audioSource: String? = null,
        /** Band analysed in the last scan (Hz). */
        val analysedLowHz: Int = 0,
        val analysedHighHz: Int = 0,
        val framesAnalysed: Int = 0,
        val framesClipped: Int = 0,
        val framesSilent: Int = 0,
        /** The device declares near-ultrasound microphone support (AudioManager property); null: unknown. */
        val nearUltrasoundDeclared: Boolean? = null,
        /** Frames the per-bucket microphone response has been learnt from since it was last reset. */
        val micResponseLearnedFrames: Int = 0,
        /** Spread between the lowest and highest learnt bucket floor (dB); null before anything is learnt. */
        val micResponseRangeDb: Double? = null,
        /** State of the microphone-jammer check after the last scan, including why it cannot run. */
        val jammerCheck: String? = null
    )

    fun startMonitoring() {
        if (isMonitoring) return

        if (!hasPermission()) {
            Log.w(TAG, "Missing RECORD_AUDIO permission")
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_ULTRASONIC,
                "Missing RECORD_AUDIO permission",
                recoverable = false
            )
            return
        }

        isMonitoring = true
        consecutiveFailures = 0
        Log.d(TAG, "Starting ultrasonic detection")

        addTimelineEvent(
            type = UltrasonicEventType.MONITORING_STARTED,
            title = "Ultrasonic Detection Started",
            description = "Listening for near-ultrasonic carriers"
        )

        errorCallback?.onDetectorStarted(DetectorHealthStatus.DETECTOR_ULTRASONIC)

        detectorJob = detectorScope.launch {
            // Older versions made one Android Keystore key per scan and could leave it
            // behind when the process died mid-scan. Remove any that are left, once.
            if (legacyKeysSwept.compareAndSet(false, true)) {
                withContext(Dispatchers.IO) { LegacyAudioKeySweep.sweep() }
            }
            while (isActive && isMonitoring) {
                performScan()
                delay(scanIntervalMs)
            }
        }
    }

    fun stopMonitoring() {
        // Set flag first to stop any ongoing scan loops
        isMonitoring = false

        // Cancel the detector job and wait briefly for it to complete
        detectorJob?.let { job ->
            job.cancel()
            try {
                runBlocking(Dispatchers.Default) {
                    withTimeoutOrNull(1000L) {
                        job.join()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Timeout waiting for detector job cancellation", e)
            }
        }
        detectorJob = null

        // Release audio resources
        releaseAudioRecord()

        // The last scan's reading is not the current state any more
        _status.value = null

        addTimelineEvent(
            type = UltrasonicEventType.MONITORING_STOPPED,
            title = "Ultrasonic Detection Stopped",
            description = "Listening paused"
        )

        errorCallback?.onDetectorStopped(DetectorHealthStatus.DETECTOR_ULTRASONIC)
        Log.d(TAG, "Stopped ultrasonic detection")
    }

    /**
     * @param fixElapsedRealtimeMs when the fix was taken (elapsedRealtime clock); null = now.
     *   A re-push of the same cached fix does not refresh it.
     */
    fun updateLocation(latitude: Double, longitude: Double, fixElapsedRealtimeMs: Long? = null) {
        locationFixes.update(latitude, longitude, fixElapsedRealtimeMs ?: elapsedClock())
        currentLatitude = latitude
        currentLongitude = longitude
    }

    /** The current location if its fix is recent enough to stand for "here, now"; else null. */
    internal fun freshLocation(): Pair<Double, Double>? {
        if (!locationFixes.isFresh(elapsedClock())) return null
        val fix = locationFixes.lastFix ?: return null
        return fix.latitude to fix.longitude
    }

    /**
     * Update scan timing configuration.
     * @param intervalSeconds Time between scans (15-120 seconds)
     * @param durationSeconds Duration of each scan (3-15 seconds)
     */
    fun updateScanTiming(intervalSeconds: Int, durationSeconds: Int) {
        scanIntervalMs = (intervalSeconds.coerceIn(15, 120) * 1000L)
        scanDurationMs = (durationSeconds.coerceIn(3, 15) * 1000L)
        Log.d(TAG, "Updated scan timing: interval=${scanIntervalMs}ms, duration=${scanDurationMs}ms")
    }

    /** The user's sliders; the effective band also depends on the capture sample rate. */
    @Volatile
    private var userThresholds = com.flockyou.data.UltrasonicThresholds()

    /**
     * Analysed band and detection threshold in effect. Defaults are the built-in values
     * (17.5-22 kHz, 20 dB above the noise floor).
     */
    @Volatile
    private var analysisBand: com.flockyou.detection.config.ThresholdMapping.UltrasonicEffective =
        com.flockyou.detection.config.ThresholdMapping.ultrasonic(userThresholds, DEFAULT_NYQUIST_HZ)

    /**
     * Apply the user's ultrasonic sliders (sensitivity above the noise floor, frequency
     * range). The upper edge is clamped to the Nyquist limit of the capture sample rate.
     * Default sliders leave behaviour unchanged; see
     * [com.flockyou.detection.config.ThresholdMapping].
     */
    fun applyThresholds(thresholds: com.flockyou.data.UltrasonicThresholds) {
        userThresholds = thresholds
        useBand(effectiveBand(captureConfig?.sampleRate))
    }

    private fun effectiveBand(sampleRate: Int?) =
        com.flockyou.detection.config.ThresholdMapping.ultrasonic(
            userThresholds, sampleRate?.let { it / 2 } ?: DEFAULT_NYQUIST_HZ
        )

    private fun useBand(effective: com.flockyou.detection.config.ThresholdMapping.UltrasonicEffective) {
        if (effective == analysisBand) return
        analysisBand = effective
        // The noise floor is the median of the analysed band, so it must be re-learned,
        // and with it the per-bucket offsets, which are relative to that median.
        noiseFloorFrames = 0
        micResponse.reset()
        Log.d(TAG, "Ultrasonic band: ${effective.lowHz}-${effective.highHz} Hz, " +
            "${effective.detectionThresholdDb} dB above floor")
    }

    private suspend fun performScan() {
        if (!hasPermission()) return
        // A scan is already running; skip rather than fight over the microphone
        if (!scanMutex.tryLock()) return
        try {
            performScanLocked()
        } finally {
            scanMutex.unlock()
        }
    }

    private fun audioManager(): AudioManager? =
        try {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        } catch (e: Exception) {
            null
        }

    private fun audioProperty(key: String): Boolean? =
        try {
            audioManager()?.getProperty(key)?.let { it == "true" }
        } catch (e: Exception) {
            null
        }

    private fun androidSource(source: UltrasonicCapture.Source): Int = when (source) {
        UltrasonicCapture.Source.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
        UltrasonicCapture.Source.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        UltrasonicCapture.Source.MIC -> MediaRecorder.AudioSource.MIC
    }

    /**
     * Open the microphone with the best configuration the device accepts: an unprocessed
     * source and 48 kHz where supported, falling back source by source and to 44.1 kHz.
     */
    @Suppress("MissingPermission")
    private fun openRecorder(): Pair<AudioRecord, UltrasonicCapture.Config>? {
        val supportsUnprocessed =
            audioProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == true
        for (config in UltrasonicCapture.attempts(supportsUnprocessed, captureConfig)) {
            val minBuffer = AudioRecord.getMinBufferSize(config.sampleRate, CHANNEL_CONFIG, AUDIO_FORMAT)
            if (minBuffer <= 0) continue
            val recorder = try {
                AudioRecord(
                    androidSource(config.source),
                    config.sampleRate,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    maxOf(minBuffer, FFT_SIZE * 2 * BUFFER_SIZE_MULTIPLIER)
                )
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord ${config.source}/${config.sampleRate} rejected: ${e.message}")
                null
            } ?: continue
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                try {
                    recorder.release()
                } catch (e: Exception) {
                    Log.w(TAG, "Error releasing unusable AudioRecord", e)
                }
                continue
            }
            if (config != captureConfig) {
                Log.i(TAG, "Capturing with ${config.source.label} at ${config.sampleRate} Hz")
            }
            captureConfig = config
            return recorder to config
        }
        captureConfig = null
        return null
    }

    private fun scanFailed(message: String) {
        consecutiveFailures++
        publishStatus(analysis = null, health = null, captureHealthy = false, captureIssue = message)
        errorCallback?.onError(
            DetectorHealthStatus.DETECTOR_ULTRASONIC,
            "$message (attempt $consecutiveFailures)",
            recoverable = consecutiveFailures < maxConsecutiveFailures
        )
    }

    private suspend fun performScanLocked() {
        withContext(Dispatchers.IO) {
            // One frame of PCM. The only copy of the audio besides the windowed copy inside
            // UltrasonicSpectrum, which wipes its own. Zeroed after every frame.
            val frame = ShortArray(FFT_SIZE)
            try {
                addTimelineEvent(
                    type = UltrasonicEventType.SCAN_STARTED,
                    title = "Listening",
                    description = "Analysing the microphone spectrum (audio is not stored)"
                )

                val opened = openRecorder()
                if (opened == null) {
                    Log.e(TAG, "AudioRecord failed to initialize")
                    scanFailed("The microphone could not be opened")
                    return@withContext
                }
                val (recorder, config) = opened
                synchronized(audioRecordLock) { audioRecord = recorder }
                // Device Integrity's microphone monitor must not report our own recording
                com.flockyou.integrity.OwnAudioSessions.add(recorder.audioSessionId)

                if (config != learntFor) {
                    // Learnt with another audio source or sample rate: not valid for this one
                    micResponse.reset()
                    jammerState = UltrasonicJammerLogic.State()
                    learntFor = config
                }
                useBand(effectiveBand(config.sampleRate))
                val band = analysisBand
                // Null: switched off, or the band above 22 kHz does not exist at this sample rate
                val jammerBands = if (jammerCheckEnabled) UltrasonicJammerLogic.bands(config.sampleRate) else null
                val jammerFrames = ArrayList<UltrasonicJammerLogic.Frame>()

                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    releaseAudioRecord()
                    scanFailed("The microphone did not start recording (it may be in use by another app)")
                    return@withContext
                }

                val frameMs = FFT_SIZE * 1000.0 / config.sampleRate
                val maxFrames = kotlin.math.ceil(scanDurationMs / frameMs).toInt().coerceAtLeast(1)
                val deadline = System.currentTimeMillis() + scanDurationMs + 2_000L
                // Null entry: a frame that could not be analysed (unknown, not silent)
                val frames = ArrayList<List<FramePeak>?>(maxFrames)
                val health = UltrasonicCapture.ScanHealth()
                var filled = 0
                var emptyReads = 0

                // Frames are read back to back, so frame count times frame length is real time
                while (frames.size < maxFrames && isMonitoring && System.currentTimeMillis() < deadline) {
                    ensureActive()
                    val readCount = recorder.read(frame, filled, FFT_SIZE - filled)
                    if (readCount < 0) {
                        // ERROR_INVALID_OPERATION, ERROR_BAD_VALUE, ERROR_DEAD_OBJECT or ERROR
                        Log.w(TAG, "AudioRecord.read failed: $readCount")
                        if (health.recordReadError(readCount)) break
                        delay(20)
                        continue
                    }
                    if (readCount == 0) {
                        if (++emptyReads > 100) break
                        delay(10)
                        continue
                    }
                    filled += readCount
                    if (filled < FFT_SIZE) continue
                    filled = 0

                    val frameHealth = UltrasonicCapture.inspect(frame, FFT_SIZE)
                    health.recordFrame(frameHealth)
                    if (frameHealth.allZero || frameHealth.clipped) {
                        // No usable audio in this frame, and the noise floor is left alone.
                        // A clipped frame is unknown, not silent (a steady tone under
                        // intermittent clipping must not read as pulsed or as ending). An
                        // all-zero frame is the input being muted, which lasts: nothing is
                        // assumed to go on inside a mute, so it stays an empty frame.
                        frames.add(if (frameHealth.allZero) emptyList() else null)
                        SecureMemory.clear(frame)
                        continue
                    }

                    val spectrum = UltrasonicSpectrum.analyze(
                        samples = frame,
                        count = FFT_SIZE,
                        sampleRate = config.sampleRate,
                        lowHz = band.lowHz,
                        highHz = band.highHz,
                        bucketHz = DetectionConstants.Ultrasonic.BUCKET_HZ
                    )
                    if (jammerBands != null) {
                        // Three band medians per frame (top, reference, audible); no audio is kept
                        UltrasonicJammerLogic.frame(
                            UltrasonicSpectrum.bandMedians(
                                frame, FFT_SIZE, config.sampleRate, jammerBands.asList(),
                                DetectionConstants.Ultrasonic.JAMMER_BINS_PER_BAND
                            )
                        )?.let { jammerFrames.add(it) }
                    }
                    SecureMemory.clear(frame)

                    // Scan capture tap: throttled spectrum peaks (no audio), only while recording
                    com.flockyou.capture.CaptureTaps.recorder?.record { t ->
                        com.flockyou.capture.CaptureSummaries.ultrasonic(
                            t, spectrum.medianDb, spectrum.peaks.map { it.peakFrequencyHz to it.amplitudeDb }
                        )
                    }

                    // Noise floor: the median level of the band. The median ignores the few
                    // bins a tone occupies, so the floor tracks the room, not the signal.
                    val floorBefore = noiseFloorDb
                    val floorFrames = noiseFloorFrames
                    noiseFloorDb = UltrasonicCapture.updatedNoiseFloor(
                        floorBefore, floorFrames > 0, spectrum.medianDb,
                        warmingUp = floorFrames < UltrasonicCapture.NOISE_FLOOR_WARMUP_FRAMES
                    )
                    if (spectrum.medianDb?.isFinite() == true && floorFrames < Int.MAX_VALUE) {
                        noiseFloorFrames = floorFrames + 1
                    }

                    // Each bucket is judged against its own floor on this device
                    micResponse.learn(spectrum)
                    val bucketOffsets = micResponse.snapshot()
                    frames.add(
                        UltrasonicFrameAnalysis.framePeaks(spectrum, noiseFloorDb, band.detectionThresholdDb) {
                            bucketOffsets[it] ?: 0.0
                        }
                    )
                }

                SecureMemory.clear(frame)
                releaseAudioRecord()

                val verdict = health.verdict()
                val issue = UltrasonicCapture.issueText(verdict, health)
                when (verdict) {
                    UltrasonicCapture.Verdict.FAILED -> {
                        // If monitoring was stopped mid-scan there is nothing to report
                        if (isMonitoring) scanFailed(issue ?: "The microphone delivered no audio")
                        return@withContext
                    }
                    UltrasonicCapture.Verdict.SILENT -> {
                        // Not a working scan: the detector hears nothing. Say so instead of
                        // reporting a healthy "nothing found".
                        addTimelineEvent(
                            type = UltrasonicEventType.SCAN_COMPLETED,
                            title = "No audio",
                            description = issue.orEmpty()
                        )
                        publishStatus(analysis = null, health = health, captureHealthy = false, captureIssue = issue)
                        errorCallback?.onError(
                            DetectorHealthStatus.DETECTOR_ULTRASONIC,
                            "Microphone is delivering silence (muted for this app)",
                            recoverable = true
                        )
                        return@withContext
                    }
                    UltrasonicCapture.Verdict.OK, UltrasonicCapture.Verdict.CLIPPING -> Unit
                }

                val analysis = UltrasonicFrameAnalysis.analyze(frames, frameMs)
                processScan(analysis)
                processJammerScan(jammerFrames, config.sampleRate)
                publishStatus(analysis = analysis, health = health, captureHealthy = true, captureIssue = issue)

                addTimelineEvent(
                    type = UltrasonicEventType.SCAN_COMPLETED,
                    title = "Scan Complete",
                    description = "${analysis.signals.size} signal(s) above the noise floor" +
                        if (issue != null) " ($issue)" else ""
                )

                consecutiveFailures = 0
                errorCallback?.onScanSuccess(DetectorHealthStatus.DETECTOR_ULTRASONIC)

            } catch (e: CancellationException) {
                // Monitoring was stopped mid-scan: not a failure
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error during ultrasonic scan", e)
                scanFailed("Scan error: ${e.message ?: "unknown error"}")
            } finally {
                // Always give the microphone back and wipe the frame, whatever path we leave by
                releaseAudioRecord()
                SecureMemory.clear(frame)
            }
        }
    }

    /** Status after a scan. [analysis] is null when the scan produced no usable audio. */
    private fun publishStatus(
        analysis: UltrasonicFrameAnalysis.ScanAnalysis?,
        health: UltrasonicCapture.ScanHealth?,
        captureHealthy: Boolean,
        captureIssue: String?
    ) {
        val strongest = analysis?.signals?.maxByOrNull { it.peakAmplitudeDb }
        val confirmed = activeBeacons.values.filter { it.confirmed }
        val threatLevel = when {
            confirmed.any { it.followingReported } -> ThreatLevel.HIGH
            confirmed.isNotEmpty() -> ThreatLevel.MEDIUM
            analysis?.signals?.isNotEmpty() == true -> ThreatLevel.LOW
            else -> ThreatLevel.INFO
        }
        val config = captureConfig
        val band = analysisBand
        _status.value = UltrasonicStatus(
            isScanning = isMonitoring,
            lastScanTime = System.currentTimeMillis(),
            noiseFloorDb = noiseFloorDb,
            ultrasonicActivityDetected = analysis?.signals?.isNotEmpty() == true,
            activeBeaconCount = confirmed.size,
            peakFrequency = strongest?.measuredFrequencyHz,
            peakAmplitudeDb = strongest?.peakAmplitudeDb,
            threatLevel = threatLevel,
            captureHealthy = captureHealthy,
            captureIssue = captureIssue,
            sampleRateHz = config?.sampleRate ?: 0,
            audioSource = config?.source?.label,
            analysedLowHz = band.lowHz,
            analysedHighHz = band.highHz,
            framesAnalysed = health?.analysedFrames ?: 0,
            framesClipped = health?.clippedFrames ?: 0,
            framesSilent = health?.silentFrames ?: 0,
            nearUltrasoundDeclared = audioProperty(AudioManager.PROPERTY_SUPPORT_MIC_NEAR_ULTRASOUND),
            micResponseLearnedFrames = micResponse.learnedFrames,
            micResponseRangeDb = micResponse.range()?.let { it.second - it.first },
            jammerCheck = jammerCheckText
        )
    }

    /**
     * Emit an anomaly. Returns false when the same kind of report for the same carrier was
     * emitted within the cooldown (the caller tries again on a later scan).
     */
    internal fun reportAnomaly(
        type: UltrasonicAnomalyType,
        description: String,
        technicalDetails: String,
        frequency: Int?,
        amplitudeDb: Double?,
        confidence: AnomalyConfidence,
        contributingFactors: List<String>,
        analysis: BeaconAnalysis? = null,
        rowKey: String? = null,
        trackStartedAt: Long? = null,
        heardBeforeAt: Long? = null
    ): Boolean {
        val now = System.currentTimeMillis()
        // Per kind and emitter: a report for one never holds back another, also not another
        // emitter on the same frequency
        val cooldownKey = "${type.name}:${rowKey ?: frequency ?: -1}"
        val lastTime = lastAnomalyTimes[cooldownKey] ?: 0

        if (now - lastTime < DetectionConstants.Ultrasonic.ANOMALY_COOLDOWN_MS) {
            return false
        }
        if (lastAnomalyTimes.size > 256) {
            lastAnomalyTimes.entries.removeIf { now - it.value >= DetectionConstants.Ultrasonic.ANOMALY_COOLDOWN_MS }
        }
        lastAnomalyTimes[cooldownKey] = now

        val severity = confidence.toThreatLevel()

        val anomaly = UltrasonicAnomaly(
            type = type,
            severity = severity,
            confidence = confidence,
            description = description,
            technicalDetails = technicalDetails,
            frequency = frequency,
            amplitudeDb = amplitudeDb,
            latitude = currentLatitude,
            longitude = currentLongitude,
            contributingFactors = contributingFactors,
            analysis = analysis,
            rowKey = rowKey,
            trackStartedAt = trackStartedAt,
            heardBeforeAt = heardBeforeAt
        )

        addDetectedAnomaly(anomaly)

        addTimelineEvent(
            type = UltrasonicEventType.ANOMALY_DETECTED,
            title = "${type.emoji} ${type.displayName}",
            description = description,
            frequency = frequency,
            isAnomaly = true,
            threatLevel = severity
        )

        Log.d(TAG, "ULTRASONIC ANOMALY [${confidence.displayName}]: ${type.displayName} at $frequency Hz")
        return true
    }

    internal fun addTimelineEvent(
        type: UltrasonicEventType,
        title: String,
        description: String,
        frequency: Int? = null,
        isAnomaly: Boolean = false,
        threatLevel: ThreatLevel = ThreatLevel.INFO
    ) {
        val event = UltrasonicEvent(
            type = type,
            title = title,
            description = description,
            frequency = frequency,
            isAnomaly = isAnomaly,
            threatLevel = threatLevel,
            latitude = currentLatitude,
            longitude = currentLongitude
        )

        // CopyOnWriteArrayList operations need to be atomic for compound operations
        synchronized(eventHistory) {
            eventHistory.add(0, event)
            while (eventHistory.size > maxEventHistory) {
                eventHistory.removeAt(eventHistory.size - 1)
            }
        }
        _events.value = eventHistory.toList()
    }

    private fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun releaseAudioRecord() {
        synchronized(audioRecordLock) {
            try {
                audioRecord?.let { recorder ->
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        try {
                            recorder.stop()
                        } catch (e: Exception) {
                            Log.e(TAG, "Error stopping AudioRecord", e)
                        }
                    }
                    recorder.release()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error releasing AudioRecord", e)
            } finally {
                audioRecord = null
            }
        }
    }

    /**
     * Append an anomaly and keep the list bounded: the oldest anomalies the service has
     * already processed are dropped first; unprocessed ones are kept (see [trimAnomalyList]).
     */
    internal fun addDetectedAnomaly(anomaly: UltrasonicAnomaly) {
        synchronized(anomalyListLock) {
            detectedAnomalies.add(anomaly)
            if (detectedAnomalies.size > MAX_DETECTED_ANOMALIES) {
                val kept = trimAnomalyList(
                    detectedAnomalies, MAX_DETECTED_ANOMALIES, ANOMALY_LIST_HARD_LIMIT
                ) { it.id in handledAnomalyIds }
                detectedAnomalies.clear()
                detectedAnomalies.addAll(kept)
                handledAnomalyIds.retainAll(kept.map { it.id }.toSet())
            }
            _anomalies.value = detectedAnomalies.toList()
        }
    }

    /**
     * Called by the service once an anomaly has been processed for good (stored, alerted or
     * found to be a duplicate). Only processed anomalies are trimmed from the bounded list.
     */
    fun markAnomalyHandled(id: String) {
        handledAnomalyIds.add(id)
    }

    private fun clearAnomalies() {
        synchronized(anomalyListLock) {
            detectedAnomalies.clear()
            handledAnomalyIds.clear()
            _anomalies.value = emptyList()
        }
    }

    /**
     * Wipe everything this detector holds about what was heard and where: tracked carriers,
     * remembered fingerprint places, the reported anomalies (they carry coordinates), the
     * timeline, cooldowns, last-heard times and the location. Every purge path (quick wipe,
     * screen-lock purge, nuke, clear history, ephemeral mode switched off) comes here; the
     * service then empties its mirrored copy and pushes it to clients
     * (ServiceDataPurge.clearWifiRfAnomalies).
     */
    fun clearHistory() {
        synchronized(trackLock) {
            activeBeacons.clear()
            // Remembered places of fingerprinted signals, and everything learnt (no audio in any of it)
            fingerprintMemory.clear()
            lastHeardByRowKey.clear()
            micResponse.reset()
            jammerState = UltrasonicJammerLogic.State()
            jammerCheckText = null
            lastAnomalyTimes.clear()
            clearAnomalies()
            // The location goes too, as the other monitors drop theirs; the service hands the
            // current fix back (LocationFanout.replay) when ultrasonic detection is running
            currentLatitude = null
            currentLongitude = null
            locationFixes.clear()
            synchronized(eventHistory) { eventHistory.clear() }
            _events.value = emptyList()
            _activeBeacons.value = emptyList()
        }
    }

    /**
     * Apply the user's retention period: drop anomalies and timeline events older than
     * [cutoff], and places older than it from tracked carriers and from the fingerprint
     * memory. Returns true when anything was dropped (the caller then refreshes its mirror).
     */
    internal fun pruneOlderThan(cutoff: Long): Boolean {
        var changed = false
        synchronized(trackLock) {
            synchronized(anomalyListLock) {
                val kept = detectedAnomalies.filter { it.timestamp >= cutoff }
                if (kept.size != detectedAnomalies.size) {
                    detectedAnomalies.clear()
                    detectedAnomalies.addAll(kept)
                    handledAnomalyIds.retainAll(kept.map { it.id }.toSet())
                    _anomalies.value = kept
                    changed = true
                }
            }
            val eventsDropped = synchronized(eventHistory) { eventHistory.removeIf { it.timestamp < cutoff } }
            if (eventsDropped) {
                _events.value = eventHistory.toList()
                changed = true
            }
            var beaconsChanged = false
            for ((id, beacon) in activeBeacons) {
                val places = beacon.locationHistory.filter { it.timestamp >= cutoff }
                if (places.size != beacon.locationHistory.size) {
                    activeBeacons[id] = beacon.copy(locationHistory = places)
                    beaconsChanged = true
                }
            }
            if (beaconsChanged) {
                publishBeacons()
                changed = true
            }
            if (fingerprintMemory.values.removeIf { it.lastHeard < cutoff }) changed = true
            for ((id, remembered) in fingerprintMemory) {
                val places = remembered.locationHistory.filter { it.timestamp >= cutoff }
                if (places.size != remembered.locationHistory.size) {
                    fingerprintMemory[id] = remembered.copy(locationHistory = places)
                    changed = true
                }
            }
            lastHeardByRowKey.values.removeIf { it < cutoff }
        }
        return changed
    }

    internal fun publishBeacons() {
        _activeBeacons.value = activeBeacons.values.sortedWith(compareBy({ it.frequency }, { it.trackId }))
    }

    fun destroy() {
        stopMonitoring()
        try {
            detectorScope.cancel()
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling detector scope", e)
        }
        releaseAudioRecord()
        clearHistory()
        Log.d(TAG, "UltrasonicDetector destroyed and resources cleaned up")
    }

    /**
     * Convert ultrasonic anomaly to Detection for storage. The stored identity is the
     * anomaly's row key (in the `macAddress` column, which holds row keys for sources
     * without a device address): the fingerprint of a coded signal, else the carrier's
     * bucket. The bucket frequency stays in `ssid` ("18000Hz") for display and for rows
     * stored before row keys existed.
     */
    fun anomalyToDetection(anomaly: UltrasonicAnomaly): Detection {
        val detectionMethod = when (anomaly.type) {
            UltrasonicAnomalyType.TRACKING_BEACON -> DetectionMethod.ULTRASONIC_TRACKING_BEACON
            UltrasonicAnomalyType.ADVERTISING_BEACON -> DetectionMethod.ULTRASONIC_AD_BEACON
            UltrasonicAnomalyType.RETAIL_BEACON -> DetectionMethod.ULTRASONIC_RETAIL_BEACON
            UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC -> DetectionMethod.ULTRASONIC_CONTINUOUS
            UltrasonicAnomalyType.CROSS_DEVICE_TRACKING -> DetectionMethod.ULTRASONIC_CROSS_DEVICE
            UltrasonicAnomalyType.UNKNOWN_ULTRASONIC -> DetectionMethod.ULTRASONIC_UNKNOWN
            UltrasonicAnomalyType.MICROPHONE_JAMMER -> DetectionMethod.ULTRASONIC_MIC_JAMMER
        }
        val deviceType = if (anomaly.type == UltrasonicAnomalyType.MICROPHONE_JAMMER) {
            DeviceType.ULTRASONIC_JAMMER
        } else {
            DeviceType.ULTRASONIC_BEACON
        }

        return Detection(
            deviceType = deviceType,
            protocol = DetectionProtocol.AUDIO,
            detectionMethod = detectionMethod,
            deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}",
            macAddress = anomaly.rowKey,
            ssid = anomaly.frequency?.let { "${it}Hz" },
            // Level in dBFS (relative to microphone full scale), not dBm
            rssi = anomaly.amplitudeDb?.toInt() ?: -50,
            signalStrength = when {
                (anomaly.amplitudeDb ?: -100.0) > -30 -> SignalStrength.EXCELLENT
                (anomaly.amplitudeDb ?: -100.0) > -40 -> SignalStrength.GOOD
                (anomaly.amplitudeDb ?: -100.0) > -50 -> SignalStrength.MEDIUM
                else -> SignalStrength.WEAK
            },
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            threatLevel = anomaly.severity,
            // The likelihood the level was decided from, kept inside that level's band (the
            // level is authoritative; ThreatScoring.alignScore). The type's base score said
            // 80 for a MEDIUM coded signal and 45 for a MEDIUM jammer. The jammer finding has
            // no likelihood: its base score, moved into its level's band.
            threatScore = com.flockyou.detection.ThreatScoring.alignScore(
                anomaly.analysis?.trackingLikelihood?.let { kotlin.math.round(it).toInt() } ?: anomaly.type.baseScore,
                anomaly.severity
            ),
            matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(anomaly.contributingFactors)
        )
    }
}
