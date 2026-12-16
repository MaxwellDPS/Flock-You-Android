package com.flockyou.scanner.probes

import java.security.MessageDigest

/** One pure authorization decision shared by the Flipper catalog and phone-side presence check. */
object ActiveProbeAuthorization {
    const val MAX_LOCATION_AGE_MS = 2 * 60_000L

    enum class Denial {
        PROBES_OFF, CATEGORY_OFF, NO_AUTHORIZATION, EXPIRED, INTEGRITY,
        NO_PROBE_CONSENT, INVALID_FENCE, LOCATION_UNKNOWN, OUTSIDE_GEOFENCE
    }

    data class Decision(val denial: Denial? = null) {
        val allowed: Boolean get() = denial == null
    }

    fun integrityHash(note: String, timestamp: Long): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$note:$timestamp".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** One blank legacy hash only; marker is persisted by the repository on the same atomic edit. */
    fun legacyBackfillHash(settings: ActiveProbeSettings): String? =
        if (settings.authorizationTokenHash.isBlank() && settings.authorizationNote.isNotBlank() &&
            settings.authorizationTimestamp > 0 && !settings.authorizationHashBackfilled
        ) integrityHash(settings.authorizationNote, settings.authorizationTimestamp) else null

    /** Exact lowercase SHA-256 comparison without early-exit timing differences. */
    fun integrityMatches(settings: ActiveProbeSettings): Boolean {
        val stored = settings.authorizationTokenHash
        if (stored.isBlank()) return !settings.authorizationHashBackfilled // accepted legacy only before atomic backfill
        if (!stored.matches(Regex("[0-9a-f]{64}"))) return false
        val expected = integrityHash(settings.authorizationNote, settings.authorizationTimestamp)
        return MessageDigest.isEqual(stored.toByteArray(Charsets.US_ASCII), expected.toByteArray(Charsets.US_ASCII))
    }

    fun evaluate(
        settings: ActiveProbeSettings,
        probe: ProbeDefinition,
        latitude: Double? = null,
        longitude: Double? = null,
        nowMs: Long = System.currentTimeMillis(),
        locationTimestampMs: Long? = null
    ): Decision {
        if (probe.type == ProbeType.PASSIVE) return Decision()
        if (!settings.activeProbesEnabled) return Decision(Denial.PROBES_OFF)
        if (!categoryEnabled(settings, probe.category)) return Decision(Denial.CATEGORY_OFF)
        if (settings.authorizationNote.isBlank() || settings.authorizationTimestamp <= 0) {
            return Decision(Denial.NO_AUTHORIZATION)
        }
        if (!integrityMatches(settings)) return Decision(Denial.INTEGRITY)
        if (settings.isAuthorizationExpiredAt(nowMs)) return Decision(Denial.EXPIRED)
        if ((settings.probeConsentConfigured || settings.consentedProbes.isNotEmpty()) &&
            probe.id !in settings.consentedProbes
        ) return Decision(Denial.NO_PROBE_CONSENT)

        val fenceCount = listOf(
            settings.authorizationLatMin, settings.authorizationLatMax,
            settings.authorizationLonMin, settings.authorizationLonMax
        ).count { it != null }
        if (fenceCount == 0) return Decision()
        if (fenceCount != 4 || !validStoredFence(settings)) return Decision(Denial.INVALID_FENCE)
        if (latitude == null || longitude == null || !latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0 ||
            (locationTimestampMs != null && (
                locationTimestampMs <= 0L ||
                    locationTimestampMs > nowMs + AUTHORIZATION_CLOCK_SLACK_MS ||
                    (nowMs >= locationTimestampMs && nowMs - locationTimestampMs > MAX_LOCATION_AGE_MS))
            )
        ) return Decision(Denial.LOCATION_UNKNOWN)
        return if (settings.isLocationAuthorized(latitude, longitude)) Decision() else Decision(Denial.OUTSIDE_GEOFENCE)
    }

    private fun categoryEnabled(settings: ActiveProbeSettings, category: ProbeCategory): Boolean = when (category) {
        ProbeCategory.PUBLIC_SAFETY -> settings.publicSafetyProbesEnabled
        ProbeCategory.INFRASTRUCTURE -> settings.infrastructureProbesEnabled
        ProbeCategory.INDUSTRIAL -> settings.industrialProbesEnabled
        ProbeCategory.PHYSICAL_ACCESS -> settings.physicalAccessProbesEnabled
        ProbeCategory.DIGITAL -> settings.digitalProbesEnabled
    }

    private fun validStoredFence(settings: ActiveProbeSettings): Boolean {
        val latMin = settings.authorizationLatMin!!
        val latMax = settings.authorizationLatMax!!
        val lonMin = settings.authorizationLonMin!!
        val lonMax = settings.authorizationLonMax!!
        return latMin.isFinite() && latMax.isFinite() && lonMin.isFinite() && lonMax.isFinite() &&
            latMin in -90.0..90.0 && latMax in -90.0..90.0 && latMin <= latMax &&
            lonMin >= -180.0 && lonMin < 180.0 && lonMax >= -180.0 && lonMax < 180.0
    }

    fun normalizeLongitude(longitude: Double): Double {
        require(longitude.isFinite() && longitude in -180.0..180.0) { "Invalid longitude" }
        return ((longitude + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
    }
}
