package com.flockyou.service

import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.UpsertResult

/** A device that stays in range is seen again every few seconds; its readings are rewritten this often. */
internal const val READINGS_REFRESH_MS = 60_000L

/**
 * Write the cached readings of a stored detection to the encrypted database, where the UI process
 * and later runs find them. Never in ephemeral mode, or while the database is unavailable.
 *
 * @param refresh the row was only seen again: skipped when its readings were written recently
 */
internal suspend fun ScanningService.persistReadings(detectionId: String, refresh: Boolean = false) {
    if (useEphemeralStorage) return
    enrichedDataCache.persist(detectionId, minIntervalMs = if (refresh) READINGS_REFRESH_MS else 0L)
}

/**
 * Keep the readings of one sighting under the id of the row it was stored in. That is an existing
 * row's id when the sighting was merged, so readings cached under the sighting's own id are moved.
 */
internal suspend fun ScanningService.keepReadings(
    sightingId: String,
    stored: Detection,
    outcome: UpsertResult.Outcome,
    readings: EnrichedDetectorData?
) {
    val incoming = readings ?: if (sightingId != stored.id) enrichedDataCache.get(sightingId) else null
    val seenAgain = outcome == UpsertResult.Outcome.SEEN_AGAIN
    if (incoming != null) {
        val current = when {
            !seenAgain -> null
            useEphemeralStorage -> enrichedDataCache.get(stored.id)
            else -> enrichedDataCache.load(stored.id)
        }
        if (replacesReadings(current, incoming)) enrichedDataCache.put(stored.id, incoming)
        if (sightingId != stored.id) enrichedDataCache.remove(sightingId)
    }
    persistReadings(stored.id, refresh = seenAgain)
}

/**
 * Whether the readings of a plain re-sighting replace the ones already kept. The row keeps the
 * level it was raised to, so it also keeps the evidence for it: readings of another detector stay,
 * and "follows you" is not replaced by a later sighting that no longer shows it. Pure.
 */
internal fun replacesReadings(current: EnrichedDetectorData?, incoming: EnrichedDetectorData): Boolean = when {
    current == null -> true
    current.javaClass != incoming.javaClass -> false
    current is EnrichedDetectorData.Ble && incoming is EnrichedDetectorData.Ble ->
        !(current.analysis.isFollowingUser && !incoming.analysis.isFollowingUser) &&
            !(current.analysis.isBleSpam && !incoming.analysis.isBleSpam)
    else -> true
}
