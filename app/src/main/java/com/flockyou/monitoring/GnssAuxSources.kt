package com.flockyou.monitoring

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs

// Independent witnesses for the GNSS monitor's cross-checks: the platform's network-derived
// position and the pressure sensor. Both only collect; the rules are in detection/gnss/.

/**
 * Network-derived position fixes (cell towers / Wi-Fi) for
 * [com.flockyou.detection.gnss.GnssPositionCrossCheck].
 *
 * Passive only: one listener on the PASSIVE provider receives the "network" provider fixes
 * that other apps and the system already cause. This class never requests a network fix, so
 * it never makes the platform's location service do a lookup on this feature's behalf, and it
 * adds no battery cost. When no such fix arrives (no other client is using the network
 * provider, or the device has none, as on some de-Googled builds) the cross-check simply does
 * not assess.
 *
 * Works on every API level the app supports (LocationManager providers, API 1) and in every
 * install mode (needs only the location permission the GNSS monitor already holds).
 *
 * Fixes flagged as mock are dropped: a mock network position is not an independent witness.
 *
 * @param onFix called on the handler thread with each real network fix
 */
internal class GnssNetworkFixSource(
    context: Context,
    private val onFix: (Location) -> Unit
) {
    private companion object {
        const val TAG = "GnssNetworkFixSource"
    }

    /** Overrides every callback: the status/provider ones are abstract before API 30. */
    private inner class Listener : LocationListener {
        override fun onLocationChanged(location: Location) {
            deliver(location)
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }

        override fun onProviderEnabled(provider: String) {
        }

        override fun onProviderDisabled(provider: String) {
        }
    }

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private var passiveListener: LocationListener? = null

    /** @return false when the device has no passive provider or the permission is missing */
    @Synchronized
    @SuppressLint("MissingPermission") // the GNSS monitor only starts with the location permission held
    fun start(handler: Handler): Boolean {
        val manager = locationManager ?: return false
        return try {
            val listener = Listener()
            manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0L, 0f, listener, handler.looper)
            passiveListener = listener
            true
        } catch (e: Exception) {
            // SecurityException without permission, IllegalArgumentException without the provider
            Log.w(TAG, "Passive location updates unavailable: ${e.message}")
            false
        }
    }

    private fun deliver(location: Location) {
        // The passive provider also relays GPS and fused fixes; those depend on the receiver
        if (location.provider != LocationManager.NETWORK_PROVIDER) return
        @Suppress("DEPRECATION") // isFromMockProvider: isMock needs API 31
        val mock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) location.isMock else location.isFromMockProvider
        if (mock) return
        onFix(location)
    }

    @Synchronized
    fun stop() {
        passiveListener?.let {
            try {
                locationManager?.removeUpdates(it)
            } catch (e: Exception) {
                Log.w(TAG, "Error removing passive location updates: ${e.message}")
            }
        }
        passiveListener = null
    }
}

/**
 * Pressure sensor feed for [com.flockyou.detection.gnss.GnssBaroAltitudeCheck].
 *
 * One sample a second, batched for up to two seconds: a barometer draws a few microamps, far
 * below the GNSS receiver that is running while the monitor is enabled, and it is only
 * registered while the barometric check is switched on. No permission is involved. Devices
 * without a pressure sensor (Sensor.TYPE_PRESSURE, API 9) return false from [start] and the
 * check does not run.
 *
 * @param onSample monotonic milliseconds and the pressure in hPa
 */
internal class GnssPressureSensor(
    context: Context,
    private val onSample: (timeMs: Long, pressureHpa: Float) -> Unit
) : SensorEventListener {

    private companion object {
        const val TAG = "GnssPressureSensor"
        const val SAMPLING_PERIOD_US = 1_000_000
        const val MAX_REPORT_LATENCY_US = 2_000_000

        /** Sensor timestamps further than this from the monotonic clock use another time base. */
        const val MAX_TIMESTAMP_SKEW_MS = 10_000L
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var registered = false

    /** @return false when the device has no pressure sensor or registration failed */
    fun start(handler: Handler): Boolean {
        val manager = sensorManager ?: return false
        val barometer = manager.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return false
        registered = try {
            manager.registerListener(this, barometer, SAMPLING_PERIOD_US, MAX_REPORT_LATENCY_US, handler)
        } catch (e: Exception) {
            Log.w(TAG, "Pressure sensor unavailable: ${e.message}")
            false
        }
        return registered
    }

    fun stop() {
        if (!registered) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering the pressure sensor: ${e.message}")
        }
        registered = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.values.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val stamped = event.timestamp / 1_000_000L
        val timeMs = if (abs(now - stamped) <= MAX_TIMESTAMP_SKEW_MS) stamped else now
        onSample(timeMs, event.values[0])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    }
}
