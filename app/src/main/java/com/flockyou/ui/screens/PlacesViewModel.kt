package com.flockyou.ui.screens

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.baseline.BaselineAlertMode
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.DwellCandidate
import com.flockyou.baseline.PlaceKind
import com.flockyou.data.PlaceBaselineRepository
import com.flockyou.data.PrivacySettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.resume

/** Position for a new place, while the "add place" dialog is open. */
sealed class PlaceLocationState {
    object Idle : PlaceLocationState()
    object Resolving : PlaceLocationState()
    data class Found(val latitude: Double, val longitude: Double, val accuracyMeters: Float?) : PlaceLocationState()
    data class Unavailable(val reason: String) : PlaceLocationState()
}

/**
 * ViewModel of the Places screen. Runs in the UI process and talks to the shared
 * multi-process store; the scanning service picks changes up from the same store.
 */
@HiltViewModel
class PlacesViewModel @Inject constructor(
    application: Application,
    private val repository: PlaceBaselineRepository,
    privacySettingsRepository: PrivacySettingsRepository
) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext

    val snapshot: StateFlow<BaselineSnapshot> = repository.snapshot
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BaselineSnapshot())

    val suggestions: StateFlow<List<DwellCandidate>> = repository.suggestions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Places are erased with the detections whenever the screen locks. */
    val autoPurgeOnScreenLock: StateFlow<Boolean> = privacySettingsRepository.settings
        .map { it.autoPurgeOnScreenLock }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _location = MutableStateFlow<PlaceLocationState>(PlaceLocationState.Idle)
    val location: StateFlow<PlaceLocationState> = _location.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    /** One-off message for a snackbar. */
    val message: StateFlow<String?> = _message.asStateFlow()

    private var locationJob: Job? = null

    fun messageShown() {
        _message.value = null
    }

    // ==================== Location for a new place ====================

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Find the device's current position for the "add place" dialog. */
    fun resolveCurrentLocation() {
        locationJob?.cancel()
        locationJob = viewModelScope.launch {
            _location.value = PlaceLocationState.Resolving
            _location.value = try {
                val fix = currentLocation()
                when {
                    fix == null -> PlaceLocationState.Unavailable(
                        if (hasLocationPermission()) "No current position. Turn location on and try again outdoors or near a window."
                        else "Location permission is needed to save a place."
                    )
                    fix.hasAccuracy() && fix.accuracy > MAX_PLACE_ACCURACY_M -> PlaceLocationState.Unavailable(
                        "The current position is only accurate to about ${fix.accuracy.toInt()} m, " +
                            "which is too coarse to mark a place. Try again in a moment."
                    )
                    else -> PlaceLocationState.Found(
                        fix.latitude,
                        fix.longitude,
                        if (fix.hasAccuracy()) fix.accuracy else null
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the current location: ${e.message}")
                PlaceLocationState.Unavailable("Could not read the current position.")
            }
        }
    }

    fun clearLocation() {
        locationJob?.cancel()
        _location.value = PlaceLocationState.Idle
    }

    /**
     * A recent last-known fix if there is one, otherwise (Android 11+) one fresh fix from the
     * platform location providers. No Play Services, nothing leaves the device.
     */
    @android.annotation.SuppressLint("MissingPermission") // checked by hasLocationPermission()
    private suspend fun currentLocation(): Location? {
        if (!hasLocationPermission()) return null
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val now = System.currentTimeMillis()
        val providers = try {
            manager.getProviders(true)
        } catch (e: Exception) {
            emptyList<String>()
        }
        val lastKnown = providers.mapNotNull { provider ->
            try {
                manager.getLastKnownLocation(provider)
            } catch (e: SecurityException) {
                null
            }
        }
        lastKnown.filter { now - it.time <= FRESH_FIX_MS && (!it.hasAccuracy() || it.accuracy <= MAX_PLACE_ACCURACY_M) }
            .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
            ?.let { return it }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .firstOrNull { it in providers }
            if (provider != null) {
                val fresh = withTimeoutOrNull(FIX_TIMEOUT_MS) {
                    suspendCancellableCoroutine<Location?> { continuation ->
                        val signal = CancellationSignal()
                        continuation.invokeOnCancellation { signal.cancel() }
                        try {
                            manager.getCurrentLocation(provider, signal, appContext.mainExecutor) { location ->
                                if (continuation.isActive) continuation.resume(location)
                            }
                        } catch (e: SecurityException) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                }
                if (fresh != null) return fresh
            }
        }
        // Fall back to a slightly older fix rather than nothing
        return lastKnown.filter { now - it.time <= STALE_FIX_MS }.maxByOrNull { it.time }
    }

    // ==================== Places ====================

    fun addPlace(name: String, kind: PlaceKind, latitude: Double, longitude: Double, radiusMeters: Int) {
        viewModelScope.launch {
            val place = repository.addPlace(name, kind, latitude, longitude, radiusMeters)
            _message.value = if (place != null) {
                "Saved \"${place.name}\". Learning what is normal there takes a few days."
            } else {
                "Could not save the place (secure storage unavailable or too many places)."
            }
            clearLocation()
        }
    }

    fun addSuggestedPlace(candidate: DwellCandidate, name: String, kind: PlaceKind, radiusMeters: Int) {
        viewModelScope.launch {
            val place = repository.addPlace(name, kind, candidate.latitude, candidate.longitude, radiusMeters)
            _message.value = if (place != null) "Saved \"${place.name}\"." else "Could not save the place."
        }
    }

    fun dismissSuggestion(candidate: DwellCandidate) {
        viewModelScope.launch { repository.dismissSuggestion(candidate.id) }
    }

    fun updatePlace(placeId: String, name: String, radiusMeters: Int) {
        viewModelScope.launch {
            if (!repository.updatePlace(placeId, name, radiusMeters)) _message.value = "Could not update the place."
        }
    }

    fun setLearningPaused(placeId: String, paused: Boolean) {
        viewModelScope.launch { repository.setLearningPaused(placeId, paused) }
    }

    fun resetBaseline(placeId: String) {
        viewModelScope.launch {
            if (repository.resetBaseline(placeId)) _message.value = "Baseline reset. Learning starts again."
        }
    }

    fun deletePlace(placeId: String) {
        viewModelScope.launch { repository.deletePlace(placeId) }
    }

    fun setEntryExcluded(placeId: String, entryKey: String, excluded: Boolean) {
        viewModelScope.launch { repository.setEntryExcluded(placeId, entryKey, excluded) }
    }

    fun removeEntry(placeId: String, entryKey: String) {
        viewModelScope.launch { repository.removeEntry(placeId, entryKey) }
    }

    // ==================== Settings ====================

    fun setAlertMode(mode: BaselineAlertMode) {
        viewModelScope.launch { repository.setAlertMode(mode) }
    }

    fun setSuggestPlaces(enabled: Boolean) {
        viewModelScope.launch { repository.setSuggestPlaces(enabled) }
    }

    private companion object {
        const val TAG = "PlacesViewModel"
        const val FRESH_FIX_MS = 2 * 60_000L
        const val STALE_FIX_MS = 10 * 60_000L
        const val FIX_TIMEOUT_MS = 20_000L
        const val MAX_PLACE_ACCURACY_M = 100f
    }
}
