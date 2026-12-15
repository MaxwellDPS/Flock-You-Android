package com.flockyou.ui.screens

import com.flockyou.data.model.Detection

/**
 * Where the detections shown in the UI are stored and edited.
 *
 * In normal mode that is Room. In ephemeral mode the Room tables are empty by design and the
 * list lives only in the scanning service's memory, so every user edit (review, false positive,
 * confirm, note, delete, undo, batch) has to go to the service over IPC instead.
 */
internal interface DetectionStore {
    /** The row as currently stored, or null if it is not (or no longer) there. */
    suspend fun get(id: String): Detection?

    /** Replace a stored row. Returns false if the change could not be applied. */
    suspend fun update(detection: Detection): Boolean

    /** Delete a stored row. Returns false if the change could not be applied. */
    suspend fun delete(detection: Detection): Boolean
}

/**
 * Picks the store for each edit from the current ephemeral-mode setting, read at the time of the
 * edit (not cached), so an edit made right after the mode changed still lands in the right place.
 */
internal class DetectionStoreRouter(
    private val isEphemeral: suspend () -> Boolean,
    private val room: DetectionStore,
    private val ephemeral: DetectionStore
) : DetectionStore {

    suspend fun current(): DetectionStore = if (isEphemeral()) ephemeral else room

    /**
     * The store that holds row [id]. With ephemeral mode off the service still keeps a row in
     * memory when it could not use the database; such a row is edited where it is.
     */
    private suspend fun storeOf(id: String): DetectionStore =
        if (isEphemeral() || ephemeral.get(id) != null) ephemeral else room

    override suspend fun get(id: String): Detection? = storeOf(id).get(id)

    override suspend fun update(detection: Detection): Boolean = storeOf(detection.id).update(detection)

    override suspend fun delete(detection: Detection): Boolean = storeOf(detection.id).delete(detection)
}

/**
 * The detections to show with ephemeral mode off: the Room rows, and in front of them the rows
 * the scanning service holds in memory. The service keeps detections in memory, whatever the
 * setting says, while the database is unavailable or its settings could not be read at start;
 * its list is empty otherwise. Without this the app showed the old Room list while the service
 * went on detecting. A row in both is shown once, as the service holds it.
 */
internal fun mergeDetectionStores(room: List<Detection>, memory: List<Detection>): List<Detection> {
    if (memory.isEmpty()) return room
    val held = memory.mapTo(HashSet(memory.size * 2)) { it.id }
    return memory + room.filter { it.id !in held }
}

/** Shown once when the scanning service process went away with [lost] rows it held in memory only. */
internal fun memoryDetectionsLostMessage(lost: Int): String =
    "The scanning service stopped. The $lost ${if (lost == 1) "detection" else "detections"} kept in memory only " +
        "${if (lost == 1) "was" else "were"} lost."
