package com.flockyou.service

import android.os.Bundle
import androidx.compose.runtime.Immutable

/**
 * Small service-process flags the Home screen shows (advanced-data-manifest section 15c),
 * carried over IPC in [ScanningServiceIpc.MSG_SERVICE_FLAGS].
 *
 * - [microphoneForegroundRefused]: ultrasonic detection is on but the system refused the
 *   microphone foreground-service type (ScanningServiceState.microphoneForegroundRefused).
 * - [databaseAvailable]: false when the encrypted database could not be opened and the
 *   service keeps detections in memory only (ScanningServiceState.isDatabaseAvailable).
 * - [highActivityDevices]: MACs whose BLE advertising rate crossed the high-activity threshold
 *   (ScanningServiceState.highActivityDevices).
 * - [shannonDiagStatus]: Shannon modem diag session status (OEM only, Idle elsewhere). Its
 *   payload (Error code/message, PermissionDenied permission, Paused reason) survives IPC.
 */
@Immutable
data class ServiceFlags(
    val microphoneForegroundRefused: Boolean = false,
    val databaseAvailable: Boolean = true,
    val highActivityDevices: List<String> = emptyList(),
    val shannonDiagStatus: SubsystemStatus = SubsystemStatus.Idle
)

/**
 * Pure encode/decode of [ServiceFlags] to a flat key/value form a Bundle can hold.
 *
 * SubsystemStatus uses the same string form as the other subsystem statuses on the wire
 * ([SubsystemStatus.toIpcString] / [SubsystemStatus.fromIpcString]). Decoding never throws:
 * a missing or wrongly typed value gives that field's default.
 */
object ServiceFlagsCodec {
    const val KEY_MIC_FOREGROUND_REFUSED = "svc_flags_mic_fgs_refused"
    const val KEY_DATABASE_AVAILABLE = "svc_flags_database_available"
    const val KEY_HIGH_ACTIVITY_DEVICES = "svc_flags_high_activity_devices"
    const val KEY_SHANNON_DIAG_STATUS = "svc_flags_shannon_diag_status"

    /** Bound on the high-activity list so one message can never get near the binder limit. */
    const val MAX_HIGH_ACTIVITY_DEVICES = 256

    /** Flat form: Boolean, Boolean, ArrayList<String>, String. */
    fun encode(flags: ServiceFlags): Map<String, Any> = mapOf(
        KEY_MIC_FOREGROUND_REFUSED to flags.microphoneForegroundRefused,
        KEY_DATABASE_AVAILABLE to flags.databaseAvailable,
        KEY_HIGH_ACTIVITY_DEVICES to ArrayList(flags.highActivityDevices.takeLast(MAX_HIGH_ACTIVITY_DEVICES)),
        KEY_SHANNON_DIAG_STATUS to flags.shannonDiagStatus.toIpcString()
    )

    /** Decodes from any key lookup (a Bundle, a Map...). Garbage gives the defaults. */
    fun decode(lookup: (String) -> Any?): ServiceFlags {
        val defaults = ServiceFlags()
        fun value(key: String): Any? = try { lookup(key) } catch (e: Exception) { null }
        val devices = when (val raw = value(KEY_HIGH_ACTIVITY_DEVICES)) {
            is Collection<*> -> raw.filterIsInstance<String>()
            is Array<*> -> raw.filterIsInstance<String>()
            else -> defaults.highActivityDevices
        }
        val shannon = (value(KEY_SHANNON_DIAG_STATUS) as? String)
            ?.let { runCatching { SubsystemStatus.fromIpcString(it) }.getOrNull() }
            ?: defaults.shannonDiagStatus
        return ServiceFlags(
            microphoneForegroundRefused = value(KEY_MIC_FOREGROUND_REFUSED) as? Boolean
                ?: defaults.microphoneForegroundRefused,
            databaseAvailable = value(KEY_DATABASE_AVAILABLE) as? Boolean ?: defaults.databaseAvailable,
            highActivityDevices = devices.take(MAX_HIGH_ACTIVITY_DEVICES),
            shannonDiagStatus = shannon
        )
    }

    fun decode(map: Map<String, Any?>?): ServiceFlags = decode { key -> map?.get(key) }

    /** Bundle adapter for the service side. */
    fun toBundle(flags: ServiceFlags): Bundle = Bundle().apply {
        val encoded = encode(flags)
        putBoolean(KEY_MIC_FOREGROUND_REFUSED, encoded[KEY_MIC_FOREGROUND_REFUSED] as Boolean)
        putBoolean(KEY_DATABASE_AVAILABLE, encoded[KEY_DATABASE_AVAILABLE] as Boolean)
        @Suppress("UNCHECKED_CAST")
        putStringArrayList(KEY_HIGH_ACTIVITY_DEVICES, encoded[KEY_HIGH_ACTIVITY_DEVICES] as ArrayList<String>)
        putString(KEY_SHANNON_DIAG_STATUS, encoded[KEY_SHANNON_DIAG_STATUS] as String)
    }

    /** Bundle adapter for the client side. A null bundle gives the defaults. */
    fun fromBundle(bundle: Bundle?): ServiceFlags {
        if (bundle == null) return ServiceFlags()
        return decode { key ->
            if (!bundle.containsKey(key)) null
            else when (key) {
                KEY_MIC_FOREGROUND_REFUSED, KEY_DATABASE_AVAILABLE -> bundle.getBoolean(key)
                KEY_HIGH_ACTIVITY_DEVICES -> bundle.getStringArrayList(key)
                KEY_SHANNON_DIAG_STATUS -> bundle.getString(key)
                else -> null
            }
        }
    }
}
