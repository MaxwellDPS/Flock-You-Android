package com.flockyou.service

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Keeps exactly one low-rate location update request registered for [ScanningService].
 *
 * - Google Play services present and working: fused provider updates.
 * - Otherwise (GrapheneOS / AOSP without Play services, or the fused request fails):
 *   platform [LocationManager] updates.
 *
 * The cached "last known" location is only used as the first value. Before this the fused
 * path read nothing but the cache, so detections kept a stale position unless some other
 * app happened to be requesting location.
 *
 * Extracted from ScanningService.kt for file-size management.
 */
internal class LocationUpdatesController(
    private val context: Context,
    private val hasPermission: () -> Boolean,
    /** Every fix, delivered on the main thread. */
    private val onLocation: (Location) -> Unit,
    private val onStatus: (SubsystemStatus) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "LocationUpdates"
        private const val UPDATE_INTERVAL_MS = 30_000L
        private const val MIN_UPDATE_INTERVAL_MS = 15_000L
        private const val MIN_DISTANCE_M = 25f
    }

    private enum class Source { NONE, FUSED, PLATFORM }

    private var source = Source.NONE
    private var fusedUnavailable = false
    @Volatile
    private var hasFix = false
    private var registeredProviders: Set<String> = emptySet()

    private val fusedClient: FusedLocationProviderClient? by lazy {
        try {
            LocationServices.getFusedLocationProviderClient(context)
        } catch (t: Throwable) {
            Log.w(TAG, "Fused location client unavailable: ${t.message}")
            null
        }
    }

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { deliver(it) }
        }
    }

    // Explicit object, not a SAM lambda: on API 26-29 LocationListener.onStatusChanged /
    // onProviderEnabled / onProviderDisabled are abstract, and a lambda-built listener throws
    // AbstractMethodError when the system calls them.
    private val platformListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            deliver(location)
        }

        @Deprecated("Deprecated in API 29; still invoked on older releases")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }

        override fun onProviderEnabled(provider: String) {
        }

        override fun onProviderDisabled(provider: String) {
        }
    }

    /** The fix last passed on ([CoarseFixPolicy]). Main thread only, like every delivery. */
    private var held: CoarseFixPolicy.Fix? = null

    private fun Location.toFix() =
        CoarseFixPolicy.Fix(latitude, longitude, if (hasAccuracy()) accuracy else null)

    private fun deliver(location: Location) {
        val fix = location.toFix()
        if (!CoarseFixPolicy.accepts(held, fix)) {
            // A cell-tower fix whose error circle contains the position already held
            Log.d(TAG, "Coarse fix dropped: accuracy ${fix.accuracyM} m, held position lies inside it")
            return
        }
        held = fix
        hasFix = true
        try {
            onLocation(location)
        } catch (e: Exception) {
            Log.e(TAG, "Location consumer failed", e)
        }
    }

    /**
     * Make sure an update request is registered. Idempotent and cheap: called on scan start
     * and once per scan cycle so that a permission granted later, a provider switched on
     * later, or a failed fused request is picked up.
     */
    @Synchronized
    fun ensureStarted() {
        if (!hasPermission()) {
            onStatus(SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION"))
            return
        }
        when (source) {
            Source.FUSED -> return
            Source.PLATFORM -> {
                // Re-register when the set of enabled providers changed (e.g. GPS switched on)
                if (enabledProviders() == registeredProviders) return
                stopPlatform()
            }
            Source.NONE -> Unit
        }
        if (!fusedUnavailable && isPlayServicesAvailable() && startFused()) return
        startPlatform()
    }

    @Synchronized
    fun stop() {
        when (source) {
            Source.FUSED -> try {
                fusedClient?.removeLocationUpdates(fusedCallback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove fused location updates: ${e.message}")
            }
            Source.PLATFORM -> stopPlatform()
            Source.NONE -> Unit
        }
        source = Source.NONE
        hasFix = false
    }

    private fun isPlayServicesAvailable(): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) ==
            ConnectionResult.SUCCESS
    } catch (t: Throwable) {
        false
    }

    @SuppressLint("MissingPermission")
    private fun startFused(): Boolean {
        val client = fusedClient ?: return false
        return try {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, UPDATE_INTERVAL_MS)
                .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
                .setMinUpdateDistanceMeters(MIN_DISTANCE_M)
                .build()
            client.requestLocationUpdates(request, fusedCallback, Looper.getMainLooper())
                .addOnFailureListener { e ->
                    Log.w(TAG, "Fused location request failed, using platform LocationManager: ${e.message}")
                    onFusedFailed()
                }
            // Cached value only as the first value
            client.lastLocation.addOnSuccessListener { cached ->
                if (cached != null && !hasFix) deliver(cached)
            }
            source = Source.FUSED
            Log.d(TAG, "Fused location updates registered")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Fused location client failed, using platform LocationManager: ${e.message}")
            fusedUnavailable = true
            false
        }
    }

    @Synchronized
    private fun onFusedFailed() {
        fusedUnavailable = true
        if (source != Source.FUSED) return
        try {
            fusedClient?.removeLocationUpdates(fusedCallback)
        } catch (e: Exception) {
            // Nothing registered to remove
        }
        source = Source.NONE
        if (hasPermission()) startPlatform()
    }

    private fun locationManager(): LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private fun enabledProviders(): Set<String> = try {
        locationManager()?.getProviders(true)
            ?.filter { it != LocationManager.PASSIVE_PROVIDER }
            ?.toSet()
            ?: emptySet()
    } catch (e: Exception) {
        emptySet()
    }

    @SuppressLint("MissingPermission")
    private fun startPlatform() {
        val lm = locationManager()
        if (lm == null) {
            onStatus(SubsystemStatus.Error(-1, "LocationManager unavailable"))
            return
        }
        try {
            val providers = enabledProviders()
            if (providers.isEmpty()) {
                if (!hasFix) onStatus(SubsystemStatus.Error(-1, "Location is turned off"))
                return
            }
            providers.forEach { provider ->
                lm.requestLocationUpdates(
                    provider, UPDATE_INTERVAL_MS, MIN_DISTANCE_M, platformListener, Looper.getMainLooper()
                )
            }
            registeredProviders = providers
            source = Source.PLATFORM
            Log.d(TAG, "Platform location updates registered: $providers")

            // Cached value only as the first value
            if (!hasFix) {
                val cached = (providers + LocationManager.PASSIVE_PROVIDER)
                    .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                    .sortedByDescending { it.time }
                // The newest, unless that is a cell-tower fix around a precise cached one
                val best = CoarseFixPolicy.firstOf(cached) { it.toFix() }
                if (best != null) {
                    // Hand over on the main thread like every other fix
                    android.os.Handler(Looper.getMainLooper()).post { if (!hasFix) deliver(best) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Platform location failed", e)
            stopPlatform()
            onStatus(SubsystemStatus.Error(-1, e.message ?: "Location error"))
            onError("Failed to get location: ${e.message}")
        }
    }

    private fun stopPlatform() {
        try {
            locationManager()?.removeUpdates(platformListener)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove platform location updates: ${e.message}")
        }
        registeredProviders = emptySet()
        if (source == Source.PLATFORM) source = Source.NONE
    }
}
