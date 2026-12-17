package com.flockyou.detection.framework

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.util.Log

/**
 * When the phone last really moved, from the significant-motion sensor
 * (Sensor.TYPE_SIGNIFICANT_MOTION: fires for motion that can change the user's location, such
 * as walking, cycling or riding in a vehicle; it does not fire for a phone lying on a desk or
 * being picked up). It is a low-power one-shot trigger, re-armed after every event, and needs
 * no permission.
 *
 * Used by the tracker following rule ([DistinctPlaces]): a phone that has not moved is not
 * being followed, whatever its position fixes say; and by the tracker analysis
 * (handler/BleTrackerMotion.kt) to tell a tracker that stays close while the phone moves from
 * one that is merely near a phone lying still.
 *
 * Cost: a wake-up trigger sensor served by the low-power sensor hub; it draws nothing
 * measurable between events. The accelerometer feed of the GNSS monitor
 * (monitoring/GnssMotionSensor.kt) was considered instead and not used: it only runs while
 * GNSS monitoring is enabled (off by default), answers "is the phone lying still", not "is the
 * user going somewhere", and would have to be kept running for Bluetooth alone. Step sensors
 * need the ACTIVITY_RECOGNITION permission on Android 10+.
 */
object DeviceMotionMonitor {
    private const val TAG = "DeviceMotionMonitor"

    @Volatile private var started = false
    @Volatile private var available = false
    @Volatile private var lastMotionAt = 0L
    @Volatile private var monitoringSince = 0L

    private var sensorManager: SensorManager? = null
    private var sensor: Sensor? = null

    private val listener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            lastMotionAt = System.currentTimeMillis()
            arm()
        }
    }

    /** Idempotent; call from the scanning process. */
    fun ensureStarted(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            try {
                val manager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
                sensorManager = manager
                sensor = manager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
                available = sensor != null && arm()
                if (available) monitoringSince = System.currentTimeMillis()
                if (!available) Log.w(TAG, "No significant-motion sensor: following is judged from positions alone")
            } catch (e: Exception) {
                available = false
                Log.w(TAG, "Significant-motion sensor unavailable: ${e.message}")
            }
        }
    }

    /**
     * Wall-clock time of the last significant motion; 0 when none was seen since monitoring
     * began; null when the phone has no such sensor (callers then fall back to positions).
     */
    fun lastMotionAtOrNull(): Long? = if (available) lastMotionAt else null

    /**
     * Wall-clock time since which motion has been watched in this process; null without the
     * sensor. A [lastMotionAtOrNull] older than some moment only means "no motion since that
     * moment" when that moment is not before this time.
     */
    fun monitoringSinceOrNull(): Long? = if (available) monitoringSince else null

    private fun arm(): Boolean = try {
        val s = sensor
        s != null && sensorManager?.requestTriggerSensor(listener, s) == true
    } catch (e: Exception) {
        Log.w(TAG, "Could not arm the significant-motion sensor: ${e.message}")
        false
    }
}
