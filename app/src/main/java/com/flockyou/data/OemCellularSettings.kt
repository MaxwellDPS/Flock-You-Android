package com.flockyou.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * Settings for the privileged (system / OEM build) cellular features in
 * `service/telephony/`. Written by the UI process, read by the `:scanning` process, so the
 * store goes through [multiProcessPreferencesDataStore].
 *
 * Everything here stays on the device.
 */
private val Context.oemCellularDataStore: DataStore<Preferences>
    by multiProcessPreferencesDataStore(name = "oem_cellular_settings")

data class OemCellularSettings(
    /** Listen for modem-reported null-cipher / identifier-disclosure events. */
    val modemSecurityEventsEnabled: Boolean = true,
    /** Listen for registration rejects, cell barring and physical channel changes. */
    val registrationEventsEnabled: Boolean = true,
    /** Run a one-shot network scan when a high-severity cellular anomaly is seen. */
    val networkScanOnAnomalyEnabled: Boolean = true,
    /** Check received emergency alerts for signs of spoofing. */
    val emergencyAlertChecksEnabled: Boolean = true,
    /**
     * Temporarily switch 2G off when a forced downgrade is detected.
     * OPT-IN: changes a system radio setting, so it defaults to off.
     */
    val auto2gLockoutEnabled: Boolean = false,
    /** How long the 2G lockout lasts before the previous setting is restored. */
    val auto2gLockoutMinutes: Int = DEFAULT_LOCKOUT_MINUTES
) {
    companion object {
        const val DEFAULT_LOCKOUT_MINUTES = 30
        const val MIN_LOCKOUT_MINUTES = 5
        const val MAX_LOCKOUT_MINUTES = 24 * 60
    }
}

/**
 * A 2G lockout that is currently applied. Persisted BEFORE the radio setting is changed so
 * that a process death in the middle can always be undone on the next start.
 */
data class TwoGLockoutRecord(
    val subscriptionId: Int,
    /** ENABLE_2G-reason mask before the lockout: what the revert writes back. */
    val previousMask: Long,
    /** Mask the lockout wrote. If the live value differs at revert time, someone else changed it. */
    val appliedMask: Long,
    /** Wall-clock time (ms) at which the lockout ends. */
    val untilMs: Long
)

class OemCellularSettingsRepository(context: Context) {

    private val dataStore = context.applicationContext.oemCellularDataStore

    private object Keys {
        val MODEM_SECURITY = booleanPreferencesKey("modem_security_events")
        val REGISTRATION = booleanPreferencesKey("registration_events")
        val NETWORK_SCAN = booleanPreferencesKey("network_scan_on_anomaly")
        val EMERGENCY_ALERTS = booleanPreferencesKey("emergency_alert_checks")
        val AUTO_2G_LOCKOUT = booleanPreferencesKey("auto_2g_lockout")
        val AUTO_2G_LOCKOUT_MINUTES = intPreferencesKey("auto_2g_lockout_minutes")

        // Active lockout record
        val LOCKOUT_ACTIVE = booleanPreferencesKey("lockout_active")
        val LOCKOUT_SUB_ID = intPreferencesKey("lockout_sub_id")
        val LOCKOUT_PREVIOUS_MASK = longPreferencesKey("lockout_previous_mask")
        val LOCKOUT_APPLIED_MASK = longPreferencesKey("lockout_applied_mask")
        val LOCKOUT_UNTIL = longPreferencesKey("lockout_until_ms")
    }

    private val preferences: Flow<Preferences> = dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val settings: Flow<OemCellularSettings> = preferences.map { p ->
        OemCellularSettings(
            modemSecurityEventsEnabled = p[Keys.MODEM_SECURITY] ?: true,
            registrationEventsEnabled = p[Keys.REGISTRATION] ?: true,
            networkScanOnAnomalyEnabled = p[Keys.NETWORK_SCAN] ?: true,
            emergencyAlertChecksEnabled = p[Keys.EMERGENCY_ALERTS] ?: true,
            auto2gLockoutEnabled = p[Keys.AUTO_2G_LOCKOUT] ?: false,
            auto2gLockoutMinutes = (p[Keys.AUTO_2G_LOCKOUT_MINUTES]
                ?: OemCellularSettings.DEFAULT_LOCKOUT_MINUTES)
                .coerceIn(OemCellularSettings.MIN_LOCKOUT_MINUTES, OemCellularSettings.MAX_LOCKOUT_MINUTES)
        )
    }

    /** The lockout currently in force, or null. */
    val activeLockout: Flow<TwoGLockoutRecord?> = preferences.map { it.toLockoutRecord() }

    suspend fun current(): OemCellularSettings = settings.first()

    suspend fun setModemSecurityEventsEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.MODEM_SECURITY] = enabled }

    suspend fun setRegistrationEventsEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.REGISTRATION] = enabled }

    suspend fun setNetworkScanOnAnomalyEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.NETWORK_SCAN] = enabled }

    suspend fun setEmergencyAlertChecksEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.EMERGENCY_ALERTS] = enabled }

    suspend fun setAuto2gLockoutEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.AUTO_2G_LOCKOUT] = enabled }

    suspend fun setAuto2gLockoutMinutes(minutes: Int) = dataStore.edit {
        it[Keys.AUTO_2G_LOCKOUT_MINUTES] = minutes.coerceIn(
            OemCellularSettings.MIN_LOCKOUT_MINUTES, OemCellularSettings.MAX_LOCKOUT_MINUTES
        )
    }

    suspend fun readLockoutRecord(): TwoGLockoutRecord? = preferences.first().toLockoutRecord()

    suspend fun writeLockoutRecord(record: TwoGLockoutRecord) = dataStore.edit {
        it[Keys.LOCKOUT_ACTIVE] = true
        it[Keys.LOCKOUT_SUB_ID] = record.subscriptionId
        it[Keys.LOCKOUT_PREVIOUS_MASK] = record.previousMask
        it[Keys.LOCKOUT_APPLIED_MASK] = record.appliedMask
        it[Keys.LOCKOUT_UNTIL] = record.untilMs
    }

    suspend fun clearLockoutRecord() = dataStore.edit {
        it.remove(Keys.LOCKOUT_ACTIVE)
        it.remove(Keys.LOCKOUT_SUB_ID)
        it.remove(Keys.LOCKOUT_PREVIOUS_MASK)
        it.remove(Keys.LOCKOUT_APPLIED_MASK)
        it.remove(Keys.LOCKOUT_UNTIL)
    }

    private fun Preferences.toLockoutRecord(): TwoGLockoutRecord? {
        if (this[Keys.LOCKOUT_ACTIVE] != true) return null
        val previous = this[Keys.LOCKOUT_PREVIOUS_MASK] ?: return null
        val applied = this[Keys.LOCKOUT_APPLIED_MASK] ?: return null
        return TwoGLockoutRecord(
            subscriptionId = this[Keys.LOCKOUT_SUB_ID] ?: -1,
            previousMask = previous,
            appliedMask = applied,
            untilMs = this[Keys.LOCKOUT_UNTIL] ?: 0L
        )
    }
}
