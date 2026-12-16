package com.flockyou.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Settings of the aircraft receiver (docs/ADSB_RECEIVER.md). Off by default and in no
 * protection preset: it claims a USB device and costs battery, even though it only receives.
 */
data class AdsbSettings(
    val enabled: Boolean = false,
    /** 0 = highest gain (the default the demodulator expects) down to [GAIN_STEPS] - 1 = lowest. */
    val gainStep: Int = 0,
    val showOnMap: Boolean = true,
    val rangeLimitEnabled: Boolean = false,
    val rangeLimitKm: Int = DEFAULT_RANGE_KM,
    /**
     * Developer switch: feed made-up traffic instead of a receiver, to look at the screens.
     * Always labelled as demo traffic wherever it shows.
     */
    val demoTraffic: Boolean = false,
    /** Counts "Try again" taps; a change makes the service start the receiver afresh. */
    val restartRequest: Int = 0,
) {
    /** Range limit in force, or null. */
    val rangeKm: Int? get() = rangeLimitKm.takeIf { rangeLimitEnabled }

    companion object {
        const val GAIN_STEPS = 5
        const val MIN_RANGE_KM = 10
        const val MAX_RANGE_KM = 400
        const val DEFAULT_RANGE_KM = 50
    }
}

// Read by the UI process and the :scanning process: must be the multi-process store
private val Context.adsbDataStore by multiProcessPreferencesDataStore(name = "adsb_settings")

class AdsbSettingsRepository(context: Context) {
    private val store = context.applicationContext.adsbDataStore

    private object Keys {
        val ENABLED = booleanPreferencesKey("adsb_enabled")
        val GAIN_STEP = intPreferencesKey("adsb_gain_step")
        val SHOW_ON_MAP = booleanPreferencesKey("adsb_show_on_map")
        val RANGE_LIMIT_ENABLED = booleanPreferencesKey("adsb_range_limit_enabled")
        val RANGE_LIMIT_KM = intPreferencesKey("adsb_range_limit_km")
        val DEMO_TRAFFIC = booleanPreferencesKey("adsb_demo_traffic")
        val RESTART_REQUEST = intPreferencesKey("adsb_restart_request")
    }

    val settings: Flow<AdsbSettings> = store.data.map { prefs ->
        AdsbSettings(
            enabled = prefs[Keys.ENABLED] ?: false,
            gainStep = (prefs[Keys.GAIN_STEP] ?: 0).coerceIn(0, AdsbSettings.GAIN_STEPS - 1),
            showOnMap = prefs[Keys.SHOW_ON_MAP] ?: true,
            rangeLimitEnabled = prefs[Keys.RANGE_LIMIT_ENABLED] ?: false,
            rangeLimitKm = (prefs[Keys.RANGE_LIMIT_KM] ?: AdsbSettings.DEFAULT_RANGE_KM)
                .coerceIn(AdsbSettings.MIN_RANGE_KM, AdsbSettings.MAX_RANGE_KM),
            demoTraffic = prefs[Keys.DEMO_TRAFFIC] ?: false,
            restartRequest = prefs[Keys.RESTART_REQUEST] ?: 0,
        )
    }

    suspend fun setEnabled(enabled: Boolean) { store.edit { it[Keys.ENABLED] = enabled } }
    suspend fun setGainStep(step: Int) { store.edit { it[Keys.GAIN_STEP] = step.coerceIn(0, AdsbSettings.GAIN_STEPS - 1) } }
    suspend fun setShowOnMap(show: Boolean) { store.edit { it[Keys.SHOW_ON_MAP] = show } }
    suspend fun setRangeLimitEnabled(enabled: Boolean) { store.edit { it[Keys.RANGE_LIMIT_ENABLED] = enabled } }
    suspend fun setRangeLimitKm(km: Int) {
        store.edit { it[Keys.RANGE_LIMIT_KM] = km.coerceIn(AdsbSettings.MIN_RANGE_KM, AdsbSettings.MAX_RANGE_KM) }
    }
    suspend fun setDemoTraffic(demo: Boolean) { store.edit { it[Keys.DEMO_TRAFFIC] = demo } }
    suspend fun requestRestart() { store.edit { it[Keys.RESTART_REQUEST] = (it[Keys.RESTART_REQUEST] ?: 0) + 1 } }
}
