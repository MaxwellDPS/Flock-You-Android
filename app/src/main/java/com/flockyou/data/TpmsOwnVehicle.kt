package com.flockyou.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.tpmsOwnVehicleDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "tpms_own_vehicle")

/**
 * The user's own tyre pressure sensors (never reported by TPMS following detection).
 *
 * @property manual marked "mine" by the user
 * @property learned learned automatically from trip starts
 * @property rejected marked "not mine": never learned automatically
 */
data class TpmsOwnVehicle(
    val manual: Set<String> = emptySet(),
    val learned: Set<String> = emptySet(),
    val rejected: Set<String> = emptySet()
) {
    val all: Set<String> get() = manual + learned
}

@Singleton
class TpmsOwnVehicleRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val MANUAL = stringSetPreferencesKey("tpms_own_manual")
        val LEARNED = stringSetPreferencesKey("tpms_own_learned")
        val REJECTED = stringSetPreferencesKey("tpms_own_rejected")
    }

    val ownVehicle: Flow<TpmsOwnVehicle> = context.tpmsOwnVehicleDataStore.data
        .map { prefs ->
            TpmsOwnVehicle(
                manual = prefs[Keys.MANUAL] ?: emptySet(),
                learned = prefs[Keys.LEARNED] ?: emptySet(),
                rejected = prefs[Keys.REJECTED] ?: emptySet()
            )
        }
        .distinctUntilChanged()

    suspend fun markMine(sensorId: String) {
        context.tpmsOwnVehicleDataStore.edit { prefs ->
            prefs[Keys.MANUAL] = (prefs[Keys.MANUAL] ?: emptySet()) + sensorId
            prefs[Keys.REJECTED] = (prefs[Keys.REJECTED] ?: emptySet()) - sensorId
        }
    }

    /** Remove from the own vehicle and keep it from being learned again. */
    suspend fun markNotMine(sensorId: String) {
        context.tpmsOwnVehicleDataStore.edit { prefs ->
            prefs[Keys.MANUAL] = (prefs[Keys.MANUAL] ?: emptySet()) - sensorId
            prefs[Keys.LEARNED] = (prefs[Keys.LEARNED] ?: emptySet()) - sensorId
            prefs[Keys.REJECTED] = (prefs[Keys.REJECTED] ?: emptySet()) + sensorId
        }
    }

    suspend fun addLearned(sensorIds: Set<String>) {
        if (sensorIds.isEmpty()) return
        context.tpmsOwnVehicleDataStore.edit { prefs ->
            val rejected = prefs[Keys.REJECTED] ?: emptySet()
            prefs[Keys.LEARNED] = (prefs[Keys.LEARNED] ?: emptySet()) + (sensorIds - rejected)
        }
    }

    suspend fun clear() {
        context.tpmsOwnVehicleDataStore.edit { it.clear() }
    }
}
