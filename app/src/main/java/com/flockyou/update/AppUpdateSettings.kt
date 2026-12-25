package com.flockyou.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.multiProcessPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appUpdateDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "app_update_settings")

data class AppUpdateSettings(
    /** Opt-in, like every other network use of the app: nothing is fetched until it is on. */
    val autoUpdateEnabled: Boolean = false,
    val lastCheckTimestamp: Long = 0L,
    /** Why the last check or install failed; null when it worked. */
    val lastError: String? = null,
    /** Last version handed to Android's installer, see [AppUpdatePolicy.mayInstall]. */
    val lastAttemptedVersionCode: Long = 0L
)

@Singleton
class AppUpdateSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val AUTO_UPDATE = booleanPreferencesKey("auto_update_enabled")
        val LAST_CHECK = longPreferencesKey("last_check_timestamp")
        val LAST_ERROR = stringPreferencesKey("last_error")
        val LAST_ATTEMPTED = longPreferencesKey("last_attempted_version_code")
    }

    val settings: Flow<AppUpdateSettings> = context.appUpdateDataStore.data.map { prefs ->
        AppUpdateSettings(
            autoUpdateEnabled = prefs[Keys.AUTO_UPDATE] ?: false,
            lastCheckTimestamp = prefs[Keys.LAST_CHECK] ?: 0L,
            lastError = prefs[Keys.LAST_ERROR],
            lastAttemptedVersionCode = prefs[Keys.LAST_ATTEMPTED] ?: 0L
        )
    }

    suspend fun setAutoUpdateEnabled(enabled: Boolean) {
        context.appUpdateDataStore.edit { it[Keys.AUTO_UPDATE] = enabled }
    }

    suspend fun recordCheck(now: Long = System.currentTimeMillis()) {
        context.appUpdateDataStore.edit {
            it[Keys.LAST_CHECK] = now
            it.remove(Keys.LAST_ERROR)
        }
    }

    suspend fun recordError(message: String) {
        context.appUpdateDataStore.edit { it[Keys.LAST_ERROR] = message }
    }

    suspend fun recordAttempt(versionCode: Long) {
        context.appUpdateDataStore.edit { it[Keys.LAST_ATTEMPTED] = versionCode }
    }
}
