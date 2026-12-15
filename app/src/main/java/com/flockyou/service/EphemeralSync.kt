package com.flockyou.service

/**
 * Transfer of the in-memory (ephemeral mode) detection list from the scanning service to the UI
 * process, without a row cap.
 *
 * The list used to be sent whole on every change, cut to the newest 250 rows and to 128,000
 * JSON characters, so after a long session most detections never reached the list, the map or
 * the route sweep. Here the list is sent as transactions of bounded chunks:
 *
 *  - a SNAPSHOT carries every row, split over as many chunks as needed;
 *  - a DELTA carries only the rows that changed since the last transaction, and the ids of
 *    the rows that went away. It names the revision it builds on, so a receiver that missed
 *    something notices and asks for a snapshot instead of showing a wrong list.
 *
 * A transaction is applied by the receiver only when all its chunks arrived, in order
 * ([EphemeralSyncAssembler]); the sender plans it from what it delivered last
 * ([EphemeralSyncPlanner]). Both are pure (no Android types) and unit tested; the Bundle
 * encoding and the pacing of the sends are in EphemeralSyncBroadcast.kt.
 */
internal object EphemeralSync {
    /**
     * Upper bound of the row and id text in one chunk (characters). A Parcel stores a string
     * as UTF-16, so this is about 96 KB per message: a tenth of the Binder transaction limit,
     * and a fifth of the space a process has for oneway transactions that are still queued.
     */
    const val MAX_CHUNK_CHARS = 48_000

    /**
     * A single row longer than this is sent without its raw data (the receiver still gets
     * the row); a chunk therefore never exceeds this size.
     */
    const val MAX_ROW_CHARS = 96_000

    /** Pause between two chunks of one transaction, so a large snapshot is not one burst. */
    const val CHUNK_GAP_MS = 40L

    enum class Kind { SNAPSHOT, DELTA }

    /**
     * One message. [R] is the row payload: the serialised row on the sending side, the parsed
     * row on the receiving side.
     *
     * @param epoch identifies the sender instance; a restarted service has a new one
     * @param syncId transaction number, increasing within an epoch
     * @param baseRevision DELTA: the revision the receiver must hold to apply it
     * @param revision the revision the receiver holds after applying the transaction
     * @param index position of this chunk in the transaction, from 0
     * @param count number of chunks of the transaction
     * @param rows new or changed rows, in list order
     * @param removedIds DELTA: ids of rows that are gone
     * @param totalRows size of the list after the transaction
     * @param orderHash [orderHash] of the list's ids after the transaction
     * @param evicted rows the sender's store dropped because of its size cap (for "N of M")
     */
    data class Chunk<R>(
        val epoch: Long,
        val syncId: Long,
        val kind: Kind,
        val baseRevision: Long,
        val revision: Long,
        val index: Int,
        val count: Int,
        val rows: List<R>,
        val removedIds: List<String>,
        val totalRows: Int,
        val orderHash: Long,
        val evicted: Int
    ) {
        fun <T> mapRows(transform: (R) -> T): Chunk<T> =
            Chunk(epoch, syncId, kind, baseRevision, revision, index, count, rows.map(transform), removedIds, totalRows, orderHash, evicted)
    }

    /** Hash of a list's ids in order; the same on both sides (String.hashCode is specified). */
    fun orderHash(ids: Iterable<String>): Long {
        var h = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        for (id in ids) h = (h xor id.hashCode().toLong()) * 0x100000001b3L
        return h
    }
}

/**
 * Sender side: decides what to send for the current list and remembers what was delivered.
 * Keeps ids and row signatures only, never the rows, so no detection outlives a purge here.
 * Not thread-safe: the caller plans and sends under one lock.
 *
 * @param epoch identifies this sender instance to the receivers
 * @param idOf the row's id
 * @param signatureOf changes whenever anything in the row changes
 * @param encode the row as sent (at most [maxRowChars] characters, see [EphemeralSync.MAX_ROW_CHARS])
 */
internal class EphemeralSyncPlanner<T>(
    val epoch: Long,
    private val idOf: (T) -> String,
    private val signatureOf: (T) -> Long,
    private val encode: (T) -> String,
    private val maxChunkChars: Int = EphemeralSync.MAX_CHUNK_CHARS
) {
    /** Delivered state: id -> signature, in list order. Null: nothing delivered yet. */
    private var delivered: LinkedHashMap<String, Long>? = null
    private var syncId = 0L

    /** Revision of the delivered state; 0 before the first transaction. */
    var revision = 0L
        private set

    /**
     * The chunks to send so that receivers hold [rows], or null when there is nothing to send.
     *
     * @param snapshot send the whole list (a receiver asked for it, or has nothing)
     * @param force send even when nothing changed: an empty DELTA that only restates the
     *   revision, the size and the order, so a receiver that fell behind finds out
     * @param evicted see [EphemeralSync.Chunk.evicted]
     */
    fun plan(rows: List<T>, snapshot: Boolean = false, force: Boolean = false, evicted: Int = 0): List<EphemeralSync.Chunk<String>>? {
        val ids = rows.map(idOf)
        val current = LinkedHashMap<String, Long>(rows.size * 2)
        rows.forEachIndexed { i, row -> current[ids[i]] = signatureOf(row) }
        // Two rows with one id cannot be told apart by a receiver: send the list as it is
        val duplicateIds = current.size != rows.size
        val orderHash = EphemeralSync.orderHash(ids)
        val before = delivered

        if (snapshot || before == null || duplicateIds) {
            return commit(current, EphemeralSync.Kind.SNAPSHOT, rows.map(encode), emptyList(), rows.size, orderHash, evicted)
        }

        val removed = before.keys.filter { it !in current }
        val changed = ArrayList<T>()
        var seenKnown = false
        var newAfterKnown = false
        rows.forEachIndexed { i, row ->
            val old = before[ids[i]]
            if (old == null) {
                if (seenKnown) newAfterKnown = true
                changed.add(row)
            } else {
                seenKnown = true
                if (old != current[ids[i]]) changed.add(row)
            }
        }
        // A receiver puts new rows in front and keeps the others where they are. Anything
        // else (a row inserted in the middle, rows reordered) is sent as a snapshot.
        val orderKept = !newAfterKnown && before.keys.filter { it in current } == ids.filter { it in before }
        if (orderKept && changed.isEmpty() && removed.isEmpty()) {
            if (!force) return null
            // Nothing new: restate the revision without starting a new one
            syncId++
            return listOf(
                EphemeralSync.Chunk(epoch, syncId, EphemeralSync.Kind.DELTA, revision, revision, 0, 1, emptyList(), emptyList(), rows.size, orderHash, evicted)
            )
        }
        if (!orderKept || changed.size >= rows.size) {
            return commit(current, EphemeralSync.Kind.SNAPSHOT, rows.map(encode), emptyList(), rows.size, orderHash, evicted)
        }
        return commit(current, EphemeralSync.Kind.DELTA, changed.map(encode), removed, rows.size, orderHash, evicted)
    }

    /** Forget what was delivered: the next plan is a snapshot. */
    fun reset() {
        delivered = null
    }

    private fun commit(
        current: LinkedHashMap<String, Long>,
        kind: EphemeralSync.Kind,
        encodedRows: List<String>,
        removedIds: List<String>,
        totalRows: Int,
        orderHash: Long,
        evicted: Int
    ): List<EphemeralSync.Chunk<String>> {
        val base = revision
        delivered = current
        revision++
        syncId++
        val parts = pack(encodedRows, removedIds)
        return parts.mapIndexed { index, (rows, removed) ->
            EphemeralSync.Chunk(epoch, syncId, kind, base, revision, index, parts.size, rows, removed, totalRows, orderHash, evicted)
        }
    }

    /**
     * Split ids and rows over chunks of at most [maxChunkChars] characters. Removed ids come
     * first, rows keep their order. A row longer than the limit travels alone. Always at least
     * one chunk (an empty snapshot is one empty chunk).
     */
    private fun pack(rows: List<String>, removedIds: List<String>): List<Pair<List<String>, List<String>>> {
        val parts = ArrayList<Pair<List<String>, List<String>>>()
        var partRows = ArrayList<String>()
        var partRemoved = ArrayList<String>()
        var size = 0
        fun flush() {
            parts.add(partRows to partRemoved)
            partRows = ArrayList()
            partRemoved = ArrayList()
            size = 0
        }
        for (id in removedIds) {
            val cost = id.length + ID_OVERHEAD_CHARS
            if (size > 0 && size + cost > maxChunkChars) flush()
            partRemoved.add(id)
            size += cost
        }
        for (row in rows) {
            val cost = row.length + ROW_OVERHEAD_CHARS
            if (size > 0 && size + cost > maxChunkChars) flush()
            partRows.add(row)
            size += cost
        }
        if (size > 0 || parts.isEmpty()) flush()
        return parts
    }

    private companion object {
        /** The comma between two rows of the JSON array. */
        const val ROW_OVERHEAD_CHARS = 1
        /** Length prefix and padding of a string in a parcelled string list. */
        const val ID_OVERHEAD_CHARS = 4
    }
}

/**
 * Receiver side: puts the chunks of a transaction together and applies it to the list, or
 * says that a snapshot is needed. The list is never changed by an incomplete transaction, a
 * transaction with a missing chunk, or a delta that does not build on what is held here.
 * Thread-safe.
 */
internal class EphemeralSyncAssembler<T>(private val idOf: (T) -> String) {

    sealed interface Result<out T> {
        /** More chunks of the transaction are expected; the list is unchanged. */
        object Incomplete : Result<Nothing>

        /** The chunk belongs to a transaction that was given up or is older than the list. */
        object Ignored : Result<Nothing>

        /** The transaction was applied; [rows] is the new list. */
        data class Applied<T>(val rows: List<T>, val evicted: Int) : Result<T>

        /** The list here cannot be brought up to date from what arrived: ask for a snapshot. */
        data class NeedSnapshot(val reason: String) : Result<Nothing>
    }

    private class Pending<T>(val epoch: Long, val syncId: Long, val kind: EphemeralSync.Kind, val count: Int) {
        var next = 0
        val rows = ArrayList<T>()
        val removed = ArrayList<String>()
    }

    private var epoch: Long? = null
    private var revision = -1L
    private var rows: List<T> = emptyList()
    private var pending: Pending<T>? = null

    /** Highest transaction of [settledEpoch] that was finished or given up; its chunks and older ones are ignored. */
    private var settledEpoch: Long? = null
    private var settledSyncId = -1L

    /** Sender instance the list came from; null when no list is held. */
    val heldEpoch: Long? @Synchronized get() = epoch

    /** Revision of the list held here; -1 when none is held. */
    val heldRevision: Long @Synchronized get() = revision

    @Synchronized
    fun accept(chunk: EphemeralSync.Chunk<T>): Result<T> {
        if (chunk.epoch == settledEpoch && chunk.syncId <= settledSyncId) return Result.Ignored

        var current = pending
        if (current != null && (current.epoch != chunk.epoch || current.syncId != chunk.syncId)) {
            if (chunk.epoch == current.epoch && chunk.syncId < current.syncId) return Result.Ignored
            // A newer transaction started before the last chunk of this one arrived
            pending = null
            current = null
        }
        if (current == null) {
            if (chunk.index != 0) return giveUp(chunk, "joined in the middle of a transfer")
            current = Pending(chunk.epoch, chunk.syncId, chunk.kind, chunk.count)
            pending = current
        }
        if (chunk.index != current.next || chunk.count != current.count || chunk.kind != current.kind) {
            return giveUp(chunk, "chunk ${current.next} of ${current.count} is missing")
        }
        current.next++
        current.rows.addAll(chunk.rows)
        current.removed.addAll(chunk.removedIds)
        if (current.next < current.count) return Result.Incomplete

        pending = null
        return when (current.kind) {
            EphemeralSync.Kind.SNAPSHOT -> {
                settle(chunk)
                epoch = chunk.epoch
                revision = chunk.revision
                rows = current.rows.toList()
                Result.Applied(rows, chunk.evicted)
            }
            EphemeralSync.Kind.DELTA -> applyDelta(current, chunk)
        }
    }

    /** Forget the list's origin (the connection was lost): only a snapshot is accepted next. */
    @Synchronized
    fun reset() {
        epoch = null
        revision = -1L
        pending = null
        settledEpoch = null
        settledSyncId = -1L
    }

    private fun applyDelta(done: Pending<T>, last: EphemeralSync.Chunk<T>): Result<T> {
        settle(last)
        if (epoch != last.epoch || revision != last.baseRevision) {
            return Result.NeedSnapshot("delta builds on revision ${last.baseRevision}, held $revision")
        }
        val removed = done.removed.toHashSet()
        val changed = LinkedHashMap<String, T>(done.rows.size * 2)
        for (row in done.rows) changed[idOf(row)] = row
        val merged = ArrayList<T>(rows.size + changed.size)
        val kept = ArrayList<T>(rows.size)
        for (row in rows) {
            val id = idOf(row)
            if (id in removed) continue
            kept.add(changed.remove(id) ?: row)
        }
        // What is left in `changed` is new: in front, in the order it was sent
        merged.addAll(changed.values)
        merged.addAll(kept)
        if (merged.size != last.totalRows || EphemeralSync.orderHash(merged.map(idOf)) != last.orderHash) {
            // Keep the list as it was; a known-wrong list is not shown
            revision = -1L
            return Result.NeedSnapshot("list differs from the sender's after the delta")
        }
        revision = last.revision
        rows = merged
        return Result.Applied(rows, last.evicted)
    }

    private fun settle(chunk: EphemeralSync.Chunk<T>) {
        settledSyncId = if (settledEpoch == chunk.epoch) maxOf(settledSyncId, chunk.syncId) else chunk.syncId
        settledEpoch = chunk.epoch
    }

    private fun giveUp(chunk: EphemeralSync.Chunk<T>, reason: String): Result<T> {
        pending = null
        // The rest of this transaction is of no use; its later chunks are ignored
        settle(chunk)
        return Result.NeedSnapshot(reason)
    }
}

/**
 * Spacing of the receiver's snapshot requests: a damaged transfer produces one request, not
 * one per chunk that follows. A refused request is not lost: the sender restates its revision
 * with every full sync, which leads to a new request once the interval has passed.
 */
internal class SnapshotRequestGate(
    private val minIntervalMs: Long = 3_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var lastAt: Long? = null

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        val last = lastAt
        if (last != null && now - last in 0 until minIntervalMs) return false
        lastAt = now
        return true
    }
}
