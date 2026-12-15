package com.flockyou.service

import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.repository.DetectionUpsertPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The sighting series of one detection, service side: recording into [DetectionSightingLog],
 * and the answer to MSG_REQUEST_SIGHTING_SERIES. Nothing here is stored on disk.
 */

private const val TAG = "ScanningService"

/**
 * Bundle form of a [SightingSeriesReply]: parallel primitive arrays, no class crosses the
 * process boundary by name. A missing position is NaN, a missing signal [NO_RSSI].
 */
internal object SightingSeriesWire {
    private const val KEY_TIMES = "sighting_times"
    private const val KEY_LATITUDES = "sighting_latitudes"
    private const val KEY_LONGITUDES = "sighting_longitudes"
    private const val KEY_RSSI = "sighting_rssi"
    private const val KEY_RECORDED = "sighting_recorded"
    private const val KEY_LOCATIONS_WITHHELD = "sighting_locations_withheld"
    private const val NO_RSSI = Int.MIN_VALUE

    fun toBundle(detectionId: String, reply: SightingSeriesReply): Bundle = Bundle().apply {
        val points = reply.points
        putString(ScanningServiceIpc.KEY_DETECTION_ID, detectionId)
        putLongArray(KEY_TIMES, LongArray(points.size) { points[it].timestamp })
        putDoubleArray(KEY_LATITUDES, DoubleArray(points.size) { points[it].latitude ?: Double.NaN })
        putDoubleArray(KEY_LONGITUDES, DoubleArray(points.size) { points[it].longitude ?: Double.NaN })
        putIntArray(KEY_RSSI, IntArray(points.size) { points[it].rssi ?: NO_RSSI })
        putInt(KEY_RECORDED, reply.recorded)
        putBoolean(KEY_LOCATIONS_WITHHELD, reply.locationsWithheld)
    }

    fun fromBundle(bundle: Bundle): SightingSeriesReply {
        val times = bundle.getLongArray(KEY_TIMES) ?: LongArray(0)
        val lats = bundle.getDoubleArray(KEY_LATITUDES)
        val lons = bundle.getDoubleArray(KEY_LONGITUDES)
        val rssi = bundle.getIntArray(KEY_RSSI)
        val points = List(times.size) { i ->
            val lat = lats?.getOrNull(i)?.takeUnless { it.isNaN() }
            val lon = lons?.getOrNull(i)?.takeUnless { it.isNaN() }
            SightingPoint(
                timestamp = times[i],
                latitude = if (lat != null && lon != null) lat else null,
                longitude = if (lat != null && lon != null) lon else null,
                rssi = rssi?.getOrNull(i)?.takeUnless { it == NO_RSSI }
            )
        }
        return SightingSeriesReply(
            points = points,
            recorded = bundle.getInt(KEY_RECORDED, points.size),
            locationsWithheld = bundle.getBoolean(KEY_LOCATIONS_WITHHELD, false)
        )
    }
}

/**
 * Record one sighting of the stored row [detectionId]. [sighting] is the sighting after the
 * privacy settings were applied (its position is already gone when positions are not stored).
 */
internal fun ScanningService.recordSightingOf(detectionId: String, sighting: Detection) {
    sightingLog.record(
        detectionId = detectionId,
        timestamp = DetectionUpsertPolicy.sightingTime(sighting),
        latitude = sighting.latitude,
        longitude = sighting.longitude,
        rssi = DetectionUpsertPolicy.measuredRssi(sighting)
    )
}

/**
 * Reply to MSG_REQUEST_SIGHTING_SERIES: what this process holds in memory about the sightings
 * of the detection. Always replies; an empty series when nothing is held (the service was
 * restarted since, or the memory was cleared), so the client can say so.
 *
 * Sources: the service's own per-row log, and the histories the following detection already
 * keeps for the same device (the tracker ledger for BLE trackers, the following-network
 * sightings for WiFi). The latter two hold the phone's position whatever the privacy setting
 * is, because following cannot be detected without it; those positions leave this process
 * only while "store location with detections" is on.
 */
internal fun ScanningService.sendSightingSeriesToClient(client: Messenger, detectionId: String) {
    serviceScope.launch {
        val reply = try {
            buildSightingSeries(detectionId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not build the sighting series: ${e.javaClass.simpleName}")
            SightingSeriesReply()
        }
        try {
            client.send(
                Message.obtain(null, ScanningServiceIpc.MSG_SIGHTING_SERIES).apply {
                    data = SightingSeriesWire.toBundle(detectionId, reply)
                }
            )
        } catch (e: RemoteException) {
            handleClientSendFailure(client, e, ScanningServiceIpc.MSG_SIGHTING_SERIES)
        }
    }
}

private suspend fun ScanningService.buildSightingSeries(detectionId: String): SightingSeriesReply {
    val detection = ephemeralRepository.getDetectionById(detectionId)
        ?: if (ScanningServiceState.isDatabaseAvailable.value && !useEphemeralStorage) repository.getDetectionById(detectionId) else null
    val sources = ArrayList<List<SightingPoint>>(2)
    sources.add(sightingLog.series(detectionId))
    // Only for a row that still exists: the device histories are keyed by address
    detection?.let { sources.add(followingHistoryOf(it)) }
    val merged = SightingSeries.merge(sources)
    val mayExposeLocation = currentPrivacySettings.storeLocationWithDetections
    val visible = if (mayExposeLocation) merged else SightingSeries.withoutLocations(merged)
    return SightingSeriesReply(
        points = SightingSeries.thin(visible, SightingSeries.MAX_REPLY_POINTS),
        recorded = merged.size,
        locationsWithheld = !mayExposeLocation && merged.any { it.hasLocation }
    )
}

/** What the following detection holds for the device of [detection]; empty when nothing. */
private fun ScanningService.followingHistoryOf(detection: Detection): List<SightingPoint> {
    val mac = detection.macAddress?.takeIf { it.isNotBlank() } ?: return emptyList()
    return when (detection.protocol) {
        DetectionProtocol.BLUETOOTH_LE ->
            bleDetectionHandler.trackerLedger.summary(mac)?.sightings.orEmpty().map {
                SightingPoint(it.timestamp, it.latitude, it.longitude, it.rssi.takeIf(DetectionUpsertPolicy::isMeasuredRssi))
            }
        DetectionProtocol.WIFI -> {
            val monitor = rogueWifiMonitor ?: return emptyList()
            val sightings = monitor.followingNetworks[mac]
                ?: monitor.followingNetworks[mac.uppercase()]
                ?: monitor.followingNetworks[mac.lowercase()]
                ?: return emptyList()
            // The monitor adds to the list under the same lock
            synchronized(sightings) { sightings.toList() }.map {
                // userLatitude / userLongitude: where the phone was, the same thing the row stores
                SightingPoint(it.timestamp, it.userLatitude, it.userLongitude, it.rssi.takeIf(DetectionUpsertPolicy::isMeasuredRssi))
            }
        }
        else -> emptyList()
    }
}
