package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicDetector.Companion.TAG
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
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
): Unit = synchronized(trackLock) {
    val heard = analysis.signals.filter { UltrasonicBeaconLogic.heardInScan(it) }
    // A fresh fix only: a stale one would count somewhere we have left as a place it was heard
    val here = freshLocation()?.let { LocationEntry(now, it.first, it.second) }

    for (signal in heard) {
        val existing = UltrasonicBeaconLogic.findExisting(activeBeacons.values, signal)
        var beacon = UltrasonicBeaconLogic.merge(
            existing, signal, now, here, currentLatitude, currentLongitude
        )
        if (existing == null) {
            // The same fingerprint heard earlier today: its places count for this sighting too
            UltrasonicBeaconLogic.recall(fingerprintMemory.values, beacon, now)?.let { beacon = it }
            // Track ids are unique by construction; never let a clash replace another carrier
            if (activeBeacons.containsKey(beacon.trackId)) beacon = beacon.copy(trackId = "${beacon.trackId}#$now")
            // When this identity was last heard before this track began: a carrier that
            // dropped out for a few minutes is not "back after a long silence"
            beacon = beacon.copy(heardBeforeAt = lastHeardByRowKey[UltrasonicBeaconLogic.rowKey(beacon)])
        }
        // Bucket frequency, for display; the carrier's identity is its row key
        val key = beacon.frequency
        val rowKey = UltrasonicBeaconLogic.rowKey(beacon)

        if (existing == null) {
            addTimelineEvent(
                type = UltrasonicEventType.BEACON_DETECTED,
                title = "Signal at ${key} Hz",
                description = "${beacon.possibleSource}, on for ${signal.activeMs} ms in this scan",
                frequency = key,
                threatLevel = ThreatLevel.INFO
            )
        }

        // Level above the floor of the carrier's own bucket on this device
        val bucketFloorDb = noiseFloorDb + micResponse.offsetDb(key)
        val beaconAnalysis = UltrasonicBeaconLogic.analyze(beacon, bucketFloorDb, (heard.size - 1).coerceAtLeast(0))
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
                analysis = reportAnalysis,
                rowKey = rowKey,
                trackStartedAt = beacon.firstDetected,
                heardBeforeAt = beacon.heardBeforeAt
            )
            // On cooldown the flag stays clear, so the next scan tries again
            if (reported) beacon = UltrasonicBeaconLogic.markReported(beacon, type)
            else Log.d(TAG, "Report ${type.name} for $key Hz deferred by cooldown")
        }

        // Replace, never mutate: readers hold immutable snapshots
        activeBeacons[beacon.trackId] = beacon
        lastHeardByRowKey[rowKey] = now
    }

    // Drop carriers not heard for a while
    val expired = activeBeacons.values.filter {
        now - it.lastDetected > DetectionConstants.Ultrasonic.BEACON_EXPIRY_MS
    }
    for (beacon in expired) {
        activeBeacons.remove(beacon.trackId)
        // A fingerprinted signal's places are kept, so the same fingerprint heard again
        // elsewhere is recognised (memory only)
        UltrasonicBeaconLogic.remember(beacon)?.let { fingerprintMemory[it.emitterId] = it }
        addTimelineEvent(
            type = UltrasonicEventType.BEACON_ENDED,
            title = "Signal ended: ${beacon.frequency} Hz",
            description = "${beacon.possibleSource} no longer heard",
            frequency = beacon.frequency
        )
    }

    // Bound the fingerprint memory in age and size
    fingerprintMemory.values.removeIf { now - it.lastHeard > DetectionConstants.Ultrasonic.FINGERPRINT_MEMORY_MS }
    while (fingerprintMemory.size > DetectionConstants.Ultrasonic.FINGERPRINT_MEMORY_MAX) {
        val oldest = fingerprintMemory.values.minByOrNull { it.lastHeard } ?: break
        fingerprintMemory.remove(oldest.emitterId)
    }

    // Last-heard times older than the recurrence gap no longer change any decision
    lastHeardByRowKey.values.removeIf { now - it > DetectionConstants.Ultrasonic.RECURRENCE_ALERT_GAP_MS }

    publishBeacons()
}

/**
 * Fold the band levels of one scan into the microphone-jammer check and report what is due.
 *
 * @param frames one entry per analysed frame (empty when the check is off or not possible)
 */
internal fun UltrasonicDetector.processJammerScan(
    frames: List<UltrasonicJammerLogic.Frame>,
    sampleRate: Int,
    now: Long = System.currentTimeMillis()
): Unit = synchronized(trackLock) {
    if (!jammerCheckEnabled) {
        jammerCheckText = "Off"
        return
    }
    val bands = UltrasonicJammerLogic.bands(sampleRate)
    if (bands == null) {
        // Said, not hidden: at this capture rate the detector is blind to it
        jammerCheckText = UltrasonicJammerLogic.unavailableReason(sampleRate)
        return
    }
    val outcome = UltrasonicJammerLogic.step(jammerState, frames, now)
    var state = outcome.state
    val summary = outcome.summary
    val due = outcome.due
    if (due != null && summary != null) {
        val reported = reportAnomaly(
            type = UltrasonicAnomalyType.MICROPHONE_JAMMER,
            description = UltrasonicJammerLogic.description(due, summary, state, bands),
            technicalDetails = UltrasonicJammerLogic.technicalDetails(due, summary, state, bands, sampleRate),
            // Not a carrier: no single frequency
            frequency = null,
            amplitudeDb = summary.topDb,
            confidence = UltrasonicJammerLogic.confidence(due),
            contributingFactors = UltrasonicJammerLogic.factors(due, summary, state),
            analysis = null,
            rowKey = UltrasonicBeaconLogic.JAMMER_ROW_KEY
        )
        // On cooldown the level stays unreported, so the next scan tries again
        if (reported) state = UltrasonicJammerLogic.markReported(state, due)
    }
    jammerState = state
    jammerCheckText = when {
        summary == null -> "Too few usable frames in the last scan"
        summary.signature -> "Signature present in ${state.signatureScans} scan(s)"
        else -> "No signature in the last scan"
    }
}
