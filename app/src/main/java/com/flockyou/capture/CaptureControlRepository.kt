package com.flockyou.capture

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.multiProcessPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.captureControlDataStore by multiProcessPreferencesDataStore(name = "scan_capture")

/** What the user asked for (written by the UI process, read by the `:scanning` process). */
data class CaptureRequest(
    /** Recording wanted. Off by default; only the test-mode screen sets it. */
    val recordRequested: Boolean = false,
    /** Wall-clock ms at which recording was requested; a stale request is not acted on. */
    val recordRequestedAtMs: Long = 0L,
    val redact: Boolean = true,
    val locationMode: CaptureLocationMode = CaptureLocationMode.NONE,
    val maxMinutes: Int = DEFAULT_MAX_MINUTES,
    val maxMegabytes: Int = DEFAULT_MAX_MEGABYTES,
    /** Wall-clock ms of the replay request; 0 = none / stop. Doubles as the request's id. */
    val replayRequestId: Long = 0L,
    val replayFile: String? = null,
    /** 1 = real time; [CaptureReplayer.SPEED_MAX] = as fast as possible. */
    val replaySpeed: Float = 1f
) {
    companion object {
        const val DEFAULT_MAX_MINUTES = 10
        const val DEFAULT_MAX_MEGABYTES = 8
    }

    fun toOptions(): CaptureOptions = CaptureOptions(
        redacted = redact,
        // An unredacted capture keeps location as recorded unless the user chose otherwise;
        // the stored mode is what the UI showed, so it is used as is.
        locationMode = locationMode,
        maxBytes = maxMegabytes * 1024L * 1024L,
        maxDurationMs = maxMinutes * 60_000L
    ).clamped()
}

/** What the `:scanning` process is doing (written by the service, read by the UI). */
data class CaptureStatus(
    val recording: Boolean = false,
    val recordingFile: String? = null,
    val recordingStartedAtMs: Long = 0L,
    val recordedEvents: Long = 0L,
    val recordedBytes: Long = 0L,
    /** Why the last recording ended or could not start; null while fine. */
    val recordingMessage: String? = null,
    val replaying: Boolean = false,
    /** Id of the replay request the service last acted on. */
    val replayHandledId: Long = 0L,
    val replayDone: Int = 0,
    val replayTotal: Int = 0,
    val replayDetections: Int = 0,
    val replayMessage: String? = null
)

/**
 * Control channel between the test-mode screen (UI process) and the capture recorder /
 * replayer (`:scanning` process). Like every other setting it travels through a
 * multi-process DataStore, not the Messenger IPC.
 */
@Singleton
class CaptureControlRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val RECORD_REQUESTED = booleanPreferencesKey("record_requested")
        val RECORD_REQUESTED_AT = longPreferencesKey("record_requested_at")
        val REDACT = booleanPreferencesKey("redact")
        val LOCATION_MODE = stringPreferencesKey("location_mode")
        val MAX_MINUTES = intPreferencesKey("max_minutes")
        val MAX_MEGABYTES = intPreferencesKey("max_megabytes")
        val REPLAY_REQUEST_ID = longPreferencesKey("replay_request_id")
        val REPLAY_FILE = stringPreferencesKey("replay_file")
        val REPLAY_SPEED = floatPreferencesKey("replay_speed")

        val ST_RECORDING = booleanPreferencesKey("st_recording")
        val ST_RECORDING_FILE = stringPreferencesKey("st_recording_file")
        val ST_RECORDING_STARTED = longPreferencesKey("st_recording_started")
        val ST_RECORDED_EVENTS = longPreferencesKey("st_recorded_events")
        val ST_RECORDED_BYTES = longPreferencesKey("st_recorded_bytes")
        val ST_RECORDING_MESSAGE = stringPreferencesKey("st_recording_message")
        val ST_REPLAYING = booleanPreferencesKey("st_replaying")
        val ST_REPLAY_HANDLED_ID = longPreferencesKey("st_replay_handled_id")
        val ST_REPLAY_DONE = intPreferencesKey("st_replay_done")
        val ST_REPLAY_TOTAL = intPreferencesKey("st_replay_total")
        val ST_REPLAY_DETECTIONS = intPreferencesKey("st_replay_detections")
        val ST_REPLAY_MESSAGE = stringPreferencesKey("st_replay_message")
    }

    val request: Flow<CaptureRequest> = context.captureControlDataStore.data.map { prefs ->
        CaptureRequest(
            recordRequested = prefs[Keys.RECORD_REQUESTED] ?: false,
            recordRequestedAtMs = prefs[Keys.RECORD_REQUESTED_AT] ?: 0L,
            redact = prefs[Keys.REDACT] ?: true,
            locationMode = CaptureLocationMode.fromWire(prefs[Keys.LOCATION_MODE]),
            maxMinutes = prefs[Keys.MAX_MINUTES] ?: CaptureRequest.DEFAULT_MAX_MINUTES,
            maxMegabytes = prefs[Keys.MAX_MEGABYTES] ?: CaptureRequest.DEFAULT_MAX_MEGABYTES,
            replayRequestId = prefs[Keys.REPLAY_REQUEST_ID] ?: 0L,
            replayFile = prefs[Keys.REPLAY_FILE],
            replaySpeed = prefs[Keys.REPLAY_SPEED] ?: 1f
        )
    }.distinctUntilChanged()

    val status: Flow<CaptureStatus> = context.captureControlDataStore.data.map { prefs ->
        CaptureStatus(
            recording = prefs[Keys.ST_RECORDING] ?: false,
            recordingFile = prefs[Keys.ST_RECORDING_FILE],
            recordingStartedAtMs = prefs[Keys.ST_RECORDING_STARTED] ?: 0L,
            recordedEvents = prefs[Keys.ST_RECORDED_EVENTS] ?: 0L,
            recordedBytes = prefs[Keys.ST_RECORDED_BYTES] ?: 0L,
            recordingMessage = prefs[Keys.ST_RECORDING_MESSAGE],
            replaying = prefs[Keys.ST_REPLAYING] ?: false,
            replayHandledId = prefs[Keys.ST_REPLAY_HANDLED_ID] ?: 0L,
            replayDone = prefs[Keys.ST_REPLAY_DONE] ?: 0,
            replayTotal = prefs[Keys.ST_REPLAY_TOTAL] ?: 0,
            replayDetections = prefs[Keys.ST_REPLAY_DETECTIONS] ?: 0,
            replayMessage = prefs[Keys.ST_REPLAY_MESSAGE]
        )
    }.distinctUntilChanged()

    // ==================== UI side ====================

    suspend fun setRecordingOptions(
        redact: Boolean,
        locationMode: CaptureLocationMode,
        maxMinutes: Int,
        maxMegabytes: Int
    ) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.REDACT] = redact
            prefs[Keys.LOCATION_MODE] = locationMode.wireName
            prefs[Keys.MAX_MINUTES] = maxMinutes.coerceIn(1, 60)
            prefs[Keys.MAX_MEGABYTES] = maxMegabytes.coerceIn(1, 64)
        }
    }

    suspend fun setRecordRequested(requested: Boolean, nowMs: Long = System.currentTimeMillis()) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.RECORD_REQUESTED] = requested
            if (requested) {
                prefs[Keys.RECORD_REQUESTED_AT] = nowMs
                prefs.remove(Keys.ST_RECORDING_MESSAGE)
            }
        }
    }

    suspend fun requestReplay(fileName: String, speed: Float, nowMs: Long = System.currentTimeMillis()) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.REPLAY_FILE] = fileName
            prefs[Keys.REPLAY_SPEED] = speed
            prefs[Keys.REPLAY_REQUEST_ID] = nowMs
            prefs.remove(Keys.ST_REPLAY_MESSAGE)
        }
    }

    suspend fun requestReplayStop() {
        context.captureControlDataStore.edit { prefs -> prefs[Keys.REPLAY_REQUEST_ID] = 0L }
    }

    /** Data wipe: withdraw every request so nothing restarts after the files are gone. */
    suspend fun cancelAllRequests() {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.RECORD_REQUESTED] = false
            prefs[Keys.REPLAY_REQUEST_ID] = 0L
            prefs.remove(Keys.REPLAY_FILE)
        }
    }

    /**
     * Data wipe (quick wipe): withdraw every request, then delete all captures and exported
     * copies. A recording in progress stops on the withdrawn request or, at the latest, when
     * it notices its file is gone.
     */
    suspend fun wipeCaptures() {
        try {
            cancelAllRequests()
        } finally {
            CaptureStore.wipeAll(context)
        }
    }

    // ==================== Service side ====================

    suspend fun reportRecordingStarted(fileName: String, startedAtMs: Long) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.ST_RECORDING] = true
            prefs[Keys.ST_RECORDING_FILE] = fileName
            prefs[Keys.ST_RECORDING_STARTED] = startedAtMs
            prefs[Keys.ST_RECORDED_EVENTS] = 0L
            prefs[Keys.ST_RECORDED_BYTES] = 0L
            prefs.remove(Keys.ST_RECORDING_MESSAGE)
        }
    }

    suspend fun reportRecordingProgress(events: Long, bytes: Long) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.ST_RECORDED_EVENTS] = events
            prefs[Keys.ST_RECORDED_BYTES] = bytes
        }
    }

    /** Recording is over (or could not start): clears the request so it never auto-resumes. */
    suspend fun reportRecordingStopped(message: String?, events: Long? = null, bytes: Long? = null) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.ST_RECORDING] = false
            prefs[Keys.RECORD_REQUESTED] = false
            events?.let { prefs[Keys.ST_RECORDED_EVENTS] = it }
            bytes?.let { prefs[Keys.ST_RECORDED_BYTES] = it }
            if (message != null) prefs[Keys.ST_RECORDING_MESSAGE] = message else prefs.remove(Keys.ST_RECORDING_MESSAGE)
        }
    }

    suspend fun reportReplay(
        handledId: Long,
        replaying: Boolean,
        done: Int,
        total: Int,
        detections: Int,
        message: String?
    ) {
        context.captureControlDataStore.edit { prefs ->
            prefs[Keys.ST_REPLAY_HANDLED_ID] = handledId
            prefs[Keys.ST_REPLAYING] = replaying
            prefs[Keys.ST_REPLAY_DONE] = done
            prefs[Keys.ST_REPLAY_TOTAL] = total
            prefs[Keys.ST_REPLAY_DETECTIONS] = detections
            if (message != null) prefs[Keys.ST_REPLAY_MESSAGE] = message else prefs.remove(Keys.ST_REPLAY_MESSAGE)
        }
    }
}
