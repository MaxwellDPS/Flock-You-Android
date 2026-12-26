package com.flockyou.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.networkDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "network_settings")

data class NetworkSettings(
    val useTorProxy: Boolean = false,
    val torProxyHost: String = "127.0.0.1",
    val torProxyPort: Int = 9050
)

/**
 * Who decides about Tor: the user's stored switch ([NetworkSettings.useTorProxy]), alone. Every
 * request follows it, whatever the build. `OemFeatureFlags.TOR_ENABLED` only decides whether a
 * build offers the switch. A build without the flag still shows it while it is on (switched on in
 * an earlier build), so the app neither leaves Tor silently nor blocks requests with no way out.
 */
fun torControlsShown(offeredByBuild: Boolean, useTorProxy: Boolean): Boolean = offeredByBuild || useTorProxy

@Singleton
class NetworkSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object PreferencesKeys {
        val USE_TOR_PROXY = booleanPreferencesKey("use_tor_proxy")
        val TOR_PROXY_HOST = stringPreferencesKey("tor_proxy_host")
        val TOR_PROXY_PORT = intPreferencesKey("tor_proxy_port")
    }

    val settings: Flow<NetworkSettings> = context.networkDataStore.data.map { preferences ->
        NetworkSettings(
            useTorProxy = preferences[PreferencesKeys.USE_TOR_PROXY] ?: false,
            torProxyHost = preferences[PreferencesKeys.TOR_PROXY_HOST] ?: "127.0.0.1",
            torProxyPort = preferences[PreferencesKeys.TOR_PROXY_PORT] ?: 9050
        )
    }

    suspend fun setUseTorProxy(enabled: Boolean) {
        context.networkDataStore.edit { preferences ->
            preferences[PreferencesKeys.USE_TOR_PROXY] = enabled
        }
    }

    suspend fun updateSettings(
        useTorProxy: Boolean? = null,
        torProxyHost: String? = null,
        torProxyPort: Int? = null
    ) {
        context.networkDataStore.edit { preferences ->
            useTorProxy?.let { preferences[PreferencesKeys.USE_TOR_PROXY] = it }
            torProxyHost?.let { preferences[PreferencesKeys.TOR_PROXY_HOST] = it }
            torProxyPort?.let { preferences[PreferencesKeys.TOR_PROXY_PORT] = it.coerceIn(1, 65535) }
        }
    }
}
