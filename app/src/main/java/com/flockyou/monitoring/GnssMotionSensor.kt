package com.flockyou.monitoring

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs

/**
 * Accelerometer feed for the GNSS monitor's "is the device lying still" question
 * ([com.flockyou.detection.gnss.InertialStillnessTracker]).
 *
 * Sampled at the slowest standard rate (about 5 Hz) and batched for up to two seconds, which
 * costs far less than the GNSS receiver that is running anyway while the monitor is enabled.
 * No permission is involved and nothing leaves the monitor. Devices without an
 * accelerometer simply never report stillness, so the checks built on it do not run.
 *
 * @param onSample monotonic milliseconds and the acceleration vector in m/s^2
 */
internal class GnssMotionSensor(
    context: Context,
    private val onSample: (timeMs: Long, x: Float, y: Float, z: Float) -> Unit
) : SensorEventListener {

    private companion object {
        const val TAG = "GnssMotionSensor"
        const val MAX_REPORT_LATENCY_US = 2_000_000

        /** Sensor timestamps further than this from the monotonic clock use another time base. */
        const val MAX_TIMESTAMP_SKEW_MS = 10_000L
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var registered = false

    /** @return false when the device has no accelerometer or registration failed */
    fun start(handler: Handler): Boolean {
        val manager = sensorManager ?: return false
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        registered = try {
            manager.registerListener(
                this, accelerometer, SensorManager.SENSOR_DELAY_NORMAL, MAX_REPORT_LATENCY_US, handler
            )
        } catch (e: Exception) {
            Log.w(TAG, "Accelerometer unavailable: ${e.message}")
            false
        }
        return registered
    }

    fun stop() {
        if (!registered) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering accelerometer: ${e.message}")
        }
        registered = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.values.size < 3) return
        val now = SystemClock.elapsedRealtime()
        // Sensor timestamps are elapsed-realtime nanoseconds on nearly every device; fall
        // back to the arrival time on the few that use another base.
        val stamped = event.timestamp / 1_000_000L
        val timeMs = if (abs(now - stamped) <= MAX_TIMESTAMP_SKEW_MS) stamped else now
        onSample(timeMs, event.values[0], event.values[1], event.values[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    }
}
