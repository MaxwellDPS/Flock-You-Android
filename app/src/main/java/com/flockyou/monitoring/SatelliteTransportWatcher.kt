package com.flockyou.monitoring

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log

/**
 * Which networks carry the satellite transport, by key. Pure, so the "report only when the
 * answer changes" behaviour is unit tested without Android.
 */
internal class SatelliteTransportSet<K : Any>(private val onChange: (active: Boolean) -> Unit) {
    private val networks = HashSet<K>()

    val active: Boolean
        @Synchronized get() = networks.isNotEmpty()

    /** A network's capabilities were (re)reported. */
    fun update(network: K, hasSatelliteTransport: Boolean) {
        val changed = synchronized(this) {
            val before = networks.isNotEmpty()
            if (hasSatelliteTransport) networks.add(network) else networks.remove(network)
            before != networks.isNotEmpty()
        }
        if (changed) onChange(active)
    }

    fun lost(network: K) = update(network, hasSatelliteTransport = false)

    fun clear() = synchronized(this) { networks.clear() }
}

/**
 * Platform confirmation that the phone has a network over a satellite link:
 * `NetworkCapabilities.TRANSPORT_SATELLITE`, observed with a passive ConnectivityManager
 * network callback.
 *
 * API level: TRANSPORT_SATELLITE was added in Android 15 (API 35). The project compiles
 * against API 34, whose stubs do not have the constant (checked: android-34 ends at
 * TRANSPORT_THREAD), so its value is read from the running platform by reflection on the
 * public field and nothing is registered below API 35 or when the field is absent. No value
 * is hardcoded.
 *
 * Privilege: needs only ACCESS_NETWORK_STATE (already in the manifest), so it works on
 * sideload installs. It is `registerNetworkCallback`, which listens: no network is requested,
 * brought up or used, and nothing is sent.
 *
 * Limits: it sees a satellite link only while Android has a data network on it (carrier
 * satellite / direct-to-cell service with data). A device emergency-messaging session
 * (Satellite SOS) exchanges datagrams through the modem without a ConnectivityManager
 * network and is not visible here.
 *
 * Battery: no polling and no wakeups of its own; the callback fires when a satellite network
 * appears, changes or goes away.
 */
internal class SatelliteTransportWatcher(
    private val context: Context,
    private val onChange: (active: Boolean) -> Unit
) {
    private val networks = SatelliteTransportSet<Network>(onChange)
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** The callback is registered: this install can see a satellite data network. */
    val registered: Boolean
        get() = callback != null

    /**
     * Why the callback is not registered on Android 15+ (transport missing from this build,
     * or registration refused); null below Android 15 and while registered.
     */
    @Volatile
    var failure: String? = null
        private set

    /** At least one network currently carries the satellite transport. */
    val active: Boolean
        get() = networks.active

    /** @return true when the callback was registered */
    fun start(): Boolean {
        stop()
        failure = null
        val transport = satelliteTransportType(Build.VERSION.SDK_INT)
        if (transport == null) {
            if (Build.VERSION.SDK_INT >= MIN_API) failure = "this Android build does not provide the satellite transport"
            return false
        }
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (manager == null) {
                failure = "connectivity service unavailable"
                return false
            }
            // clearCapabilities(): the builder's defaults (NOT_RESTRICTED, TRUSTED, NOT_VPN)
            // would hide a satellite network that is restricted or constrained.
            val request = NetworkRequest.Builder()
                .clearCapabilities()
                .addTransportType(transport)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    networks.update(network, capabilities.hasTransport(transport))
                }

                override fun onLost(network: Network) {
                    networks.lost(network)
                }
            }
            manager.registerNetworkCallback(request, cb)
            callback = cb
            Log.i(TAG, "Satellite transport callback registered (transport $transport)")
            true
        } catch (e: Exception) {
            // SecurityException (permission), IllegalArgumentException (transport rejected),
            // RuntimeException (too many callbacks): the other evidence sources carry on
            Log.w(TAG, "Satellite transport callback not registered: ${e.javaClass.simpleName}: ${e.message}")
            callback = null
            failure = "Android refused the callback (${e.javaClass.simpleName})"
            false
        }
    }

    fun stop() {
        val cb = callback
        callback = null
        if (cb != null) {
            try {
                (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                    ?.unregisterNetworkCallback(cb)
            } catch (e: Exception) {
                Log.w(TAG, "Satellite transport callback not unregistered: ${e.message}")
            }
        }
        networks.clear()
    }

    companion object {
        private const val TAG = "SatelliteTransport"

        /** Android 15: first release with NetworkCapabilities.TRANSPORT_SATELLITE. */
        const val MIN_API = 35

        /**
         * The platform's TRANSPORT_SATELLITE value, or null below [MIN_API] or when the field
         * cannot be read. [readField] is replaced in tests.
         */
        fun satelliteTransportType(
            sdkInt: Int,
            readField: () -> Int = { NetworkCapabilities::class.java.getField("TRANSPORT_SATELLITE").getInt(null) }
        ): Int? {
            if (sdkInt < MIN_API) return null
            return try {
                readField().takeIf { it >= 0 }
            } catch (e: Exception) {
                null
            } catch (e: LinkageError) {
                null
            }
        }
    }
}
