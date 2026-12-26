package com.flockyou.ui.screens

import android.content.Context
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.handler.LearnedSignature
import com.flockyou.detection.handler.LearnedSignatureStore
import com.flockyou.detection.handler.isPossiblyRandomBleAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/*
 * "Learn this device" on the detection detail: the scanning service saves the device's signature
 * (LearnedSignatureHandler) and rates the device HIGH from its next sighting: a new row alerts, a
 * lower row is raised and alerts once, a row that is already HIGH does not alert again. The service refuses in
 * ephemeral mode; the result shown comes from the saved list, not from the request being sent.
 */

/** Outcome of [learnDevice], with the text shown to the user. */
internal enum class LearnDeviceResult(val message: String) {
    LEARNED("Device learned. It is rated high threat from the next time it is picked up."),
    LEARNED_ADDRESS_ONLY(
        "Device learned, but it can change its address and sends no name, so it may not be recognised later."
    ),
    PRIVATE_MODE("Not learned: ephemeral mode keeps nothing on this phone."),
    SERVICE_NOT_RUNNING("Not learned: the scanning service is not running. Start scanning and try again."),
    NOT_SAVED("Not learned: the scanning service did not save it. Try again.")
}

/** Only a Bluetooth or Wi-Fi row with a real address has a signature, and own devices need none. Pure. */
internal fun canLearnDevice(detection: Detection, isOwnDevice: Boolean): Boolean =
    !isOwnDevice &&
        (detection.protocol == DetectionProtocol.BLUETOOTH_LE || detection.protocol == DetectionProtocol.WIFI) &&
        DetectionAddress.isDeviceAddress(detection.macAddress)

/** What a saved signature of [detection] is good for: a rotating address without a name cannot be matched later. */
internal fun learnedResultFor(detection: Detection): LearnDeviceResult {
    val address = DetectionAddress.deviceAddressOrNull(detection.macAddress).orEmpty()
    val addressOnly = detection.protocol == DetectionProtocol.BLUETOOTH_LE &&
        detection.deviceName.isNullOrBlank() && isPossiblyRandomBleAddress(address)
    return if (addressOnly) LearnDeviceResult.LEARNED_ADDRESS_ONLY else LearnDeviceResult.LEARNED
}

internal suspend fun MainViewModel.learnDevice(context: Context, detection: Detection): LearnDeviceResult {
    if (ephemeralModeActive) return LearnDeviceResult.PRIVATE_MODE
    val askedAt = System.currentTimeMillis()
    if (!serviceConnection.learnDeviceSignature(detection.id)) return LearnDeviceResult.SERVICE_NOT_RUNNING
    val address = DetectionAddress.deviceAddressOrNull(detection.macAddress)
    val store = LearnedSignatureStore(context)
    val saved = awaitSignatures({ store.load() }) { list ->
        list.any { it.id == address && it.learnedAt >= askedAt }
    }
    return if (saved) learnedResultFor(detection) else LearnDeviceResult.NOT_SAVED
}

/**
 * Reads the saved signatures until [done] holds, for about [SIGNATURE_WAIT_STEPS] x
 * [SIGNATURE_WAIT_STEP_MS]: the scanning process writes them after it was asked to.
 */
internal suspend fun awaitSignatures(
    load: suspend () -> List<LearnedSignature>,
    done: (List<LearnedSignature>) -> Boolean
): Boolean {
    repeat(SIGNATURE_WAIT_STEPS) {
        val ready = try {
            done(load())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (ready) return true
        delay(SIGNATURE_WAIT_STEP_MS)
    }
    return false
}

private const val SIGNATURE_WAIT_STEPS = 15
private const val SIGNATURE_WAIT_STEP_MS = 200L
