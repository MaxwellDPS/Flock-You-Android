package com.flockyou.scanner.probes

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.multiProcessPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.activeConfirmDataStore by multiProcessPreferencesDataStore(name = "active_confirm")

/** One user action: "check whether this stored WiFi detection's device is present". */
data class ActiveConfirmRequest(
    /** Wall-clock ms of the tap; doubles as the request's id. 0 = none. */
    val id: Long = 0L,
    /** The stored detection the user had open. The service takes the address from that row. */
    val detectionId: String? = null
)

enum class ActiveConfirmOutcome { ACKNOWLEDGED, NOT_ACKNOWLEDGED, COULD_NOT_SEND }

/**
 * What "not acknowledged" means, shown with that result everywhere. It is a statement about
 * what the phone heard, not about where the device is.
 */
const val ACTIVE_CONFIRM_NOT_ACKNOWLEDGED_MEANING =
    "No acknowledgement was heard. The device may be out of range, asleep or on another channel, " +
        "or this phone's WiFi chip may not have sent the frame. This does not show that the device is absent."

/** What the scanning service reports (written only by the `:scanning` process). */
data class ActiveConfirmStatus(
    /** The service's own gate decision: every switch, the authorization, the area and the daemon allow a frame. */
    val gateOpen: Boolean = false,
    /** Why the gate is shut, in plain words; null while open. */
    val gateReason: String? = null,
    /**
     * The user's switches and authorization allow it (the daemon aside). The trigger is
     * offered only then; the service still decides on every request.
     */
    val couldOpen: Boolean = false,
    /** Wall-clock ms of the service's last report. An old report means the service is not running. */
    val reportedAtMs: Long = 0L,
    /** Id of the request being worked on right now; 0 = idle. */
    val busyRequestId: Long = 0L,
    /** Id of the last request the service took; it never takes the same id twice. */
    val handledRequestId: Long = 0L,
    val resultRequestId: Long = 0L,
    val resultOutcome: ActiveConfirmOutcome? = null,
    /** Reason when the frame could not be sent; null otherwise. */
    val resultDetail: String? = null
) {
    /** The service said "open" recently enough to be believed. */
    fun isOpenNow(nowMs: Long = System.currentTimeMillis()): Boolean = gateOpen && isFresh(nowMs)

    fun couldOpenNow(nowMs: Long = System.currentTimeMillis()): Boolean = couldOpen && isFresh(nowMs)

    private fun isFresh(nowMs: Long): Boolean = nowMs - reportedAtMs in -STALE_AFTER_MS..STALE_AFTER_MS

    companion object {
        /** The service re-reports at least every [REPORT_INTERVAL_MS] while there is something to show. */
        const val REPORT_INTERVAL_MS = 20_000L
        const val STALE_AFTER_MS = 3 * REPORT_INTERVAL_MS
    }
}

/**
 * Control channel of the WiFi presence check between the UI process (asks) and the
 * `:scanning` process (decides, sends, reports). Like the scan-capture controls it is a
 * multi-process DataStore, not the Messenger IPC.
 *
 * Writing a request sends nothing by itself: the service evaluates `ActiveConfirmGate`
 * for every request and takes the destination from its own detection store.
 *
 * What stays here about devices: the request (a detection id) is removed when the service
 * takes it and the result carries only the request id. The pacing state keeps, for at most
 * [ActiveConfirmRateLimiter.MAX_TARGETS] recently checked devices, a digest of the address
 * and the time, so the limits survive a restart of the scanning process; entries are dropped
 * when their minute is over. The wipe paths clear the whole file ([wipe]).
 */
@Singleton
class ActiveConfirmControlRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val REQ_ID = longPreferencesKey("req_id")
        val REQ_DETECTION_ID = stringPreferencesKey("req_detection_id")

        val ST_GATE_OPEN = booleanPreferencesKey("st_gate_open")
        val ST_GATE_REASON = stringPreferencesKey("st_gate_reason")
        val ST_COULD_OPEN = booleanPreferencesKey("st_could_open")
        val ST_REPORTED_AT = longPreferencesKey("st_reported_at")
        val ST_BUSY_ID = longPreferencesKey("st_busy_id")
        val ST_HANDLED_ID = longPreferencesKey("st_handled_id")
        val ST_RESULT_ID = longPreferencesKey("st_result_id")
        val ST_RESULT_OUTCOME = stringPreferencesKey("st_result_outcome")
        val ST_RESULT_DETAIL = stringPreferencesKey("st_result_detail")

        val PACE_LAST_SENT_AT = longPreferencesKey("pace_last_sent_at")
        /** "key=ms;key=ms" */
        val PACE_TARGETS = stringPreferencesKey("pace_targets")
    }

    val request: Flow<ActiveConfirmRequest> = context.activeConfirmDataStore.data.map { prefs ->
        ActiveConfirmRequest(prefs[Keys.REQ_ID] ?: 0L, prefs[Keys.REQ_DETECTION_ID])
    }.distinctUntilChanged()

    val status: Flow<ActiveConfirmStatus> = context.activeConfirmDataStore.data.map { prefs ->
        ActiveConfirmStatus(
            gateOpen = prefs[Keys.ST_GATE_OPEN] ?: false,
            gateReason = prefs[Keys.ST_GATE_REASON],
            couldOpen = prefs[Keys.ST_COULD_OPEN] ?: false,
            reportedAtMs = prefs[Keys.ST_REPORTED_AT] ?: 0L,
            busyRequestId = prefs[Keys.ST_BUSY_ID] ?: 0L,
            handledRequestId = prefs[Keys.ST_HANDLED_ID] ?: 0L,
            resultRequestId = prefs[Keys.ST_RESULT_ID] ?: 0L,
            resultOutcome = prefs[Keys.ST_RESULT_OUTCOME]?.let { name ->
                ActiveConfirmOutcome.values().firstOrNull { it.name == name }
            },
            resultDetail = prefs[Keys.ST_RESULT_DETAIL]
        )
    }.distinctUntilChanged()

    // ==================== UI side ====================

    /**
     * One explicit user action. Returns the request id to match the result against. The id
     * is always newer than any the service has taken, so a tap is never mistaken for an
     * old one, and one tap is one request.
     */
    suspend fun requestCheck(detectionId: String, nowMs: Long = System.currentTimeMillis()): Long {
        var id = nowMs
        context.activeConfirmDataStore.edit { prefs ->
            id = maxOf(nowMs, (prefs[Keys.ST_HANDLED_ID] ?: 0L) + 1, (prefs[Keys.REQ_ID] ?: 0L) + 1)
            prefs[Keys.REQ_ID] = id
            prefs[Keys.REQ_DETECTION_ID] = detectionId
        }
        return id
    }

    // ==================== Service side ====================

    /**
     * Marks [id] as taken and removes the request, in one write and before anything is
     * sent. Returns false when the id was taken before (also by an earlier process): the
     * caller must then do nothing, so a restart can never repeat a frame.
     */
    suspend fun claim(id: Long): Boolean {
        var claimed = false
        context.activeConfirmDataStore.edit { prefs ->
            if (id > (prefs[Keys.ST_HANDLED_ID] ?: 0L)) {
                claimed = true
                prefs[Keys.ST_HANDLED_ID] = id
                prefs[Keys.ST_BUSY_ID] = id
            }
            if ((prefs[Keys.REQ_ID] ?: 0L) <= id) {
                prefs.remove(Keys.REQ_ID)
                prefs.remove(Keys.REQ_DETECTION_ID)
            }
        }
        return claimed
    }

    /** Stored limiter state. Unreadable entries are skipped; a failed read throws (the caller sends nothing). */
    suspend fun loadPacing(): ActiveConfirmPacing {
        val prefs = context.activeConfirmDataStore.data.first()
        return ActiveConfirmPacing(prefs[Keys.PACE_LAST_SENT_AT], decodeTargets(prefs[Keys.PACE_TARGETS]))
    }

    /** Written before the frame is requested, so a process that dies right after still left the mark. */
    suspend fun savePacing(pacing: ActiveConfirmPacing) {
        context.activeConfirmDataStore.edit { prefs ->
            if (pacing.lastSentAtMs == null) prefs.remove(Keys.PACE_LAST_SENT_AT)
            else prefs[Keys.PACE_LAST_SENT_AT] = pacing.lastSentAtMs
            prefs[Keys.PACE_TARGETS] = encodeTargets(pacing.targets)
        }
    }

    /** Data wipe (nuke, quick wipe): nothing of this feature is left on disk. */
    suspend fun wipe() {
        context.activeConfirmDataStore.edit { it.clear() }
    }

    suspend fun reportResult(id: Long, outcome: ActiveConfirmOutcome, detail: String?) {
        context.activeConfirmDataStore.edit { prefs ->
            prefs[Keys.ST_BUSY_ID] = 0L
            prefs[Keys.ST_RESULT_ID] = id
            prefs[Keys.ST_RESULT_OUTCOME] = outcome.name
            if (detail == null) prefs.remove(Keys.ST_RESULT_DETAIL) else prefs[Keys.ST_RESULT_DETAIL] = detail
        }
    }

    suspend fun reportGate(open: Boolean, reason: String?, couldOpen: Boolean, nowMs: Long = System.currentTimeMillis()) {
        context.activeConfirmDataStore.edit { prefs ->
            prefs[Keys.ST_GATE_OPEN] = open
            prefs[Keys.ST_COULD_OPEN] = couldOpen
            prefs[Keys.ST_REPORTED_AT] = nowMs
            if (reason == null) prefs.remove(Keys.ST_GATE_REASON) else prefs[Keys.ST_GATE_REASON] = reason
        }
    }

    /** Service start and stop: nothing is in progress and the gate is shut until evaluated again. */
    suspend fun reportStopped(reason: String) {
        context.activeConfirmDataStore.edit { prefs ->
            val busy = prefs[Keys.ST_BUSY_ID] ?: 0L
            if (busy != 0L) {
                // The process ended in the middle of a request: it is over, not repeated
                prefs[Keys.ST_RESULT_ID] = busy
                prefs[Keys.ST_RESULT_OUTCOME] = ActiveConfirmOutcome.COULD_NOT_SEND.name
                prefs[Keys.ST_RESULT_DETAIL] = "The scanning service restarted; nothing was repeated"
            }
            prefs[Keys.ST_BUSY_ID] = 0L
            prefs[Keys.ST_GATE_OPEN] = false
            prefs[Keys.ST_COULD_OPEN] = false
            prefs[Keys.ST_GATE_REASON] = reason
            prefs[Keys.ST_REPORTED_AT] = System.currentTimeMillis()
        }
    }
}

private val TARGET_KEY = Regex("^[0-9a-f]{1,64}$")

internal fun encodeTargets(targets: List<Pair<String, Long>>): String =
    targets.filter { TARGET_KEY.matches(it.first) }
        .takeLast(ActiveConfirmRateLimiter.MAX_TARGETS)
        .joinToString(";") { "${it.first}=${it.second}" }

internal fun decodeTargets(raw: String?): List<Pair<String, Long>> =
    raw.orEmpty().split(';').mapNotNull { entry ->
        val eq = entry.indexOf('=')
        if (eq <= 0) return@mapNotNull null
        val key = entry.substring(0, eq)
        val at = entry.substring(eq + 1).toLongOrNull() ?: return@mapNotNull null
        if (TARGET_KEY.matches(key)) key to at else null
    }.takeLast(ActiveConfirmRateLimiter.MAX_TARGETS)
