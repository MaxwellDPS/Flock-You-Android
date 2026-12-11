package com.flockyou.service

import android.location.Location

/**
 * Hands every value published to it to the listeners registered at that moment, and
 * replays the last value to a listener when it registers.
 *
 * [ScanningService] publishes each location fix it receives (`onLocationUpdated`); a
 * monitor registers when it starts and unregisters when it stops. This replaces one
 * coroutine per monitor that re-read the cached fix every 5 seconds.
 *
 * - A listener registered after the last fix still gets that fix at once.
 * - After [unregister] returns the listener is not called again.
 * - Nothing is delivered before the first value: no location, no call.
 * - Deliveries are serialised (one lock), so a listener never runs concurrently with
 *   itself. Listeners must be quick and must not call back into this object's owner in
 *   a way that blocks.
 *
 * Generic so it can be unit tested without android.location.Location.
 */
internal class LocationFanout<T : Any>(
    private val onListenerError: (key: String, error: Exception) -> Unit = { _, _ -> }
) {
    private val listeners = LinkedHashMap<String, (T) -> Unit>()
    private var last: T? = null

    /** The value most recently published; null before the first one. */
    val lastValue: T?
        @Synchronized get() = last

    val registeredKeys: Set<String>
        @Synchronized get() = listeners.keys.toSet()

    /** Remember [value] and hand it to every registered listener. */
    @Synchronized
    fun publish(value: T) {
        last = value
        // Copy: a listener may register / unregister while being called
        listeners.entries.toList().forEach { (key, listener) -> deliver(key, listener, value) }
    }

    /**
     * Register [listener] under [key], replacing a listener already registered under that
     * key, and hand it the last published value (if any) before returning.
     */
    @Synchronized
    fun register(key: String, listener: (T) -> Unit) {
        listeners[key] = listener
        last?.let { deliver(key, listener, it) }
    }

    /** Stop delivering to [key]. No-op when nothing is registered under it. */
    @Synchronized
    fun unregister(key: String) {
        listeners.remove(key)
    }

    /**
     * Hand the last published value to [key] again, e.g. after the listener's owner wiped
     * its own copy. No-op when [key] is not registered or nothing was published yet.
     */
    @Synchronized
    fun replay(key: String) {
        val listener = listeners[key] ?: return
        last?.let { deliver(key, listener, it) }
    }

    private fun deliver(key: String, listener: (T) -> Unit, value: T) {
        try {
            listener(value)
        } catch (e: Exception) {
            onListenerError(key, e)
        }
    }

    companion object {
        const val KEY_CELLULAR = "cellular"
        const val KEY_ROGUE_WIFI = "rogue_wifi"
        const val KEY_RF = "rf"
        const val KEY_ULTRASONIC = "ultrasonic"
        const val KEY_GNSS = "gnss"
    }
}

/**
 * Deliver location fixes to a monitor from now until [ScanningService.locationFanout] is
 * told to unregister [key]. Like the polling loop this replaces, nothing is delivered
 * while scanning is stopped.
 */
internal fun ScanningService.registerLocationListener(key: String, push: (Location) -> Unit) {
    locationFanout.register(key) { location ->
        if (ScanningServiceState.isScanning.value) push(location)
    }
}
