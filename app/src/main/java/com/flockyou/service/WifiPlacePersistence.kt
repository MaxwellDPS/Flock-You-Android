package com.flockyou.service

import android.util.Log
import com.flockyou.data.repository.WifiPlaceSightingEntity
import com.flockyou.data.repository.WifiPlaceSightingRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps [WifiPlaceMemory] (where each access point has been heard) in the encrypted database,
 * so the following-network detection of [RogueWifiMonitor] survives a restart and can compare
 * places days apart. Table and privacy rules: `data/repository/WifiPlaceSighting.kt`.
 *
 * One lock serialises reads, writes and the delete, so a write that was being prepared when
 * the history is cleared cannot land after the delete.
 */
internal class WifiPlaceStore(
    private val memory: WifiPlaceMemory,
    private val repository: WifiPlaceSightingRepository,
    /**
     * Marker file of the one-time purge of places stored by earlier versions; null = no purge
     * (tests). See [purgeLegacyPlacesOnce].
     */
    private val legacyPurgeMarker: java.io.File? = null
) {
    private val mutex = Mutex()
    private var lastLimitCheck = 0L

    /**
     * Load the stored places of [bssids] that are not in memory yet, then write what is new.
     *
     * @param oldestKept places last seen before this are neither loaded nor kept (retention)
     * @param mayStore read under the lock: storage may have been switched off meanwhile
     * @return false when nothing was read or written
     */
    suspend fun sync(bssids: Collection<String>, now: Long, oldestKept: Long, mayStore: () -> Boolean): Boolean =
        mutex.withLock {
            if (!mayStore()) return@withLock false
            purgeLegacyPlacesOnce()

            val toLoad = memory.unhydrated(bssids)
            if (toLoad.isNotEmpty()) {
                val stored = repository.forBssids(toLoad)
                    .filter { it.lastSeen >= oldestKept }
                    .map {
                        WifiPlaceMemory.StoredPlace(
                            rowId = it.id, bssid = it.bssid, latitude = it.latitude, longitude = it.longitude,
                            firstSeen = it.firstSeen, lastSeen = it.lastSeen,
                            sightingCount = it.sightingCount, lastRssi = it.lastRssi,
                            accuracyM = it.accuracyM?.toFloat()
                        )
                    }
                memory.hydrate(toLoad, stored)
            }

            val pending = memory.pendingWrites()
            if (pending.inserts.isNotEmpty()) {
                val ids = repository.insert(
                    pending.inserts.map {
                        WifiPlaceSightingEntity(
                            bssid = it.row.bssid, latitude = it.row.latitude, longitude = it.row.longitude,
                            firstSeen = it.row.firstSeen, lastSeen = it.row.lastSeen,
                            sightingCount = it.row.sightingCount, lastRssi = it.row.lastRssi,
                            accuracyM = it.row.accuracyM?.toDouble()
                        )
                    }
                )
                pending.inserts.zip(ids).forEach { (write, id) -> memory.markStored(write.place, id, write.row.lastSeen) }
            }
            for (write in pending.updates) {
                val kept = repository.touch(
                    write.row.rowId, write.row.lastSeen, write.row.sightingCount, write.row.lastRssi,
                    write.row.accuracyM?.toDouble()
                )
                if (kept) memory.markStored(write.place, write.row.rowId, write.row.lastSeen) else memory.markRowMissing(write.place)
            }

            if (now - lastLimitCheck >= LIMIT_CHECK_INTERVAL_MS || now < lastLimitCheck) {
                lastLimitCheck = now
                repository.enforceLimits(oldestKept)
            }
            true
        }

    /**
     * Delete, once, every place stored before this version (drive audit 2026-12-20). Earlier
     * versions stored places from fixes with a kilometre of error and from fixes taken well
     * before the scan while the phone moved; one such place made a home router "follow" the
     * user for days (94 CRITICAL rows). Their accuracy was never kept, so the bad ones cannot
     * be told from the good ones: all go. Runs before anything is loaded, under the lock.
     * What is lost: following evidence older than the upgrade; a network that really follows
     * builds it again from the next sightings. A marker file in filesDir records that the
     * purge ran (the nuke wipes both, so a purge after it deletes nothing that is left).
     * A marker that cannot be written makes the purge run again at the next start; nothing
     * worse.
     */
    /** Set once the purge ran or was found done in this process (read and written under the lock). */
    private var legacyPurgeChecked = false

    private suspend fun purgeLegacyPlacesOnce() {
        if (legacyPurgeChecked) return
        val marker = legacyPurgeMarker ?: return
        if (marker.exists()) {
            legacyPurgeChecked = true
            return
        }
        repository.deleteAll()
        legacyPurgeChecked = true
        try {
            marker.parentFile?.mkdirs()
            marker.createNewFile()
        } catch (e: Exception) {
            Log.w(TAG, "Could not record the WiFi place purge: ${e.message}")
        }
    }

    /** Forget every place, in memory and (when [rows] is true) in the database. */
    suspend fun deleteAll(rows: Boolean) = mutex.withLock {
        memory.clear()
        if (rows) repository.deleteAll()
    }

    companion object {
        const val LIMIT_CHECK_INTERVAL_MS = 60 * 60_000L

        /** Marker of [purgeLegacyPlacesOnce]; bump the suffix to purge again after a format change. */
        const val LEGACY_PURGE_MARKER = "wifi_place_memory_purged_v2"
    }
}

private const val TAG = "WifiPlacePersistence"

/** Oldest place sighting kept: the user's retention period, at most 30 days. */
internal fun ScanningService.wifiPlaceRetentionMs(): Long =
    minOf(WifiPlaceSightingRepository.MAX_AGE_MS, currentPrivacySettings.retentionPeriod.hours * 3_600_000L)

/**
 * Whether place sightings may be written: not in memory-only storage (ephemeral mode, or the
 * database is unavailable) and only while the user lets locations be stored with detections.
 */
internal val ScanningService.wifiPlaceStorageAllowed: Boolean
    get() = !useEphemeralStorage && currentPrivacySettings.storeLocationWithDetections

/** Before a scan is processed: hand the monitor the current privacy state. */
internal fun ScanningService.prepareWifiPlaceMemory(monitor: RogueWifiMonitor) {
    monitor.placeStorageAllowed = wifiPlaceStorageAllowed
    monitor.placeRetentionMs = wifiPlaceRetentionMs()
}

/**
 * After a scan was processed: load the stored places of the access points just heard and
 * write the new ones. Does nothing in memory-only storage.
 */
internal fun ScanningService.syncWifiPlaceMemory(monitor: RogueWifiMonitor, results: List<android.net.wifi.ScanResult>) {
    if (!wifiPlaceStorageAllowed) return
    val bssids = results.mapNotNull { it.BSSID?.uppercase() }.distinct()
    if (bssids.isEmpty()) return
    val store = wifiPlaceStore(monitor)
    val now = System.currentTimeMillis()
    val oldestKept = now - wifiPlaceRetentionMs()
    serviceScope.launch {
        try {
            store.sync(bssids, now, oldestKept) { wifiPlaceStorageAllowed }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store WiFi place sightings", e)
        }
    }
}

/**
 * Before the signature handler rates vehicle-grade routers: load where they were heard on
 * earlier days. [syncWifiPlaceMemory] loads after the scan, which is too late for a router
 * passed on a freeway: it is often heard in one scan only. [networks] is name to address.
 */
internal suspend fun ScanningService.loadVehicleRouterPlaces(networks: List<Pair<String, String>>) {
    val monitor = rogueWifiMonitor ?: return
    if (!wifiPlaceStorageAllowed) return
    val bssids = networks.filter { (ssid, bssid) -> VehicleWifiRules.isVehicleRouterOnVendorMac(ssid, bssid) }
        .map { it.second.uppercase() }.distinct()
    if (monitor.placeMemory.unhydrated(bssids).isEmpty()) return
    val now = System.currentTimeMillis()
    try {
        wifiPlaceStore(monitor).sync(bssids, now, now - wifiPlaceRetentionMs()) { wifiPlaceStorageAllowed }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        // Without history the router keeps its first-pass level
        Log.e(TAG, "Failed to load vehicle router places", e)
    }
}

/** The store of [monitor]'s place memory; one per monitor instance. */
internal fun ScanningService.wifiPlaceStore(monitor: RogueWifiMonitor): WifiPlaceStore =
    monitor.placeStore ?: synchronized(monitor) {
        monitor.placeStore ?: WifiPlaceStore(
            monitor.placeMemory,
            wifiPlaceSightingRepository,
            java.io.File(applicationContext.filesDir, WifiPlaceStore.LEGACY_PURGE_MARKER)
        ).also { monitor.placeStore = it }
    }

/**
 * Forget where WiFi networks were heard: the monitor's memory, and the stored rows unless
 * [rows] is false or the database is gone. Part of every purge path (ServiceDataPurge.kt) and
 * of "clear history": there the UI process has deleted the rows already, but the rows are
 * deleted again here, under the store's lock, because a sync running between that delete and
 * this call can have written places observed before the clear back into the table.
 */
internal fun ScanningService.clearWifiPlaceSightings(rows: Boolean = true) {
    val deleteRows = rows && ScanningServiceState.isDatabaseAvailable.value
    val monitor = rogueWifiMonitor
    // Memory first and synchronously: the rows follow on the IO dispatcher
    monitor?.placeMemory?.clear()
    if (monitor == null && !deleteRows) return
    serviceScope.launch {
        try {
            if (monitor != null) {
                wifiPlaceStore(monitor).deleteAll(deleteRows)
            } else {
                wifiPlaceSightingRepository.deleteAll()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete stored WiFi place sightings", e)
        }
    }
}
