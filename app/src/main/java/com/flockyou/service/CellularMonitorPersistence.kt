package com.flockyou.service

import android.telephony.*
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import com.flockyou.service.CellularMonitor.CellularEvent
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.CellularMonitor.SeenCellTower
import com.flockyou.service.CellularMonitor.TrustedCellInfo
import kotlinx.coroutines.*
import org.json.JSONArray

// Persistence helpers and entity conversion of CellularMonitor.

/**
 * Save a seen cell tower to the database.
 */
internal fun CellularMonitor.persistSeenCellTower(tower: SeenCellTower) {
    // Skip persistence in ephemeral mode
    if (!persistenceAllowed) return

    persistenceScope.launch {
        try {
            cellularDao.insertSeenCellTower(seenCellTowerToEntity(tower, storeLocation))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist seen cell tower", e)
        }
    }
}

/**
 * Save a trusted cell to the database.
 */
internal fun CellularMonitor.persistTrustedCell(cellId: String, info: TrustedCellInfo) {
    // Skip persistence in ephemeral mode
    if (!persistenceAllowed) return

    persistenceScope.launch {
        try {
            // The saved table is not in memory (its load failed, timed out or is still
            // running): [info] holds only this session's sightings, and writing it would
            // replace the saved row of a cell seen for weeks with a count of 1. The saved row
            // stays; the live sightings are added to it when the load is retried
            // (CellTrust.merge).
            if (!isDataLoaded && cellularDao.getTrustedCell(cellId) != null) return@launch
            cellularDao.insertTrustedCell(trustedCellInfoToEntity(cellId, info))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist trusted cell", e)
        }
    }
}

/** Remove one trusted-cell row (a pruned record, or a row adopted under the current key). */
internal fun CellularMonitor.deletePersistedTrustedCell(key: String) {
    if (!persistenceAllowed) return
    persistenceScope.launch {
        try {
            cellularDao.deleteTrustedCell(key)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete trusted cell", e)
        }
    }
}

/** Remove one seen-tower row (pruned from the bounded table). */
internal fun CellularMonitor.deletePersistedSeenCellTower(cellId: String) {
    if (!persistenceAllowed) return
    persistenceScope.launch {
        try {
            cellularDao.deleteSeenCellTower(cellId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete seen cell tower", e)
        }
    }
}

/**
 * Save a cellular event to the database.
 */
internal fun CellularMonitor.persistCellularEvent(event: CellularEvent) {
    // Skip persistence in ephemeral mode
    if (!persistenceAllowed) return

    persistenceScope.launch {
        try {
            cellularDao.insertCellularEvent(cellularEventToEntity(event, storeLocation))
            // Keep the newest maxPersistedEvents rows (the in-memory list stays at
            // maxEventHistory); DataRetentionWorker also prunes them by age
            val count = cellularDao.getCellularEventCount()
            if (count > maxPersistedEvents) {
                cellularDao.trimCellularEvents(maxPersistedEvents)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist cellular event", e)
        }
    }
}

/**
 * Row of a seen tower. The position is the user's when the tower last served the phone; it is
 * written only when [storeLocation] (the "store location with detections" setting) allows it.
 * Nothing in the analysis reads the stored tower position, it is only shown.
 */
internal fun seenCellTowerToEntity(tower: SeenCellTower, storeLocation: Boolean): SeenCellTowerEntity {
    return SeenCellTowerEntity(
        cellId = tower.cellId,
        lac = tower.lac,
        tac = tower.tac,
        mcc = tower.mcc,
        mnc = tower.mnc,
        operator = tower.operator,
        networkType = tower.networkType,
        networkGeneration = tower.networkGeneration,
        firstSeen = tower.firstSeen,
        lastSeen = tower.lastSeen,
        seenCount = tower.seenCount,
        minSignal = tower.minSignal,
        maxSignal = tower.maxSignal,
        lastSignal = tower.lastSignal,
        latitude = tower.latitude.takeIf { storeLocation },
        longitude = tower.longitude.takeIf { storeLocation },
        isTrusted = tower.isTrusted
    )
}

internal fun CellularMonitor.entityToSeenCellTower(entity: SeenCellTowerEntity): SeenCellTower = seenCellTowerFromEntity(entity)

internal fun seenCellTowerFromEntity(entity: SeenCellTowerEntity): SeenCellTower {
    return SeenCellTower(
        cellId = entity.cellId,
        lac = entity.lac,
        tac = entity.tac,
        mcc = entity.mcc,
        mnc = entity.mnc,
        operator = entity.operator,
        networkType = entity.networkType,
        networkGeneration = entity.networkGeneration,
        firstSeen = entity.firstSeen,
        lastSeen = entity.lastSeen,
        seenCount = entity.seenCount,
        minSignal = entity.minSignal,
        maxSignal = entity.maxSignal,
        lastSignal = entity.lastSignal,
        latitude = entity.latitude,
        longitude = entity.longitude,
        isTrusted = entity.isTrusted
    )
}

/**
 * The locations of a trusted cell are stored whatever the "store location with detections"
 * setting says: they are the learned baseline behind isInFamiliarArea() and
 * countNearbyTrustedCells(). Without them an unknown cell at a familiar place would not be
 * scored as such after a restart (UNKNOWN_CELL_FAMILIAR_AREA) until the phone has again been
 * served, with a fix, by two trusted cells there. Do not drop them without a documented decision.
 */
private fun CellularMonitor.trustedCellInfoToEntity(cellId: String, info: TrustedCellInfo): TrustedCellEntity {
    val locationsJson = JSONArray().apply {
        info.locations.forEach { (lat, lon) ->
            put(JSONArray().apply {
                put(lat)
                put(lon)
            })
        }
    }.toString()

    return TrustedCellEntity(
        cellId = cellId,
        seenCount = info.seenCount,
        firstSeen = info.firstSeen,
        lastSeen = info.lastSeen,
        locationsJson = locationsJson,
        operator = info.operator,
        networkType = info.networkType
    )
}

internal fun CellularMonitor.entityToTrustedCellInfo(entity: TrustedCellEntity): TrustedCellInfo {
    val locations = mutableListOf<Pair<Double, Double>>()
    try {
        val jsonArray = JSONArray(entity.locationsJson)
        for (i in 0 until jsonArray.length()) {
            val locArray = jsonArray.getJSONArray(i)
            locations.add(Pair(locArray.getDouble(0), locArray.getDouble(1)))
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to parse locations JSON", e)
    }

    return TrustedCellInfo(
        cellId = entity.cellId,
        seenCount = entity.seenCount,
        firstSeen = entity.firstSeen,
        lastSeen = entity.lastSeen,
        locations = locations,
        operator = entity.operator,
        networkType = entity.networkType
    )
}

/**
 * Row of a timeline event. The user's position is written only when [storeLocation] (the
 * "store location with detections" setting) allows it; the restored timeline is display only.
 */
internal fun cellularEventToEntity(event: CellularEvent, storeLocation: Boolean): CellularEventEntity {
    return CellularEventEntity(
        id = event.id,
        timestamp = event.timestamp,
        eventType = event.type.name,
        title = event.title,
        description = event.description,
        cellId = event.cellId,
        networkType = event.networkType,
        signalStrength = event.signalStrength,
        isAnomaly = event.isAnomaly,
        threatLevel = event.threatLevel.name,
        latitude = event.latitude.takeIf { storeLocation },
        longitude = event.longitude.takeIf { storeLocation }
    )
}

internal fun CellularMonitor.entityToCellularEvent(entity: CellularEventEntity): CellularEvent = cellularEventFromEntity(entity)

internal fun cellularEventFromEntity(entity: CellularEventEntity): CellularEvent {
    // A type name this build does not know (newer build, renamed value) falls back to a
    // neutral handoff instead of failing the whole load
    val eventType = CellularEventType.entries.firstOrNull { it.name == entity.eventType }
        ?: CellularEventType.CELL_HANDOFF

    val threatLevel = ThreatLevel.entries.firstOrNull { it.name == entity.threatLevel } ?: ThreatLevel.INFO

    return CellularEvent(
        id = entity.id,
        timestamp = entity.timestamp,
        type = eventType,
        title = entity.title,
        description = entity.description,
        cellId = entity.cellId,
        networkType = entity.networkType,
        signalStrength = entity.signalStrength,
        isAnomaly = entity.isAnomaly,
        threatLevel = threatLevel,
        latitude = entity.latitude,
        longitude = entity.longitude
    )
}

/**
 * Read the persisted baseline into memory. Runs on the persistence scope before the first
 * serving cell is evaluated (CellularMonitor.loadPersistedData).
 */
internal suspend fun CellularMonitor.loadBaselineFromDatabase() {
    Log.d(TAG, "Loading persisted cellular data...")

    // Trusted cells first: they decide whether the serving cell is known
    // Rows written before trust was keyed by the full cell identity hold a bare cell ID. They
    // cannot say which PLMN / area / radio type was trusted, so they grant nothing: skipped
    // here and removed from the table.
    // Rows of the previous key format (no PCI / channel number) are kept aside and adopted
    // by the first sighting of their cell (CellularMonitorTrust.kt).
    val allTrusted = cellularDao.getAllTrustedCellsSnapshot()
    val trustedEntities = allTrusted.filter { CellTrust.isCurrentKey(it.cellId) }
    allTrusted.filter { CellTrust.isLegacyKey(it.cellId) }.forEach { entity ->
        legacyTrustedCells.putIfAbsent(entity.cellId, entityToTrustedCellInfo(entity))
    }
    val legacyEntities = allTrusted.filter { !it.cellId.startsWith(CellTrust.KEY_FAMILY_PREFIX) }
    if (legacyEntities.isNotEmpty() && persistenceAllowed) {
        try {
            cellularDao.deleteTrustedCellsWithoutKeyPrefix(CellTrust.KEY_FAMILY_PREFIX)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove trusted cells stored under the old key", e)
        }
    }
    trustedEntities.forEach { entity ->
        // A cell may already be in memory when a load is retried after a failed one:
        // merge instead of overwriting the fresh sighting.
        trustedCells.merge(entity.cellId, entityToTrustedCellInfo(entity)) { live, persisted ->
            CellTrust.merge(live, persisted)
        }
    }

    // Seen cell towers; a tower already seen in this process keeps its live record
    val seenTowers = cellularDao.getAllSeenCellTowersSnapshot()
    seenTowers.forEach { entity ->
        seenCellTowerMap.putIfAbsent(entity.cellId, entityToSeenCellTower(entity))
    }
    _seenCellTowers.value = seenCellTowerMap.values.toList().sortedByDescending { it.lastSeen }

    // Cellular events (most recent 200), keeping anything already recorded this session
    // (e.g. MONITORING_STARTED)
    val events = cellularDao.getRecentCellularEventsSnapshot(maxEventHistory)
    val liveEvents = eventHistory.toList()
    val liveIds = liveEvents.map { it.id }.toSet()
    val merged = (liveEvents + events.map { entityToCellularEvent(it) }.filter { it.id !in liveIds })
        .sortedByDescending { it.timestamp }
        .take(maxEventHistory)
    eventHistory.clear()
    eventHistory.addAll(merged)
    publishEventHistory()

    // Anomaly list: rebuilt from the stored cellular detections
    val restored = try {
        val since = System.currentTimeMillis() - CellularAnomalyRestore.MAX_AGE_MS
        CellularAnomalyRestore.fromDetections(
            // Both types a cellular anomaly row can have (observation rows are CELLULAR_ANOMALY)
            com.flockyou.detection.ObservationDeviceTypes.cellularRowTypes.flatMap { type ->
                database.detectionDao().getRecentDetectionsByType(type.name, since)
            },
            merged
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not rebuild the anomaly list from stored detections", e)
        emptyList()
    }
    restoreAnomalies(restored)

    isDataLoaded = true
    Log.d(TAG, "Loaded ${seenTowers.size} seen towers, ${trustedEntities.size} trusted cells, " +
        "${events.size} events, ${restored.size} anomalies")
}
