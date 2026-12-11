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
 * Persist all current in-memory data to the database.
 * Called when transitioning from ephemeral to normal mode.
 */
internal fun CellularMonitor.persistAllCurrentData() {
    if (ephemeralModeEnabled) return

    persistenceScope.launch {
        try {
            // Persist all seen cell towers
            seenCellTowerMap.values.forEach { tower ->
                cellularDao.insertSeenCellTower(seenCellTowerToEntity(tower))
            }

            // Persist all trusted cells
            trustedCells.forEach { (cellId, info) ->
                cellularDao.insertTrustedCell(trustedCellInfoToEntity(cellId, info))
            }

            // Persist recent events
            eventHistory.forEach { event ->
                cellularDao.insertCellularEvent(cellularEventToEntity(event))
            }

            Log.d(TAG, "Persisted ${seenCellTowerMap.size} towers, ${trustedCells.size} trusted cells, ${eventHistory.size} events")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist current cellular data", e)
        }
    }
}

/**
 * Save a seen cell tower to the database.
 */
internal fun CellularMonitor.persistSeenCellTower(tower: SeenCellTower) {
    // Skip persistence in ephemeral mode
    if (ephemeralModeEnabled) return

    persistenceScope.launch {
        try {
            cellularDao.insertSeenCellTower(seenCellTowerToEntity(tower))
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
    if (ephemeralModeEnabled) return

    persistenceScope.launch {
        try {
            cellularDao.insertTrustedCell(trustedCellInfoToEntity(cellId, info))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist trusted cell", e)
        }
    }
}

/**
 * Save a cellular event to the database.
 */
internal fun CellularMonitor.persistCellularEvent(event: CellularEvent) {
    // Skip persistence in ephemeral mode
    if (ephemeralModeEnabled) return

    persistenceScope.launch {
        try {
            cellularDao.insertCellularEvent(cellularEventToEntity(event))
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

private fun CellularMonitor.seenCellTowerToEntity(tower: SeenCellTower): SeenCellTowerEntity {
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
        latitude = tower.latitude,
        longitude = tower.longitude,
        isTrusted = tower.isTrusted
    )
}

internal fun CellularMonitor.entityToSeenCellTower(entity: SeenCellTowerEntity): SeenCellTower {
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

private fun CellularMonitor.cellularEventToEntity(event: CellularEvent): CellularEventEntity {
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
        latitude = event.latitude,
        longitude = event.longitude
    )
}

internal fun CellularMonitor.entityToCellularEvent(entity: CellularEventEntity): CellularEvent {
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
    val trustedEntities = cellularDao.getAllTrustedCellsSnapshot()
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
            database.detectionDao().getRecentDetectionsByType(DeviceType.STINGRAY_IMSI.name, since),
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
