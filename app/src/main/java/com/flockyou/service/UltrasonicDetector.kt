package com.flockyou.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.model.*
import com.flockyou.detection.framework.TrackerDatabase
import com.flockyou.detection.framework.UltrasonicTrackingPurpose
import com.flockyou.security.SecureAudioBuffer
import com.flockyou.security.SecureMemory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Detects ultrasonic audio beacons used for cross-device tracking.
 *
 * Many apps and advertisements embed inaudible ultrasonic tones (18-22 kHz) that are
 * picked up by other devices to track users across screens and locations.
 *
 * Detection methods:
 * 1. Ultrasonic Beacon Detection - 18-22 kHz tones from ads/TV
 * 2. Audio Fingerprinting Signals - Patterns used by SilverPush, Alphonso, etc.
 * 3. Continuous Ultrasonic Sources - Hidden audio surveillance
 * 4. Cross-device Tracking Beacons - Retail/advertising beacons
 *
 * Privacy Note: This detector samples audio but does NOT record or store it.
 * Audio data is analyzed in real-time for frequency content only.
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

        // A location fix older than this is not used as a sample of where a beacon was heard
        internal const val LOCATION_STALENESS_THRESHOLD_MS = 2 * 60 * 1000L

        // Audio parameters
        private const val SAMPLE_RATE = 44100 // 44.1kHz - standard for detecting up to ~22kHz
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BUFFER_SIZE_MULTIPLIER = 4

        // Ultrasonic frequency ranges (Hz)
        private const val ULTRASONIC_LOW = 17500  // Start of near-ultrasonic
        private const val ULTRASONIC_MID = 18000  // Common beacon frequency
        private const val ULTRASONIC_HIGH = 22000 // Upper limit of human hearing
        private const val NYQUIST_LIMIT = SAMPLE_RATE / 2 // 22050 Hz max detectable

        // Detection thresholds
        private const val FFT_SIZE = 4096 // Good frequency resolution (~10.7 Hz per bin)
        // A bucket's peak must be this many dB above the band's median level (the noise
        // floor). Levels are dBFS from a Hann-windowed, normalised spectrum; random noise
        // peaks sit roughly 8-9 dB above the median, so 20 dB leaves a clear margin.
        private const val DETECTION_THRESHOLD_DB = 20.0
        private const val BEACON_DURATION_THRESHOLD_MS = 5_000L // Must persist for 5 seconds (true beacons are persistent)
        internal const val MIN_DETECTIONS_TO_CONFIRM = 5 // Require multiple detections before showing in UI
        private const val ANOMALY_COOLDOWN_MS = 60_000L // 1 minute between alerts

        // Tracking likelihood thresholds for alert severity
        internal const val TRACKING_LIKELIHOOD_HIGH = 80f    // HIGH alert - definite tracking beacon
        internal const val TRACKING_LIKELIHOOD_MEDIUM = 60f  // MEDIUM alert - likely tracking
        internal const val TRACKING_LIKELIHOOD_LOW = 40f     // LOW alert - possible, needs monitoring
        // Below 40% = INFO only, don't create anomaly record

        // False positive reduction thresholds
        internal const val FREQUENCY_STABILITY_TOLERANCE_HZ = 10 // True beacons are precise (+/-10Hz)
        internal const val AMPLITUDE_STABILITY_THRESHOLD = 3.0   // dB variance threshold for steady signal
        internal const val MIN_PERSISTENCE_FOR_ALERT_MS = 5_000L // Must persist 5+ seconds
        internal const val MAX_CONCURRENT_BEACONS_FOR_NOISE = 4  // If 5+ detected, likely noise burst
        // Default timing values (can be overridden by updateScanTiming)
        private const val DEFAULT_SCAN_DURATION_MS = 5_000L // 5 second scan windows
        private const val DEFAULT_SCAN_INTERVAL_MS = 20_000L // Scan every 20 seconds (more frequent)

        // Frequency tolerance for matching (Hz)
        internal const val FREQUENCY_TOLERANCE = 100

        /**
         * Get all known beacon frequencies from the unified tracker database
         * This provides expanded coverage of ultrasonic tracking technologies
         */
        fun getKnownBeaconFrequencies(): List<Int> {
            return TrackerDatabase.getAllUltrasonicFrequencies()
        }
    }

    // Use expanded frequency database
    private val knownBeaconFrequencies: List<Int>
        get() = TrackerDatabase.getAllUltrasonicFrequencies()

    // Audio recording - use volatile for thread visibility
    @Volatile private var audioRecord: AudioRecord? = null
    private val audioRecordLock = Any()
    // Only one scan may own the microphone at a time (periodic loop vs triggerScan)
    private val scanMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile private var isMonitoring = false
    @Volatile private var detectorJob: Job? = null
    private val detectorScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Error tracking for graceful restart
    private var consecutiveFailures = 0
    private val maxConsecutiveFailures = 3

    // Configurable timing
    private var scanDurationMs: Long = DEFAULT_SCAN_DURATION_MS
    private var scanIntervalMs: Long = DEFAULT_SCAN_INTERVAL_MS

    // Location (last known; for display on anomalies/events)
    @Volatile internal var currentLatitude: Double? = null
    @Volatile internal var currentLongitude: Double? = null
    // Fix time of the location above. The service re-pushes its cached fix every few
    // seconds; only a fresh fix counts as a sample of where a beacon was heard.
    private val locationFixes = LocationFixTracker(LOCATION_STALENESS_THRESHOLD_MS)
    internal var elapsedClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    // Detection state - use concurrent collections for thread safety
    private val lastAnomalyTimes = java.util.concurrent.ConcurrentHashMap<UltrasonicAnomalyType, Long>()
    internal val activeBeacons = java.util.concurrent.ConcurrentHashMap<Int, BeaconDetection>() // frequency -> detection
    // Noise floor in dBFS, estimated from the median level of the ultrasonic band.
    // Starts at a placeholder and is seeded from the first analysed frame.
    @Volatile internal var noiseFloorDb = -60.0
    @Volatile private var noiseFloorSeeded = false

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

    // Data classes
    data class BeaconDetection(
        val frequency: Int,
        val firstDetected: Long,
        var lastDetected: Long,
        var peakAmplitudeDb: Double,
        var detectionCount: Int = 1,
        val possibleSource: String,
        val latitude: Double?,
        val longitude: Double?,
        // Enhanced fields for enrichment
        var amplitudeHistory: MutableList<Double> = mutableListOf(),
        var locationHistory: MutableList<LocationEntry> = mutableListOf(),
        // Frequency stability tracking (true beacons are precise +/-10Hz)
        var frequencyHistory: MutableList<Int> = mutableListOf(),
        // Environmental context
        var environmentalContext: EnvironmentalContext = EnvironmentalContext.UNKNOWN,
        // Cross-location tracking (same beacon at multiple user locations = suspicious)
        var seenAtHomeLocation: Boolean = false,
        var seenAtOtherLocations: Int = 0,
        // True once an anomaly has been emitted for this beacon
        var anomalyReported: Boolean = false
    )

    data class LocationEntry(
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double
    )

    /**
     * Environmental context for threat assessment
     */
    enum class EnvironmentalContext(val displayName: String, val baseThreatMultiplier: Float) {
        HOME("Home Location", 0.5f),           // Your own devices - lower threat
        WORK("Work Location", 0.6f),           // Expected beacons - moderate
        RETAIL("Retail Store", 0.7f),          // Expect beacons - moderate unless following
        OUTDOOR_RANDOM("Random Outdoor", 1.2f), // Higher threat - unexpected
        UNKNOWN("Unknown Location", 1.0f)       // Default multiplier
    }

    /**
     * False positive source categories
     *
     * Real-world sources of ultrasonic frequencies that are NOT tracking beacons:
     * - CRT monitors/TVs: 15.75 kHz horizontal scan (fading out)
     * - LCD backlight PWM: 20-25 kHz range
     * - Switching power supplies: 20-100 kHz
     * - HVAC ultrasonic humidifiers: 20+ kHz
     * - Dog/pest deterrents: 18-25 kHz
     * - Older hard drives: High-frequency whine
     * - Tinnitus: User may perceive sounds that aren't there
     */
    enum class FalsePositiveSource(val displayName: String, val frequencyRanges: List<IntRange>, val description: String) {
        CRT_MONITOR(
            "CRT Monitor/TV (15.75 kHz)",
            listOf(15700..15800),
            "CRT horizontal scan at 15.75 kHz. Fading out as CRTs become rare."
        ),
        LCD_BACKLIGHT(
            "LCD Backlight PWM",
            listOf(20000..25000),
            "LCD backlight pulse-width modulation can generate ultrasonic frequencies."
        ),
        SWITCHING_POWER(
            "Switching Power Supply",
            listOf(20000..100000),
            "Laptop chargers, USB adapters, and other switching power supplies emit ultrasonic noise."
        ),
        HVAC_HUMIDIFIER(
            "HVAC Ultrasonic Humidifier",
            listOf(20000..25000),
            "Ultrasonic humidifiers in HVAC systems generate constant ultrasonic frequencies."
        ),
        DOG_PEST_DETERRENT(
            "Dog/Pest Deterrent",
            listOf(18000..25000),
            "Ultrasonic pest/dog deterrent devices emit continuous or pulsed tones in this range."
        ),
        HARD_DRIVE(
            "Hard Drive (older)",
            listOf(17000..20000),
            "Older mechanical hard drives can produce high-frequency whine."
        ),
        FLUORESCENT_LIGHTS(
            "Fluorescent Lights",
            listOf(20000..40000),
            "Fluorescent light ballasts can generate ultrasonic frequencies."
        ),
        ELECTRONICS(
            "Electronics (TV/Monitor)",
            listOf(17500..18500, 19800..20200),
            "General electronics including TVs and monitors may emit spurious ultrasonic frequencies."
        ),
        EV_PEDESTRIAN_WARNING(
            "EV/Vehicle Pedestrian Warning (AVAS)",
            listOf(17000..20000),
            "Electric vehicles emit ultrasonic tones when reversing or at low speeds to warn pedestrians. " +
            "Characterized by brief duration (seconds), rising-then-falling amplitude as vehicle passes, " +
            "and outdoor detection. Common in modern EVs, hybrids, and delivery vehicles."
        ),
        NATURAL(
            "Natural Sources (keys, whistles)",
            listOf(17500..22000),
            "Metal keys jingling, dog whistles, and other natural sources can produce brief ultrasonic bursts."
        )
    }

    /**
     * Amplitude profile classification
     */
    enum class AmplitudeProfile(val displayName: String) {
        STEADY("Steady"),
        PULSING("Pulsing"),
        MODULATED("Modulated"),
        ERRATIC("Erratic")
    }

    /**
     * Known beacon type classification
     *
     * Real-world ultrasonic tracking systems:
     * - SilverPush (India): ~18 kHz, FSK modulation, 2-5 second beacons
     * - Alphonso (US): ~18.5 kHz, PSK modulation, always-on ACR
     * - LISNR (US): ~19.5 kHz, CHIRP modulation, higher bandwidth
     * - Shopkick: ~20 kHz, retail presence in Target, Macy's, Best Buy
     * - Signal360: ~19 kHz, malls and airports
     * - Samba TV / Inscape: ~20-21 kHz, built into Samsung, Vizio, LG smart TVs
     */
    enum class KnownBeaconType(val displayName: String, val company: String, val frequencyHz: Int, val description: String) {
        SILVERPUSH(
            "SilverPush",
            "SilverPush Technologies (India)",
            18000,
            "Cross-device ad tracking. SDK was in 200+ apps (2015-2017). FSK modulation, 2-5 second beacons."
        ),
        ALPHONSO(
            "Alphonso",
            "Alphonso Inc (US)",
            18500,
            "Automated Content Recognition. Found in 1,000+ apps. Always-on background listening. FTC investigated 2018."
        ),
        SIGNAL360(
            "Signal360",
            "Signal360 (US)",
            19000,
            "Location-based advertising. Deployed in malls and airports."
        ),
        LISNR(
            "LISNR",
            "LISNR Inc (US)",
            19500,
            "Ultrasonic data transfer. Higher bandwidth. Legitimate uses (payments, ticketing) but also enables tracking."
        ),
        SHOPKICK(
            "Shopkick",
            "Shopkick/SK Telecom",
            20000,
            "Retail presence detection. Deployed in Target, Macy's, Best Buy, Walmart, CVS. Usually opt-in for rewards."
        ),
        SAMBA_TV(
            "Samba TV / Inscape",
            "Samba TV / Vizio",
            20200,
            "Smart TV ACR. Built into Samsung, Vizio, LG, Sony smart TVs. Tracks everything you watch including streaming, cable, gaming."
        ),
        ZAPR(
            "Zapr",
            "Zapr Media Labs (India)",
            17500,
            "TV content recognition for targeted advertising."
        ),
        TVISION(
            "TVision",
            "TVision Insights",
            19800,
            "TV viewership measurement. Tracks what you watch and for how long."
        ),
        UNKNOWN(
            "Unknown",
            "Unknown Source",
            0,
            "Unknown ultrasonic source. May be tracking or environmental noise."
        )
    }

    /**
     * Source category classification
     */
    enum class SourceCategory(val displayName: String) {
        ADVERTISING("Advertising/Marketing"),
        RETAIL("Retail Tracking"),
        TRACKING("Cross-Device Tracking"),
        ANALYTICS("Analytics/Attribution"),
        UNKNOWN("Unknown Purpose")
    }

    /**
     * Comprehensive beacon analysis with enriched data
     */
    data class BeaconAnalysis(
        // Amplitude Fingerprinting
        val peakAmplitudeDb: Double,
        val avgAmplitudeDb: Double,
        val amplitudeVariance: Float,
        val amplitudeProfile: AmplitudeProfile,

        // Source Attribution
        val frequencyHz: Int,
        val matchedSource: KnownBeaconType,
        val sourceConfidence: Float,              // 0-100%
        val sourceCategory: SourceCategory,

        // Cross-Location Analysis
        val locationsDetected: Int,
        val persistenceScore: Float,              // 0-1, how persistent is this beacon
        val followingUser: Boolean,               // Detected at multiple user locations
        val totalDetectionCount: Int,
        val detectionDurationMs: Long,

        // Environmental Context
        val noiseFloorDb: Double,
        val snrDb: Double,                        // Signal-to-noise ratio
        val environmentalContext: EnvironmentalContext = EnvironmentalContext.UNKNOWN,

        // Risk Assessment
        val trackingLikelihood: Float,            // 0-100%
        val riskIndicators: List<String>,

        // False Positive Heuristics
        val falsePositiveLikelihood: Float = 0f,  // 0-100%
        val fpIndicators: List<String> = emptyList(),
        val concurrentBeaconCount: Int = 0,       // How many beacons detected at same time
        val isLikelyAmbientNoise: Boolean = false,
        val isLikelyDeviceArtifact: Boolean = false,

        // Frequency Stability Analysis (true beacons are stable +/-10Hz)
        val frequencyStabilityHz: Float = 0f,     // Standard deviation of frequency readings
        val isFrequencyStable: Boolean = false,   // True if stable within tolerance

        // Modulation Pattern Analysis
        val hasKnownModulationPattern: Boolean = false,
        val modulationPatternType: String? = null,

        // Enriched Description Fields
        val probableSourceDescription: String = "",
        val whatItDoes: String = "",
        val recommendedAction: String = "",
        val isFollowingAcrossLocations: Boolean = false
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
        // Full heuristics analysis for LLM processing
        val analysis: BeaconAnalysis? = null
    )

    enum class AnomalyConfidence(val displayName: String) {
        LOW("Low - Possibly Normal"),
        MEDIUM("Medium - Suspicious"),
        HIGH("High - Likely Tracking"),
        CRITICAL("Critical - Confirmed Beacon");

        /** The level an anomaly of this confidence is stored and listed with (one mapping for both). */
        fun toThreatLevel(): ThreatLevel = when (this) {
            CRITICAL -> ThreatLevel.CRITICAL
            HIGH -> ThreatLevel.HIGH
            MEDIUM -> ThreatLevel.MEDIUM
            LOW -> ThreatLevel.LOW
        }
    }

    enum class UltrasonicAnomalyType(
        val displayName: String,
        val baseScore: Int,
        val emoji: String
    ) {
        TRACKING_BEACON("Tracking Beacon", 80, "📢"),
        ADVERTISING_BEACON("Advertising Beacon", 70, "📺"),
        RETAIL_BEACON("Retail Beacon", 65, "🏪"),
        CONTINUOUS_ULTRASONIC("Continuous Ultrasonic", 75, "🔊"),
        CROSS_DEVICE_TRACKING("Cross-Device Tracking", 85, "📲"),
        UNKNOWN_ULTRASONIC("Unknown Ultrasonic", 60, "❓")
    }

    enum class UltrasonicEventType(val displayName: String, val emoji: String) {
        SCAN_STARTED("Scan Started", "🎤"),
        SCAN_COMPLETED("Scan Completed", "✅"),
        BEACON_DETECTED("Beacon Detected", "📢"),
        BEACON_ENDED("Beacon Ended", "🔇"),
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
        val threatLevel: ThreatLevel
    )

    data class FrequencyBin(
        val frequency: Int,
        val amplitudeDb: Double,
        val isUltrasonic: Boolean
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
        Log.d(TAG, "Starting ultrasonic beacon detection")

        addTimelineEvent(
            type = UltrasonicEventType.MONITORING_STARTED,
            title = "Ultrasonic Detection Started",
            description = "Monitoring for tracking beacons (18-22 kHz)"
        )

        errorCallback?.onDetectorStarted(DetectorHealthStatus.DETECTOR_ULTRASONIC)

        // Start periodic scanning
        detectorJob = detectorScope.launch {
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
            // Give a brief moment for cancellation to propagate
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

        addTimelineEvent(
            type = UltrasonicEventType.MONITORING_STOPPED,
            title = "Ultrasonic Detection Stopped",
            description = "Beacon monitoring paused"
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

    /**
     * Analysed band and detection threshold. Defaults are the built-in values
     * (ULTRASONIC_LOW..ULTRASONIC_HIGH, DETECTION_THRESHOLD_DB above the noise floor).
     */
    @Volatile
    private var analysisBand: com.flockyou.detection.config.ThresholdMapping.UltrasonicEffective =
        com.flockyou.detection.config.ThresholdMapping.ultrasonic(
            com.flockyou.data.UltrasonicThresholds(), NYQUIST_LIMIT
        )

    /**
     * Apply the user's ultrasonic sliders (minimum amplitude, frequency range). The upper
     * edge is clamped to the Nyquist limit of the capture sample rate. Default sliders leave
     * behaviour unchanged; see [com.flockyou.detection.config.ThresholdMapping].
     */
    fun applyThresholds(thresholds: com.flockyou.data.UltrasonicThresholds) {
        val effective = com.flockyou.detection.config.ThresholdMapping.ultrasonic(thresholds, NYQUIST_LIMIT)
        if (effective == analysisBand) return
        analysisBand = effective
        // The noise floor is the median of the analysed band, so it must be re-learned.
        noiseFloorSeeded = false
        Log.d(TAG, "Ultrasonic thresholds: ${effective.lowHz}-${effective.highHz} Hz, " +
            "${effective.detectionThresholdDb} dB above floor")
    }

    /**
     * Perform a single ultrasonic scan with secure encrypted audio processing.
     *
     * SECURITY: Audio samples are encrypted in memory using AES-256-GCM.
     * Raw audio is never stored to disk and is cleared immediately after analysis.
     */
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

    private suspend fun performScanLocked() {
        withContext(Dispatchers.IO) {
            // Create secure encrypted buffer for audio samples
            var secureBuffer: SecureAudioBuffer? = null

            try {
                addTimelineEvent(
                    type = UltrasonicEventType.SCAN_STARTED,
                    title = "Scanning for Beacons",
                    description = "Analyzing audio for ultrasonic frequencies (encrypted)"
                )

                val bufferSize = maxOf(
                    AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT),
                    FFT_SIZE * BUFFER_SIZE_MULTIPLIER
                )

                // Initialize secure buffer for encrypted audio storage
                secureBuffer = SecureAudioBuffer(FFT_SIZE, SAMPLE_RATE)

                @Suppress("MissingPermission")
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )
                synchronized(audioRecordLock) { audioRecord = recorder }
                // Device Integrity's microphone monitor must not report our own recording
                com.flockyou.integrity.OwnAudioSessions.add(recorder.audioSessionId)

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioRecord failed to initialize")
                    releaseAudioRecord()
                    consecutiveFailures++
                    errorCallback?.onError(
                        DetectorHealthStatus.DETECTOR_ULTRASONIC,
                        "AudioRecord failed to initialize (attempt $consecutiveFailures)",
                        recoverable = consecutiveFailures < maxConsecutiveFailures
                    )
                    return@withContext
                }

                recorder.startRecording()

                // Temporary buffer for reading - will be cleared after each read
                val tempBuffer = ShortArray(FFT_SIZE)
                val detectedFrequencies = mutableMapOf<Int, MutableList<Double>>()
                // Measured peak frequency per 100Hz bucket, for frequency stability analysis
                val detectedPeakFrequencies = mutableMapOf<Int, MutableList<Int>>()
                val scanStartTime = System.currentTimeMillis()

                // Collect samples for scan duration
                while (System.currentTimeMillis() - scanStartTime < scanDurationMs && isMonitoring) {
                    val readCount = recorder.read(tempBuffer, 0, FFT_SIZE)

                    if (readCount > 0) {
                        // Write to secure encrypted buffer
                        secureBuffer.write(tempBuffer, readCount)

                        // Analyze within secure context - data decrypted only during analysis
                        val spectrum = secureBuffer.analyze { samples ->
                            UltrasonicSpectrum.analyze(
                                samples = samples,
                                count = samples.size,
                                sampleRate = SAMPLE_RATE,
                                lowHz = analysisBand.lowHz,
                                highHz = analysisBand.highHz
                            )
                        }

                        // Scan capture tap: throttled spectrum peaks (no audio), only while recording
                        com.flockyou.capture.CaptureTaps.recorder?.record { t ->
                            com.flockyou.capture.CaptureSummaries.ultrasonic(
                                t, spectrum.medianDb, spectrum.peaks.map { it.peakFrequencyHz to it.amplitudeDb }
                            )
                        }

                        // Update noise floor estimate from the median level of the ultrasonic
                        // band. The median ignores the few bins a beacon tone occupies, so the
                        // floor tracks the room, not the signal. Seed it from the first frame.
                        spectrum.medianDb?.let { median ->
                            noiseFloorDb = if (!noiseFloorSeeded) {
                                noiseFloorSeeded = true
                                median
                            } else {
                                noiseFloorDb * 0.9 + median * 0.1
                            }
                        }

                        // Check for ultrasonic content
                        for (peak in spectrum.peaks) {
                            if ((peak.amplitudeDb - noiseFloorDb) > analysisBand.detectionThresholdDb) {
                                detectedFrequencies.getOrPut(peak.bucketHz) { mutableListOf() }
                                    .add(peak.amplitudeDb)
                                detectedPeakFrequencies.getOrPut(peak.bucketHz) { mutableListOf() }
                                    .add(peak.peakFrequencyHz)
                            }
                        }

                        // Clear secure buffer after each analysis cycle
                        secureBuffer.clear()
                    }

                    // Securely clear temporary buffer after each read
                    SecureMemory.clear(tempBuffer)

                    delay(50) // Small delay between reads
                }

                // Final secure clear of temp buffer
                SecureMemory.clear(tempBuffer)

                releaseAudioRecord()

                // Analyze detected frequencies
                processDetectedFrequencies(detectedFrequencies, detectedPeakFrequencies)

                // Update status
                updateStatus(detectedFrequencies)

                addTimelineEvent(
                    type = UltrasonicEventType.SCAN_COMPLETED,
                    title = "Scan Complete",
                    description = "Found ${detectedFrequencies.size} ultrasonic frequencies"
                )

                // Report successful scan
                consecutiveFailures = 0
                errorCallback?.onScanSuccess(DetectorHealthStatus.DETECTOR_ULTRASONIC)

            } catch (e: CancellationException) {
                // Monitoring was stopped mid-scan: not a failure
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error during ultrasonic scan", e)
                consecutiveFailures++
                errorCallback?.onError(
                    DetectorHealthStatus.DETECTOR_ULTRASONIC,
                    "Scan error: ${e.message ?: "Unknown error"} (attempt $consecutiveFailures)",
                    recoverable = consecutiveFailures < maxConsecutiveFailures
                )
            } finally {
                // Always give the microphone back, whatever path we leave by
                releaseAudioRecord()
                // CRITICAL: Always destroy secure buffer to wipe encryption keys
                secureBuffer?.destroy()
            }
        }
    }

    private fun updateStatus(detectedFrequencies: Map<Int, MutableList<Double>>) {
        val peakEntry = detectedFrequencies.maxByOrNull {
            it.value.maxOrNull() ?: Double.MIN_VALUE
        }

        // Only count confirmed beacons for threat level
        val confirmedBeacons = activeBeacons.filter { it.value.detectionCount >= MIN_DETECTIONS_TO_CONFIRM }
        val threatLevel = when {
            confirmedBeacons.any { beacon ->
                TrackerDatabase.findUltrasonicByFrequency(beacon.key, FREQUENCY_TOLERANCE) != null
            } -> ThreatLevel.HIGH
            confirmedBeacons.isNotEmpty() -> ThreatLevel.MEDIUM
            detectedFrequencies.isNotEmpty() -> ThreatLevel.LOW
            else -> ThreatLevel.INFO
        }

        _status.value = UltrasonicStatus(
            isScanning = isMonitoring,
            lastScanTime = System.currentTimeMillis(),
            noiseFloorDb = noiseFloorDb,
            ultrasonicActivityDetected = detectedFrequencies.isNotEmpty(),
            activeBeaconCount = confirmedBeacons.size,  // Only count confirmed beacons
            peakFrequency = peakEntry?.key,
            peakAmplitudeDb = peakEntry?.value?.maxOrNull(),
            threatLevel = threatLevel
        )
    }

    internal fun reportAnomaly(
        type: UltrasonicAnomalyType,
        description: String,
        technicalDetails: String,
        frequency: Int?,
        amplitudeDb: Double?,
        confidence: AnomalyConfidence,
        contributingFactors: List<String>,
        analysis: BeaconAnalysis? = null
    ): Boolean {
        val now = System.currentTimeMillis()
        val lastTime = lastAnomalyTimes[type] ?: 0

        if (now - lastTime < ANOMALY_COOLDOWN_MS) {
            return false
        }
        lastAnomalyTimes[type] = now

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
            analysis = analysis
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

        Log.d(TAG, "ULTRASONIC ANOMALY [${confidence.displayName}]: ${type.displayName} - $description")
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
                    // Stop recording if still recording
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        try {
                            recorder.stop()
                        } catch (e: Exception) {
                            Log.e(TAG, "Error stopping AudioRecord", e)
                        }
                    }
                    // Release the resources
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

    fun clearAnomalies() {
        synchronized(anomalyListLock) {
            detectedAnomalies.clear()
            handledAnomalyIds.clear()
            _anomalies.value = emptyList()
        }
    }

    fun clearHistory() {
        activeBeacons.clear()
        eventHistory.clear()
        _events.value = emptyList()
        _activeBeacons.value = emptyList()
    }

    fun destroy() {
        stopMonitoring()
        // Ensure all coroutines are cancelled and resources released
        try {
            detectorScope.cancel()
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling detector scope", e)
        }
        // Double-check audio record is released
        releaseAudioRecord()
        // Clear all state
        clearAnomalies()
        clearHistory()
        Log.d(TAG, "UltrasonicDetector destroyed and resources cleaned up")
    }

    /**
     * Force an immediate scan (user-triggered)
     */
    fun triggerScan() {
        if (!isMonitoring) return

        detectorScope.launch {
            performScan()
        }
    }

    /**
     * Trigger a test detection to verify ultrasonic detection is working.
     * Simulates detecting an 18kHz SilverPush advertising beacon.
     */
    fun triggerTestDetection() {
        Log.i(TAG, "Triggering test ultrasonic detection")

        val testFrequency = 18000
        val testAmplitude = -35.0

        val beacon = BeaconDetection(
            frequency = testFrequency,
            firstDetected = System.currentTimeMillis(),
            lastDetected = System.currentTimeMillis(),
            peakAmplitudeDb = testAmplitude,
            detectionCount = MIN_DETECTIONS_TO_CONFIRM,  // Ensure test beacon shows in UI
            possibleSource = "TEST: SilverPush/Ad Tracking",
            latitude = currentLatitude,
            longitude = currentLongitude
        )
        activeBeacons[testFrequency] = beacon
        _activeBeacons.value = activeBeacons.values
            .filter { it.detectionCount >= MIN_DETECTIONS_TO_CONFIRM }
            .toList()

        addTimelineEvent(
            type = UltrasonicEventType.BEACON_DETECTED,
            title = "TEST: Beacon Detected: ${testFrequency}Hz",
            description = "Test detection - SilverPush/Ad Tracking",
            frequency = testFrequency,
            threatLevel = ThreatLevel.HIGH
        )

        reportAnomaly(
            type = UltrasonicAnomalyType.ADVERTISING_BEACON,
            description = "TEST: Ultrasonic advertising beacon detected at ${testFrequency}Hz",
            technicalDetails = "Test detection to verify ultrasonic pipeline. " +
                "Peak amplitude: ${String.format("%.1f", testAmplitude)}dB",
            frequency = testFrequency,
            amplitudeDb = testAmplitude,
            confidence = AnomalyConfidence.HIGH,
            contributingFactors = listOf(
                "TEST DETECTION",
                "Frequency: ${testFrequency}Hz",
                "Amplitude: ${String.format("%.1f", testAmplitude)}dB"
            )
        )

        val confirmedCount = activeBeacons.count { it.value.detectionCount >= MIN_DETECTIONS_TO_CONFIRM }
        _status.value = UltrasonicStatus(
            isScanning = isMonitoring,
            lastScanTime = System.currentTimeMillis(),
            noiseFloorDb = noiseFloorDb,
            ultrasonicActivityDetected = true,
            activeBeaconCount = confirmedCount,
            peakFrequency = testFrequency,
            peakAmplitudeDb = testAmplitude,
            threatLevel = ThreatLevel.HIGH
        )

        Log.i(TAG, "Test detection triggered successfully")
    }

    // ==================== ENRICHMENT ANALYSIS FUNCTIONS ====================

    /**
     * Enriched signature details for display and LLM context
     */
    data class SignatureDetails(
        val name: String,
        val manufacturer: String,
        val description: String,
        val trackingPurpose: UltrasonicTrackingPurpose,
        val confirmationMethod: String?,
        val mitigationAdvice: String?,
        val hasLegitimateUses: Boolean,
        val deploymentLocations: List<String>
    )

    /**
     * Get confirmation instructions based on detected beacon type
     *
     * Real-world confirmation methods:
     * - Check if you have Shopkick, SilverPush SDK apps installed
     * - Note if detection happens near store entrance (Shopkick)
     * - Check if detection correlates with TV commercials
     * - Use another phone with ultrasonic app to cross-verify
     * - Move away from suspected source - signal should drop
     * - Record audio sample for later frequency analysis
     */
    fun getConfirmationInstructions(beacon: BeaconDetection): String {
        val signatureDetails = getSignatureDetails(beacon.frequency)

        // If we have specific confirmation method from database, use it
        if (signatureDetails?.confirmationMethod != null) {
            return signatureDetails.confirmationMethod
        }

        // Otherwise, generate based on source type
        val analysis = buildBeaconAnalysis(beacon)

        return when (analysis.matchedSource) {
            KnownBeaconType.SILVERPUSH, KnownBeaconType.ALPHONSO, KnownBeaconType.ZAPR -> {
                """CONFIRMATION STEPS:
1. Check if detection correlates with TV commercials being on
2. Mute the TV - detection should stop within seconds
3. Use another phone with an ultrasonic detector app to cross-verify
4. Check installed apps for SilverPush/Alphonso/Zapr SDKs (use app scanner)
5. Record audio sample for later frequency analysis

NOTE: These beacons are embedded in TV ads and tracked by apps with mic permission."""
            }
            KnownBeaconType.SHOPKICK -> {
                """CONFIRMATION STEPS:
1. Note if detection happens near store entrance
2. Check if you have Shopkick app installed
3. Move away from the store - signal should drop
4. The beacon is stationary - if it follows you, something else is the source

DEPLOYMENT: Target, Macy's, Best Buy, Walmart, CVS and other major retailers."""
            }
            KnownBeaconType.LISNR -> {
                """CONFIRMATION STEPS:
1. Are you at a ticketing event or using a payment app? May be legitimate.
2. Move away from suspected source - signal should drop if stationary
3. Check if you have apps that use LISNR for payments/check-in
4. If in random location with no clear source - suspicious

NOTE: LISNR has legitimate uses for payments and ticketing."""
            }
            KnownBeaconType.SAMBA_TV, KnownBeaconType.TVISION -> {
                """CONFIRMATION STEPS:
1. Is your smart TV on? This is likely coming from the TV itself.
2. Check smart TV settings for ACR (Automatic Content Recognition):
   - Samsung: Settings > Support > Terms & Policy > Viewing Information Services
   - Vizio: Settings > System > Reset & Admin > Viewing Data
   - LG: Settings > General > LivePlus
   - Sony: Settings > Device Preferences > Samba Interactive TV
3. Turn off the TV - detection should stop

NOTE: This tracks everything you watch including streaming, cable, and HDMI inputs."""
            }
            else -> {
                """CONFIRMATION STEPS:
1. Move away from the location - does the signal drop?
2. Use another phone with ultrasonic app to cross-verify
3. Record audio sample for later frequency analysis
4. Note if signal correlates with specific devices being on
5. Check for ultrasonic pest deterrents, humidifiers, or other devices

FALSE POSITIVE SOURCES:
- Switching power supplies (laptop chargers)
- LCD backlight PWM
- HVAC ultrasonic humidifiers
- Electronic interference"""
            }
        }
    }

    /**
     * Convert ultrasonic anomaly to Detection for storage
     */
    fun anomalyToDetection(anomaly: UltrasonicAnomaly): Detection {
        val detectionMethod = when (anomaly.type) {
            UltrasonicAnomalyType.TRACKING_BEACON -> DetectionMethod.ULTRASONIC_TRACKING_BEACON
            UltrasonicAnomalyType.ADVERTISING_BEACON -> DetectionMethod.ULTRASONIC_AD_BEACON
            UltrasonicAnomalyType.RETAIL_BEACON -> DetectionMethod.ULTRASONIC_RETAIL_BEACON
            UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC -> DetectionMethod.ULTRASONIC_CONTINUOUS
            UltrasonicAnomalyType.CROSS_DEVICE_TRACKING -> DetectionMethod.ULTRASONIC_CROSS_DEVICE
            UltrasonicAnomalyType.UNKNOWN_ULTRASONIC -> DetectionMethod.ULTRASONIC_UNKNOWN
        }

        return Detection(
            deviceType = DeviceType.ULTRASONIC_BEACON,
            protocol = DetectionProtocol.AUDIO,
            detectionMethod = detectionMethod,
            deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}",
            macAddress = null,
            ssid = anomaly.frequency?.let { "${it}Hz" },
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
            threatScore = anomaly.type.baseScore,
            matchedPatterns = anomaly.contributingFactors.joinToString(", ")
        )
    }
}
