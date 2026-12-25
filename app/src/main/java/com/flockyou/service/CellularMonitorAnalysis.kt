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
import com.flockyou.service.CellularMonitor.Companion.NR_5G_MINIMUM_IMSI_SCORE_TO_REPORT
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
    // Key of the serving cell for the indicators collected across passes (CellularEvidence.kt)
    val cellKey = evidenceKey(current)
    sim.testNetworkCamps.onServing(cellKey, now)

    // The generation to compare with: the previous snapshot's, or the last known one when the
    // modem reported no radio type for it (LTE -> unknown -> GSM is still a downgrade)
    val generationReference = CellularScoring.generationReference(previous.networkType, sim.lastKnownNetworkType)

    // Build comprehensive analysis using enrichment functions
    val analysis = buildCellularAnalysis(current, previous, generationReference)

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

    // Neighbour list collapse / timing advance near zero (CellularNeighbourWatch): weak
    // signals that corroborate whatever else is found below.
    val radioWatch = radioWatchContribution()
    // Place-based rules (CellularNeighbourhoodWatch.kt): the serving cell against what this
    // phone recorded at this place, and its timing advance against its own history here.
    val hood = neighbourhoodContribution()

    // 1. CRITICAL: test / reserved network ID. Reported once per camped cell (CampedTestNetworkReports).
    if (mccMnc in SUSPICIOUS_MCC_MNC) {
        val enrichedFactors = buildCellularContributingFactors(analysis) + listOf(
            "Test network MCC/MNC detected",
            "Network: $mccMnc"
        ) + radioWatch.factors + hood.factors
        val campKey = cellKey ?: "plmn:$mccMnc"
        // Severity is derived from the IMSI score, which has no term for a test network
        // ID. Without the floor a test network on an otherwise quiet LTE cell scored
        // under 30, was rated INFO and was dropped by the detection handler.
        val scored = analysis.copy(imsiCatcherScore = suspiciousNetworkScore(analysis.imsiCatcherScore))
        val decision = sim.testNetworkCamps.onTestNetwork(campKey, now)
        if (decision is CampedTestNetworkReports.Decision.Quiet) {
            holdTrustAfterAnomaly(current.cellId)
            return
        }
        val id = reportAnomalyImproved(
            type = AnomalyType.SUSPICIOUS_NETWORK,
            description = "Connected to suspicious test network",
            technicalDetails = buildCellularTechnicalDetails(scored, current, previous),
            contributingFactors = enrichedFactors,
            confidence = AnomalyConfidence.CRITICAL,
            current = current,
            previous = previous,
            analysis = scored,
            resightingOf = (decision as? CampedTestNetworkReports.Decision.Resight)?.anomalyId
        )
        if (decision is CampedTestNetworkReports.Decision.Report && id != null) {
            sim.testNetworkCamps.reported(campKey, id, now)
        }
        return // Don't analyze further - this is definitive
    }

    // 2. Downgrade from 3G/4G/5G to 2G. What is measured is the radio generation; the
    // cipher in use is not readable by the app, and the wording says so.
    if (CellularScoring.isDowngradeTo2g(generationReference, current.networkType)) {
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
            contributingFactors.add(
                if (analysis.signalSpikeDetected) "Downgrade with signal spike (+${analysis.signalDeltaDbm} dBm)"
                else "Downgrade onto an unusually strong cell (${current.signalStrength} dBm)"
            )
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
        // The same 2G cell again with nothing new updates the row of its first alert (DowngradeReports)
        val downgradeKey = DowngradeReports.cellKey(current)
        val physicalId = DowngradeReports.physicalId(current)
        val downgradeLevel = CellularScoring.severityForScore(downgradeScore)
        val signs = DowngradeSign.of(analysis, isStationary, radioWatch, hood)
        val downgradeDecision = sim.downgradeReports.decide(downgradeKey, physicalId, downgradeLevel, signs, now)
        val downgradeId = reportAnomalyImproved(
            type = AnomalyType.ENCRYPTION_DOWNGRADE,
            description = "Phone downgraded to 2G (cipher unknown) - IMSI catcher likelihood: $downgradeScore%",
            technicalDetails = buildCellularTechnicalDetails(scored, current, previous),
            contributingFactors = contributingFactors,
            confidence = confidence,
            current = current,
            previous = previous,
            analysis = scored,
            resightingOf = (downgradeDecision as? DowngradeReports.Decision.Resight)?.anomalyId
        )
        if (downgradeId != null && downgradeDecision is DowngradeReports.Decision.Report) {
            sim.downgradeReports.reported(downgradeKey, physicalId, downgradeId, downgradeLevel, signs, now)
        }
        return
    }

    // Everything below is lower priority and respects the global cooldown
    if (inGlobalCooldown) {
        return
    }

    // Independent facts about this serving cell seen on this pass (CellFact). They are
    // counted together with the facts of earlier passes on the same cell, below.
    val facts = ArrayList<FactObservation>()
    fun note(fact: CellFact, type: AnomalyType, factor: String) {
        facts += FactObservation(fact, type, factor)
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
            } else if (patternOn(AnomalyType.STATIONARY_CELL_CHANGE)) {
                // Stationary + new cell = potentially suspicious, but calibrate score based on patterns
                contributingFactors.add("Cell changed while ${analysis.movementType.displayName.lowercase()}")
                contributingFactors.add("New cell tower (trust: ${analysis.cellTrustScore}%)")
                note(
                    CellFact.NEW_CELL_HERE, AnomalyType.STATIONARY_CELL_CHANGE,
                    "Cell changed while ${analysis.movementType.displayName.lowercase()} to a cell this phone does not trust (trust: ${analysis.cellTrustScore}%)"
                )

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
                if (analysis.impossibleSpeed && patternOn(AnomalyType.CELL_TOWER_CHANGE)) {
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
            if (analysis.impossibleSpeed && patternOn(AnomalyType.CELL_TOWER_CHANGE)) {
                contributingFactors.add("IMPOSSIBLE movement speed: ${String.format("%.0f", analysis.speedKmh)} km/h")
                totalScore += 30
            }
        }
    }

    // 4. Check for rapid cell switching
    val recentChanges = countRecentCellChanges(60_000)
    // Unknown movement keeps the stricter (stationary) switching threshold
    val switchThreshold = if (isStationary || !movementKnown) rapidSwitchCountStationary else rapidSwitchCountMoving

    val rapidSwitching = recentChanges > switchThreshold && patternOn(AnomalyType.RAPID_CELL_SWITCHING)
    if (rapidSwitching) {
        contributingFactors.add("$recentChanges cell changes in last minute")
        // Unknown movement is not "Stationary": the speed then reads 0 only for want of a fix pair
        contributingFactors.add(
            if (movementKnown) "Movement: ${analysis.movementType.displayName}"
            else "Movement: unknown (no two recent distinct location fixes)"
        )
        totalScore += AnomalyType.RAPID_CELL_SWITCHING.baseScore

        if (isStationary) {
            totalScore += 25 // Much more suspicious if not moving
            note(CellFact.RAPID_SWITCHING, AnomalyType.RAPID_CELL_SWITCHING, "$recentChanges cell changes in the last minute while standing still")
        }
    }

    // 5. Check for signal spike - now with enriched context
    if (analysis.signalSpikeDetected && patternOn(AnomalyType.SIGNAL_SPIKE)) {
        contributingFactors.add("Signal spiked +${analysis.signalDeltaDbm}dBm in ${timeSinceLastSnapshot/1000}s")
        totalScore += AnomalyType.SIGNAL_SPIKE.baseScore
        note(CellFact.PROXIMITY, AnomalyType.SIGNAL_SPIKE, "Signal jumped +${analysis.signalDeltaDbm} dB in ${timeSinceLastSnapshot / 1000}s")

        // More suspicious if combined with cell change
        if (current.cellId != previous.cellId) {
            contributingFactors.add("Combined with cell tower change")
            totalScore += 15
        }
    }

    // 7. LAC/TAC anomaly
    if (analysis.lacTacChanged && patternOn(AnomalyType.LAC_TAC_ANOMALY)) {
        contributingFactors.add("Location area code changed without cell change")
        totalScore += AnomalyType.LAC_TAC_ANOMALY.baseScore
        note(CellFact.AREA_CODE_CHANGE, AnomalyType.LAC_TAC_ANOMALY, "Location area code changed without a change of cell")
    }

    // 8. The network (MCC+MNC) changed between two consecutive snapshots
    if (analysis.operatorChanged && patternOn(AnomalyType.CELL_TOWER_CHANGE)) {
        val text = "Network (MCC-MNC) changed: ${previous.mcc}-${previous.mnc} -> $mccMnc"
        contributingFactors.add(text)
        totalScore += 20
        note(CellFact.NETWORK_CHANGE, AnomalyType.CELL_TOWER_CHANGE, text)
    }

    // 8b. Shared international network code (MCC 901): unusual for a land cell, not definitive
    // (CellularScoring.isSharedInternationalMcc). Starts a report once per cell; after that it
    // joins reports other findings start.
    if (CellularScoring.isSharedInternationalMcc(current.mcc) && patternOn(AnomalyType.SUSPICIOUS_NETWORK)) {
        val text = "Network $mccMnc uses the shared international code range 901 (satellite, maritime and " +
            "global operators), which is unusual for a land cell"
        val firstTime = cellKey == null || !sim.cellEvidence.holds(cellKey, CellFact.UNUSUAL_NETWORK, now)
        if (firstTime || contributingFactors.any { !it.startsWith("Note:") }) {
            contributingFactors.add(text)
            totalScore += 20
        }
        note(CellFact.UNUSUAL_NETWORK, AnomalyType.SUSPICIOUS_NETWORK, text)
    }

    // 6. Unknown cell in a familiar area. It raises a report of its own once per visit to
    // the cell; after that it only adds to a report something else started. It used to
    // re-fire on every signal update while camped on the cell, and since every anomaly holds
    // back the cell's trust, a new legitimate tower near home could never become trusted.
    // The fact itself (NEW_CELL_HERE) is noted on every pass: it is the same fact as a change
    // of cell while standing still and counts once with it.
    val otherFindings = contributingFactors.any { !it.startsWith("Note:") }
    val trustCellKey = trustKey(current)
    val unknownHere = !currentCellTrusted && analysis.isInFamiliarArea && patternOn(AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA)
    if (unknownHere) {
        val text = "Unknown cell (trust: ${analysis.cellTrustScore}%) in familiar area (${analysis.nearbyTrustedCells} trusted cells nearby)"
        if (otherFindings || trustCellKey != unknownCellNotedKey) {
            contributingFactors.add(text)
            totalScore += AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA.baseScore
            unknownCellNotedKey = trustCellKey
        }
        note(CellFact.NEW_CELL_HERE, AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA, text)
    }

    // Indicators that are part of the IMSI score but had no factor of their own here. They
    // join a report that has other findings; alone they start none. They are noted as facts
    // of the cell on every pass.
    val hasFindings = contributingFactors.any { !it.startsWith("Note:") }
    if (analysis.impossibleSpeed && patternOn(AnomalyType.CELL_TOWER_CHANGE)) {
        note(CellFact.IMPOSSIBLE_MOVE, AnomalyType.CELL_TOWER_CHANGE, "Impossible movement: ${String.format("%.0f", analysis.speedKmh)} km/h between accurate fixes")
    }
    if (!currentCellTrusted && CellularScoring.isUnusuallyStrong(current.networkType, current.signalStrength) &&
        patternOn(AnomalyType.SIGNAL_SPIKE)) {
        val text = "Very strong signal (${current.signalStrength} dBm) from a cell this phone does not trust"
        if (hasFindings) contributingFactors.add(text)
        note(CellFact.PROXIMITY, AnomalyType.SIGNAL_SPIKE, text)
    }
    if (!currentCellTrusted && CellularScoring.hasSuspiciousIdentity(current) && patternOn(AnomalyType.CELL_TOWER_CHANGE)) {
        val text = "Area code or cell ID typical of test equipment (LAC/TAC ${current.tac ?: current.lac ?: "?"}, cell ${current.cellId ?: "?"})"
        if (hasFindings) contributingFactors.add(text)
        note(CellFact.TEST_IDENTITY, AnomalyType.CELL_TOWER_CHANGE, text)
    }
    if (unknownHere) {
        foreignAreaCodeFactor(current)?.let { text ->
            if (hasFindings) contributingFactors.add(text)
            note(CellFact.FOREIGN_AREA_CODE, AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA, text)
        }
    }
    // The weak radio and place rules are facts of the cell while they hold
    if (radioWatch.neighbourCollapse) note(CellFact.NO_NEIGHBOURS, AnomalyType.NEIGHBOUR_LIST_COLLAPSE, NEIGHBOUR_COLLAPSE_FACTOR)
    if (radioWatch.timingAdvanceNear) note(CellFact.PROXIMITY, AnomalyType.TIMING_ADVANCE_NEAR_ZERO, TIMING_ADVANCE_NEAR_FACTOR)
    hood.factors.firstOrNull()?.let { first ->
        if (hood.servingNeverSeen || hood.identityReused) note(CellFact.PLACE_MISMATCH, AnomalyType.NEIGHBOURHOOD_ANOMALY, first)
    }
    if (hood.only2g) note(CellFact.ONLY_2G, AnomalyType.NEIGHBOURHOOD_ANOMALY, hood.factors.first { it.startsWith("No 4G/5G") })
    if (hood.timingAdvanceMismatch) note(CellFact.TIMING_MISMATCH, AnomalyType.TIMING_ADVANCE_MISMATCH, hood.factors.last())

    // 9. Neighbour list collapse / timing advance near zero. They join any report that has
    // other factors; on their own they are reported once, when a rule starts to hold.
    val otherFactorCount = contributingFactors.count { !it.startsWith("Note:") }
    val radioWatchCounts = radioWatch.active && (otherFactorCount > 0 || radioWatch.reportType != null)
    if (radioWatchCounts) contributingFactors.addAll(radioWatch.factors)
    // 10. Place-based rules, on the same terms
    val hoodCounts = hood.active && (otherFactorCount > 0 || hood.reportType != null)
    if (hoodCounts) contributingFactors.addAll(hood.factors)

    // Everything known about this cell, this pass and earlier ones (CellularEvidence.kt).
    // Distinct facts only: restatements of one fact count once.
    val evidence = cellKey?.let { sim.cellEvidence.observe(it, now, facts) }
    val indicatorCount = evidence?.count ?: facts.map { it.fact }.distinct().size

    // Determine if we should report based on total score and factors.
    // The IMSI score has no terms for rapid switching, signal spikes, unknown cells in a
    // familiar area, LAC/TAC anomalies or the stationary-pattern bonuses, so fold the
    // accumulated behaviour score in. Otherwise e.g. a dozen cell changes a minute while
    // stationary scores 10 and is never even logged.
    val behaviourScore = (analysis.imsiCatcherScore + totalScore / 3).coerceIn(0, 100)
    // Several weak indicators agreeing are rated MEDIUM / HIGH even when their sum is low:
    // this is the only way a catcher that keeps the phone on 4G/5G shows up at all.
    val scoreWithoutRadioWatch = maxOf(
        analysis.imsiCatcherScore, behaviourScore, CellularScoring.corroborationFloor(indicatorCount)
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
    val weakRulesScore = if (hoodCounts) {
        NeighbourhoodScoring.withWeakRules(
            scoreWithRadioWatch, hood.points, otherFactorCount,
            com.flockyou.detection.config.DetectionConstants.Cellular.RADIO_RULES_ALONE_MAX_SCORE
        )
    } else scoreWithRadioWatch
    // A cell this phone trusts with an unchanged identity: a full copy of it shows only as a
    // timing advance jump against a long record here, or a neighbour list collapse, while the
    // user stands still (CellularScoring.trustedCellCloneFloor).
    val cloneFloor = CellularScoring.trustedCellCloneFloor(
        trusted = currentCellTrusted,
        stationary = isStationary,
        solidTimingAdvanceMismatch = hood.timingAdvanceMismatch && hood.timingAdvanceSolid,
        neighbourCollapse = radioWatch.neighbourCollapse
    )
    val effectiveScore = maxOf(weakRulesScore, cloneFloor)
    if (radioWatchCounts && effectiveScore >= 15) radioWatchReported()
    if (hoodCounts && effectiveScore >= 15) neighbourhoodReported()
    val scoredAnalysis = if (effectiveScore != analysis.imsiCatcherScore) {
        analysis.copy(imsiCatcherScore = effectiveScore)
    } else analysis

    // The cell's evidence reached a higher level than was reported for it, also when this
    // pass found nothing new of its own (an indicator that joined silently)
    val severityNow = CellularScoring.severityForScore(effectiveScore).severity
    val escalated = evidence != null && evidence.count >= 3 && severityNow > evidence.reportedSeverity

    // Nothing but a reused physical identity that was already reported here for this cell ID:
    // no new row (CellNeighbourhoodWatch.reuseAlreadyReported). It is still an anomaly of the cell.
    val signNames = (evidence?.facts ?: facts.map { it.fact }).map { it.name }.toSet()
    val repeatedReuse = hood.onlyIdentityReused && otherFactorCount == 0 && !radioWatch.active && !escalated &&
        sim.neighbourhood.reuseAlreadyReported(severityNow, signNames, now)
    if (repeatedReuse) {
        if (hoodCounts) holdTrustAfterAnomaly(current.cellId)
        return
    }

    // Only report if the score reaches at least LOW concern level (30+)
    if ((contributingFactors.isNotEmpty() || escalated) && effectiveScore >= 30) {
        // Determine confidence based on factor quality and count
        val confidence = when {
            effectiveScore >= 90 -> AnomalyConfidence.CRITICAL
            effectiveScore >= 70 -> AnomalyConfidence.HIGH
            effectiveScore >= 50 -> AnomalyConfidence.MEDIUM
            else -> AnomalyConfidence.LOW
        }

        val primaryType = when {
            analysis.impossibleSpeed && patternOn(AnomalyType.CELL_TOWER_CHANGE) -> AnomalyType.CELL_TOWER_CHANGE // Likely spoofing/IMSI catcher
            // Checked before the string matching below: the rapid-switching factor
            // "Movement: Stationary" would otherwise be read as a stationary cell change.
            rapidSwitching -> AnomalyType.RAPID_CELL_SWITCHING
            contributingFactors.any { it.startsWith("Cell changed while", ignoreCase = true) } ->
                AnomalyType.STATIONARY_CELL_CHANGE
            contributingFactors.any { it.contains("signal spiked", ignoreCase = true) } ->
                AnomalyType.SIGNAL_SPIKE
            analysis.lacTacChanged && patternOn(AnomalyType.LAC_TAC_ANOMALY) -> AnomalyType.LAC_TAC_ANOMALY
            contributingFactors.any { it.contains("unknown", ignoreCase = true) } ->
                AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA
            // Lowest priority: only when no existing type describes the report
            radioWatchCounts -> radioWatch.reportType
                ?: if (radioWatch.neighbourCollapse) AnomalyType.NEIGHBOUR_LIST_COLLAPSE
                else AnomalyType.TIMING_ADVANCE_NEAR_ZERO
            hoodCounts -> hood.reportType ?: hood.primaryType
            // Raised by the cell's earlier evidence alone
            contributingFactors.none { !it.startsWith("Note:") } && evidence != null && evidence.types.isNotEmpty() ->
                evidence.types.first()
            else -> AnomalyType.CELL_TOWER_CHANGE
        }

        // Build a specific description based on the primary anomaly type and factors
        val specificDescription = buildSpecificAnomalyDescription(primaryType, analysis, contributingFactors)

        // The report names everything known about the cell, also what earlier passes found
        val reportFactors = contributingFactors.toMutableList()
        evidence?.factors?.forEach { if (it !in reportFactors) reportFactors.add(it) }
        if (cloneFloor > 0 && cloneFloor >= weakRulesScore) reportFactors.add(CLONE_FACTOR)

        // Rapid switching on the same cell within an open episode updates the episode's row;
        // a more severe report is still a new one (RapidSwitchEpisodes)
        val levelNow = CellularScoring.severityForScore(effectiveScore)
        val switchDecision = if (primaryType == AnomalyType.RAPID_CELL_SWITCHING) {
            sim.rapidSwitchEpisodes.decide(cellKey, levelNow, now)
        } else null
        val id = reportAnomalyImproved(
            type = primaryType,
            description = specificDescription,
            technicalDetails = buildCellularTechnicalDetails(analysis, current, previous) +
                (hood.earlierCellDetails?.let { "\n$it" } ?: ""),
            contributingFactors = reportFactors,
            confidence = confidence,
            current = current,
            previous = previous,
            analysis = scoredAnalysis,
            contributingTypes = ((evidence?.types ?: facts.map { it.type }) + primaryType).distinct(),
            resightingOf = (switchDecision as? RapidSwitchEpisodes.Decision.Resight)?.anomalyId,
            placeDetails = hood.earlierCellDetails
        )
        if (id != null && hoodCounts && hood.identityReused && switchDecision !is RapidSwitchEpisodes.Decision.Resight) {
            sim.neighbourhood.reuseReported(severityNow, signNames, now)
        }
        if (id != null && switchDecision is RapidSwitchEpisodes.Decision.Report) {
            sim.rapidSwitchEpisodes.reported(cellKey, id, levelNow, now)
        }
        if (id != null && cellKey != null) sim.cellEvidence.markReported(cellKey, severityNow)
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

/** Wording of the trusted-cell clone rule (CellularScoring.trustedCellCloneFloor). */
internal const val CLONE_FACTOR =
    "This phone has trusted this cell for a long time and its identity is unchanged; while you stand still, " +
        "this change is the only sign a copy of the cell would give. A network serving the cell from several " +
        "sites, or nearby cells going off air, can cause it too"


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

/**
 * Rate limit of the monitor's own anomaly list per anomaly type.
 *  - ENCRYPTION_DOWNGRADE: none. Each report is a 3G/4G/5G -> 2G transition, which cannot recur
 *    without the phone climbing back up first, so it limits itself; a second forced downgrade
 *    a few seconds later must not be dropped. (The former "10 s edge-triggered" limit was
 *    min(3 s, 10 s) = 3 s, i.e. never in effect.)
 *  - SUSPICIOUS_NETWORK: none here; it is reported once per camped cell
 *    (CampedTestNetworkReports), and the first report of a cell is never held back.
 *  - everything else: [CellularMonitor.minAnomalyIntervalMs].
 */
internal fun anomalyTypeIntervalMs(type: AnomalyType, defaultIntervalMs: Long): Long = when (type) {
    AnomalyType.ENCRYPTION_DOWNGRADE, AnomalyType.SUSPICIOUS_NETWORK -> 0L
    else -> defaultIntervalMs
}

/** @return the id of the anomaly raised, or null when the rate limit held it back */
private fun CellularMonitor.reportAnomalyImproved(
    type: AnomalyType,
    description: String,
    technicalDetails: String,
    contributingFactors: List<String>,
    confidence: AnomalyConfidence,
    current: CellSnapshot,
    previous: CellSnapshot,
    analysis: CellularAnomalyAnalysis? = null,
    contributingTypes: List<AnomalyType>? = null,
    resightingOf: String? = null,
    placeDetails: String? = null
): String? {
    val now = elapsedClock()
    // Before the rate limit: a suppressed repeat is still an anomaly of this cell
    holdTrustAfterAnomaly(current.cellId)

    // Rate limit same anomaly type - thread-safe access (anomalyTypeIntervalMs)
    val typeInterval = anomalyTypeIntervalMs(type, minAnomalyIntervalMs)
    val lastTime = synchronized(anomalyTimesLock) { lastAnomalyTimes[type] }
    if (typeInterval > 0 && lastTime != null && now - lastTime < typeInterval) {
        return null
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
        twoGGuidance = guidance,
        contributingTypes = contributingTypes,
        resightingOf = resightingOf,
        placeDetails = placeDetails
    )

    addDetectedAnomaly(anomaly)
    // A re-sighting only refreshes the stored report: no timeline entry, no privileged follow-up.
    // Except for a downgrade: the network scan and the 2G lockout must react to every one of them.
    if (resightingOf != null) {
        if (type == AnomalyType.ENCRYPTION_DOWNGRADE) oemTelephonyMonitor.onHeuristicAnomaly(anomaly)
        return anomaly.id
    }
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
    return anomaly.id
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
