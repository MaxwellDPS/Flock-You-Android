package com.flockyou.service

import android.content.Intent
import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Flipper Zero detections, run through the scanning service's detection processing.
 *
 * The Flipper link (USB / Bluetooth transport, scan loops, active probes) lives in the main
 * process: its UI drives it directly. What it finds used to be written to the database from
 * there, past everything a detection of any other source goes through. A detection made from
 * Flipper data is now sent here (MSG_INGEST_FLIPPER_DETECTION) and takes the same path as a
 * detection of the phone's own radios: pattern toggles and rule categories, score
 * reconciliation, location tagging and the location privacy switch, the false-positive
 * pre-check, the store that is in use (database or memory), cross-domain correlation, place
 * baseline, alerting, the analysis queue and the automation broadcasts.
 *
 * The reply (MSG_FLIPPER_DETECTION_RESULT) says what happened, so the sender can keep the
 * stored row's id (TPMS analysis, probe evidence) and can store the detection itself when
 * this service is not scanning (see `FlipperDetectionIngest` in the main process).
 */
object FlipperIngestWire {
    const val KEY_REQUEST_ID = "flipper_ingest_request_id"
    const val KEY_STATUS = "flipper_ingest_status"
    const val KEY_STORED_ID = "flipper_ingest_stored_id"
    const val KEY_IS_NEW = "flipper_ingest_is_new"

    /** Processed (new row or a re-sighting); KEY_STORED_ID is the row's id when one is found under its address. */
    const val STATUS_STORED = 1
    /** A pattern toggle or rule category the user switched off covers it: nothing stored. */
    const val STATUS_SUPPRESSED = 2
    /** The service is not scanning: its settings are not current, the sender decides. */
    const val STATUS_NOT_SCANNING = 3
    /** The request could not be read or processing threw: the sender decides. */
    const val STATUS_FAILED = 4
}

/** The reply to one ingest request, read out of the IPC bundle. */
data class FlipperIngestReply(val status: Int, val storedId: String?, val isNew: Boolean)

private const val TAG = "FlipperIngest"

/** What the service does with a Flipper detection, given its own state. Pure, for tests. */
internal enum class FlipperIngestDecision { PROCESS, SUPPRESSED, NOT_SCANNING }

/**
 * The decision before any processing. The gate is the one every detection passes
 * ([DetectionSettingsGate.allows]); it is asked here as well as inside handleDetection so the
 * sender is told "suppressed" and does not mistake a toggled-off pattern for a failure.
 */
internal fun flipperIngestDecision(
    detection: Detection,
    scanning: Boolean,
    settings: DetectionSettings,
    rules: com.flockyou.data.RuleSettingsRepository.RuleSettings?
): FlipperIngestDecision = when {
    !scanning -> FlipperIngestDecision.NOT_SCANNING
    !DetectionSettingsGate.allows(detection, settings, rules) -> FlipperIngestDecision.SUPPRESSED
    else -> FlipperIngestDecision.PROCESS
}

/**
 * [detection] tagged with the service's current fix when it carries none. The Flipper link has
 * no location source of its own (its detections always arrived without coordinates). Whether a
 * location may be stored at all is decided later by the privacy settings (applyPrivacySettings).
 * Pure, for tests.
 */
internal fun withServiceLocation(detection: Detection, latitude: Double?, longitude: Double?): Detection =
    if (detection.latitude != null || detection.longitude != null || latitude == null || longitude == null) detection
    else detection.copy(latitude = latitude, longitude = longitude)

/** MSG_INGEST_FLIPPER_DETECTION. Reads the message now: it is recycled when the handler returns. */
internal fun ScanningService.handleFlipperIngestMessage(msg: Message) {
    val client: Messenger? = msg.replyTo
    val requestId = msg.data?.getString(FlipperIngestWire.KEY_REQUEST_ID)
    val json = msg.data?.getString(ScanningServiceIpc.KEY_DETECTION_JSON)
    val detection = try {
        json?.let { ScanningServiceIpc.gson.fromJson(it, Detection::class.java) }
    } catch (e: Exception) {
        Log.e(TAG, "Malformed detection in MSG_INGEST_FLIPPER_DETECTION", e)
        null
    }
    serviceScope.launch {
        val reply = if (detection == null) {
            FlipperIngestReply(FlipperIngestWire.STATUS_FAILED, null, false)
        } else {
            try {
                ingestFlipperDetection(detection)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Flipper detection ingest failed: ${e.message}", e)
                FlipperIngestReply(FlipperIngestWire.STATUS_FAILED, null, false)
            }
        }
        if (client != null && requestId != null) sendFlipperIngestReply(client, requestId, reply)
    }
}

internal suspend fun ScanningService.ingestFlipperDetection(detection: Detection): FlipperIngestReply {
    val decision = flipperIngestDecision(
        detection, ScanningServiceState.isScanning.value, currentDetectionSettings, UserRuleState.ruleSettings
    )
    when (decision) {
        FlipperIngestDecision.NOT_SCANNING ->
            return FlipperIngestReply(FlipperIngestWire.STATUS_NOT_SCANNING, null, false)
        FlipperIngestDecision.SUPPRESSED -> {
            // The decoded-signal toggle is off, so no row for this sighting. Transmitter
            // following has its own toggle and still needs to know where it was heard. With
            // that toggle off too, nothing is noted: positions are not kept for no use.
            val followingOn = com.flockyou.data.RfPattern.SUBGHZ_FOLLOWING in currentDetectionSettings.enabledRfPatterns
            val positioned = withServiceLocation(detection, currentLocation?.latitude, currentLocation?.longitude)
            if (followingOn) noteSubGhzIdentity(positioned)?.let { (identity, result) ->
                if (result.kind == SubGhzRecurrenceKind.FOLLOWING) {
                    applySubGhzRecurrence(positioned, null, identity, result)
                }
            }
            return FlipperIngestReply(FlipperIngestWire.STATUS_SUPPRESSED, null, false)
        }
        FlipperIngestDecision.PROCESS -> Unit
    }

    val positioned = withServiceLocation(detection, currentLocation?.latitude, currentLocation?.longitude)
    // A decoded sub-GHz transmitter with an identity: note where it was heard. One that has
    // only ever been heard at this one place, on several occasions, is rated as ambient
    // (SubGhzIdentityRecurrence.kt).
    val recurrence = noteSubGhzIdentity(positioned)
    val located = recurrence?.let { SubGhzRecurrenceRule.asAmbient(positioned, it.second) } ?: positioned
    // A Flipper row is keyed by its address (the BSSID / BLE address, or the synthetic
    // sub-GHz / IR / TPMS key), like every row of a subsystem monitor.
    val before = findStoredDetection(located.macAddress, located.ssid)
    handleDetection(located)
    // Processed, but no row under this address: merged into another row by the deduplicator,
    // or dropped by the rapid-detection throttle. Not a failure: the sender must not store it again.
    val stored = findStoredDetection(located.macAddress, located.ssid)
    // Ambient: lower a row stored before that was known. Following: its own detection.
    recurrence?.let { (identity, result) -> applySubGhzRecurrence(located, stored, identity, result) }
    if (stored == null) return FlipperIngestReply(FlipperIngestWire.STATUS_STORED, null, false)

    val isNew = before == null
    // RF automation: sub-GHz, infrared and TPMS detections are announced like the RF
    // anomalies of the WiFi-derived analyser, on the first sighting and on an escalation.
    if (located.protocol == DetectionProtocol.RF &&
        (isNew || stored.threatLevel.severity > before!!.threatLevel.severity)
    ) {
        sendFlipperRfBroadcast(stored)
    }
    return FlipperIngestReply(FlipperIngestWire.STATUS_STORED, stored.id, isNew)
}

private fun sendFlipperIngestReply(client: Messenger, requestId: String, reply: FlipperIngestReply) {
    try {
        client.send(
            Message.obtain(null, ScanningServiceIpc.MSG_FLIPPER_DETECTION_RESULT).apply {
                data = Bundle().apply {
                    putString(FlipperIngestWire.KEY_REQUEST_ID, requestId)
                    putInt(FlipperIngestWire.KEY_STATUS, reply.status)
                    putString(FlipperIngestWire.KEY_STORED_ID, reply.storedId)
                    putBoolean(FlipperIngestWire.KEY_IS_NEW, reply.isNew)
                }
            }
        )
    } catch (e: Exception) {
        // The client went away; it falls back on its own after its timeout
        Log.w(TAG, "Could not answer Flipper ingest request: ${e.message}")
    }
}

/**
 * RF automation broadcast (com.flockyou.RF_ANOMALY) for a Flipper RF detection, with the same
 * extras as [sendRfAnomalyBroadcast]; the type is the detection method's name.
 */
internal fun ScanningService.sendFlipperRfBroadcast(detection: Detection) {
    val settings = currentBroadcastSettings
    if (!settings.enabled || !settings.broadcastOnRfAnomaly) return
    val intent = Intent(com.flockyou.data.BroadcastSettings.ACTION_RF_ANOMALY).apply {
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_TYPE, detection.detectionMethod.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION, detection.deviceName ?: detection.detectionMethod.displayName)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_THREAT_LEVEL, detection.threatLevel.name)
        putExtra(com.flockyou.data.BroadcastSettings.EXTRA_TIMESTAMP, detection.timestamp)
        setPackage(settings.targetPackageOrNull)
    }
    sendBroadcast(intent)
    Log.d(TAG, "Broadcast sent: ${com.flockyou.data.BroadcastSettings.ACTION_RF_ANOMALY} (Flipper)")
}
