package com.flockyou.data.cameras

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.flockyou.data.multiProcessPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// Read by the UI process (settings, map) and the :scanning process (proximity alerts)
private val Context.knownCameraDataStore: DataStore<Preferences>
    by multiProcessPreferencesDataStore(name = "known_camera_settings")

data class KnownCameraSettings(
    /** Draw the imported cameras on the map. */
    val showOnMap: Boolean = true,
    /** "Known ALPR ahead" notifications. Off until the user asks for them. */
    val proximityAlertsEnabled: Boolean = false,
    val alertRadiusMeters: Int = DEFAULT_ALERT_RADIUS_M,
    /** Also alert for mapped cameras that are not licence plate readers. */
    val alertForGenericCameras: Boolean = false,
    /** Annotate live Flock / ALPR detections that are at a mapped camera. */
    val corroborationEnabled: Boolean = true
) {
    companion object {
        const val DEFAULT_ALERT_RADIUS_M = 150
        const val MIN_ALERT_RADIUS_M = 50
        const val MAX_ALERT_RADIUS_M = 1000
    }
}

@Singleton
class KnownCameraSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val SHOW_ON_MAP = booleanPreferencesKey("show_on_map")
        val PROXIMITY_ALERTS = booleanPreferencesKey("proximity_alerts_enabled")
        val ALERT_RADIUS_M = intPreferencesKey("alert_radius_m")
        val ALERT_GENERIC = booleanPreferencesKey("alert_generic_cameras")
        val CORROBORATION = booleanPreferencesKey("corroboration_enabled")
    }

    val settings: Flow<KnownCameraSettings> = context.knownCameraDataStore.data.map { prefs ->
        KnownCameraSettings(
            showOnMap = prefs[Keys.SHOW_ON_MAP] ?: true,
            proximityAlertsEnabled = prefs[Keys.PROXIMITY_ALERTS] ?: false,
            alertRadiusMeters = (prefs[Keys.ALERT_RADIUS_M] ?: KnownCameraSettings.DEFAULT_ALERT_RADIUS_M)
                .coerceIn(KnownCameraSettings.MIN_ALERT_RADIUS_M, KnownCameraSettings.MAX_ALERT_RADIUS_M),
            alertForGenericCameras = prefs[Keys.ALERT_GENERIC] ?: false,
            corroborationEnabled = prefs[Keys.CORROBORATION] ?: true
        )
    }

    suspend fun setShowOnMap(enabled: Boolean) {
        context.knownCameraDataStore.edit { it[Keys.SHOW_ON_MAP] = enabled }
    }

    suspend fun setProximityAlertsEnabled(enabled: Boolean) {
        context.knownCameraDataStore.edit { it[Keys.PROXIMITY_ALERTS] = enabled }
    }

    suspend fun setAlertRadiusMeters(meters: Int) {
        context.knownCameraDataStore.edit {
            it[Keys.ALERT_RADIUS_M] = meters.coerceIn(
                KnownCameraSettings.MIN_ALERT_RADIUS_M, KnownCameraSettings.MAX_ALERT_RADIUS_M
            )
        }
    }

    suspend fun setAlertForGenericCameras(enabled: Boolean) {
        context.knownCameraDataStore.edit { it[Keys.ALERT_GENERIC] = enabled }
    }

    suspend fun setCorroborationEnabled(enabled: Boolean) {
        context.knownCameraDataStore.edit { it[Keys.CORROBORATION] = enabled }
    }
}
