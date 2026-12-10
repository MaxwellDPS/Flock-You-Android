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

    override suspend fun get(id: String): Detection? = current().get(id)

    override suspend fun update(detection: Detection): Boolean = current().update(detection)

    override suspend fun delete(detection: Detection): Boolean = current().delete(detection)
}
