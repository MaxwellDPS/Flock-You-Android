package com.flockyou.service

import android.util.Log
import com.flockyou.adsb.detect.AircraftWatchList
import com.flockyou.adsb.detect.PhoneFix
import com.flockyou.adsb.detect.SurveillanceAircraftRules
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.data.RfPattern
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.sigpack.InstalledPack

/**
 * Surveillance-aircraft detections of the ADS-B receiver (docs/ADSB_RECEIVER.md, phase 4):
 * the glue between the receiver's once-a-second snapshot (AdsbSubsystem.kt), the rules
 * (adsb/detect/) and the detection pipeline (handleDetection).
 *
 * Everything here is in memory. The watch list follows the signature pack store (built in
 * ServiceRuleHooks.kt's pack collector); the rule state is dropped when the receiver stops and
 * by every purge path (ServiceDataPurge.clearWifiRfAnomalies).
 */
private const val AIRCRAFT_TAG = "AdsbDetections"
/** Test-mode marker (DetectionUpsertPolicy.isTestMode): stored and shown, never alerted. */
private const val DEMO_MARKER = "[TEST_MODE]"

internal object AircraftDetectionState {
    /** Guards [rules]: the publisher loop and the purge paths run on different threads. */
    private val lock = Any()
    private val rules = SurveillanceAircraftRules()

    /** The aircraft addresses of the active signature packs. */
    @Volatile
    var watchList: AircraftWatchList = AircraftWatchList.EMPTY
        private set

    fun updateWatchList(packs: List<InstalledPack>) {
        watchList = try {
            AircraftWatchList.fromInstalled(packs)
        } catch (e: Exception) {
            // A list must never take the receiver down: anything unexpected unloads all lists
            Log.e(AIRCRAFT_TAG, "Aircraft watch lists could not be built; none are active", e)
            AircraftWatchList.EMPTY
        }
    }

    fun <T> withRules(block: (SurveillanceAircraftRules) -> T): T = synchronized(lock) { block(rules) }

    fun clear() = withRules { it.clear() }
}

/** The signal toggles of the user's detection settings. */
internal fun ScanningService.aircraftToggles(): SurveillanceAircraftRules.Toggles {
    val enabled = currentDetectionSettings.enabledRfPatterns
    return SurveillanceAircraftRules.Toggles(
        watchList = RfPattern.AIRCRAFT_WATCH_LIST in enabled,
        orbit = RfPattern.AIRCRAFT_ORBIT in enabled,
        emergencySquawk = RfPattern.AIRCRAFT_EMERGENCY_SQUAWK in enabled,
    )
}

/**
 * Runs the rules over [snapshot], hands the detections that are due to [handleDetection], and
 * returns [snapshot] with the flagged aircraft marked for the map badge.
 *
 * Demo traffic is made up: its detections are stored as test data (shown, never alerted).
 */
internal suspend fun ScanningService.evaluateSurveillanceAircraft(snapshot: AdsbLiveSnapshot): AdsbLiveSnapshot {
    val location = currentLocation
    val phone = location?.let { PhoneFix(it.latitude, it.longitude, it.time) }
    val storeLocation = currentPrivacySettings.storeLocationWithDetections
    val emissions = try {
        AircraftDetectionState.withRules {
            it.evaluate(snapshot, phone, AircraftDetectionState.watchList, aircraftToggles(), storeLocation)
        }
    } catch (e: Exception) {
        Log.e(AIRCRAFT_TAG, "Aircraft rules failed: ${e.javaClass.simpleName}")
        emptyList()
    }
    val demo = snapshot.source == AdsbSourceKind.DEMO
    for (emission in emissions) {
        val detection = if (demo) {
            emission.detection.copy(
                matchedPatterns = MatchedPatterns.toJson(
                    listOf(DEMO_MARKER) + MatchedPatterns.parse(emission.detection.matchedPatterns)
                )
            )
        } else emission.detection
        handleDetection(detection) { stored, _ ->
            AircraftDetectionState.withRules { it.onStored(emission.icaoHex, stored) }
            // The upsert refreshes time and location of a known row; the aircraft snapshot is
            // written when this sighting is the row's own (highest) method, so a weaker
            // re-sighting never replaces the details of the signal that set the row's level
            val rawData = detection.rawData
            val mac = detection.macAddress
            val name = detection.deviceName
            if (rawData != null && mac != null && name != null && stored.detectionMethod == detection.detectionMethod) {
                if (useEphemeralStorage) {
                    ephemeralRepository.updateAircraftSnapshot(mac, name, rawData)
                    broadcastEphemeralDetections()
                } else {
                    repository.updateAircraftSnapshot(mac, name, rawData)
                }
            }
        }
    }
    return AircraftDetectionState.withRules { it.mark(snapshot) }
}
