package com.flockyou.service

import android.os.Message
import android.util.Log
import kotlinx.coroutines.flow.first
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Service-side handlers for the per-detection IPC commands, kept out of ScanningService.kt
 * for file-size management.
 *
 * - MSG_ADD_EPHEMERAL_DETECTION: a detection made in the UI process (Flipper Zero) joins the
 *   in-memory list
 * - MSG_UPDATE_EPHEMERAL_DETECTION / MSG_DELETE_EPHEMERAL_DETECTION: the in-memory detection
 *   list lives in the service process, so the UI cannot edit it directly.
 * - MSG_LEARN_DEVICE_SIGNATURE: learned signatures are matched in the service process.
 */

private const val TAG = "ScanningService"

/**
 * @return true when [msg] was one of the commands handled here.
 */
internal fun ScanningService.handleDetectionIpcMessage(msg: Message): Boolean {
    // Read everything out of the Message now: it is recycled once handleMessage() returns.
    val data = msg.data
    return when (msg.what) {
        ScanningServiceIpc.MSG_CLEAR_WIFI_RF_ANOMALIES -> {
            clearWifiRfAnomalies()
            true
        }
        ScanningServiceIpc.MSG_UPDATE_EPHEMERAL_DETECTION -> {
            val json = data?.getString(ScanningServiceIpc.KEY_DETECTION_JSON)
            val detection = try {
                json?.let { ScanningServiceIpc.gson.fromJson(it, Detection::class.java) }
            } catch (e: Exception) {
                Log.e(TAG, "Malformed detection in MSG_UPDATE_EPHEMERAL_DETECTION", e)
                null
            }
            if (detection != null) {
                launchDetectionCommand("update ephemeral detection") {
                    ephemeralRepository.updateDetection(detection)
                    broadcastEphemeralDetections(force = true)
                    broadcastDetectionRefresh()
                }
            }
            true
        }
        ScanningServiceIpc.MSG_ADD_EPHEMERAL_DETECTION -> {
            val json = data?.getString(ScanningServiceIpc.KEY_DETECTION_JSON)
            val detection = try {
                json?.let { ScanningServiceIpc.gson.fromJson(it, Detection::class.java) }
            } catch (e: Exception) {
                Log.e(TAG, "Malformed detection in MSG_ADD_EPHEMERAL_DETECTION", e)
                null
            }
            if (detection != null) {
                launchDetectionCommand("add ephemeral detection") {
                    addForwardedEphemeralDetection(detection)
                }
            }
            true
        }
        ScanningServiceIpc.MSG_DELETE_EPHEMERAL_DETECTION -> {
            val id = data?.getString(ScanningServiceIpc.KEY_DETECTION_ID)
            if (!id.isNullOrEmpty()) {
                launchDetectionCommand("delete ephemeral detection") {
                    ephemeralRepository.getDetectionById(id)?.let { ephemeralRepository.deleteDetection(it) }
                    enrichedDataCache.remove(id)
                    broadcastEphemeralDetections(force = true)
                    broadcastDetectionRefresh()
                }
            }
            true
        }
        ScanningServiceIpc.MSG_LEARN_DEVICE_SIGNATURE -> {
            val id = data?.getString(ScanningServiceIpc.KEY_DETECTION_ID)
            if (!id.isNullOrEmpty()) {
                launchDetectionCommand("learn device signature") { learnSignatureFromDetection(id) }
            }
            true
        }
        else -> false
    }
}

private fun ScanningService.launchDetectionCommand(what: String, block: suspend () -> Unit) {
    serviceScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to $what", e)
        }
    }
}

/**
 * Learn a signature from a stored detection (in-memory list first, then the database).
 * Only BLE and WiFi detections carry something a signature can be built from.
 */
private suspend fun ScanningService.learnSignatureFromDetection(detectionId: String) {
    val detection = ephemeralRepository.getDetectionById(detectionId)
        ?: if (ScanningServiceState.isDatabaseAvailable.value) repository.getDetectionById(detectionId) else null
    if (detection == null) {
        Log.w(TAG, "Cannot learn signature: detection $detectionId not found")
        return
    }
    val mac = detection.macAddress
    if (mac.isNullOrBlank()) {
        Log.w(TAG, "Cannot learn signature: detection $detectionId has no MAC address")
        return
    }
    when (detection.protocol) {
        DetectionProtocol.WIFI -> learnedSignatureHandler.learnWifiSignature(
            bssid = mac,
            ssid = detection.ssid,
            notes = detection.userNote
        )
        DetectionProtocol.BLUETOOTH_LE -> learnedSignatureHandler.learnBleSignature(
            macAddress = mac,
            deviceName = detection.deviceName,
            serviceUuids = detection.serviceUuids
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList(),
            // The stored detection keeps the manufacturer name, not the numeric company IDs
            manufacturerIds = emptyList(),
            notes = detection.userNote
        )
        else -> Log.w(TAG, "Cannot learn signature for ${detection.protocol} detection $detectionId")
    }
}


/**
 * A detection made in the UI process (Flipper Zero, TPMS, test mode) joins the in-memory list.
 *
 * Memory only, and only in ephemeral mode: never a way to put a row into the database. The
 * stored setting is read here, because this process's copy is only kept current while it is
 * scanning. Idempotent per id: the same detection sent again (changed, or re-sent after a
 * reconnect) replaces what was observed and keeps what the user did to the row here (note,
 * review, false-positive marking); it does not count as another sighting.
 */
internal suspend fun ScanningService.addForwardedEphemeralDetection(detection: Detection) {
    val ephemeral = try {
        privacySettingsRepository.settings.first().ephemeralModeEnabled
    } catch (e: Exception) {
        false
    }
    if (!ephemeral) return
    val existing = ephemeralRepository.getDetectionById(detection.id)
    if (existing == null) {
        ephemeralRepository.insertDetection(detection)
    } else {
        ephemeralRepository.updateDetection(mergeForwardedSighting(existing, detection))
    }
    broadcastEphemeralDetections(force = true)
}

/** [incoming]'s observation on top of [existing]: the user's edits of the row are kept. */
internal fun mergeForwardedSighting(existing: Detection, incoming: Detection): Detection = existing.copy(
    lastSeenTimestamp = incoming.lastSeenTimestamp,
    seenCount = incoming.seenCount,
    rssi = incoming.rssi,
    signalStrength = incoming.signalStrength,
    threatLevel = incoming.threatLevel,
    threatScore = incoming.threatScore,
    isActive = incoming.isActive,
    latitude = incoming.latitude,
    longitude = incoming.longitude,
    matchedPatterns = incoming.matchedPatterns,
    rawData = incoming.rawData
)
