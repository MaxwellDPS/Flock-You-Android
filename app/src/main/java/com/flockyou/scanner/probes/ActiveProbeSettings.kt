package com.flockyou.scanner.probes

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.flockyou.data.multiProcessPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject
import javax.inject.Singleton

private val Context.activeProbeDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "active_probe_settings")

/**
 * Settings for Active Probe features.
 * All active probes are disabled by default and require explicit global consent.
 * Once consent is given via authorization note, all probes in enabled categories are allowed.
 */
/** How far in the future an authorization timestamp may lie before it is refused. */
const val AUTHORIZATION_CLOCK_SLACK_MS = 5 * 60_000L

data class ActiveProbeSettings(
    // Master toggle - must be enabled before any active probe can fire
    val activeProbesEnabled: Boolean = false,

    // Per-category toggles
    val publicSafetyProbesEnabled: Boolean = false,
    val infrastructureProbesEnabled: Boolean = false,
    val industrialProbesEnabled: Boolean = false,
    val physicalAccessProbesEnabled: Boolean = false,
    val digitalProbesEnabled: Boolean = false,

    // Safety limits
    val maxLfDurationMs: Int = 5000,        // Max TPMS wake duration
    val maxIrStrobeDurationMs: Int = 5000,  // Max Opticom strobe duration (firmware limit 5000)
    val maxReplayCount: Int = 10,           // Max sub-GHz replay iterations

    // Audit logging
    val logActiveProbeUsage: Boolean = true,

    // Global authorization/consent (for pentesting engagements)
    // Setting this note serves as consent for ALL active probes
    val authorizationNote: String = "",
    val authorizationTimestamp: Long = 0,

    // Authorization expiration (default 24 hours)
    val authorizationExpirationMs: Long = 24 * 60 * 60 * 1000L,

    // Geographic restriction (optional bounding box)
    val authorizationLatMin: Double? = null,
    val authorizationLatMax: Double? = null,
    val authorizationLonMin: Double? = null,
    val authorizationLonMax: Double? = null,

    // Authorization token hash for verification (SHA-256 of note+timestamp)
    val authorizationTokenHash: String = "",

    // Per-probe consent tracking. configured=false keeps the legacy global-note behavior,
    // including its historical nonempty-list restriction; true+empty explicitly denies all.
    val consentedProbes: Set<String> = emptySet(),
    val probeConsentConfigured: Boolean = false,
    val authorizationHashBackfilled: Boolean = false
) {
    /** Returns true if global consent has been given and is still valid */
    val hasGlobalConsent: Boolean
        get() = authorizationNote.isNotBlank() &&
                authorizationTimestamp > 0 &&
                !isAuthorizationExpired

    /**
     * Returns true if authorization has expired. A timestamp from the future (beyond a few
     * minutes of clock slack) counts as expired too: setting the clock back after authorizing
     * must not stretch the window. Same rule as [ActiveConfirmGate].
     */
    val isAuthorizationExpired: Boolean
        get() = isAuthorizationExpiredAt(System.currentTimeMillis())

    fun isAuthorizationExpiredAt(nowMs: Long): Boolean =
        authorizationTimestamp > 0 &&
            ((nowMs >= authorizationTimestamp && nowMs - authorizationTimestamp > authorizationExpirationMs) ||
                authorizationTimestamp > nowMs + AUTHORIZATION_CLOCK_SLACK_MS)

    /** Returns remaining time until expiration in milliseconds, or 0 if expired */
    val authorizationRemainingMs: Long
        get() {
            if (authorizationTimestamp <= 0) return 0
            val elapsed = System.currentTimeMillis() - authorizationTimestamp
            return (authorizationExpirationMs - elapsed).coerceAtLeast(0)
        }

    /** Returns true if a complete geographic restriction (bounding box) is configured */
    val hasGeofence: Boolean
        get() = authorizationLatMin != null && authorizationLatMax != null &&
                authorizationLonMin != null && authorizationLonMax != null

    /** True if any part of a geofence is stored; partial data must fail closed. */
    val hasAnyGeofenceData: Boolean
        get() = listOf(authorizationLatMin, authorizationLatMax, authorizationLonMin, authorizationLonMax)
            .any { it != null }

    /** Check if a location is within the authorized geofence (if set), including antimeridian boxes. */
    fun isLocationAuthorized(latitude: Double, longitude: Double): Boolean {
        if (!hasAnyGeofenceData) return true
        val latMin = authorizationLatMin ?: return false
        val latMax = authorizationLatMax ?: return false
        val lonMin = authorizationLonMin ?: return false
        val lonMax = authorizationLonMax ?: return false
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        // Stored bounds use -180 for the dateline; Android fixes may report the same meridian as +180.
        val normalizedLongitude = if (longitude == 180.0) -180.0 else longitude
        val inLatitude = latitude in latMin..latMax
        val inLongitude = if (lonMin <= lonMax) normalizedLongitude in lonMin..lonMax
        else normalizedLongitude >= lonMin || normalizedLongitude <= lonMax
        return inLatitude && inLongitude
    }
}

@Singleton
class ActiveProbeSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object PreferencesKeys {
        val ACTIVE_PROBES_ENABLED = booleanPreferencesKey("active_probes_enabled")
        val PUBLIC_SAFETY_ENABLED = booleanPreferencesKey("public_safety_probes_enabled")
        val INFRASTRUCTURE_ENABLED = booleanPreferencesKey("infrastructure_probes_enabled")
        val INDUSTRIAL_ENABLED = booleanPreferencesKey("industrial_probes_enabled")
        val PHYSICAL_ACCESS_ENABLED = booleanPreferencesKey("physical_access_probes_enabled")
        val DIGITAL_ENABLED = booleanPreferencesKey("digital_probes_enabled")
        val MAX_LF_DURATION_MS = intPreferencesKey("max_lf_duration_ms")
        val MAX_IR_STROBE_DURATION_MS = intPreferencesKey("max_ir_strobe_duration_ms")
        val MAX_REPLAY_COUNT = intPreferencesKey("max_replay_count")
        val LOG_ACTIVE_PROBE_USAGE = booleanPreferencesKey("log_active_probe_usage")
        val AUTHORIZATION_NOTE = stringPreferencesKey("authorization_note")
        val AUTHORIZATION_TIMESTAMP = longPreferencesKey("authorization_timestamp")
        val AUTHORIZATION_EXPIRATION_MS = longPreferencesKey("authorization_expiration_ms")
        val AUTHORIZATION_TOKEN_HASH = stringPreferencesKey("authorization_token_hash")
        val AUTH_LAT_MIN = doublePreferencesKey("auth_lat_min")
        val AUTH_LAT_MAX = doublePreferencesKey("auth_lat_max")
        val AUTH_LON_MIN = doublePreferencesKey("auth_lon_min")
        val AUTH_LON_MAX = doublePreferencesKey("auth_lon_max")
        val CONSENTED_PROBES = stringSetPreferencesKey("consented_probes")
        val PROBE_CONSENT_CONFIGURED = booleanPreferencesKey("probe_consent_configured")
        val AUTHORIZATION_HASH_BACKFILLED = booleanPreferencesKey("authorization_hash_backfilled")
    }

    val settings: Flow<ActiveProbeSettings> = context.activeProbeDataStore.data.map { preferences ->
        ActiveProbeSettings(
            activeProbesEnabled = preferences[PreferencesKeys.ACTIVE_PROBES_ENABLED] ?: false,
            publicSafetyProbesEnabled = preferences[PreferencesKeys.PUBLIC_SAFETY_ENABLED] ?: false,
            infrastructureProbesEnabled = preferences[PreferencesKeys.INFRASTRUCTURE_ENABLED] ?: false,
            industrialProbesEnabled = preferences[PreferencesKeys.INDUSTRIAL_ENABLED] ?: false,
            physicalAccessProbesEnabled = preferences[PreferencesKeys.PHYSICAL_ACCESS_ENABLED] ?: false,
            digitalProbesEnabled = preferences[PreferencesKeys.DIGITAL_ENABLED] ?: false,
            maxLfDurationMs = preferences[PreferencesKeys.MAX_LF_DURATION_MS] ?: 5000,
            // Values up to 10000 were stored by older builds; the firmware rejects more than 5000
            maxIrStrobeDurationMs = (preferences[PreferencesKeys.MAX_IR_STROBE_DURATION_MS] ?: 5000).coerceIn(100, 5000),
            maxReplayCount = (preferences[PreferencesKeys.MAX_REPLAY_COUNT] ?: 10).coerceIn(1, 10),
            logActiveProbeUsage = preferences[PreferencesKeys.LOG_ACTIVE_PROBE_USAGE] ?: true,
            authorizationNote = preferences[PreferencesKeys.AUTHORIZATION_NOTE] ?: "",
            authorizationTimestamp = preferences[PreferencesKeys.AUTHORIZATION_TIMESTAMP] ?: 0,
            authorizationExpirationMs = preferences[PreferencesKeys.AUTHORIZATION_EXPIRATION_MS] ?: (24 * 60 * 60 * 1000L),
            authorizationLatMin = preferences[PreferencesKeys.AUTH_LAT_MIN],
            authorizationLatMax = preferences[PreferencesKeys.AUTH_LAT_MAX],
            authorizationLonMin = preferences[PreferencesKeys.AUTH_LON_MIN],
            authorizationLonMax = preferences[PreferencesKeys.AUTH_LON_MAX],
            authorizationTokenHash = preferences[PreferencesKeys.AUTHORIZATION_TOKEN_HASH] ?: "",
            consentedProbes = preferences[PreferencesKeys.CONSENTED_PROBES] ?: emptySet(),
            probeConsentConfigured = preferences[PreferencesKeys.PROBE_CONSENT_CONFIGURED] ?: false,
            authorizationHashBackfilled = preferences[PreferencesKeys.AUTHORIZATION_HASH_BACKFILLED] ?: false
        )
    }.onEach { value ->
        // Backfill one legacy hash atomically, without re-emitting or rewriting a malformed hash.
        val backfill = ActiveProbeAuthorization.legacyBackfillHash(value)
        if (backfill != null) {
            context.activeProbeDataStore.edit { preferences ->
                if ((preferences[PreferencesKeys.AUTHORIZATION_TOKEN_HASH] ?: "").isBlank() &&
                    preferences[PreferencesKeys.AUTHORIZATION_NOTE] == value.authorizationNote &&
                    preferences[PreferencesKeys.AUTHORIZATION_TIMESTAMP] == value.authorizationTimestamp &&
                    !(preferences[PreferencesKeys.AUTHORIZATION_HASH_BACKFILLED] ?: false)
                ) {
                    preferences[PreferencesKeys.AUTHORIZATION_TOKEN_HASH] = backfill
                    preferences[PreferencesKeys.AUTHORIZATION_HASH_BACKFILLED] = true
                }
            }
        }
    }

    /**
     * Enable/disable all active probes (master toggle).
     */
    suspend fun setActiveProbesEnabled(enabled: Boolean) {
        context.activeProbeDataStore.edit { preferences ->
            preferences[PreferencesKeys.ACTIVE_PROBES_ENABLED] = enabled
        }
    }

    /**
     * Enable/disable a specific category of probes.
     */
    suspend fun setCategoryEnabled(category: ProbeCategory, enabled: Boolean) {
        context.activeProbeDataStore.edit { preferences ->
            val key = when (category) {
                ProbeCategory.PUBLIC_SAFETY -> PreferencesKeys.PUBLIC_SAFETY_ENABLED
                ProbeCategory.INFRASTRUCTURE -> PreferencesKeys.INFRASTRUCTURE_ENABLED
                ProbeCategory.INDUSTRIAL -> PreferencesKeys.INDUSTRIAL_ENABLED
                ProbeCategory.PHYSICAL_ACCESS -> PreferencesKeys.PHYSICAL_ACCESS_ENABLED
                ProbeCategory.DIGITAL -> PreferencesKeys.DIGITAL_ENABLED
            }
            preferences[key] = enabled
        }
    }

    /**
     * Check if a probe is allowed to execute based on current settings.
     * With global consent model, once authorization is given all probes in enabled categories are allowed.
     *
     * @param settings The current active probe settings
     * @param probeId The probe to check
     * @param currentLatitude Optional current latitude for geofence check
     * @param currentLongitude Optional current longitude for geofence check
     */
    fun isProbeAllowed(
        settings: ActiveProbeSettings,
        probeId: String,
        currentLatitude: Double? = null,
        currentLongitude: Double? = null,
        nowMs: Long = System.currentTimeMillis(),
        locationTimestampMs: Long? = null
    ): ProbeAllowedResult {
        val probe = ProbeCatalog.getById(probeId)
            ?: return ProbeAllowedResult.Denied("Unknown probe: $probeId")
        val decision = ActiveProbeAuthorization.evaluate(
            settings, probe, currentLatitude, currentLongitude, nowMs, locationTimestampMs
        )
        val reason = when (decision.denial) {
            null -> return ProbeAllowedResult.Allowed
            ActiveProbeAuthorization.Denial.PROBES_OFF -> "Active probes are disabled. Enable in settings first."
            ActiveProbeAuthorization.Denial.CATEGORY_OFF -> "${probe.category.displayName} probes are disabled."
            ActiveProbeAuthorization.Denial.NO_AUTHORIZATION ->
                "Global authorization required. Enable Active Probes to provide consent."
            ActiveProbeAuthorization.Denial.EXPIRED ->
                "Authorization has expired. Please re-authorize to continue."
            ActiveProbeAuthorization.Denial.INTEGRITY ->
                "Authorization note/timestamp integrity check failed. Re-authorize to continue."
            ActiveProbeAuthorization.Denial.NO_PROBE_CONSENT -> "No consent recorded for this probe."
            ActiveProbeAuthorization.Denial.INVALID_FENCE ->
                "The authorized area is incomplete or invalid. Re-save all four coordinates."
            ActiveProbeAuthorization.Denial.LOCATION_UNKNOWN ->
                "A current, valid location is required to verify the authorized geofence."
            ActiveProbeAuthorization.Denial.OUTSIDE_GEOFENCE ->
                "Current location is outside the authorized geofence."
        }
        return ProbeAllowedResult.Denied(reason)
    }

    /**
     * Set authorization context (for pentesting engagements).
     *
     * @param note Authorization note/justification
     * @param expirationHours How long the authorization is valid (default 24 hours)
     * @param geofence Optional bounding box to restrict probe execution geographically
     */
    suspend fun setAuthorizationContext(
        note: String,
        expirationHours: Int = 24,
        geofence: GeofenceBounds? = null
    ) {
        val timestamp = System.currentTimeMillis()
        val expirationMs = expirationHours.toLong() * 60 * 60 * 1000
        val normalizedFence = geofence?.normalized()
        val tokenHash = ActiveProbeAuthorization.integrityHash(note, timestamp)

        context.activeProbeDataStore.edit { preferences ->
            preferences[PreferencesKeys.AUTHORIZATION_NOTE] = note
            preferences[PreferencesKeys.AUTHORIZATION_TIMESTAMP] = timestamp
            preferences[PreferencesKeys.AUTHORIZATION_EXPIRATION_MS] = expirationMs
            preferences[PreferencesKeys.AUTHORIZATION_TOKEN_HASH] = tokenHash
            preferences[PreferencesKeys.AUTHORIZATION_HASH_BACKFILLED] = true

            // Normalize and sort latitude, preserving directed longitude order for antimeridian zones.
            if (normalizedFence != null) {
                preferences[PreferencesKeys.AUTH_LAT_MIN] = normalizedFence.latMin
                preferences[PreferencesKeys.AUTH_LAT_MAX] = normalizedFence.latMax
                preferences[PreferencesKeys.AUTH_LON_MIN] = normalizedFence.lonMin
                preferences[PreferencesKeys.AUTH_LON_MAX] = normalizedFence.lonMax
            } else {
                preferences.remove(PreferencesKeys.AUTH_LAT_MIN)
                preferences.remove(PreferencesKeys.AUTH_LAT_MAX)
                preferences.remove(PreferencesKeys.AUTH_LON_MIN)
                preferences.remove(PreferencesKeys.AUTH_LON_MAX)
            }
        }
    }

    /**
     * Geographic bounding box for authorization geofencing.
     */
    data class GeofenceBounds(
        val latMin: Double,
        val latMax: Double,
        val lonMin: Double,
        val lonMax: Double
    ) {
        fun normalized(): GeofenceBounds {
            require(latMin.isFinite() && latMax.isFinite() && lonMin.isFinite() && lonMax.isFinite())
            require(latMin in -90.0..90.0 && latMax in -90.0..90.0)
            val sortedLatMin = minOf(latMin, latMax)
            val sortedLatMax = maxOf(latMin, latMax)
            return GeofenceBounds(
                sortedLatMin, sortedLatMax,
                ActiveProbeAuthorization.normalizeLongitude(lonMin),
                ActiveProbeAuthorization.normalizeLongitude(lonMax)
            )
        }
    }

    /**
     * Clear authorization/consent and disable active probes.
     */
    suspend fun clearAuthorization() {
        context.activeProbeDataStore.edit { preferences ->
            preferences[PreferencesKeys.AUTHORIZATION_NOTE] = ""
            preferences[PreferencesKeys.AUTHORIZATION_TIMESTAMP] = 0
            preferences[PreferencesKeys.ACTIVE_PROBES_ENABLED] = false
            preferences[PreferencesKeys.CONSENTED_PROBES] = emptySet()
            preferences[PreferencesKeys.PROBE_CONSENT_CONFIGURED] = false
            preferences[PreferencesKeys.AUTHORIZATION_HASH_BACKFILLED] = false
            preferences[PreferencesKeys.AUTHORIZATION_TOKEN_HASH] = ""
        }
    }

    /**
     * Grant consent for a specific probe.
     */
    suspend fun grantProbeConsent(probeId: String) {
        context.activeProbeDataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.CONSENTED_PROBES] ?: emptySet()
            preferences[PreferencesKeys.CONSENTED_PROBES] = current + probeId
            preferences[PreferencesKeys.PROBE_CONSENT_CONFIGURED] = true
        }
    }

    /**
     * Revoke consent for a specific probe.
     */
    suspend fun revokeProbeConsent(probeId: String) {
        context.activeProbeDataStore.edit { preferences ->
            val current = preferences[PreferencesKeys.CONSENTED_PROBES] ?: emptySet()
            preferences[PreferencesKeys.CONSENTED_PROBES] = current - probeId
            preferences[PreferencesKeys.PROBE_CONSENT_CONFIGURED] = true
        }
    }

    /** Atomically apply the Select All / Select None choice. */
    suspend fun setConsentedProbes(probeIds: Set<String>) {
        context.activeProbeDataStore.edit { preferences ->
            preferences[PreferencesKeys.CONSENTED_PROBES] = probeIds
            preferences[PreferencesKeys.PROBE_CONSENT_CONFIGURED] = true
        }
    }

    /** Update only the area, preserving the note/timestamp and their integrity checksum. */
    suspend fun setAuthorizationGeofence(geofence: GeofenceBounds?) {
        val normalized = geofence?.normalized()
        context.activeProbeDataStore.edit { preferences ->
            if (normalized == null) {
                preferences.remove(PreferencesKeys.AUTH_LAT_MIN)
                preferences.remove(PreferencesKeys.AUTH_LAT_MAX)
                preferences.remove(PreferencesKeys.AUTH_LON_MIN)
                preferences.remove(PreferencesKeys.AUTH_LON_MAX)
            } else {
                preferences[PreferencesKeys.AUTH_LAT_MIN] = normalized.latMin
                preferences[PreferencesKeys.AUTH_LAT_MAX] = normalized.latMax
                preferences[PreferencesKeys.AUTH_LON_MIN] = normalized.lonMin
                preferences[PreferencesKeys.AUTH_LON_MAX] = normalized.lonMax
            }
        }
    }

    /**
     * Update safety limits.
     */
    suspend fun setSafetyLimits(
        maxLfDurationMs: Int? = null,
        maxIrStrobeDurationMs: Int? = null,
        maxReplayCount: Int? = null
    ) {
        context.activeProbeDataStore.edit { preferences ->
            maxLfDurationMs?.let {
                preferences[PreferencesKeys.MAX_LF_DURATION_MS] = it.coerceIn(100, 5000)
            }
            maxIrStrobeDurationMs?.let {
                preferences[PreferencesKeys.MAX_IR_STROBE_DURATION_MS] = it.coerceIn(100, 5000)
            }
            maxReplayCount?.let {
                preferences[PreferencesKeys.MAX_REPLAY_COUNT] = it.coerceIn(1, 10)
            }
        }
    }
}

/**
 * Result of checking if a probe is allowed to execute.
 */
sealed class ProbeAllowedResult {
    object Allowed : ProbeAllowedResult()
    data class Denied(val reason: String) : ProbeAllowedResult()
}
