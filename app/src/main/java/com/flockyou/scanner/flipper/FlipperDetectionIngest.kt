package com.flockyou.scanner.flipper

import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.detection.ThreatScoring
import com.flockyou.service.DetectionSettingsGate
import com.flockyou.service.FlipperIngestReply
import com.flockyou.service.FlipperIngestWire
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.service.ScanningServiceIpc
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** What became of one Flipper detection. [stored] is the row as stored (it keeps an existing row's id). */
data class FlipperIngestResult(val stored: Detection?, val isNew: Boolean)

/** Where the Flipper link hands its detections. An interface so the manager can be tested without Android. */
interface FlipperDetectionSink {
    suspend fun submit(detection: Detection): FlipperIngestResult
}

/** Which path a detection takes after the service answered (or did not). Pure, for tests. */
internal enum class FlipperIngestRoute {
    /** The service processed it: nothing more to do here. */
    SERVICE_STORED,
    /** A toggle the user switched off covers it: dropped. */
    SUPPRESSED,
    /** The service is not scanning or did not answer: gate and store it in this process. */
    LOCAL
}

internal fun flipperIngestRoute(reply: FlipperIngestReply?): FlipperIngestRoute = when (reply?.status) {
    FlipperIngestWire.STATUS_STORED -> FlipperIngestRoute.SERVICE_STORED
    FlipperIngestWire.STATUS_SUPPRESSED -> FlipperIngestRoute.SUPPRESSED
    else -> FlipperIngestRoute.LOCAL
}

/**
 * [detection] as the local path may store it, or null when a pattern toggle the user switched
 * off covers it. The same gate as the scanning service ([DetectionSettingsGate.allows]; the
 * built-in rule categories are only known to the service), and the score in its level's band.
 * Pure, for tests.
 */
internal fun prepareLocalFlipperDetection(detection: Detection, settings: DetectionSettings): Detection? =
    if (!DetectionSettingsGate.allows(detection, settings)) null else ThreatScoring.reconcile(detection)

/**
 * Hands every detection made from Flipper Zero data to the scanning service, which runs it
 * through the same processing as a detection of the phone's own radios (service/FlipperIngest.kt).
 *
 * While the service is not scanning (the user stopped scanning but left the Flipper connected)
 * or cannot be reached, the detection is still kept: gated by the same pattern toggles, stored
 * from this process and alerted by [FlipperAlertManager], as all Flipper detections were before.
 */
@Singleton
class FlipperDetectionIngest @Inject constructor(
    private val serviceConnection: ScanningServiceConnection,
    private val detectionRepository: DetectionRepository,
    private val ephemeralRepository: EphemeralDetectionRepository,
    private val detectionSettingsRepository: DetectionSettingsRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val alertManager: FlipperAlertManager
) : FlipperDetectionSink {

    private companion object {
        const val TAG = "FlipperIngest"
        // The service answers after its own storage and false-positive pre-check; well under
        // a second normally. A late answer after this is ignored and the detection is stored
        // here as well (the upsert merges it into the same row).
        const val SERVICE_REPLY_TIMEOUT_MS = 5_000L
    }

    override suspend fun submit(detection: Detection): FlipperIngestResult {
        val reply = try {
            serviceConnection.ingestFlipperDetection(ScanningServiceIpc.gson.toJson(detection), SERVICE_REPLY_TIMEOUT_MS)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not hand detection to the scanning service: ${e.message}")
            null
        }
        return when (flipperIngestRoute(reply)) {
            FlipperIngestRoute.SERVICE_STORED ->
                FlipperIngestResult(reply?.storedId?.let { detection.copy(id = it) }, reply?.isNew == true)
            FlipperIngestRoute.SUPPRESSED -> FlipperIngestResult(null, false)
            FlipperIngestRoute.LOCAL -> storeLocally(detection)
        }
    }

    private suspend fun storeLocally(detection: Detection): FlipperIngestResult {
        return try {
            val prepared = prepareLocalFlipperDetection(detection, detectionSettingsRepository.settings.first())
                ?: return FlipperIngestResult(null, false)
            // Read each time: memory-only storage must hold from the first detection on,
            // also when no screen ever told this process about the setting.
            val ephemeral = privacySettingsRepository.settings.first().ephemeralModeEnabled
            val result = if (ephemeral) {
                ephemeralRepository.upsertDetectionWithResult(prepared)
            } else {
                detectionRepository.upsertDetectionWithResult(prepared)
            }
            if (result.shouldAlert) {
                // New detections and known devices that escalated (haptic, sound, notification)
                alertManager.onDetection(result.detection, isNew = true)
            }
            FlipperIngestResult(result.detection, result.isNew)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save detection", e)
            FlipperIngestResult(null, false)
        }
    }
}
