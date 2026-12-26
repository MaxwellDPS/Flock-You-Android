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
 * - MSG_LEARN_DEVICE_SIGNATURE / MSG_REMOVE_LEARNED_SIGNATURE: learned signatures are matched in
 *   the service process.
 * - MSG_ADSB_REQUEST_USB_PERMISSION: the aircraft receiver's USB stick is opened by the
 *   service, so the permission dialog is asked for there (AdsbSubsystem.kt).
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
        ScanningServiceIpc.MSG_ADSB_REQUEST_USB_PERMISSION -> {
            requestAdsbUsbPermission()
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
                    // Only what the user can edit is taken from the client's copy: that copy is
                    // behind this process's row by the push window or more
                    val current = ephemeralRepository.getDetectionById(detection.id)
                    if (current != null) ephemeralRepository.updateDetection(mergeUserEdit(current, detection))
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
        ScanningServiceIpc.MSG_INGEST_FLIPPER_DETECTION -> {
            // A Flipper Zero detection takes the service's own detection path (FlipperIngest.kt)
            handleFlipperIngestMessage(msg)
            true
        }
        ScanningServiceIpc.MSG_DELETE_EPHEMERAL_DETECTION -> {
            val id = data?.getString(ScanningServiceIpc.KEY_DETECTION_ID)
            if (!id.isNullOrEmpty()) {
                launchDetectionCommand("delete ephemeral detection") {
                    ephemeralRepository.getDetectionById(id)?.let { ephemeralRepository.deleteDetection(it) }
                    enrichedDataCache.remove(id)
                    sightingLog.forget(id)
                    broadcastEphemeralDetections(force = true)
                    broadcastDetectionRefresh()
                }
            }
            true
        }
        ScanningServiceIpc.MSG_REQUEST_EPHEMERAL_SNAPSHOT -> {
            syncEphemeralDetectionsFor(data)
            true
        }
        ScanningServiceIpc.MSG_CLIENT_VISIBILITY -> {
            // Becoming visible is the client's MSG_REQUEST_STATE, which also brings it up to date
            val client = msg.replyTo
            if (client != null && data?.getBoolean(ScanningServiceIpc.KEY_CLIENT_VISIBLE, true) == false) {
                markIpcClientHidden(client)
            }
            true
        }
        ScanningServiceIpc.MSG_REQUEST_SIGHTING_SERIES -> {
            val client = msg.replyTo
            val id = data?.getString(ScanningServiceIpc.KEY_DETECTION_ID)
            if (client != null && !id.isNullOrEmpty()) sendSightingSeriesToClient(client, id)
            true
        }
        ScanningServiceIpc.MSG_LEARN_DEVICE_SIGNATURE -> {
            val id = data?.getString(ScanningServiceIpc.KEY_DETECTION_ID)
            if (!id.isNullOrEmpty()) {
                launchDetectionCommand("learn device signature") { learnSignatureFromDetection(id) }
            }
            true
        }
        ScanningServiceIpc.MSG_REMOVE_LEARNED_SIGNATURE -> {
            val id = data?.getString(ScanningServiceIpc.KEY_SIGNATURE_ID)
            if (!id.isNullOrEmpty()) {
                launchDetectionCommand("remove learned signature") {
                    syncLearnedDevicesMode()
                    learnedSignatureHandler.removeSignature(id)
                    broadcastServiceFlags()
                }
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
 *
 * In ephemeral mode the device is learned for the session: in memory only, never on disk. The stored
 * setting is read here, because this process's copy is only kept current while it is scanning; when
 * it cannot be read nothing is learned.
 */
private suspend fun ScanningService.learnSignatureFromDetection(detectionId: String) {
    if (!syncLearnedDevicesMode()) {
        Log.w(TAG, "Signature not learned: the privacy settings cannot be read")
        return
    }
    val detection = ephemeralRepository.getDetectionById(detectionId)
        ?: if (ScanningServiceState.isDatabaseAvailable.value) repository.getDetectionById(detectionId) else null
    if (detection == null) {
        Log.w(TAG, "Cannot learn signature: detection $detectionId not found")
        return
    }
    // Some rows keep a key of their own in this column: that is no device to recognise
    val mac = com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(detection.macAddress)
    if (mac == null) {
        Log.w(TAG, "Cannot learn signature: detection $detectionId has no device address")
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
    broadcastServiceFlags()
}

/** Gives the learned-device list the stored ephemeral setting. False when it cannot be read. */
private suspend fun ScanningService.syncLearnedDevicesMode(): Boolean = try {
    learnedSignatureHandler.setEphemeralMode(privacySettingsRepository.settings.first().ephemeralModeEnabled)
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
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

/**
 * The user's edit of a row on top of the row as it is stored now. A client edits its copy of
 * the row and sends it back whole; taking the whole copy put an older level, seen count and
 * last-seen time back over a row that was raised or seen again in the meantime, and the next
 * sighting then alerted a second time. Only the fields a user edit can change are taken from
 * [edited]: the false-positive / review marking, the confirmation and the note.
 */
internal fun mergeUserEdit(existing: Detection, edited: Detection): Detection = existing.copy(
    fpScore = edited.fpScore,
    fpReason = edited.fpReason,
    fpCategory = edited.fpCategory,
    analyzedAt = edited.analyzedAt,
    llmAnalyzed = edited.llmAnalyzed,
    userNote = edited.userNote,
    confirmedThreat = edited.confirmedThreat
)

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
