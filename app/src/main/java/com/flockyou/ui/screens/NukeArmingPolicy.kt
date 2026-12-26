package com.flockyou.ui.screens

import com.flockyou.data.DangerZone
import com.flockyou.data.NukeSettings
import com.flockyou.security.AppLockManager
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.flattenRawFields
import java.util.Locale

/**
 * Pure rules of the Emergency wipe screen (no Android imports, unit tested in NukeArmingPolicyTest).
 *
 * Triggers can be configured while the wipe is not armed; they do nothing until it is armed (every trigger path
 * checks [NukeSettings.nukeEnabled]). Arming is only offered once at least one trigger would actually be able to
 * fire, so "armed" never means "armed with nothing".
 */
object NukeArmingPolicy {

    /** Danger zone radius bounds accepted by [validateDangerZone] (the coordinate-entry fallback range). */
    const val MIN_ZONE_RADIUS_M = 10f
    const val MAX_ZONE_RADIUS_M = 50_000f

    /** Radius slider range of the map picker. Existing larger zones extend the upper end. */
    const val PICKER_MIN_RADIUS_M = 50f
    const val PICKER_MAX_RADIUS_M = 5_000f

    const val LABEL_USB = "USB / ADB connection"
    const val LABEL_FAILED_AUTH = "Failed unlock attempts"
    const val LABEL_DEAD_MAN = "Dead man's switch"
    const val LABEL_NETWORK = "Network isolation"
    const val LABEL_SIM = "SIM removal"
    const val LABEL_REBOOT = "Rapid reboot"
    const val LABEL_GEOFENCE = "Danger zones"
    const val LABEL_DURESS = "Duress PIN"
    private const val NEEDS_PIN_LOCK = "needs App lock with a PIN"

    /**
     * Labels of the triggers that are switched on and fully configured, i.e. that would fire once armed, in screen
     * order. A trigger that is switched on but cannot fire (danger zones with no enabled zone, duress PIN not set,
     * USB with neither condition selected, an unlock trigger without a PIN lock) is listed by [incompleteTriggers]
     * instead.
     *
     * @param pinLock the app asks for a PIN ([com.flockyou.security.AppLockManager.pinLockActive]). Failed unlocks and
     *   the duress PIN are only ever seen there.
     */
    fun enabledTriggerLabels(s: NukeSettings, pinLock: Boolean): List<String> = buildList {
        if (s.usbTriggerEnabled && usbConfigured(s)) add(LABEL_USB)
        if (s.failedAuthTriggerEnabled && pinLock && failedAuthReachable(s)) add(LABEL_FAILED_AUTH)
        if (s.deadManSwitchEnabled) add(LABEL_DEAD_MAN)
        if (s.networkIsolationTriggerEnabled) add(LABEL_NETWORK)
        if (s.simRemovalTriggerEnabled) add(LABEL_SIM)
        if (s.rapidRebootTriggerEnabled) add(LABEL_REBOOT)
        if (s.geofenceTriggerEnabled && enabledZoneCount(s) > 0) add(LABEL_GEOFENCE)
        if (s.duressPinEnabled && duressPinSet(s) && pinLock) add(LABEL_DURESS)
    }

    /** Triggers that are switched on but cannot fire yet, each with what is missing. */
    fun incompleteTriggers(s: NukeSettings, pinLock: Boolean): List<String> = buildList {
        if (s.usbTriggerEnabled && !usbConfigured(s)) {
            add("$LABEL_USB: choose data connection and / or ADB")
        }
        if (s.failedAuthTriggerEnabled) {
            if (!pinLock) {
                add("$LABEL_FAILED_AUTH: $NEEDS_PIN_LOCK")
            } else if (!failedAuthReachable(s)) {
                add(
                    "$LABEL_FAILED_AUTH: lockouts allow at most ${maxFailedUnlocksWithin(s.failedAuthResetHours)} " +
                        "attempts before the counter resets. Lower the threshold or extend the reset time"
                )
            }
        }
        if (s.geofenceTriggerEnabled && enabledZoneCount(s) == 0) add("$LABEL_GEOFENCE: no zone is switched on")
        if (s.duressPinEnabled) {
            if (!duressPinSet(s)) add("$LABEL_DURESS: no PIN set") else if (!pinLock) add("$LABEL_DURESS: $NEEDS_PIN_LOCK")
        }
    }

    /** True when at least one trigger would fire once armed. */
    fun canArm(s: NukeSettings, pinLock: Boolean): Boolean = enabledTriggerLabels(s, pinLock).isNotEmpty()

    private fun failedAuthReachable(s: NukeSettings): Boolean =
        s.failedAuthThreshold <= maxFailedUnlocksWithin(s.failedAuthResetHours)

    /**
     * Most failed unlocks that can be counted before the counter resets: from the fifth on, each one is followed by a
     * lockout that doubles up to an hour (AppLockManager), and attempts during a lockout do not count.
     */
    fun maxFailedUnlocksWithin(resetHours: Int): Int {
        val windowMs = resetHours * 3_600_000L
        var attempts = AppLockManager.DEFAULT_MAX_FAILED_ATTEMPTS
        var lockoutMs = AppLockManager.DEFAULT_LOCKOUT_DURATION_MS
        var nextAttemptAt = lockoutMs
        while (nextAttemptAt <= windowMs) {
            attempts++
            lockoutMs = minOf(lockoutMs * 2, AppLockManager.DEFAULT_MAX_LOCKOUT_DURATION_MS)
            nextAttemptAt += lockoutMs
        }
        return attempts
    }

    /** Why arming is not possible, or null when it is. */
    fun armBlockedReason(s: NukeSettings, pinLock: Boolean): String? =
        if (canArm(s, pinLock)) null else "Switch on and configure at least one trigger below before arming."

    /** Plain-language summary of what a wipe deletes, for the arm confirmation. */
    fun wipeScope(s: NukeSettings): String {
        val parts = buildList {
            if (s.wipeDatabase) add("detection database")
            if (s.wipeSettings) add("app settings")
            if (s.wipeCache) add("cache")
        }
        val what = if (parts.isEmpty()) "nothing selected" else parts.joinToString(", ")
        val how = if (s.secureWipe) {
            "overwritten ${s.secureWipePasses} time${if (s.secureWipePasses == 1) "" else "s"} before deletion"
        } else {
            "deleted without overwriting"
        }
        return "Wipes: $what ($how)."
    }

    /** Message of the "Arm emergency wipe?" confirmation: the triggers that become live and the wipe scope. */
    fun armConfirmationMessage(s: NukeSettings, pinLock: Boolean): String {
        val triggers = enabledTriggerLabels(s, pinLock).joinToString(separator = "\n") { "- $it" }
        return "These triggers become active immediately:\n$triggers\n\n${wipeScope(s)}\n\n" +
            "A triggered wipe permanently deletes app data and cannot be undone."
    }

    /**
     * Validates a danger zone centre and radius. Returns the error text, or null when valid. Name validation is
     * done by the caller. NaN and infinities are rejected (they parse from text and pass plain range checks).
     */
    fun validateDangerZone(lat: Double?, lon: Double?, radius: Float?): String? = when {
        lat == null || !lat.isFinite() || lat < -90.0 || lat > 90.0 -> "Invalid latitude"
        lon == null || !lon.isFinite() || lon < -180.0 || lon > 180.0 -> "Invalid longitude"
        radius == null || !radius.isFinite() || radius < MIN_ZONE_RADIUS_M || radius > MAX_ZONE_RADIUS_M ->
            "Radius must be ${MIN_ZONE_RADIUS_M.toInt()}-${MAX_ZONE_RADIUS_M.toInt()} m"
        else -> null
    }

    /** "300 m" / "1.2 km". */
    fun formatRadius(radiusMeters: Float): String =
        if (radiusMeters < 1000f) {
            "${radiusMeters.toInt()} m"
        } else {
            String.format(Locale.US, "%.1f km", radiusMeters / 1000f)
        }

    /** Spoken form of [formatRadius]: "300 metres", "1.5 kilometres". */
    fun spokenRadius(radiusMeters: Float): String =
        if (radiusMeters < 1000f) {
            val m = radiusMeters.toInt()
            if (m == 1) "1 metre" else "$m metres"
        } else {
            String.format(Locale.US, "%.1f kilometres", radiusMeters / 1000f)
        }

    /** Coarse zone description for simple mode: "Zone 1 · 300 m" ([index] is 0-based). */
    fun zoneSummary(index: Int, zone: DangerZone): String = "Zone ${index + 1} · ${formatRadius(zone.radiusMeters)}"

    /** Centre coordinates to 4 decimals, for advanced mode. */
    fun zoneCoordinates(zone: DangerZone): String =
        String.format(Locale.US, "%.4f, %.4f", zone.latitude, zone.longitude)

    /**
     * Every [NukeSettings] field as raw rows for the advanced-mode technical details, with secrets masked: the duress
     * PIN hash / salt (and any key that looks like a hash, salt, PIN, token or `*_enc` value) render as "set" /
     * "not set". [NukeSettings.dangerZonesJson] is replaced by its parsed form (`dangerZones.count` and one group of
     * rows per zone); unparseable JSON is reported as such, never dropped silently.
     */
    fun technicalFields(s: NukeSettings): List<RawField> {
        val out = ArrayList<RawField>()
        for (field in flattenRawFields(s)) {
            when {
                field.key == DANGER_ZONES_JSON_KEY -> {
                    val zones = s.getDangerZones()
                    out += RawField("dangerZones.count", zones.size.toString())
                    if (zones.isEmpty() && field.value.isNotBlank() && field.value.trim() != "[]") {
                        out += RawField("dangerZonesJson", "unparseable (${field.value.length} chars)")
                    }
                    out += flattenRawFields(zones, "dangerZones")
                }
                isSecretKey(field.key) -> out += RawField(field.key, maskSecret(field.value))
                else -> out += field
            }
        }
        return out
    }

    /** True for keys whose value must never be displayed. */
    fun isSecretKey(key: String): Boolean {
        val k = key.lowercase(Locale.US)
        return k.endsWith("hash") || k.endsWith("salt") || k.endsWith("_enc") || k.endsWith("enc") ||
            k.endsWith("token") || k.endsWith("secret") || k == "pin" || k.endsWith("pinvalue")
    }

    private fun maskSecret(value: String): String =
        if (value.isBlank() || value == "null") "not set" else "set"

    private const val DANGER_ZONES_JSON_KEY = "dangerZonesJson"

    private fun usbConfigured(s: NukeSettings) = s.usbTriggerOnDataConnection || s.usbTriggerOnAdbConnection

    private fun enabledZoneCount(s: NukeSettings) = s.getDangerZones().count { it.enabled }

    private fun duressPinSet(s: NukeSettings) = s.duressPinHash.isNotBlank() && s.duressPinSalt.isNotBlank()
}
