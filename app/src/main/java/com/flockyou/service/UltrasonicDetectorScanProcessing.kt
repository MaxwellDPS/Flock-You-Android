package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.detection.framework.TrackerDatabase
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.Companion.FREQUENCY_TOLERANCE
import com.flockyou.service.UltrasonicDetector.Companion.MIN_DETECTIONS_TO_CONFIRM
import com.flockyou.service.UltrasonicDetector.Companion.MIN_PERSISTENCE_FOR_ALERT_MS
import com.flockyou.service.UltrasonicDetector.Companion.TAG
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_HIGH
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_LOW
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_MEDIUM
import com.flockyou.service.UltrasonicDetector.KnownBeaconType
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicEventType
import kotlin.math.abs
import kotlinx.coroutines.*

// Per-scan handling of detected frequencies in UltrasonicDetector.

internal fun UltrasonicDetector.processDetectedFrequencies(
    frequencies: Map<Int, MutableList<Double>>,
    peakFrequencies: Map<Int, List<Int>> = emptyMap()
) {
    val now = System.currentTimeMillis()

    for ((freq, amplitudes) in frequencies) {
        if (amplitudes.size < 3) continue // Need consistent detection

        // Measured tone frequency this scan (median of per-frame peaks); falls back to the bucket
        val measuredFreq = peakFrequencies[freq]
            ?.takeIf { it.isNotEmpty() }
            ?.sorted()
            ?.let { it[it.size / 2] }
            ?: freq

        val avgAmplitude = amplitudes.average()
        val peakAmplitude = amplitudes.maxOrNull() ?: avgAmplitude

        // Look up signature from unified tracker database
        val matchedSignature = TrackerDatabase.findUltrasonicByFrequency(freq, FREQUENCY_TOLERANCE)

        // Check if this matches known beacon frequencies
        val isKnownBeacon = matchedSignature != null

        // Determine source type from signature or fallback to legacy matching
        val possibleSource = matchedSignature?.let {
            "${it.manufacturer} (${it.trackingPurpose.displayName})"
        } ?: when {
            abs(freq - 18000) <= FREQUENCY_TOLERANCE -> "SilverPush/Ad Tracking"
            abs(freq - 18500) <= FREQUENCY_TOLERANCE -> "Alphonso/TV Tracking"
            abs(freq - 17500) <= FREQUENCY_TOLERANCE -> "Zapr/TV Attribution"
            abs(freq - 19000) <= FREQUENCY_TOLERANCE -> "Signal360/Advertising"
            abs(freq - 19200) <= FREQUENCY_TOLERANCE -> "Realeyes/Attention"
            abs(freq - 19500) <= FREQUENCY_TOLERANCE -> "LISNR/Cross-Device"
            abs(freq - 19800) <= FREQUENCY_TOLERANCE -> "TVision/Viewership"
            abs(freq - 20000) <= FREQUENCY_TOLERANCE -> "Shopkick/Retail"
            abs(freq - 20200) <= FREQUENCY_TOLERANCE -> "Samba TV/ACR"
            abs(freq - 20500) <= FREQUENCY_TOLERANCE -> "Location Beacon"
            abs(freq - 21000) <= FREQUENCY_TOLERANCE -> "Retail Beacon"
            abs(freq - 21500) <= FREQUENCY_TOLERANCE -> "Inscape/Smart TV"
            abs(freq - 22000) <= FREQUENCY_TOLERANCE -> "Data Plus Math/Attribution"
            else -> "Unknown Ultrasonic Source"
        }

        // Update or create beacon detection
        val existing = activeBeacons[freq]
        val beacon: BeaconDetection
        val shouldReportAnomaly: Boolean

        if (existing != null) {
            existing.lastDetected = now
            existing.detectionCount++
            if (peakAmplitude > existing.peakAmplitudeDb) {
                existing.peakAmplitudeDb = peakAmplitude
            }
            // Track amplitude history for enrichment
            existing.amplitudeHistory.add(avgAmplitude)
            if (existing.amplitudeHistory.size > 50) {
                existing.amplitudeHistory.removeAt(0)
            }
            // Track frequency history for stability analysis (true beacons are stable +/-10Hz)
            existing.frequencyHistory.add(measuredFreq)
            if (existing.frequencyHistory.size > 30) {
                existing.frequencyHistory.removeAt(0)
            }
            // Track location history for cross-location detection. Only a fresh fix is a
            // sample: a stale cached fix would add dwell time at a place already left.
            freshLocation()?.let { (lat, lon) ->
                existing.locationHistory.add(LocationEntry(now, lat, lon))
                if (existing.locationHistory.size > 20) {
                    existing.locationHistory.removeAt(0)
                }
            }
            beacon = existing
            // Evaluate once the beacon is confirmed, and keep evaluating until it has
            // actually been reported: the gates or the per-type cooldown may reject the
            // first attempt, and a persistent beacon must not be dropped for good.
            shouldReportAnomaly = !existing.anomalyReported &&
                existing.detectionCount >= MIN_DETECTIONS_TO_CONFIRM
        } else {
            // New beacon detected - create but don't report anomaly yet (wait for persistence)
            val initialAmplitudeHistory = mutableListOf(avgAmplitude)
            val initialLocationHistory = mutableListOf<LocationEntry>()
            val initialFrequencyHistory = mutableListOf(measuredFreq)
            freshLocation()?.let { (lat, lon) ->
                initialLocationHistory.add(LocationEntry(now, lat, lon))
            }

            beacon = BeaconDetection(
                frequency = freq,
                firstDetected = now,
                lastDetected = now,
                peakAmplitudeDb = peakAmplitude,
                possibleSource = possibleSource,
                latitude = currentLatitude,
                longitude = currentLongitude,
                amplitudeHistory = initialAmplitudeHistory,
                locationHistory = initialLocationHistory,
                frequencyHistory = initialFrequencyHistory
            )
            activeBeacons[freq] = beacon

            addTimelineEvent(
                type = UltrasonicEventType.BEACON_DETECTED,
                title = "📢 Potential Beacon: ${freq}Hz",
                description = "${possibleSource} - waiting for confirmation",
                frequency = freq,
                threatLevel = ThreatLevel.INFO  // Low severity until confirmed
            )

            // Don't report anomaly yet - wait for multiple detections
            shouldReportAnomaly = false
        }

        // Report anomaly only after the beacon has been detected multiple times
        if (shouldReportAnomaly) {
            // Timeline notes for suppressed beacons are only written on the first evaluation
            val isFirstEvaluation = beacon.detectionCount == MIN_DETECTIONS_TO_CONFIRM
            val analysis = buildBeaconAnalysis(beacon)
            val detectionDuration = beacon.lastDetected - beacon.firstDetected

            // ===== ENTERPRISE-GRADE ALERT GATING =====
            // Gate 1: Duration-based filtering (true beacons persist > 5 seconds)
            val hasSufficientDuration = detectionDuration >= MIN_PERSISTENCE_FOR_ALERT_MS

            // Gate 2: Tracking likelihood threshold gating
            // Below 40% = INFO only, don't create anomaly record
            val meetsTrackingThreshold = analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_LOW

            // Gate 3: False positive suppression
            val isLikelyFalsePositive = analysis.falsePositiveLikelihood > 60f

            // Gate 4: Frequency stability check (true beacons are stable)
            val hasStableFrequency = analysis.isFrequencyStable

            // Combined gating decision
            val shouldCreateAnomaly = hasSufficientDuration &&
                meetsTrackingThreshold &&
                !isLikelyFalsePositive &&
                (hasStableFrequency || analysis.matchedSource != KnownBeaconType.UNKNOWN)

            // Log gating decisions for debugging
            Log.d(TAG, "Beacon ${freq}Hz gating: duration=${detectionDuration}ms (need $MIN_PERSISTENCE_FOR_ALERT_MS), " +
                "likelihood=${analysis.trackingLikelihood}% (need $TRACKING_LIKELIHOOD_LOW%), " +
                "fpLikelihood=${analysis.falsePositiveLikelihood}%, " +
                "freqStable=${analysis.isFrequencyStable}, " +
                "decision=$shouldCreateAnomaly")

            if (!hasSufficientDuration) {
                // Too short duration - likely transient noise
                Log.d(TAG, "Suppressing beacon ${freq}Hz - insufficient duration (${detectionDuration}ms < ${MIN_PERSISTENCE_FOR_ALERT_MS}ms)")
                if (isFirstEvaluation) addTimelineEvent(
                    type = UltrasonicEventType.BEACON_DETECTED,
                    title = "Transient signal: ${freq}Hz",
                    description = "Brief detection (${detectionDuration/1000}s) - monitoring for persistence",
                    frequency = freq,
                    threatLevel = ThreatLevel.INFO
                )
            } else if (!meetsTrackingThreshold) {
                // Below 40% tracking likelihood - INFO only, no anomaly record
                Log.d(TAG, "Suppressing beacon ${freq}Hz - tracking likelihood too low (${analysis.trackingLikelihood}% < $TRACKING_LIKELIHOOD_LOW%)")
                if (isFirstEvaluation) addTimelineEvent(
                    type = UltrasonicEventType.BEACON_DETECTED,
                    title = "Low-confidence signal: ${freq}Hz",
                    description = "Tracking likelihood ${String.format("%.0f", analysis.trackingLikelihood)}% - likely environmental noise",
                    frequency = freq,
                    threatLevel = ThreatLevel.INFO
                )
            } else if (isLikelyFalsePositive) {
                // High false positive likelihood
                Log.d(TAG, "Suppressing beacon ${freq}Hz - FP likelihood ${analysis.falsePositiveLikelihood}%")
                if (isFirstEvaluation) addTimelineEvent(
                    type = UltrasonicEventType.BEACON_DETECTED,
                    title = "Possible noise: ${freq}Hz",
                    description = buildFalsePositiveDescription(analysis),
                    frequency = freq,
                    threatLevel = ThreatLevel.INFO
                )
            } else if (shouldCreateAnomaly) {
                // ===== CREATE ANOMALY RECORD =====
                val anomalyType = determineAnomalyType(possibleSource, isKnownBeacon, analysis)

                // Determine confidence based on tracking likelihood thresholds
                val baseConfidence = when {
                    analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_HIGH -> AnomalyConfidence.CRITICAL
                    analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_MEDIUM -> AnomalyConfidence.HIGH
                    analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_LOW -> AnomalyConfidence.MEDIUM
                    else -> AnomalyConfidence.LOW  // Should not reach here due to gating
                }

                // Adjust confidence based on FP likelihood
                val confidence = if (analysis.falsePositiveLikelihood > 40f) {
                    when (baseConfidence) {
                        AnomalyConfidence.CRITICAL -> AnomalyConfidence.HIGH
                        AnomalyConfidence.HIGH -> AnomalyConfidence.MEDIUM
                        else -> AnomalyConfidence.LOW
                    }
                } else baseConfidence

                // Determine threat level for timeline
                val timelineThreatLevel = when {
                    analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_HIGH -> ThreatLevel.HIGH
                    analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_MEDIUM -> ThreatLevel.MEDIUM
                    else -> ThreatLevel.LOW
                }

                val reported = reportAnomaly(
                    type = anomalyType,
                    description = buildEnrichedDescription(analysis, freq),
                    technicalDetails = buildBeaconTechnicalDetails(analysis),
                    frequency = freq,
                    amplitudeDb = peakAmplitude,
                    confidence = confidence,
                    contributingFactors = buildBeaconContributingFactors(analysis),
                    analysis = analysis
                )

                // If the per-type cooldown swallowed it, try again on the next scan
                if (reported) {
                    beacon.anomalyReported = true
                    addTimelineEvent(
                        type = UltrasonicEventType.BEACON_DETECTED,
                        title = "Confirmed: ${analysis.probableSourceDescription}",
                        description = "${analysis.whatItDoes}. ${analysis.recommendedAction}",
                        frequency = freq,
                        threatLevel = timelineThreatLevel
                    )
                }
            }
        }
    }

    // Clean up old beacons (not seen in 2 minutes)
    val expiredThreshold = now - 120_000L
    val expiredBeacons = activeBeacons.filter { it.value.lastDetected < expiredThreshold }
    for ((freq, beacon) in expiredBeacons) {
        activeBeacons.remove(freq)
        addTimelineEvent(
            type = UltrasonicEventType.BEACON_ENDED,
            title = "Beacon Ended: ${freq}Hz",
            description = "No longer detecting ${beacon.possibleSource}",
            frequency = freq
        )
    }

    // Only show confirmed beacons in UI (detected multiple times)
    _activeBeacons.value = activeBeacons.values
        .filter { it.detectionCount >= MIN_DETECTIONS_TO_CONFIRM }
        .toList()
}
