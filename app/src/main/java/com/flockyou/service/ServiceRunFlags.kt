package com.flockyou.service

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import com.flockyou.data.multiProcessPreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

private val Context.serviceRunFlagsDataStore: DataStore<Preferences>
    by multiProcessPreferencesDataStore(name = "service_run_flags")

/**
 * "Should scanning be running" flags: whether the service is enabled (set by a start, cleared
 * by a user stop or a wipe), whether it starts at boot, and the one-time OEM defaults marker.
 *
 * They are read and written by both processes: the UI process (BootReceiver, the force stop,
 * the Background scanning screen, FlockYouApplication) and the `:scanning` process (the
 * service, the restart receiver and the restart job). They used to live in the
 * `flockyou_prefs` SharedPreferences file, which is not multi-process safe: each process
 * keeps its own copy of the whole file and rewrites all of it on any change. The UI process
 * saving an unrelated key (getting-started dialog, map notice) wrote its stale copy of
 * `service_enabled` over the value the service had stored, so scanning was not restored
 * after a reboot, or came back after the user had stopped it.
 *
 * The flags now live in a multi-process DataStore. The old values are copied over once
 * ([withLegacy]); the old keys are left in place and no longer read.
 *
 * The accessors block (they are called from broadcast receivers and service lifecycle
 * callbacks that need the answer synchronously); the store holds three booleans.
 */
internal object ServiceRunFlags {

    private const val TAG = "ServiceRunFlags"

    private const val LEGACY_PREFS_NAME = "flockyou_prefs"
    private const val LEGACY_KEY_SERVICE_ENABLED = "service_enabled"
    private const val LEGACY_KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
    private const val LEGACY_KEY_OEM_DEFAULTS_INITIALIZED = "oem_defaults_initialized"

    val SERVICE_ENABLED = booleanPreferencesKey("service_enabled")
    val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
    val OEM_DEFAULTS_INITIALIZED = booleanPreferencesKey("oem_defaults_initialized")
    val LEGACY_MIGRATED = booleanPreferencesKey("legacy_prefs_migrated")

    /** Values found in the old SharedPreferences file; null = the key was never written. */
    data class Legacy(
        val serviceEnabled: Boolean? = null,
        val autoStartOnBoot: Boolean? = null,
        val oemDefaultsInitialized: Boolean? = null
    )

    // ---- Pure rules (unit tested) ----

    /**
     * One-time copy of the old values. Runs inside a DataStore transaction, so two processes
     * cannot both migrate. Does nothing once [LEGACY_MIGRATED] is set; never overwrites a
     * value that is already in the store; a key the old file never held stays unset, so its
     * default (which differs between OEM and other builds) keeps applying.
     */
    fun withLegacy(current: Preferences, legacy: Legacy): Preferences {
        if (current[LEGACY_MIGRATED] == true) return current
        val next = current.toMutablePreferences()
        legacy.serviceEnabled?.let { if (SERVICE_ENABLED !in current) next[SERVICE_ENABLED] = it }
        legacy.autoStartOnBoot?.let { if (AUTO_START_ON_BOOT !in current) next[AUTO_START_ON_BOOT] = it }
        legacy.oemDefaultsInitialized?.let {
            if (OEM_DEFAULTS_INITIALIZED !in current) next[OEM_DEFAULTS_INITIALIZED] = it
        }
        next[LEGACY_MIGRATED] = true
        return next.toPreferences()
    }

    /** OEM builds scan continuously unless the user stopped it; other builds start stopped. */
    fun serviceEnabled(prefs: Preferences, isOemBuild: Boolean): Boolean = prefs[SERVICE_ENABLED] ?: isOemBuild

    fun autoStartOnBoot(prefs: Preferences): Boolean = prefs[AUTO_START_ON_BOOT] ?: true

    /** First run of an OEM build: enabled and starting at boot. Later runs change nothing. */
    fun withOemDefaults(current: Preferences): Preferences {
        if (current[OEM_DEFAULTS_INITIALIZED] == true) return current
        val next = current.toMutablePreferences()
        next[SERVICE_ENABLED] = true
        next[AUTO_START_ON_BOOT] = true
        next[OEM_DEFAULTS_INITIALIZED] = true
        return next.toPreferences()
    }

    // ---- Storage ----

    @Volatile
    private var migratedInThisProcess = false

    fun isServiceEnabled(context: Context, isOemBuild: Boolean): Boolean = serviceEnabled(read(context), isOemBuild)

    fun setServiceEnabled(context: Context, enabled: Boolean) = write(context) { prefs ->
        prefs.toMutablePreferences().also { it[SERVICE_ENABLED] = enabled }.toPreferences()
    }

    fun isAutoStartOnBoot(context: Context): Boolean = autoStartOnBoot(read(context))

    fun setAutoStartOnBoot(context: Context, enabled: Boolean) = write(context) { prefs ->
        prefs.toMutablePreferences().also { it[AUTO_START_ON_BOOT] = enabled }.toPreferences()
    }

    /** @return true when the defaults were applied by this call */
    fun initializeOemDefaults(context: Context): Boolean {
        var applied = false
        write(context) { prefs ->
            val next = withOemDefaults(prefs)
            applied = next !== prefs
            next
        }
        return applied
    }

    private fun read(context: Context): Preferences = try {
        runBlocking {
            ensureMigrated(context)
            context.applicationContext.serviceRunFlagsDataStore.data.first()
        }
    } catch (e: Exception) {
        // Unreadable store: fall back to the defaults rather than crash a receiver
        Log.e(TAG, "Could not read the service flags", e)
        emptyPreferences()
    }

    private fun write(context: Context, transform: (Preferences) -> Preferences) {
        try {
            runBlocking {
                ensureMigrated(context)
                context.applicationContext.serviceRunFlagsDataStore.updateData { transform(it) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not store the service flags", e)
        }
    }

    private suspend fun ensureMigrated(context: Context) {
        if (migratedInThisProcess) return
        val legacy = readLegacy(context)
        context.applicationContext.serviceRunFlagsDataStore.updateData { withLegacy(it, legacy) }
        migratedInThisProcess = true
    }

    /**
     * The old values. After an upgrade both processes are new, so the first read here loads
     * the file from disk, and nothing writes these keys any more.
     */
    private fun readLegacy(context: Context): Legacy {
        val prefs = context.applicationContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        fun flag(key: String): Boolean? = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        return Legacy(
            serviceEnabled = flag(LEGACY_KEY_SERVICE_ENABLED),
            autoStartOnBoot = flag(LEGACY_KEY_AUTO_START_ON_BOOT),
            oemDefaultsInitialized = flag(LEGACY_KEY_OEM_DEFAULTS_INITIALIZED)
        )
    }
}
