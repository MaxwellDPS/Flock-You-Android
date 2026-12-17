package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicDetector.Companion.TAG
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicEventType

// Per-scan handling of the signals found by UltrasonicFrameAnalysis: carrier tracking,
// reporting and expiry. The decisions themselves are in UltrasonicBeaconLogic.

/**
 * Fold one scan into the tracked carriers and emit whatever is due.
 *
 * @param now wall-clock time of the scan (parameter so tests can step it)
 */
internal fun UltrasonicDetector.processScan(
    analysis: UltrasonicFrameAnalysis.ScanAnalysis,
    now: Long = System.currentTimeMillis()
) {
    val heard = analysis.signals.filter { UltrasonicBeaconLogic.heardInScan(it) }
    // A fresh fix only: a stale one would count somewhere we have left as a place it was heard
    val here = freshLocation()?.let { LocationEntry(now, it.first, it.second) }

    for (signal in heard) {
        val existing = UltrasonicBeaconLogic.findExisting(activeBeacons.values, signal)
        var beacon = UltrasonicBeaconLogic.merge(
            existing, signal, now, here, currentLatitude, currentLongitude
        )
        val key = beacon.frequency

        if (existing == null) {
            addTimelineEvent(
                type = UltrasonicEventType.BEACON_DETECTED,
                title = "Signal at ${key} Hz",
                description = "${beacon.possibleSource}, on for ${signal.activeMs} ms in this scan",
                frequency = key,
                threatLevel = ThreatLevel.INFO
            )
        }

        val beaconAnalysis = UltrasonicBeaconLogic.analyze(beacon, noiseFloorDb, (heard.size - 1).coerceAtLeast(0))
        val decision = UltrasonicBeaconLogic.decide(beacon, beaconAnalysis)

        val hold = decision.hold
        if (hold != null && hold != UltrasonicBeaconLogic.Hold.NOT_CONFIRMED && !beacon.notReportedNoted) {
            addTimelineEvent(
                type = UltrasonicEventType.BEACON_DETECTED,
                title = "Signal at ${key} Hz not reported",
                description = UltrasonicText.holdDescription(hold, beaconAnalysis),
                frequency = key,
                threatLevel = ThreatLevel.INFO
            )
            beacon = beacon.copy(notReportedNoted = true)
        }

        for (type in decision.reports) {
            // The continuous report is an extra report about a carrier whose own type stays
            val reportAnalysis = if (type == beaconAnalysis.signalType) beaconAnalysis else {
                val retyped = beaconAnalysis.copy(signalType = type)
                retyped.copy(
                    probableSourceDescription = UltrasonicText.sourceDescription(retyped),
                    whatItDoes = UltrasonicText.whatItMeans(retyped),
                    recommendedAction = UltrasonicText.recommendedAction(retyped)
                )
            }
            val reported = reportAnomaly(
                type = type,
                description = UltrasonicText.description(reportAnalysis),
                technicalDetails = UltrasonicText.technicalDetails(reportAnalysis),
                frequency = key,
                amplitudeDb = beacon.peakAmplitudeDb,
                confidence = UltrasonicBeaconLogic.confidence(reportAnalysis),
                contributingFactors = reportAnalysis.riskIndicators,
                analysis = reportAnalysis
            )
            // On cooldown the flag stays clear, so the next scan tries again
            if (reported) beacon = UltrasonicBeaconLogic.markReported(beacon, type)
            else Log.d(TAG, "Report ${type.name} for $key Hz deferred by cooldown")
        }

        // Replace, never mutate: readers hold immutable snapshots
        activeBeacons[key] = beacon
    }

    // Drop carriers not heard for a while
    val expired = activeBeacons.values.filter {
        now - it.lastDetected > DetectionConstants.Ultrasonic.BEACON_EXPIRY_MS
    }
    for (beacon in expired) {
        activeBeacons.remove(beacon.frequency)
        addTimelineEvent(
            type = UltrasonicEventType.BEACON_ENDED,
            title = "Signal ended: ${beacon.frequency} Hz",
            description = "${beacon.possibleSource} no longer heard",
            frequency = beacon.frequency
        )
    }

    _activeBeacons.value = activeBeacons.values.sortedBy { it.frequency }
}
