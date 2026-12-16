package com.flockyou.scanner.probes.passive

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the phone scanner behind a [PassiveProbeBackend.PHONE_DETECTIONS] probe is running. */
sealed interface PhoneSourceStatus {
    /** The scanner that produces these detections is on. */
    data object ScannerOn : PhoneSourceStatus

    /** The scanner is off; [reason] tells the user what to switch on. */
    data class ScannerOff(val reason: String) : PhoneSourceStatus

    /** These detections cannot be made on this phone / build; [reason] says why. */
    data class Unavailable(val reason: String) : PhoneSourceStatus
}

/**
 * Supplies the hits of the [PassiveProbeBackend.PHONE_DETECTIONS] probes (`blue_canary`,
 * `mdt_profiler`, `drone_id`): detections the phone's own scanner already stored. These probes
 * start nothing; the engine only subscribes to the two flows while the probe is open.
 */
interface PhoneDetectionHitSource {
    /** State of the scanner that produces [probeId]'s detections. */
    fun status(probeId: String): Flow<PhoneSourceStatus>

    /** The matching detections as hits, newest first; the engine keeps the first 200. */
    fun hits(probeId: String): Flow<List<PassiveProbeHit>>
}

/**
 * The bound [PhoneDetectionHitSource] (see `PassiveProbeModule`).
 *
 * FOUNDATION PLACEHOLDER: reports every phone probe as not implemented. The phone-detections
 * work replaces the two bodies with queries of the detection repository (add the repository
 * and the scanner state to the constructor; Hilt needs no other change).
 */
@Singleton
class DetectionRepositoryHitSource @Inject constructor() : PhoneDetectionHitSource {

    override fun status(probeId: String): Flow<PhoneSourceStatus> =
        flowOf(PhoneSourceStatus.Unavailable(NOT_IMPLEMENTED))

    override fun hits(probeId: String): Flow<List<PassiveProbeHit>> = flowOf(emptyList())

    companion object {
        const val NOT_IMPLEMENTED = "Not implemented in this version of the app yet."
    }
}
