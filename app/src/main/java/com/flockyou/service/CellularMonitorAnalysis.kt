// These constants are compile-time ints/strings that are only compared or passed on; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.*
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import com.flockyou.service.CellularMonitor.AnomalyConfidence
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomaly
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.service.CellularMonitor.Companion.AGGRESSIVE_HANDOFF_CARRIERS
import com.flockyou.service.CellularMonitor.Companion.EDGE_TRIGGERED_ANOMALY_INTERVAL_MS
import com.flockyou.service.CellularMonitor.Companion.NR_5G_MINIMUM_IMSI_SCORE_TO_REPORT
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUSLY_STRONG_SIGNAL_DBM
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUS_MCC_MNC
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.CellularMonitor.Companion.TRUSTED_CELL_LOCATION_RADIUS
import com.flockyou.service.CellularMonitor.MovementType
import com.flockyou.service.CellularMonitor.StationaryCellChangeEvent
import com.flockyou.service.CellularMonitor.StationaryCellPatternResult
import kotlinx.coroutines.*

// Anomaly detection of CellularMonitor: cell-change analysis, stationary cell patterns and anomaly reporting.

/**
 * IMSI score of a report for a test / reserved network ID (SUSPICIOUS_MCC_MNC). Such an ID on
 * a public network is definitive by itself, so the report is never rated below CRITICAL
 * whatever the rest of the heuristics say.
 */
internal fun suspiciousNetworkScore(heuristicScore: Int): Int =
    maxOf(heuristicScore, com.flockyou.detection.config.DetectionConstants.Cellular.IMSI_CRITICAL_THRESHOLD).coerceAtMost(100)

internal fun CellularMonitor.analyzeForAnomaliesImproved(previous: CellSnapshot, current: CellSnapshot) {
    // Global cooldown - don't spam alerts. The analysis below always runs, because it
    // also tracks state (downgrade chain, operator), and because a suspicious network or
    // an encryption downgrade is a one-shot transition: if it is skipped here it is
    // never seen again (the next snapshot is 2G -> 2G).
    val now = elapsedClock()
    if (current.cellId != previous.cellId) unknownCellNotedKey = null // a new visit
    val inGlobalCooldown = lastAnyAnomalyTime != 0L && now - lastAnyAnomalyTime < globalAnomalyCooldownMs

    // Build comprehensive analysis using enrichment functions
    val analysis = buildCellularAnalysis(current, previous)

    val contributingFactors = mutableListOf<String>()
    var totalScore = 0

    val mccMnc = "${current.mcc}-${current.mnc}"
    val timeSinceLastSnapshot = current.timestamp - previous.timestamp

    // Use enriched movement analysis instead of simple threshold. Only a fresh location
    // fix can show the user is stationary: without one both snapshots carry the same
    // stale position, and a user driving with GPS lost would read as stationary.
    val movementKnown = analysis.movementKnown
    val isStationary = movementKnown && (analysis.movementType == MovementType.STATIONARY ||
        analysis.movementType == MovementType.WALKING)
    val currentCellTrusted = analysis.cellTrustScore >= CellTrust.TRUSTED_SCORE
    // Independent indicators that agree on this cell (CellularScoring.corroborationFloor)
    var corroboratingIndicators = 0

    // Neighbour list collapse / timing advance near zero (CellularNeighbourWatch): weak
    // signals that corroborate whatever else is found below.
    val radioWatch = radioWatchContribution()
    // Place-based rules (CellularNeighbourhoodWatch.kt): the serving cell against what this
    // phone recorded at this place, and its timing advance against its own history here.
    val hood = neighbourhoodContribution()

    // 1. CRITICAL: Suspicious MCC/MNC - always flag
    if (mccMnc in SUSPICIOUS_MCC_MNC) {
        val enrichedFactors = buildCellularContributingFactors(analysis) + listOf(
            "Test network MCC/MNC detected",
            "Network: $mccMnc"
        ) + radioWatch.factors + hood.factors
        reportAnomalyImproved(
            type = AnomalyType.SUSPICIOUS_NETWORK,
            description = "Connected to suspicious test network",
            technicalDetails = buildCellularTechnicalDetails(analysis, current, previous),
            contributingFactors = enrichedFactors,
            confidence = AnomalyConfidence.CRITICAL,
            current = current,
            previous = previous,
            // Severity is derived from the IMSI score, which has no term for a test network
            // ID. Without the floor a test network on an otherwise quiet LTE cell scored
            // under 30, was rated INFO and was dropped by the detection handler.
            analysis = analysis.copy(imsiCatcherScore = suspiciousNetworkScore(analysis.imsiCatcherScore))
        )
        return // Don't analyze further - this is definitive
    }

    // 2. Downgrade from 3G/4G/5G to 2G. What is measured is the radio generation; the
    // cipher in use is not readable by the app, and the wording says so.
    if (CellularScoring.isDowngradeTo2g(previous.networkType, current.networkType)) {
        // Never below MEDIUM (CellularScoring.downgradeScore). Place-based rules that
        // already hold add their points (weights and reasons: NeighbourhoodScoring); most
        // can only hold a few samples after the change and then raise a follow-up report.
        val downgradeScore = CellularScoring.downgradeScore(
            (analysis.imsiCatcherScore + hood.points).coerceAtMost(100)
        )
        contributingFactors.add("Downgraded to 2G (cipher unknown): ${analysis.networkGenerationChange ?: "to 2G"}")
        totalScore += AnomalyType.ENCRYPTION_DOWNGRADE.baseScore

        // Use IMSI catcher score to boost confidence
        if (downgradeScore >= 70) {
            totalScore += 30
            contributingFactors.add("HIGH IMSI catcher signature ($downgradeScore%)")
        } else if (downgradeScore >= 50) {
            totalScore += 15
            contributingFactors.add("Moderate IMSI catcher signature ($downgradeScore%)")
        }

        // Additional factors from enrichment
        if (analysis.downgradeWithSignalSpike) {
            contributingFactors.add("Downgrade with signal spike (+${analysis.signalDeltaDbm} dBm)")
            totalScore += 15
        }
        if (analysis.downgradeWithNewTower) {
            contributingFactors.add("Downgrade to unknown cell tower")
            totalScore += 10
        }
        if (isStationary) {
            contributingFactors.add("Device is ${analysis.movementType.displayName.lowercase()}")
            totalScore += 15
        }
        if (analysis.impossibleSpeed) {
            contributingFactors.add("Impossible movement detected (${String.format("%.0f", analysis.speedKmh)} km/h)")
            totalScore += 20
        }
        if (radioWatch.active) {
            contributingFactors.addAll(radioWatch.factors)
            totalScore += radioWatch.points
        }
        if (hood.active) {
            contributingFactors.addAll(hood.factors)
            totalScore += hood.points
            neighbourhoodReported()
        }

        // 2G downgrade is always at least MEDIUM, but boost based on IMSI score
        val confidence = when {
            downgradeScore >= 90 || totalScore >= 100 -> AnomalyConfidence.CRITICAL
            downgradeScore >= 70 || totalScore >= 85 -> AnomalyConfidence.HIGH
            else -> AnomalyConfidence.MEDIUM
        }

        val scored = analysis.copy(imsiCatcherScore = downgradeScore)
        reportAnomalyImproved(
            type = AnomalyType.ENCRYPTION_DOWNGRADE,
            description = "Phone downgraded to 2G (cipher unknown) - IMSI catcher likelihood: $downgradeScore%",
            technicalDetails = buildCellularTechnicalDetails(scored, current, previous),
            contributingFactors = contributingFactors,
            confidence = confidence,
            current = current,
            previous = previous,
            analysis = scored
        )
        return
    }

    // Everything below is lower priority and respects the global cooldown
    if (inGlobalCooldown) {
        return
    }

    // 3. Cell tower changed - check context with enriched analysis and pattern heuristics
    if (current.cellId != previous.cellId && current.cellId != null) {
        // Check if this is a 5G handoff - these are MUCH more frequent and normal
        val is5GHandoff = current.networkType == TelephonyManager.NETWORK_TYPE_NR &&
            previous.networkType == TelephonyManager.NETWORK_TYPE_NR
        val isSameCarrier = current.mcc == previous.mcc && current.mnc == previous.mnc
        val isAggressiveHandoffCarrier = simTelephony.networkOperatorName in AGGRESSIVE_HANDOFF_CARRIERS

        // Record timeline event first
        addTimelineEvent(
            type = if (currentCellTrusted) CellularEventType.RETURNED_TO_TRUSTED else CellularEventType.CELL_HANDOFF,
            title = if (currentCellTrusted) "Returned to Known Cell" else if (is5GHandoff) "5G Cell Handoff" else "Cell Handoff",
            description = "Cell changed: ${previous.cellId ?: "?"} -> ${current.cellId} (${analysis.movementType.displayName}, ${String.format("%.0f", analysis.distanceMeters)}m)",
            cellId = current.cellId.toString(),
            networkType = getNetworkTypeName(current.networkType),
            signalStrength = current.signalStrength
        )

        // ===== STATIONARY CELL CHANGE PATTERN ANALYSIS =====
        // Track cell changes while stationary for pattern detection
        if (isStationary) {
            trackStationaryCellChange(previous.cellId, current.cellId)
        }

        // Analyze stationary cell change patterns
        val stationaryPattern = analyzeStationaryCellPattern(previous.cellId, current.cellId)

        // Use enriched movement analysis for better detection
        if (isStationary && !currentCellTrusted) {
            // 5G networks do frequent handoffs even while stationary - this is NORMAL behavior
            // Only flag if:
            // 1. IMSI catcher score is significant (>= 40%)
            // 2. OR there are multiple other suspicious factors
            // 3. AND it's NOT a same-carrier 5G handoff on an aggressive handoff carrier
            val shouldSuppress5GHandoff = is5GHandoff && isSameCarrier &&
                (isAggressiveHandoffCarrier || analysis.imsiCatcherScore < NR_5G_MINIMUM_IMSI_SCORE_TO_REPORT)

            // NEW: Check for quick return pattern (network optimization, not threat)
            if (stationaryPattern.isQuickReturn) {
                Log.d(TAG, "Quick return pattern detected - likely network optimization, suppressing")
                contributingFactors.add("Note: Quick return to original cell detected (likely network optimization)")
                // Don't add score - this is likely benign
            } else if (shouldSuppress5GHandoff) {
                // Normal 5G handoff - don't report but log for debug
                Log.d(TAG, "Suppressing 5G handoff alert: same carrier, IMSI=${analysis.imsiCatcherScore}%")
            } else {
                // Stationary + new cell = potentially suspicious, but calibrate score based on patterns
                contributingFactors.add("Cell changed while ${analysis.movementType.displayName.lowercase()}")
                contributingFactors.add("New cell tower (trust: ${analysis.cellTrustScore}%)")
                corroboratingIndicators++

                // NEW: Score based on pattern, not just single event
                val baseHandoffScore = AnomalyType.STATIONARY_CELL_CHANGE.baseScore // Now 15 (was 50)

                // Add context-based scoring
                var patternScore = baseHandoffScore

                // Multiple changes in short window = more suspicious
                if (stationaryPattern.recentChangesCount >= 3) {
                    patternScore += 25
                    contributingFactors.add("${stationaryPattern.recentChangesCount} cell changes in ${stationaryChangeWindowMs / 60000} minutes while stationary")
                } else if (stationaryPattern.recentChangesCount >= 2) {
                    patternScore += 10
                    contributingFactors.add("${stationaryPattern.recentChangesCount} cell changes recently while stationary")
                }

                // Oscillating between same cells = network issue, not threat
                if (stationaryPattern.isOscillating) {
                    patternScore -= 10 // Reduce suspicion
                    contributingFactors.add("Note: Oscillating between same cells (likely edge-of-coverage)")
                }

                // Unknown cell that's never been seen anywhere = more suspicious
                if (analysis.cellTrustScore == 0 && !analysis.isInFamiliarArea) {
                    patternScore += 15
                    contributingFactors.add("Completely unknown cell in unfamiliar area")
                }

                // 5G same-carrier handoffs are less suspicious
                if (is5GHandoff && isSameCarrier) {
                    patternScore -= 5
                }

                totalScore += patternScore.coerceAtLeast(0)

                // Check for impossible movement (potential IMSI catcher mobility)
                if (analysis.impossibleSpeed) {
                    contributingFactors.add("IMPOSSIBLE movement: ${String.format("%.0f", analysis.speedKmh)} km/h")
                    totalScore += 25
                }
            }
        } else if (isStationary && currentCellTrusted) {
            // Stationary but returned to known cell - probably normal
            addTimelineEvent(
                type = CellularEventType.CELL_HANDOFF,
                title = "Normal Handoff",
                description = "Switched to trusted cell ${current.cellId} (trust: ${analysis.cellTrustScore}%)",
                cellId = current.cellId.toString(),
                networkType = getNetworkTypeName(current.networkType),
                signalStrength = current.signalStrength,
                threatLevel = ThreatLevel.INFO
            )
            // Don't report as anomaly - this is normal behavior
        } else if (!isStationary) {
            // Moving - cell changes are expected, but check for impossible speed
            if (analysis.impossibleSpeed) {
                contributingFactors.add("IMPOSSIBLE movement speed: ${String.format("%.0f", analysis.speedKmh)} km/h")
                totalScore += 30
            }
        }
    }

    // 4. Check for rapid cell switching
    val recentChanges = countRecentCellChanges(60_000)
    // Unknown movement keeps the stricter (stationary) switching threshold
    val switchThreshold = if (isStationary || !movementKnown) rapidSwitchCountStationary else rapidSwitchCountMoving

    val rapidSwitching = recentChanges > switchThreshold
    if (rapidSwitching) {
        contributingFactors.add("$recentChanges cell changes in last minute")
        contributingFactors.add("Movement: ${analysis.movementType.displayName}")
        totalScore += AnomalyType.RAPID_CELL_SWITCHING.baseScore

        if (isStationary) {
            totalScore += 25 // Much more suspicious if not moving
            corroboratingIndicators++
        }
    }

    // 5. Check for signal spike - now with enriched context
    if (analysis.signalSpikeDetected) {
        contributingFactors.add("Signal spiked +${analysis.signalDeltaDbm}dBm in ${timeSinceLastSnapshot/1000}s")
        totalScore += AnomalyType.SIGNAL_SPIKE.baseScore
        corroboratingIndicators++

        // More suspicious if combined with cell change
        if (current.cellId != previous.cellId) {
            contributingFactors.add("Combined with cell tower change")
            totalScore += 15
        }
    }

    // 7. LAC/TAC anomaly
    if (analysis.lacTacChanged) {
        contributingFactors.add("Location area code changed without cell change")
        totalScore += AnomalyType.LAC_TAC_ANOMALY.baseScore
        corroboratingIndicators++
    }

    // 8. The network (MCC+MNC) changed between two consecutive snapshots
    if (analysis.operatorChanged) {
        contributingFactors.add("Network (MCC-MNC) changed: ${previous.mcc}-${previous.mnc} -> $mccMnc")
        totalScore += 20
        corroboratingIndicators++
    }

    // 6. Unknown cell in a familiar area. It raises a report of its own once per visit to
    // the cell; after that it only adds to a report something else started. It used to
    // re-fire on every signal update while camped on the cell, and since every anomaly holds
    // back the cell's trust, a new legitimate tower near home could never become trusted.
    val otherFindings = contributingFactors.any { !it.startsWith("Note:") }
    val cellKey = trustKey(current)
    if (!currentCellTrusted && analysis.isInFamiliarArea && (otherFindings || cellKey != unknownCellNotedKey)) {
        contributingFactors.add("Unknown cell (trust: ${analysis.cellTrustScore}%) in familiar area (${analysis.nearbyTrustedCells} trusted cells nearby)")
        totalScore += AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA.baseScore
        corroboratingIndicators++
        unknownCellNotedKey = cellKey
    }

    // Indicators that are part of the IMSI score but had no factor of their own here. They
    // join a report that has other findings; alone they start none.
    val hasFindings = contributingFactors.any { !it.startsWith("Note:") }
    if (analysis.impossibleSpeed) corroboratingIndicators++
    if (hasFindings && !currentCellTrusted && current.signalStrength >= SUSPICIOUSLY_STRONG_SIGNAL_DBM) {
        contributingFactors.add("Very strong signal (${current.signalStrength} dBm) from a cell this phone does not trust")
        corroboratingIndicators++
    }
    if (hasFindings && !currentCellTrusted && CellularScoring.hasSuspiciousIdentity(current)) {
        contributingFactors.add("Area code or cell ID typical of test equipment (LAC/TAC ${current.tac ?: current.lac ?: "?"}, cell ${current.cellId ?: "?"})")
        corroboratingIndicators++
    }

    // 9. Neighbour list collapse / timing advance near zero. They join any report that has
    // other factors; on their own they are reported once, when a rule starts to hold.
    val otherFactorCount = contributingFactors.count { !it.startsWith("Note:") }
    val radioWatchCounts = radioWatch.active && (otherFactorCount > 0 || radioWatch.reportType != null)
    if (radioWatchCounts) contributingFactors.addAll(radioWatch.factors)
    // 10. Place-based rules, on the same terms
    val hoodCounts = hood.active && (otherFactorCount > 0 || hood.reportType != null)
    if (hoodCounts) contributingFactors.addAll(hood.factors)

    // Determine if we should report based on total score and factors.
    // The IMSI score has no terms for rapid switching, signal spikes, unknown cells in a
    // familiar area, LAC/TAC anomalies or the stationary-pattern bonuses, so fold the
    // accumulated behaviour score in. Otherwise e.g. a dozen cell changes a minute while
    // stationary scores 10 and is never even logged.
    val behaviourScore = (analysis.imsiCatcherScore + totalScore / 3).coerceIn(0, 100)
    if (radioWatchCounts) corroboratingIndicators++
    if (hoodCounts) corroboratingIndicators += hood.indicators
    // Several weak indicators agreeing are rated MEDIUM / HIGH even when their sum is low:
    // this is the only way a catcher that keeps the phone on 4G/5G shows up at all.
    val scoreWithoutRadioWatch = maxOf(
        analysis.imsiCatcherScore, behaviourScore, CellularScoring.corroborationFloor(corroboratingIndicators)
    )
    // Added on top, and capped at MEDIUM when nothing else was found (RadioWatchScoring)
    val scoreWithRadioWatch = if (radioWatchCounts) {
        RadioWatchScoring.score(
            scoreWithoutRadioWatch, radioWatch.neighbourCollapse, radioWatch.timingAdvanceNear, otherFactorCount
        )
    } else scoreWithoutRadioWatch
    // The place-based rules are added on top as well. With nothing but weak rules found
    // their points cannot lift the score above MEDIUM; a score that is already higher (a
    // phone sitting on an untrusted 2G cell right after a downgrade) is kept.
    val effectiveScore = if (hoodCounts) {
        NeighbourhoodScoring.withWeakRules(
            scoreWithRadioWatch, hood.points, otherFactorCount,
            com.flockyou.detection.config.DetectionConstants.Cellular.RADIO_RULES_ALONE_MAX_SCORE
        )
    } else scoreWithRadioWatch
    if (radioWatchCounts && effectiveScore >= 15) radioWatchReported()
    if (hoodCounts && effectiveScore >= 15) neighbourhoodReported()
    val scoredAnalysis = if (effectiveScore != analysis.imsiCatcherScore) {
        analysis.copy(imsiCatcherScore = effectiveScore)
    } else analysis

    // Only report if the score reaches at least LOW concern level (30+)
    if (contributingFactors.isNotEmpty() && effectiveScore >= 30) {
        // Determine confidence based on factor quality and count
        val confidence = when {
            effectiveScore >= 90 -> AnomalyConfidence.CRITICAL
            effectiveScore >= 70 -> AnomalyConfidence.HIGH
            effectiveScore >= 50 -> AnomalyConfidence.MEDIUM
            else -> AnomalyConfidence.LOW
        }

        val primaryType = when {
            analysis.impossibleSpeed -> AnomalyType.CELL_TOWER_CHANGE // Likely spoofing/IMSI catcher
            // Checked before the string matching below: the rapid-switching factor
            // "Movement: Stationary" would otherwise be read as a stationary cell change.
            rapidSwitching -> AnomalyType.RAPID_CELL_SWITCHING
            contributingFactors.any { it.startsWith("Cell changed while", ignoreCase = true) } ->
                AnomalyType.STATIONARY_CELL_CHANGE
            contributingFactors.any { it.contains("signal spiked", ignoreCase = true) } ->
                AnomalyType.SIGNAL_SPIKE
            analysis.lacTacChanged -> AnomalyType.LAC_TAC_ANOMALY
            contributingFactors.any { it.contains("unknown", ignoreCase = true) } ->
                AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA
            // Lowest priority: only when no existing type describes the report
            radioWatchCounts -> radioWatch.reportType
                ?: if (radioWatch.neighbourCollapse) AnomalyType.NEIGHBOUR_LIST_COLLAPSE
                else AnomalyType.TIMING_ADVANCE_NEAR_ZERO
            hoodCounts -> hood.reportType ?: hood.primaryType
            else -> AnomalyType.CELL_TOWER_CHANGE
        }

        // Build a specific description based on the primary anomaly type and factors
        val specificDescription = buildSpecificAnomalyDescription(primaryType, analysis, contributingFactors)

        reportAnomalyImproved(
            type = primaryType,
            description = specificDescription,
            technicalDetails = buildCellularTechnicalDetails(analysis, current, previous),
            contributingFactors = contributingFactors,
            confidence = confidence,
            current = current,
            previous = previous,
            analysis = scoredAnalysis
        )
    } else if (contributingFactors.isNotEmpty() && effectiveScore >= 15) {
        // Low score (15-29) - log to timeline as informational, don't alert
        addTimelineEvent(
            type = CellularEventType.CELL_HANDOFF,
            title = "Cell Activity (Normal)",
            description = "${contributingFactors.firstOrNull() ?: "Cell network change"} - IMSI score: ${effectiveScore}% (below alert threshold)",
            cellId = current.cellId?.toString(),
            networkType = getNetworkTypeName(current.networkType),
            signalStrength = current.signalStrength,
            threatLevel = ThreatLevel.INFO
        )
    }
    // Below 15% IMSI score - don't report at all, this is normal network behavior
}

/**
 * Build a specific, contextual description for the anomaly instead of generic text.
 */
private fun CellularMonitor.buildSpecificAnomalyDescription(
    type: AnomalyType,
    analysis: CellularAnomalyAnalysis,
    factors: List<String>
): String {
    val sb = StringBuilder()

    when (type) {
        AnomalyType.STATIONARY_CELL_CHANGE -> {
            sb.append("Cell tower changed while you were stationary")
            if (analysis.cellTrustScore < 30) {
                sb.append(" to an unfamiliar tower")
            }
            if (factors.any { it.contains("changes in") }) {
                val countMatch = factors.find { it.contains("changes in") }
                sb.append(". $countMatch")
            }
        }
        AnomalyType.RAPID_CELL_SWITCHING -> {
            sb.append("Rapid cell tower switching detected")
            val countMatch = factors.find { it.contains("cell changes") }
            countMatch?.let { sb.append(": $it") }
        }
        AnomalyType.SIGNAL_SPIKE -> {
            sb.append("Unusual signal spike detected")
            if (analysis.signalDeltaDbm > 0) {
                sb.append(" (+${analysis.signalDeltaDbm} dBm)")
            }
        }
        AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> {
            sb.append("Unknown cell tower appeared in an area where you've been before")
        }
        AnomalyType.NEIGHBOUR_LIST_COLLAPSE -> {
            sb.append("Neighbour cells disappeared while the serving cell stayed strong")
        }
        AnomalyType.TIMING_ADVANCE_NEAR_ZERO -> {
            sb.append("Strong cell this phone does not know reports a distance near zero")
        }
        AnomalyType.NEIGHBOURHOOD_ANOMALY -> {
            sb.append("The serving cell does not match what this phone recorded at this place")
        }
        AnomalyType.TIMING_ADVANCE_MISMATCH -> {
            sb.append("The serving cell reports a distance far from its earlier readings at this spot")
        }
        AnomalyType.CELL_TOWER_CHANGE -> {
            if (analysis.impossibleSpeed) {
                sb.append("Cell tower change with impossible movement speed (${String.format("%.0f", analysis.speedKmh)} km/h) - possible IMSI catcher")
            } else {
                sb.append("Suspicious cell tower change detected")
            }
        }
        else -> {
            sb.append(type.displayName)
        }
    }

    return sb.toString()
}

private fun CellularMonitor.reportAnomalyImproved(
    type: AnomalyType,
    description: String,
    technicalDetails: String,
    contributingFactors: List<String>,
    confidence: AnomalyConfidence,
    current: CellSnapshot,
    previous: CellSnapshot,
    analysis: CellularAnomalyAnalysis? = null
) {
    val now = elapsedClock()
    // Before the rate limit: a suppressed repeat is still an anomaly of this cell
    holdTrustAfterAnomaly(current.cellId)

    // Rate limit same anomaly type - thread-safe access.
    // An encryption downgrade is a one-shot transition, so it only gets a short limit:
    // a second forced downgrade a few seconds later must not be dropped.
    val typeInterval = if (type == AnomalyType.ENCRYPTION_DOWNGRADE) {
        minOf(minAnomalyIntervalMs, EDGE_TRIGGERED_ANOMALY_INTERVAL_MS)
    } else {
        minAnomalyIntervalMs
    }
    val lastTime = synchronized(anomalyTimesLock) { lastAnomalyTimes[type] }
    if (lastTime != null && now - lastTime < typeInterval) {
        return
    }
    synchronized(anomalyTimesLock) {
        lastAnomalyTimes[type] = now
    }
    lastAnyAnomalyTime = now // Update global cooldown

    val imsiScore = analysis?.imsiCatcherScore ?: 0

    // FIXED: Severity MUST match the IMSI likelihood score
    // Score 90-100 = CRITICAL (immediate threat)
    // Score 70-89 = HIGH (confirmed surveillance indicators)
    // Score 50-69 = MEDIUM (likely surveillance equipment)
    // Score 30-49 = LOW (possible, continue monitoring)
    // Score 0-29 = INFO (notable but not threatening)
    val severity = CellularScoring.severityForScore(imsiScore)

    // Downgrade to 2G: tell the user about the "Allow 2G" setting (CellularTwoGGuidance.kt)
    val guidance = if (type == AnomalyType.ENCRYPTION_DOWNGRADE) twoGGuidance() else null

    // Build rich, actionable description
    val enrichedDescription = buildRichDescription(type, analysis, contributingFactors, imsiScore) +
        (guidance?.let { "\n\n$it" } ?: "")

    val anomaly = CellularAnomaly(
        type = type,
        severity = severity,
        confidence = confidence,
        description = enrichedDescription,
        technicalDetails = technicalDetails + simNote(),
        cellId = current.cellId,
        previousCellId = previous.cellId,
        signalStrength = current.signalStrength,
        previousSignalStrength = previous.signalStrength,
        networkType = getNetworkTypeName(current.networkType),
        previousNetworkType = getNetworkTypeName(previous.networkType),
        mccMnc = "${current.mcc}-${current.mnc}",
        latitude = currentLatitude,
        longitude = currentLongitude,
        contributingFactors = contributingFactors,
        analysis = analysis,  // Include full heuristics analysis for LLM
        lac = current.lac,
        tac = current.tac,
        twoGGuidance = guidance
    )

    addDetectedAnomaly(anomaly)
    // Let the privileged features react (network scan, optional 2G lockout)
    oemTelephonyMonitor.onHeuristicAnomaly(anomaly)

    // Add to timeline with enriched info
    val timelineTitle = if (analysis != null && analysis.imsiCatcherScore >= 50) {
        "${type.emoji} ${type.displayName} (IMSI: ${analysis.imsiCatcherScore}%)"
    } else {
        "${type.emoji} ${type.displayName}"
    }

    addTimelineEvent(
        type = CellularEventType.ANOMALY_DETECTED,
        title = timelineTitle,
        description = enrichedDescription,
        cellId = current.cellId?.toString(),
        networkType = getNetworkTypeName(current.networkType),
        signalStrength = current.signalStrength,
        isAnomaly = true,
        threatLevel = severity
    )

    // Enhanced logging with IMSI catcher score
    val imsiInfo = analysis?.let { " | IMSI Score: ${it.imsiCatcherScore}%" } ?: ""
    // No description: it can carry cell ids
    Log.w(TAG, "ANOMALY [${confidence.displayName}]: ${type.displayName} (${severity.name})$imsiInfo")
}

internal fun CellularMonitor.isInFamiliarArea(): Boolean {
    val lat = currentLatitude ?: return false
    val lon = currentLongitude ?: return false

    // BUG FIX: Require at least 2 TRUSTED cells (seen 5+ times) near this location
    // to consider it a "familiar area". Previously any single cell sighting made
    // everywhere "familiar", causing too many false positives.
    val trustedCellsNearby = trustedCells.values.count { cell ->
        // Only count cells that are actually trusted (seen enough times)
        isTrustedInfo(cell) &&
        cell.locations.any { (cellLat, cellLon) ->
            kotlin.math.abs(lat - cellLat) < TRUSTED_CELL_LOCATION_RADIUS &&
            kotlin.math.abs(lon - cellLon) < TRUSTED_CELL_LOCATION_RADIUS
        }
    }
    return trustedCellsNearby >= 2
}

private fun CellularMonitor.countRecentCellChanges(withinMs: Long): Int {
    // Take a thread-safe snapshot of cell history
    val historySnapshot = synchronized(cellHistoryLock) { cellHistory.toList() }
    return CellularScoring.countCellChanges(historySnapshot, elapsedClock() - withinMs)
}

internal fun CellularMonitor.hasLacTacAnomaly(previous: CellSnapshot, current: CellSnapshot): Boolean =
    CellularScoring.isLacTacAnomaly(previous, current)

/**
 * Track a stationary cell change event for pattern analysis.
 */
private fun CellularMonitor.trackStationaryCellChange(fromCellId: Long?, toCellId: Long?) {
    val now = elapsedClock()

    // Check if this is a return to a previous cell
    val isReturn = stationaryCellChanges.isNotEmpty() &&
        stationaryCellChanges.any { it.toCellId == fromCellId || it.fromCellId == toCellId }

    stationaryCellChanges.add(StationaryCellChangeEvent(
        timestamp = now,
        fromCellId = fromCellId,
        toCellId = toCellId,
        returnedToOriginal = isReturn
    ))

    // Clean up old entries
    val cutoff = now - stationaryChangeWindowMs
    stationaryCellChanges.removeAll { it.timestamp < cutoff }

    // Limit history size
    while (stationaryCellChanges.size > maxStationaryCellChangeHistory) {
        stationaryCellChanges.removeAt(0)
    }
}

/**
 * Analyze recent stationary cell changes to detect patterns.
 *
 * Heuristics:
 * - Quick return to original cell = likely network optimization (NOT suspicious)
 * - Oscillating between 2-3 cells = likely edge-of-coverage (less suspicious)
 * - Multiple unique cells = more suspicious
 * - Sustained change to unknown cell = most suspicious
 */
private fun CellularMonitor.analyzeStationaryCellPattern(fromCellId: Long?, toCellId: Long?): StationaryCellPatternResult {
    val now = elapsedClock()
    val cutoff = now - stationaryChangeWindowMs
    val recentChanges = stationaryCellChanges.filter { it.timestamp > cutoff }

    if (recentChanges.isEmpty()) {
        return StationaryCellPatternResult(
            recentChangesCount = 0,
            isQuickReturn = false,
            isOscillating = false,
            uniqueCellsCount = 0,
            timeSinceFirstChange = 0
        )
    }

    // Count unique cells involved in recent changes
    val uniqueCells = mutableSetOf<Long>()
    recentChanges.forEach { change ->
        change.fromCellId?.let { uniqueCells.add(it) }
        change.toCellId?.let { uniqueCells.add(it) }
    }

    // Check for quick return pattern:
    // If we changed FROM cell A TO cell B, and now we're changing back TO cell A
    // within the quick return threshold, this is likely network optimization
    // (i.e. an earlier change LEFT the cell we are now arriving on). Matching on
    // change.toCellId == fromCellId is true for any two consecutive hops (X -> A -> B).
    val isQuickReturn = toCellId != null && recentChanges.any { change ->
        change.fromCellId == toCellId &&
        (now - change.timestamp) < quickReturnThresholdMs
    }

    // Check for oscillation pattern:
    // If we're bouncing between the same 2-3 cells, this is usually edge-of-coverage
    val isOscillating = uniqueCells.size <= 3 && recentChanges.size >= 3 &&
        recentChanges.count { it.returnedToOriginal } >= recentChanges.size / 2

    val timeSinceFirst = if (recentChanges.isNotEmpty()) {
        now - recentChanges.first().timestamp
    } else 0L

    return StationaryCellPatternResult(
        recentChangesCount = recentChanges.size,
        isQuickReturn = isQuickReturn,
        isOscillating = isOscillating,
        uniqueCellsCount = uniqueCells.size,
        timeSinceFirstChange = timeSinceFirst
    )
}
