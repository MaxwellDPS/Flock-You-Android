package com.flockyou.service

import android.os.Bundle
import android.os.Message
import android.os.RemoteException
import android.util.Log
import com.flockyou.data.model.Detection
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * Service side of the in-memory detection list transfer (see [EphemeralSync]) and the Bundle
 * encoding both sides use. Extension functions on [ScanningService], as in
 * ScanningServiceBroadcaster.kt.
 */

private const val TAG = "ScanningService"

/** Bundle form of an [EphemeralSync.Chunk]; rows travel as one JSON array string. */
internal object EphemeralSyncWire {
    private const val KEY_EPOCH = "eph_epoch"
    private const val KEY_SYNC_ID = "eph_sync_id"
    private const val KEY_KIND = "eph_kind"
    private const val KEY_BASE_REVISION = "eph_base_revision"
    private const val KEY_REVISION = "eph_revision"
    private const val KEY_INDEX = "eph_index"
    private const val KEY_COUNT = "eph_count"
    private const val KEY_ROWS_JSON = "eph_rows_json"
    private const val KEY_REMOVED_IDS = "eph_removed_ids"
    private const val KEY_TOTAL_ROWS = "eph_total_rows"
    private const val KEY_ORDER_HASH = "eph_order_hash"
    private const val KEY_EVICTED = "eph_evicted"

    /** In a client's request: the list it holds, so an up-to-date client is not sent it again. */
    const val KEY_HELD_EPOCH = "eph_held_epoch"
    const val KEY_HELD_REVISION = "eph_held_revision"

    /** One row as sent: whole, or without its raw data when it is longer than a chunk may be. */
    fun encodeRow(detection: Detection): String {
        val json = ScanningServiceIpc.gson.toJson(detection)
        if (json.length <= EphemeralSync.MAX_ROW_CHARS) return json
        val trimmed = ScanningServiceIpc.gson.toJson(detection.copy(rawData = null))
        // Still too long: the text fields are the only unbounded ones left
        return if (trimmed.length <= EphemeralSync.MAX_ROW_CHARS) trimmed
        else ScanningServiceIpc.gson.toJson(detection.copy(rawData = null, matchedPatterns = null, userNote = null))
    }

    /** Changes whenever any field of the row changes (data class hash plus the sighting fields). */
    fun signature(detection: Detection): Long =
        (detection.hashCode().toLong() shl 32) xor detection.lastSeenTimestamp xor (detection.seenCount.toLong() shl 48)

    fun toBundle(chunk: EphemeralSync.Chunk<String>): Bundle = Bundle().apply {
        putLong(KEY_EPOCH, chunk.epoch)
        putLong(KEY_SYNC_ID, chunk.syncId)
        putInt(KEY_KIND, chunk.kind.ordinal)
        putLong(KEY_BASE_REVISION, chunk.baseRevision)
        putLong(KEY_REVISION, chunk.revision)
        putInt(KEY_INDEX, chunk.index)
        putInt(KEY_COUNT, chunk.count)
        putString(KEY_ROWS_JSON, chunk.rows.joinToString(separator = ",", prefix = "[", postfix = "]"))
        putStringArrayList(KEY_REMOVED_IDS, ArrayList(chunk.removedIds))
        putInt(KEY_TOTAL_ROWS, chunk.totalRows)
        putLong(KEY_ORDER_HASH, chunk.orderHash)
        putInt(KEY_EVICTED, chunk.evicted)
    }

    /** Null when the bundle is not a complete chunk (it is then treated as lost). */
    fun fromBundle(bundle: Bundle?): EphemeralSync.Chunk<Detection>? {
        if (bundle == null || !bundle.containsKey(KEY_SYNC_ID)) return null
        val kind = EphemeralSync.Kind.values().getOrNull(bundle.getInt(KEY_KIND, -1)) ?: return null
        val type = object : TypeToken<List<Detection>>() {}.type
        val rows: List<Detection> = ScanningServiceIpc.gson.fromJson(bundle.getString(KEY_ROWS_JSON) ?: "[]", type) ?: emptyList()
        return EphemeralSync.Chunk(
            epoch = bundle.getLong(KEY_EPOCH),
            syncId = bundle.getLong(KEY_SYNC_ID),
            kind = kind,
            baseRevision = bundle.getLong(KEY_BASE_REVISION),
            revision = bundle.getLong(KEY_REVISION),
            index = bundle.getInt(KEY_INDEX),
            count = bundle.getInt(KEY_COUNT),
            rows = rows,
            removedIds = bundle.getStringArrayList(KEY_REMOVED_IDS) ?: emptyList(),
            totalRows = bundle.getInt(KEY_TOTAL_ROWS),
            orderHash = bundle.getLong(KEY_ORDER_HASH),
            evicted = bundle.getInt(KEY_EVICTED)
        )
    }
}

/**
 * Push the in-memory detection list to IPC clients. The list lives only in this process, so
 * the UI process has no other way to see detections made in ephemeral mode. Every row reaches
 * the clients: the first transfer is a snapshot in bounded chunks, later ones carry only the
 * rows that changed ([EphemeralSync]). An empty list is sent when in-memory storage is not in
 * use, so clients drop stale data.
 *
 * Unforced pushes (every detection and re-sighting) are coalesced with a trailing edge, so a
 * push requested inside the window is sent when it ends instead of being dropped, and nothing
 * is sent when the list did not change. A forced push is immediate and, when nothing changed,
 * only restates the revision (one small message), which lets a client that missed a transfer
 * find out and ask for a snapshot; the full sync of every scan cycle does that.
 */
internal fun ScanningService.broadcastEphemeralDetections(force: Boolean = false) {
    if (pushClients().isEmpty()) return
    coalesced(ipcPushes.ephemeralList, force) { launchEphemeralSync(force = force, request = null, answerRequest = false) }
}

/**
 * Answer a client that asked for the list (full sync, or after a damaged transfer): a snapshot,
 * unless [request] shows that the client holds the current revision, in which case only what
 * changed since is sent. The transfer goes to every client; they all end at the same revision.
 */
internal fun ScanningService.syncEphemeralDetectionsFor(request: Bundle?) {
    if (pushClients().isEmpty()) return
    // Counts as a send for the rate limit of the unforced pushes
    ipcPushes.ephemeralList.request(force = true)
    launchEphemeralSync(force = true, request = request, answerRequest = true)
}

private fun ScanningService.launchEphemeralSync(force: Boolean, request: Bundle?, answerRequest: Boolean) {
    val heldEpoch = request?.takeIf { it.containsKey(EphemeralSyncWire.KEY_HELD_EPOCH) }?.getLong(EphemeralSyncWire.KEY_HELD_EPOCH)
    val heldRevision = request?.getLong(EphemeralSyncWire.KEY_HELD_REVISION, -1L) ?: -1L
    serviceScope.launch {
        try {
            // Plan and send under one lock: transactions never interleave and a later one is
            // never older than the one before it
            ipcPushes.ephemeralSendLock.withLock {
                val inMemory = useEphemeralStorage
                val rows = if (inMemory) ephemeralRepository.getAllDetectionsSnapshot() else emptyList()
                val evicted = if (inMemory) ephemeralRepository.evictedCount.value else 0
                // "Detections: N" of the notification is the list the user sees in this mode: it
                // follows clears, deletes, retention and the size cap instead of only counting up
                if (inMemory && ScanningServiceState.detectionCount.value != rows.size) {
                    ScanningServiceState.detectionCount.value = rows.size
                    broadcastStateToClients()
                }
                val planner = ipcPushes.ephemeralSync
                val snapshot = answerRequest && !(heldEpoch == planner.epoch && heldRevision == planner.revision)
                val chunks = planner.plan(rows, snapshot = snapshot, force = force, evicted = evicted) ?: return@withLock
                for ((index, chunk) in chunks.withIndex()) {
                    // Spread a large transfer out instead of queueing it all at once
                    if (index > 0) delay(EphemeralSync.CHUNK_GAP_MS)
                    sendEphemeralChunk(EphemeralSyncWire.toBundle(chunk))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error sending in-memory detections", e)
        }
    }
}

/** Pause before the one retry of a chunk the client's transaction buffer had no room for. */
private const val CHUNK_RETRY_DELAY_MS = 250L

private suspend fun ScanningService.sendEphemeralChunk(bundle: Bundle) {
    for (client in pushClients()) {
        var attempt = 0
        while (true) {
            try {
                client.send(Message.obtain(null, ScanningServiceIpc.MSG_EPHEMERAL_SYNC).apply { data = bundle })
                break
            } catch (e: android.os.TransactionTooLargeException) {
                // The client's buffer is full of unread transactions. One retry; after that the
                // chunk is lost for this client, which notices the gap and asks for a snapshot.
                if (attempt++ >= 1) {
                    if (IpcPayloadLimits.firstTooLarge(ScanningServiceIpc.MSG_EPHEMERAL_SYNC)) {
                        Log.w(TAG, "In-memory detection chunk not delivered: client transaction buffer full (logged once)")
                    }
                    break
                }
                delay(CHUNK_RETRY_DELAY_MS)
            } catch (e: RemoteException) {
                handleClientSendFailure(client, e, ScanningServiceIpc.MSG_EPHEMERAL_SYNC)
                break
            }
        }
    }
}
