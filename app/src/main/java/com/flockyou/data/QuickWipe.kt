package com.flockyou.data

import android.content.Context
import android.util.Log
import com.flockyou.ai.AnalysisFeedbackTracker
import com.flockyou.capture.CaptureControlRepository
import com.flockyou.detection.handler.LearnedSignatureStore
import com.flockyou.scanner.probes.ActiveConfirmControlRepository
import kotlinx.coroutines.CancellationException

/**
 * The in-app "Wipe all data now" (Privacy settings): everything the user or the scanners
 * recorded, deleted while the app keeps running with its settings.
 *
 * It clears the user data the emergency wipe (security/NukeManager) clears, without deleting
 * the database file or the settings:
 *  - detections, drone flights, cell sightings, cell tower history, trusted cells, cellular
 *    events, joined-network fingerprints, tyre sensor history, device integrity events and
 *    plaintext export copies ([EphemeralStoredDataPurge])
 *  - the own-device list ("this is mine": the user's own MACs and SSIDs) and the own tyre
 *    sensor ids
 *  - saved places and their learned baselines
 *  - watch-listed (learned) signatures and analysis feedback
 *  - recorded scan captures and the WiFi presence-check state
 *  - memory-only (ephemeral mode) detections and active-probe runs/observations
 *  - what the scanning service holds in memory: seen devices, cellular and satellite
 *    history, WiFi / RF anomaly and event lists, errors, counters
 *
 * Deliberately kept:
 *  - settings, including the app lock PIN and the emergency-wipe configuration: the app has to
 *    stay locked and armed after a quick wipe. The emergency wipe is the tool that removes them.
 *  - reference data that says nothing about the user: OUI database, signature packs, the
 *    known-camera database, downloaded pattern updates, AI model files.
 *  - cached map tiles. They do show which areas were viewed, and the emergency wipe deletes
 *    them (cache step); they are kept here so the map still works offline after a wipe.
 *
 * Every step is attempted even when an earlier one fails. The steps are passed in so the
 * list can be tested without Android.
 */
object QuickWipe {
    private const val TAG = "QuickWipe"

    const val STEP_STORED_OBSERVATIONS = "stored observations"
    const val STEP_OWN_DEVICES = "own devices"
    const val STEP_OWN_TYRE_SENSORS = "own tyre sensors"
    const val STEP_SAVED_PLACES = "saved places"
    const val STEP_LEARNED_SIGNATURES = "learned signatures"
    const val STEP_ANALYSIS_FEEDBACK = "analysis feedback"
    const val STEP_SCAN_CAPTURES = "scan captures"
    const val STEP_PRESENCE_CHECK = "presence check state"
    const val STEP_EPHEMERAL = "memory-only detections"
    const val STEP_SERVICE_MEMORY = "scanning service memory"

    /**
     * @param clearStoredObservations [EphemeralStoredDataPurge.purge]; returns its failed steps
     * @param clearServiceMemory the IPC clears, including the WiFi / RF anomaly lists
     */
    fun steps(
        clearStoredObservations: suspend () -> List<String>,
        clearOwnDevices: suspend () -> Unit,
        clearOwnTyreSensors: suspend () -> Unit,
        clearSavedPlaces: suspend () -> Unit,
        clearLearnedSignatures: suspend () -> Unit,
        clearAnalysisFeedback: suspend () -> Unit,
        wipeScanCaptures: suspend () -> Unit,
        wipePresenceCheck: suspend () -> Unit,
        clearEphemeral: suspend () -> Unit,
        clearServiceMemory: suspend () -> Unit
    ): List<Pair<String, suspend () -> Unit>> = listOf(
        STEP_STORED_OBSERVATIONS to {
            val failed = clearStoredObservations()
            if (failed.isNotEmpty()) throw IllegalStateException("not deleted: ${failed.joinToString(", ")}")
        },
        STEP_OWN_DEVICES to clearOwnDevices,
        STEP_OWN_TYRE_SENSORS to clearOwnTyreSensors,
        STEP_SAVED_PLACES to clearSavedPlaces,
        STEP_LEARNED_SIGNATURES to clearLearnedSignatures,
        STEP_ANALYSIS_FEEDBACK to clearAnalysisFeedback,
        STEP_SCAN_CAPTURES to wipeScanCaptures,
        STEP_PRESENCE_CHECK to wipePresenceCheck,
        STEP_EPHEMERAL to clearEphemeral,
        STEP_SERVICE_MEMORY to clearServiceMemory
    )

    /**
     * What the user or a tool recorded outside the database. The wipes that do not go through
     * [steps] (quick wipe tile, its confirmation, screen-lock purge) run these, so that none of
     * them forgets one.
     */
    fun recordedDataSteps(
        context: Context,
        tpmsOwnVehicleRepository: TpmsOwnVehicleRepository,
        analysisFeedbackTracker: AnalysisFeedbackTracker
    ): List<Pair<String, suspend () -> Unit>> = listOf(
        STEP_OWN_TYRE_SENSORS to { tpmsOwnVehicleRepository.clear() },
        // The stored copy; the scanning service's copy in memory is cleared by the caller
        STEP_LEARNED_SIGNATURES to { LearnedSignatureStore(context).save(emptyList()); Unit },
        STEP_ANALYSIS_FEEDBACK to { analysisFeedbackTracker.clearAllFeedback() },
        STEP_SCAN_CAPTURES to { CaptureControlRepository(context).wipeCaptures() },
        STEP_PRESENCE_CHECK to { ActiveConfirmControlRepository(context).wipe() }
    )

    /** @return the names of the steps that failed (empty when everything was deleted) */
    suspend fun run(steps: List<Pair<String, suspend () -> Unit>>): List<String> {
        val failed = mutableListOf<String>()
        for ((name, step) in steps) {
            try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += name
                Log.e(TAG, "Quick wipe step failed: $name (${e.message})")
            }
        }
        return failed
    }
}
