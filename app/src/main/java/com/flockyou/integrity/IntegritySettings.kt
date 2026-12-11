package com.flockyou.integrity

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.multiProcessPreferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * Device Integrity state. The monitors run in the `:scanning` process and the screen in the
 * UI process, so the store goes through [multiProcessPreferencesDataStore]. On-device only.
 */
private val Context.integrityDataStore: DataStore<Preferences>
    by multiProcessPreferencesDataStore(name = "device_integrity")

data class IntegritySettings(
    /** Watch for microphone / camera use by other apps while the scanning service runs. */
    val micCameraMonitorEnabled: Boolean = true,
    /** Evaluate the USB state when a cable or device is plugged in. */
    val usbAlertsEnabled: Boolean = true,
    /** Post a notification for MEDIUM and above monitor events. */
    val notificationsEnabled: Boolean = true,
    val dismissedFindingIds: Set<String> = emptySet()
)

enum class IntegrityEventKind(val displayName: String) {
    MICROPHONE("Microphone"),
    CAMERA("Camera"),
    USB("USB")
}

/** Something a monitor saw at a point in time (as opposed to a finding from a scan). */
data class IntegrityEvent(
    val timestampMs: Long,
    val kind: IntegrityEventKind,
    val severity: ThreatLevel,
    val title: String,
    val detail: String,
    val packageName: String? = null,
    /** Events with the same key inside the dedupe window are recorded once. */
    val dedupeKey: String = "${kind.name}:$title"
)

/**
 * Line-based codec for the event log: one event per line, fields separated by the ASCII
 * unit separator. Hand-rolled so no reflection-based serializer (and no keep rule) is needed.
 */
object IntegrityEventCodec {
    private const val FIELD = '\u001F'
    private const val RECORD = '\n'
    const val MAX_EVENTS = 50

    private fun clean(s: String) = s.replace(FIELD, ' ').replace(RECORD, ' ').replace('\r', ' ')

    fun encode(events: List<IntegrityEvent>): String = events.joinToString(RECORD.toString()) { e ->
        listOf(
            e.timestampMs.toString(), e.kind.name, e.severity.name,
            clean(e.title), clean(e.detail), clean(e.packageName.orEmpty()), clean(e.dedupeKey)
        ).joinToString(FIELD.toString())
    }

    /** Malformed lines are skipped, never thrown on. */
    fun decode(raw: String?): List<IntegrityEvent> {
        if (raw.isNullOrEmpty()) return emptyList()
        return raw.split(RECORD).mapNotNull { line ->
            val f = line.split(FIELD)
            if (f.size != 7) return@mapNotNull null
            try {
                IntegrityEvent(
                    timestampMs = f[0].toLong(),
                    kind = IntegrityEventKind.valueOf(f[1]),
                    severity = ThreatLevel.valueOf(f[2]),
                    title = f[3],
                    detail = f[4],
                    packageName = f[5].ifEmpty { null },
                    dedupeKey = f[6]
                )
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }

    /**
     * Add [event] to [existing] (newest first, capped at [MAX_EVENTS]). Returns null when an
     * event with the same dedupe key was recorded less than [dedupeWindowMs] before it.
     */
    fun append(existing: List<IntegrityEvent>, event: IntegrityEvent, dedupeWindowMs: Long): List<IntegrityEvent>? {
        val duplicate = existing.any {
            it.dedupeKey == event.dedupeKey && event.timestampMs - it.timestampMs in 0 until dedupeWindowMs
        }
        if (duplicate) return null
        return (listOf(event) + existing).take(MAX_EVENTS)
    }
}

class IntegritySettingsRepository(context: Context) {

    private val dataStore = context.applicationContext.integrityDataStore

    private object Keys {
        val MIC_CAMERA_MONITOR = booleanPreferencesKey("mic_camera_monitor")
        val USB_ALERTS = booleanPreferencesKey("usb_alerts")
        val NOTIFICATIONS = booleanPreferencesKey("notifications")
        val DISMISSED = stringSetPreferencesKey("dismissed_findings")
        val EVENTS = stringPreferencesKey("events")
    }

    private val preferences: Flow<Preferences> = dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val settings: Flow<IntegritySettings> = preferences.map { p ->
        IntegritySettings(
            micCameraMonitorEnabled = p[Keys.MIC_CAMERA_MONITOR] ?: true,
            usbAlertsEnabled = p[Keys.USB_ALERTS] ?: true,
            notificationsEnabled = p[Keys.NOTIFICATIONS] ?: true,
            dismissedFindingIds = p[Keys.DISMISSED] ?: emptySet()
        )
    }

    private val privacy = com.flockyou.data.PrivacySettingsRepository(context.applicationContext)

    /** Stored events, plus (ephemeral mode) the ones this process holds in memory only. */
    val events: Flow<List<IntegrityEvent>> = combine(preferences, memoryEvents) { p, memory ->
        (memory + IntegrityEventCodec.decode(p[Keys.EVENTS])).sortedByDescending { it.timestampMs }
    }

    suspend fun current(): IntegritySettings = settings.first()

    suspend fun setMicCameraMonitorEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.MIC_CAMERA_MONITOR] = enabled }
    }

    suspend fun setUsbAlertsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.USB_ALERTS] = enabled }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.NOTIFICATIONS] = enabled }
    }

    suspend fun dismiss(findingId: String) {
        dataStore.edit { it[Keys.DISMISSED] = (it[Keys.DISMISSED] ?: emptySet()) + findingId }
    }

    suspend fun restore(findingId: String) {
        dataStore.edit { it[Keys.DISMISSED] = (it[Keys.DISMISSED] ?: emptySet()) - findingId }
    }

    /** Drop dismissals whose finding no longer exists, so the set cannot grow without bound. */
    suspend fun pruneDismissed(liveFindingIds: Set<String>, prefix: String) {
        dataStore.edit { p ->
            val current = p[Keys.DISMISSED] ?: return@edit
            val kept = current.filterTo(HashSet()) { !it.startsWith(prefix) || it in liveFindingIds }
            if (kept.size != current.size) p[Keys.DISMISSED] = kept
        }
    }

    /**
     * Record an event unless the same one was just recorded. The check and the write happen
     * in one DataStore transaction, which is serialised across processes, so the UI and the
     * `:scanning` process seeing the same system event produce one entry (and one
     * notification: callers notify only when this returns true).
     */
    suspend fun recordEvent(event: IntegrityEvent, dedupeWindowMs: Long = DEFAULT_DEDUPE_WINDOW_MS): Boolean {
        // Ephemeral mode: nothing observed is written to disk. The event is kept in this
        // process's memory (so it is de-duplicated per process, not across both).
        val ephemeral = try {
            privacy.settings.first().ephemeralModeEnabled
        } catch (e: Exception) {
            true
        }
        if (ephemeral) {
            var added = false
            memoryEvents.update { existing ->
                val updated = IntegrityEventCodec.append(existing, event, dedupeWindowMs)
                added = updated != null
                updated ?: existing
            }
            return added
        }
        var recorded = false
        dataStore.edit { p ->
            val updated = IntegrityEventCodec.append(IntegrityEventCodec.decode(p[Keys.EVENTS]), event, dedupeWindowMs)
            recorded = updated != null
            if (updated != null) p[Keys.EVENTS] = IntegrityEventCodec.encode(updated)
        }
        return recorded
    }

    suspend fun clearEvents() {
        memoryEvents.value = emptyList()
        dataStore.edit { it.remove(Keys.EVENTS) }
    }

    companion object {
        /** Events of this process while ephemeral mode is on; never written anywhere. */
        private val memoryEvents = MutableStateFlow<List<IntegrityEvent>>(emptyList())
        const val DEFAULT_DEDUPE_WINDOW_MS = 60_000L
    }
}
