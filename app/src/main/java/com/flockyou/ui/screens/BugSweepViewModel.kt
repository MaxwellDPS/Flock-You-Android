package com.flockyou.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.sweep.IrCameraController
import com.flockyou.sweep.IrFrameResult
import com.flockyou.sweep.IrSpot
import com.flockyou.sweep.MagneticSweepProcessor
import com.flockyou.sweep.MagneticSweepState
import com.flockyou.sweep.SweepFeedback
import com.flockyou.sweep.SweepFindings
import com.flockyou.sweep.SweepPhase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.sqrt

data class MagnetUiState(
    val sensorAvailable: Boolean = true,
    /** True when the uncalibrated sensor (with a latched bias) is in use. */
    val usingUncalibrated: Boolean = false,
    /** Platform reports the magnetometer needs a figure-8 calibration. */
    val lowAccuracy: Boolean = false,
    val sweep: MagneticSweepState = MagneticSweepState(),
    val hapticEnabled: Boolean = true,
    val soundEnabled: Boolean = false,
    val canVibrate: Boolean = true
)

data class IrUiState(
    val cameraAvailable: Boolean = true,
    val hasFrontCamera: Boolean = false,
    val hasBackCamera: Boolean = false,
    val backHasFlash: Boolean = false,
    val useFront: Boolean = true,
    val torchOn: Boolean = false,
    val running: Boolean = false,
    val error: String? = null,
    /** Latest preview frame; held in memory only. */
    val bitmap: Bitmap? = null,
    val frameSequence: Long = -1,
    val result: IrFrameResult? = null,
    val spots: List<IrSpot> = emptyList()
)

/**
 * State for the manual Bug Sweep tool: the magnetometer sweep and the IR emitter spotter.
 *
 * Everything runs in the UI process while the screen is visible; nothing here needs the
 * scanning service or any privilege mode.
 */
@HiltViewModel
class BugSweepViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val detectionRepository: DetectionRepository,
    private val privacySettingsRepository: PrivacySettingsRepository
) : ViewModel(), SensorEventListener {

    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val uncalibratedSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
    private val calibratedSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val magnetSensor = uncalibratedSensor ?: calibratedSensor
    private val gyroscope = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val processor = MagneticSweepProcessor()
    private val feedback = SweepFeedback(appContext)
    private var sensorsRegistered = false
    private var lastUiUpdateMs = 0L
    private var lastTickMs = 0L
    private var blankUntilMs = 0L

    private val _magnet = MutableStateFlow(
        MagnetUiState(
            sensorAvailable = magnetSensor != null,
            usingUncalibrated = uncalibratedSensor != null,
            canVibrate = feedback.canVibrate
        )
    )
    val magnet: StateFlow<MagnetUiState> = _magnet.asStateFlow()

    private val _ir = MutableStateFlow(IrUiState())
    val ir: StateFlow<IrUiState> = _ir.asStateFlow()

    private val camera = IrCameraController(
        context = appContext,
        onFrame = { frame ->
            _ir.update {
                if (!it.running) it
                else it.copy(
                    bitmap = frame.bitmap,
                    frameSequence = frame.sequence,
                    result = frame.result,
                    spots = frame.spots,
                    error = null
                )
            }
        },
        onError = { message ->
            _ir.update { it.copy(error = message, running = false, bitmap = null, spots = emptyList()) }
        }
    )

    private val _message = MutableStateFlow<String?>(null)
    /** One-shot user message (snackbar). */
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        val front = camera.hasFrontCamera()
        val back = camera.hasBackCamera()
        _ir.value = IrUiState(
            cameraAvailable = front || back,
            hasFrontCamera = front,
            hasBackCamera = back,
            backHasFlash = camera.backCameraHasFlash(),
            useFront = front
        )
    }

    fun consumeMessage() {
        _message.value = null
    }

    // ---- Magnetometer ---------------------------------------------------------------

    /** Register sensors; call when the magnetometer tab becomes visible. */
    fun startMagnet() {
        val manager = sensorManager ?: return
        val sensor = magnetSensor ?: return
        if (sensorsRegistered) return
        sensorsRegistered = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        gyroscope?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (!sensorsRegistered) {
            _magnet.update { it.copy(sensorAvailable = false) }
        }
    }

    /** Unregister sensors and drop the baseline (it is stale once the phone moved on). */
    fun stopMagnet() {
        if (sensorsRegistered) {
            sensorManager?.unregisterListener(this)
            sensorsRegistered = false
        }
        processor.reset()
        _magnet.update { it.copy(sweep = processor.snapshot()) }
    }

    fun calibrate() {
        processor.startCalibration()
        _magnet.update { it.copy(sweep = processor.snapshot()) }
    }

    fun resetPeak() {
        processor.resetPeak()
        _magnet.update { it.copy(sweep = processor.snapshot()) }
    }

    fun setHaptic(enabled: Boolean) = _magnet.update { it.copy(hapticEnabled = enabled) }
    fun setSound(enabled: Boolean) = _magnet.update { it.copy(soundEnabled = enabled) }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val v = event.values
                if (v.size >= 3) processor.onRotationRate(sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]))
            }
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> {
                val v = event.values
                if (v.size >= 6) onMagnetSample(v[0], v[1], v[2], v[3], v[4], v[5], event.timestamp)
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                val v = event.values
                if (v.size >= 3) onMagnetSample(v[0], v[1], v[2], 0f, 0f, 0f, event.timestamp)
            }
        }
    }

    private fun onMagnetSample(
        x: Float, y: Float, z: Float, bx: Float, by: Float, bz: Float, timestampNanos: Long
    ) {
        val nowMs = SystemClock.elapsedRealtime()
        // The vibration motor is itself a magnet with a coil: skip the samples it disturbs.
        if (nowMs < blankUntilMs) return
        val state = processor.onSample(x, y, z, bx, by, bz, timestampNanos)

        val current = _magnet.value
        if (state.phase == SweepPhase.SWEEPING && (current.hapticEnabled || current.soundEnabled)) {
            val interval = MagneticSweepProcessor.feedbackIntervalMs(state.level, state.intensity)
            if (interval != null && nowMs - lastTickMs >= interval) {
                lastTickMs = nowMs
                val vibrationMs = feedback.tick(state.intensity, current.hapticEnabled, current.soundEnabled)
                if (vibrationMs > 0) blankUntilMs = nowMs + vibrationMs + VIBRATION_SETTLE_MS
            }
        }

        val phaseChanged = state.phase != current.sweep.phase || state.level != current.sweep.level
        if (phaseChanged || nowMs - lastUiUpdateMs >= UI_UPDATE_INTERVAL_MS) {
            lastUiUpdateMs = nowMs
            _magnet.update { it.copy(sweep = state) }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor.type == Sensor.TYPE_GYROSCOPE) return
        val low = accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE ||
            accuracy == SensorManager.SENSOR_STATUS_ACCURACY_LOW
        _magnet.update { it.copy(lowAccuracy = low) }
    }

    // ---- IR spotter -----------------------------------------------------------------

    fun hasCameraPermission(): Boolean = camera.hasPermission()

    /** Open the camera; call when the IR tab is visible, resumed and permission is granted. */
    fun startIr() {
        val state = _ir.value
        if (!state.cameraAvailable || !camera.hasPermission()) return
        _ir.update { it.copy(running = true, error = null) }
        camera.start(useFront = state.useFront, torch = state.torchOn)
    }

    fun stopIr() {
        camera.stop()
        // Drop the last frame so no image outlives the tool.
        _ir.update { it.copy(running = false, bitmap = null, result = null, spots = emptyList()) }
    }

    fun setDisplayRotation(degrees: Int) {
        camera.displayRotationDegrees = degrees
    }

    fun switchCamera() {
        val state = _ir.value
        if (!(state.hasFrontCamera && state.hasBackCamera)) return
        val front = !state.useFront
        _ir.update { it.copy(useFront = front, torchOn = if (front) false else it.torchOn) }
        if (state.running) startIr()
    }

    fun setTorch(on: Boolean) {
        val state = _ir.value
        if (state.useFront || !state.backHasFlash) return
        _ir.update { it.copy(torchOn = on) }
        if (state.running) startIr()
    }

    // ---- Saving a finding -----------------------------------------------------------

    fun saveMagneticFinding(note: String) {
        val sweep = _magnet.value.sweep
        if (sweep.phase != SweepPhase.SWEEPING || sweep.peakUt <= 0f) {
            _message.value = "Nothing to save yet: calibrate and sweep first"
            return
        }
        save { lat, lon -> SweepFindings.magnetic(sweep.peakUt, sweep.baselineUt, note, lat, lon) }
    }

    fun saveIrFinding(note: String) {
        val state = _ir.value
        save { lat, lon -> SweepFindings.infrared(state.spots.size, state.useFront, note, lat, lon) }
    }

    private fun save(build: (Double?, Double?) -> com.flockyou.data.model.Detection) {
        viewModelScope.launch {
            try {
                val privacy = privacySettingsRepository.settings.first()
                if (privacy.ephemeralModeEnabled) {
                    // Ephemeral detections live only in the scanning service's memory; a
                    // manual note written to the database would break that promise.
                    _message.value = "Ephemeral mode is on: findings are not saved"
                    return@launch
                }
                val location = if (privacy.storeLocationWithDetections) currentLocation() else null
                val detection = build(location?.first, location?.second)
                withContext(Dispatchers.IO) { detectionRepository.insertDetection(detection) }
                _message.value = if (location != null) "Finding saved with location"
                else "Finding saved (no location)"
            } catch (e: Exception) {
                Log.w(TAG, "Unable to save sweep finding", e)
                _message.value = "Could not save the finding"
            }
        }
    }

    /** Recent last-known location from any provider; null without permission or a fresh fix. */
    private fun currentLocation(): Pair<Double, Double>? {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return null
            val now = System.currentTimeMillis()
            manager.getProviders(true)
                .mapNotNull { provider ->
                    try {
                        manager.getLastKnownLocation(provider)
                    } catch (e: SecurityException) {
                        null
                    }
                }
                .filter { now - it.time <= MAX_LOCATION_AGE_MS }
                .maxByOrNull { it.time }
                ?.let { it.latitude to it.longitude }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read location for sweep finding", e)
            null
        }
    }

    override fun onCleared() {
        stopMagnet()
        camera.stop()
        feedback.release()
        super.onCleared()
    }

    private companion object {
        const val TAG = "BugSweepViewModel"
        const val UI_UPDATE_INTERVAL_MS = 50L
        const val VIBRATION_SETTLE_MS = 40L
        const val MAX_LOCATION_AGE_MS = 5 * 60 * 1000L
    }
}
