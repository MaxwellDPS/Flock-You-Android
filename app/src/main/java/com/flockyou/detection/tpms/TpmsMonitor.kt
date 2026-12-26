package com.flockyou.detection.tpms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.ai.EnrichedDataCache
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.RfPattern
import com.flockyou.data.TpmsOwnVehicleRepository
import com.flockyou.data.model.Detection
import com.flockyou.scanner.flipper.FlipperSubGhzDecodedFrame
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether tyre-sensor following runs. Only the pattern toggle counts: the RF master switch
 * governs the phone's WiFi-derived analysis, not Flipper findings (DetectionSettingsGate.allows).
 */
internal fun tpmsFollowingEnabled(s: com.flockyou.data.DetectionSettings): Boolean =
    RfPattern.TPMS_FOLLOWING in s.enabledRfPatterns

/** What the tyre sensor card shows. */
data class TpmsUiState(
    /** The "Vehicle Following (TPMS)" pattern is on (the RF master switch does not govern Flipper findings). */
    val enabled: Boolean = false,
    val sensors: List<TpmsSensorView> = emptyList(),
    val tripsObserved: Int = 0,
    val ownSensorCount: Int = 0,
    /** TPMS frames received since the app started. */
    val framesReceived: Int = 0,
    val hasLocation: Boolean = false
)

/** A detection to store, with its enriched data if it has any. */
data class TpmsOutput(val detection: Detection, val analysis: TpmsFollowingAnalysis? = null)

/**
 * Android side of TPMS tail detection. Lives in the UI process, next to
 * [com.flockyou.scanner.flipper.FlipperScannerManager], which hands it every decoded
 * Sub-GHz frame and stores the detections it returns.
 *
 * Nothing leaves the device. Sensor history is kept in memory and, unless ephemeral mode is
 * on or location storage is off, in an app-private file ([TpmsStateStore]).
 */
@Singleton
class TpmsMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val detectionSettingsRepository: DetectionSettingsRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val ownVehicleRepository: TpmsOwnVehicleRepository,
    private val enrichedDataCache: EnrichedDataCache
) {
    companion object {
        private const val TAG = "TpmsMonitor"
        private const val MAX_LOCATION_AGE_MS = 2 * 60_000L
        private const val LOCATION_POLL_MS = 30_000L
        private const val SAVE_INTERVAL_MS = 60_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val engine = TpmsEngine()
    private val store = TpmsStateStore(File(context.filesDir, "tpms"))

    @Volatile private var enabled = false
    @Volatile private var persistAllowed = false
    /** Ephemeral mode as last delivered by the settings; null before the first delivery. */
    @Volatile private var ephemeral: Boolean? = null
    @Volatile private var storeLocation = false
    private var loaded = false
    private var lastSaveTime = 0L
    private var framesReceived = 0
    private var hasLocation = false
    private var ownCount = 0
    private var locationJob: Job? = null

    private val _state = MutableStateFlow(TpmsUiState())
    val state: StateFlow<TpmsUiState> = _state.asStateFlow()

    init {
        // A wipe that starts elsewhere (screen lock, quick wipe tile) deletes the file only
        TpmsHistoryWipeSignal.register(context) { forgetObserved() }
        scope.launch {
            detectionSettingsRepository.settings.collect { s ->
                // Like every Flipper finding: attaching the Flipper is the opt-in and the
                // pattern toggle governs it. The RF master switch is the WiFi-scan analyser's
                // (DetectionSettingsGate.allows); requiring it here hid tyre-sensor following
                // from everyone who left that default-off switch alone.
                enabled = tpmsFollowingEnabled(s)
                mutex.withLock { publish() }
            }
        }
        scope.launch {
            privacySettingsRepository.settings.collect { p ->
                storeLocation = p.storeLocationWithDetections
                val allowed = !p.ephemeralModeEnabled && p.storeLocationWithDetections
                // The history must not stay on disk once the user asked for RAM-only
                // operation or for positions not to be stored
                if (!allowed && persistAllowed) store.delete()
                // Ephemeral mode switched off (seen as a change here, not at start): the
                // sensors seen during it are dropped, not written by the next save
                val leftEphemeral = ephemeral == true && !p.ephemeralModeEnabled
                ephemeral = p.ephemeralModeEnabled
                if (leftEphemeral) {
                    mutex.withLock {
                        engine.clear()
                        store.delete()
                        publish()
                    }
                }
                persistAllowed = allowed
            }
        }
        scope.launch {
            ownVehicleRepository.ownVehicle.collect { own ->
                mutex.withLock {
                    ensureLoaded()
                    engine.setOwnership(own.manual, own.learned, own.rejected)
                    ownCount = own.all.size
                    publish()
                }
            }
        }
    }

    /**
     * Called while the Flipper is scanning: keeps trip starts visible to the baseline learner
     * between frames.
     */
    fun setScanning(active: Boolean) {
        if (!active) {
            locationJob?.cancel()
            locationJob = null
            scope.launch { mutex.withLock { save(force = true) } }
            return
        }
        if (locationJob?.isActive == true) return
        locationJob = scope.launch {
            while (isActive) {
                if (enabled) {
                    currentLocation()?.let { (lat, lon) ->
                        mutex.withLock {
                            ensureLoaded()
                            engine.onLocation(System.currentTimeMillis(), lat, lon)
                        }
                    }
                }
                delay(LOCATION_POLL_MS)
            }
        }
    }

    /**
     * Handle one decoded Sub-GHz frame. Returns the detections to store (usually none).
     * Frames that are not TPMS, and all frames while the pattern is switched off, are ignored.
     */
    suspend fun onDecodedFrame(frame: FlipperSubGhzDecodedFrame, timestamp: Long): List<TpmsOutput> {
        if (!enabled) return emptyList()
        val reading = TpmsFrameParser.parse(frame.protocolId, frame.protocolName, frame.text) ?: return emptyList()
        val location = currentLocation()

        return mutex.withLock {
            ensureLoaded()
            framesReceived++
            hasLocation = location != null

            val sighting = TpmsSighting(
                sensorId = reading.sensorId,
                protocol = reading.protocol,
                pressureKpa = reading.pressureKpa,
                temperatureC = reading.temperatureC,
                frequencyHz = frame.frequency,
                rssi = frame.rssi,
                timestamp = timestamp,
                latitude = location?.first,
                longitude = location?.second
            )
            val outputs = when (val event = engine.onSighting(sighting)) {
                is TpmsEvent.Following -> listOf(
                    TpmsOutput(
                        TpmsDetectionFactory.following(
                            event.record, event.assessment,
                            latitude = location?.first.takeIf { storeLocation },
                            longitude = location?.second.takeIf { storeLocation }
                        ),
                        TpmsDetectionFactory.analysis(event.record, event.assessment)
                    )
                )
                is TpmsEvent.Passing -> listOf(TpmsOutput(TpmsDetectionFactory.passing(event.record)))
                is TpmsEvent.Learned -> {
                    Log.i(TAG, "Learned ${event.sensorIds.size} tyre sensor(s) as the user's vehicle")
                    // In ephemeral mode the learned sensors stay in the engine's memory only
                    if (ephemeral != true) scope.launch { ownVehicleRepository.addLearned(event.sensorIds) }
                    event.sensorIds.map { TpmsOutput(TpmsDetectionFactory.learned(it, timestamp)) }
                }
                null -> emptyList()
            }
            save(force = false)
            publish()
            outputs
        }
    }

    /** Make the enriched data available under the id the detection was stored with. */
    fun attachAnalysis(storedDetectionId: String, analysis: TpmsFollowingAnalysis) {
        enrichedDataCache.put(storedDetectionId, EnrichedDetectorData.TpmsFollowing(analysis))
        // Unknown counts as ephemeral: nothing is written until the setting has been read
        if (ephemeral == false) scope.launch { enrichedDataCache.persist(storedDetectionId) }
    }

    fun markMine(sensorId: String) {
        scope.launch { ownVehicleRepository.markMine(sensorId) }
    }

    fun markNotMine(sensorId: String) {
        scope.launch { ownVehicleRepository.markNotMine(sensorId) }
    }

    /** Forget every observed sensor and the learned baseline (manual marks included). */
    fun clearAll() {
        scope.launch {
            dropObserved()
            ownVehicleRepository.clear()
        }
    }

    /** Forget every observed sensor, in memory and on disk. The user's own-sensor marks stay. */
    fun forgetObserved() {
        scope.launch { dropObserved() }
    }

    private suspend fun dropObserved() = mutex.withLock {
        engine.clear()
        store.delete()
        framesReceived = 0
        publish()
    }

    // ---- under mutex ----

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        // Read the privacy settings here rather than rely on the collector having run first
        try {
            val p = privacySettingsRepository.settings.first()
            storeLocation = p.storeLocationWithDetections
            persistAllowed = !p.ephemeralModeEnabled && p.storeLocationWithDetections
            if (ephemeral == null) ephemeral = p.ephemeralModeEnabled
        } catch (e: Exception) {
            Log.w(TAG, "Privacy settings unavailable, keeping TPMS history in memory only: ${e.message}")
        }
        if (!persistAllowed) return
        store.load()?.let {
            engine.importState(it)
            engine.prune(System.currentTimeMillis())
        }
    }

    private fun save(force: Boolean) {
        if (!persistAllowed || !loaded) return
        val now = System.currentTimeMillis()
        if (!force && now - lastSaveTime < SAVE_INTERVAL_MS) return
        lastSaveTime = now
        store.save(engine.exportState())
    }

    private fun publish() {
        _state.value = TpmsUiState(
            enabled = enabled,
            sensors = engine.snapshot(),
            tripsObserved = engine.tripCount,
            ownSensorCount = ownCount,
            framesReceived = framesReceived,
            hasLocation = hasLocation
        )
    }

    /**
     * Most recent last-known position, at most [MAX_LOCATION_AGE_MS] old. The scanning service
     * keeps a location request registered while it runs, so the cached fix is fresh; this
     * class registers no location request of its own.
     */
    private fun currentLocation(): Pair<Double, Double>? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val now = System.currentTimeMillis()
            lm.getProviders(true)
                .mapNotNull { provider ->
                    try {
                        lm.getLastKnownLocation(provider)
                    } catch (e: SecurityException) {
                        null
                    }
                }
                .filter { now - it.time <= MAX_LOCATION_AGE_MS }
                .maxByOrNull { it.time }
                ?.let { it.latitude to it.longitude }
        } catch (e: Exception) {
            Log.w(TAG, "No position for TPMS sighting: ${e.message}")
            null
        }
    }
}
