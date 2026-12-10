package com.flockyou.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.model.ThreatLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// Read by the UI process (settings screen) and the :scanning process (widget, tiles, alerts)
private val Context.surfaceDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "surface_settings")

/**
 * Settings for the glanceable surfaces: home-screen widget, Quick Settings tiles and the
 * detection notifications as they appear on the phone and on a paired watch.
 */
data class SurfaceSettings(
    /** Widget and tiles use a neutral label and icon and never name a device or a threat. */
    val discreetSurfaces: Boolean = false,
    /**
     * With app lock on, the widget and the alert notifications hide what was detected unless
     * this is set: they are visible without unlocking the app.
     */
    val showDetailWhenAppLocked: Boolean = false,
    /** Let detection notifications be bridged to a paired watch (off = phone only). */
    val bridgeToWearables: Boolean = true,
    /** Alerts below this level stay on the phone. */
    val wearMinLevel: ThreatLevel = ThreatLevel.INFO,
    /** Alert notifications carry neutral text only (phone and watch). */
    val discreetAlerts: Boolean = false,
    /** "Mark reviewed" / "Mark false positive" buttons on alert notifications. */
    val alertActionsEnabled: Boolean = true,
    /**
     * Post alerts on per-threat-level channels that carry the vibration pattern, instead of the
     * app vibrating the phone itself. A watch only sees the notification, so this is what lets
     * the pattern travel with it.
     */
    val levelVibrationChannels: Boolean = false
)

@Singleton
class SurfaceSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val DISCREET_SURFACES = booleanPreferencesKey("discreet_surfaces")
        val SHOW_DETAIL_WHEN_APP_LOCKED = booleanPreferencesKey("show_detail_when_app_locked")
        val BRIDGE_TO_WEARABLES = booleanPreferencesKey("bridge_to_wearables")
        val WEAR_MIN_LEVEL = stringPreferencesKey("wear_min_level")
        val DISCREET_ALERTS = booleanPreferencesKey("discreet_alerts")
        val ALERT_ACTIONS = booleanPreferencesKey("alert_actions")
        val LEVEL_VIBRATION_CHANNELS = booleanPreferencesKey("level_vibration_channels")
    }

    private fun read(prefs: Preferences): SurfaceSettings {
        val defaults = SurfaceSettings()
        return SurfaceSettings(
            discreetSurfaces = prefs[Keys.DISCREET_SURFACES] ?: defaults.discreetSurfaces,
            showDetailWhenAppLocked = prefs[Keys.SHOW_DETAIL_WHEN_APP_LOCKED] ?: defaults.showDetailWhenAppLocked,
            bridgeToWearables = prefs[Keys.BRIDGE_TO_WEARABLES] ?: defaults.bridgeToWearables,
            wearMinLevel = prefs[Keys.WEAR_MIN_LEVEL]
                ?.let { name -> ThreatLevel.entries.firstOrNull { it.name == name } }
                ?: defaults.wearMinLevel,
            discreetAlerts = prefs[Keys.DISCREET_ALERTS] ?: defaults.discreetAlerts,
            alertActionsEnabled = prefs[Keys.ALERT_ACTIONS] ?: defaults.alertActionsEnabled,
            levelVibrationChannels = prefs[Keys.LEVEL_VIBRATION_CHANNELS] ?: defaults.levelVibrationChannels
        )
    }

    val settings: Flow<SurfaceSettings> = context.surfaceDataStore.data.map { read(it) }

    suspend fun update(transform: (SurfaceSettings) -> SurfaceSettings) {
        context.surfaceDataStore.edit { prefs ->
            val updated = transform(read(prefs))
            prefs[Keys.DISCREET_SURFACES] = updated.discreetSurfaces
            prefs[Keys.SHOW_DETAIL_WHEN_APP_LOCKED] = updated.showDetailWhenAppLocked
            prefs[Keys.BRIDGE_TO_WEARABLES] = updated.bridgeToWearables
            prefs[Keys.WEAR_MIN_LEVEL] = updated.wearMinLevel.name
            prefs[Keys.DISCREET_ALERTS] = updated.discreetAlerts
            prefs[Keys.ALERT_ACTIONS] = updated.alertActionsEnabled
            prefs[Keys.LEVEL_VIBRATION_CHANNELS] = updated.levelVibrationChannels
        }
    }
}
