package com.flockyou.ui.screens

import com.flockyou.data.model.*
import com.flockyou.service.CellularMonitor
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.lastSeenAt
import kotlinx.coroutines.flow.update

// ========== Filter / Sort Logic (extension functions on MainViewModel) ==========

fun MainViewModel.setSortOrder(order: SortOrder) {
    _uiState.update { it.copy(sortOrder = order) }
}

fun MainViewModel.setSearchQuery(query: String) {
    _uiState.update { it.copy(searchQuery = query) }
}

/** Show only [threatLevel] (null clears the threat filter). */
fun MainViewModel.setThreatFilter(threatLevel: ThreatLevel?) {
    _uiState.update { it.copy(filterThreatLevels = setOfNotNull(threatLevel)) }
}

/** Adds or removes one threat level; several can be chosen at once (a detection matches any of them). */
fun MainViewModel.toggleThreatLevelFilter(level: ThreatLevel) {
    _uiState.update { state ->
        val levels = state.filterThreatLevels
        state.copy(filterThreatLevels = if (level in levels) levels - level else levels + level)
    }
}

fun MainViewModel.clearThreatLevelFilter() {
    _uiState.update { it.copy(filterThreatLevels = emptySet()) }
}

fun MainViewModel.clearDeviceTypeFilter() {
    _uiState.update { it.copy(filterDeviceTypes = emptySet()) }
}

fun MainViewModel.clearProtocolFilter() {
    _uiState.update { it.copy(filterProtocols = emptySet()) }
}

fun MainViewModel.addDeviceTypeFilter(deviceType: DeviceType) {
    _uiState.update { it.copy(filterDeviceTypes = it.filterDeviceTypes + deviceType) }
}

fun MainViewModel.removeDeviceTypeFilter(deviceType: DeviceType) {
    _uiState.update { it.copy(filterDeviceTypes = it.filterDeviceTypes - deviceType) }
}

fun MainViewModel.toggleDeviceTypeFilter(deviceType: DeviceType) {
    _uiState.update { state ->
        if (deviceType in state.filterDeviceTypes) {
            state.copy(filterDeviceTypes = state.filterDeviceTypes - deviceType)
        } else {
            state.copy(filterDeviceTypes = state.filterDeviceTypes + deviceType)
        }
    }
}

fun MainViewModel.setFilterMatchAll(matchAll: Boolean) {
    _uiState.update { it.copy(filterMatchAll = matchAll) }
}

fun MainViewModel.clearFilters() {
    _uiState.update {
        it.copy(
            filterThreatLevels = emptySet(),
            filterDeviceTypes = emptySet(),
            filterProtocols = emptySet(),
            filterTimeRange = TimeRange.ALL_TIME,
            filterCustomStartTime = null,
            filterCustomEndTime = null,
            filterSignalStrength = emptySet(),
            filterActiveOnly = false,
            hideBaseline = false,
            filterNeedsReview = false,
            filterMinThreatLevel = null,
            searchQuery = ""
        )
    }
}

/**
 * Returns true if any filters (excluding sort order) are active.
 */
fun MainViewModel.hasActiveFilters(): Boolean {
    val state = _uiState.value
    return state.filterThreatLevels.isNotEmpty() ||
        state.filterDeviceTypes.isNotEmpty() ||
        state.filterProtocols.isNotEmpty() ||
        state.filterTimeRange != TimeRange.ALL_TIME ||
        state.filterSignalStrength.isNotEmpty() ||
        state.filterActiveOnly ||
        state.filterNeedsReview ||
        state.filterMinThreatLevel != null ||
        state.searchQuery.isNotBlank()
}

/** "Needs review": only detections without a user verdict that are not hidden false positives. */
fun MainViewModel.setNeedsReviewFilter(enabled: Boolean) {
    _uiState.update { it.copy(filterNeedsReview = enabled) }
}

/** Minimum severity (compared by [ThreatLevel.severity]); null shows every level. */
fun MainViewModel.setMinThreatLevel(level: ThreatLevel?) {
    _uiState.update { it.copy(filterMinThreatLevel = level) }
}

// Protocol filter methods
fun MainViewModel.toggleProtocolFilter(protocol: DetectionProtocol) {
    _uiState.update { state ->
        if (protocol in state.filterProtocols) {
            state.copy(filterProtocols = state.filterProtocols - protocol)
        } else {
            state.copy(filterProtocols = state.filterProtocols + protocol)
        }
    }
}

// Time range filter methods
fun MainViewModel.setTimeRange(range: TimeRange) {
    _uiState.update {
        if (range != TimeRange.CUSTOM) {
            it.copy(
                filterTimeRange = range,
                filterCustomStartTime = null,
                filterCustomEndTime = null
            )
        } else {
            it.copy(filterTimeRange = range)
        }
    }
}

fun MainViewModel.setCustomTimeRange(start: Long, end: Long) {
    _uiState.update {
        it.copy(
            filterTimeRange = TimeRange.CUSTOM,
            filterCustomStartTime = start,
            filterCustomEndTime = end
        )
    }
}

// Signal strength filter methods
fun MainViewModel.toggleSignalStrengthFilter(strength: SignalStrength) {
    _uiState.update { state ->
        if (strength in state.filterSignalStrength) {
            state.copy(filterSignalStrength = state.filterSignalStrength - strength)
        } else {
            state.copy(filterSignalStrength = state.filterSignalStrength + strength)
        }
    }
}

// Active only filter method
fun MainViewModel.setActiveOnly(activeOnly: Boolean) {
    _uiState.update { it.copy(filterActiveOnly = activeOnly) }
}

/**
 * Returns the count of active filters for displaying on filter badges.
 */
fun MainViewModel.getActiveFilterCount(): Int = activeFilterCount(_uiState.value)

/** Count of active filters (badges): each device type, protocol and signal strength counts once. Pure. */
internal fun activeFilterCount(state: MainUiState): Int {
    var count = 0
    count += state.filterThreatLevels.size
    if (state.filterDeviceTypes.isNotEmpty()) count += state.filterDeviceTypes.size
    if (state.filterProtocols.isNotEmpty()) count += state.filterProtocols.size
    if (state.filterTimeRange != TimeRange.ALL_TIME) count++
    if (state.filterSignalStrength.isNotEmpty()) count += state.filterSignalStrength.size
    if (state.filterActiveOnly) count++
    if (state.filterNeedsReview) count++
    if (state.filterMinThreatLevel != null) count++
    return count
}

/**
 * Toggle whether to hide false positive detections. Records the user's choice as the override,
 * so it no longer follows the mode default (hidden in simple mode, shown in advanced mode).
 */
fun MainViewModel.toggleHideFalsePositives() {
    _uiState.update { it.copy(hideFalsePositivesOverride = !it.effectiveHideFalsePositives) }
}

/**
 * Set false positive filter threshold.
 * Detections with fpScore >= threshold are hidden when hideFalsePositives is true, except
 * HIGH / CRITICAL ones the user has not marked ([isHiddenAsFalsePositive]).
 */
fun MainViewModel.setFpFilterThreshold(threshold: Float) {
    _uiState.update { it.copy(fpFilterThreshold = threshold.coerceIn(0f, 1f)) }
}

/**
 * Get count of detections that are filtered as false positives.
 */
fun MainViewModel.getFalsePositiveCount(): Int {
    val state = _uiState.value
    return countFalsePositives(state.detections, state.fpFilterThreshold)
}

/**
 * Whether the "hide likely false positives" filter hides this detection at [threshold].
 *
 * The FP score (null = 0) must be at or above the threshold, and then:
 *  - a detection the user marked as a false positive is hidden at any severity (their verdict);
 *  - otherwise only below HIGH. A HIGH or CRITICAL detection is never hidden on an FP score
 *    alone: the score is an estimate (heuristics alone reach 0.75, above the default 0.6
 *    threshold), and a wrong estimate must not make an IMSI catcher or a following tracker
 *    disappear from the default view. It stays listed, with its "likely safe" label.
 *
 * Compared by [ThreatLevel.severity] (the enum's ordinal runs backwards).
 */
internal fun Detection.isHiddenAsFalsePositive(threshold: Float): Boolean {
    if ((fpScore ?: 0f) < threshold) return false
    if (fpCategory == USER_MARKED_FP_CATEGORY) return true
    return threatLevel.severity < ThreatLevel.HIGH.severity
}

/** Detections the FP filter hides at [threshold] ([isHiddenAsFalsePositive]). Pure. */
internal fun countFalsePositives(detections: List<Detection>, threshold: Float): Int =
    detections.count { it.isHiddenAsFalsePositive(threshold) }

fun MainViewModel.getFilteredDetections(): List<Detection> =
    filterAndSortDetections(_uiState.value)

/**
 * Everything [filterAndSortDetections] depends on. Use as a `remember` key so the list is only
 * re-filtered when the detections or a filter change, not on every recomposition.
 */
internal fun MainUiState.detectionFilterSignature(): List<Any?> = listOf(
    effectiveHideFalsePositives,
    fpFilterThreshold,
    hideBaseline,
    placeTags,
    quietedTrackerTypes,
    showQuietedTrackers,
    correlatedThreats,
    filterThreatLevels,
    filterDeviceTypes,
    filterMatchAll,
    filterProtocols,
    filterTimeRange,
    filterCustomStartTime,
    filterCustomEndTime,
    filterSignalStrength,
    filterActiveOnly,
    filterNeedsReview,
    filterMinThreatLevel,
    sortOrder,
    searchQuery
)

/** True if the detection was seen at any time within [start, end] (inclusive). */
internal fun Detection.seenWithin(start: Long, end: Long): Boolean =
    timestamp <= end && lastSeenAt() >= start

internal fun filterAndSortDetections(
    state: MainUiState,
    now: Long = System.currentTimeMillis()
): List<Detection> {
    val hideFp = state.effectiveHideFalsePositives
    val minSeverity = state.filterMinThreatLevel?.severity
    val filtered = state.detectionsWithoutQuietedTrackers().filter { detection ->
        // 1. FP filter - hide detections flagged as false positives
        val isHiddenFp = hideFp && detection.isHiddenAsFalsePositive(state.fpFilterThreshold)
        val fpPass = !isHiddenFp

        // 1a. Needs review: no user verdict yet, and not a hidden false positive
        val reviewPass = !state.filterNeedsReview ||
            (!com.flockyou.ai.EnrichmentStatus.hasUserVerdict(detection.fpCategory) && !isHiddenFp)

        // 1c. Minimum severity
        val minThreatPass = minSeverity == null || detection.threatLevel.severity >= minSeverity

        // 1b. "Hide baseline": detections that are part of the normal environment of a
        // saved place. Only those whose notification may be lowered are hidden, so a
        // critical, confirmed or moving-tracker detection always stays in the list.
        val baselinePass = !state.hideBaseline || state.placeTags[detection.id]?.suppressible != true

        // 2. Threat Level filter
        val threatPass = state.filterThreatLevels.isEmpty() || detection.threatLevel in state.filterThreatLevels

        // 3. Device Type filter
        val typePass = if (state.filterDeviceTypes.isEmpty()) {
            true
        } else {
            detection.deviceType in state.filterDeviceTypes
        }

        // 4. Protocol filter
        val protocolPass = if (state.filterProtocols.isEmpty()) {
            true
        } else {
            detection.protocol in state.filterProtocols
        }

        // 5. Time Range filter
        val timePass = when (state.filterTimeRange) {
            TimeRange.ALL_TIME -> true
            TimeRange.CUSTOM -> {
                val start = state.filterCustomStartTime ?: 0L
                val end = state.filterCustomEndTime ?: Long.MAX_VALUE
                detection.seenWithin(start, end)
            }
            else -> {
                val cutoff = now - (state.filterTimeRange.durationMs ?: 0L)
                detection.lastSeenAt() >= cutoff
            }
        }

        // 6. Signal Strength filter
        val signalPass = if (state.filterSignalStrength.isEmpty()) {
            true
        } else {
            detection.signalStrength in state.filterSignalStrength
        }

        // 7. Active Only filter
        val activePass = !state.filterActiveOnly || detection.isActive

        // 8. Search query filter
        val searchPass = if (state.searchQuery.isBlank()) {
            true
        } else {
            val query = state.searchQuery.lowercase()
            detection.deviceType.displayName.lowercase().contains(query) ||
                (detection.macAddress?.lowercase()?.contains(query) == true) ||
                (detection.ssid?.lowercase()?.contains(query) == true) ||
                (detection.deviceName?.lowercase()?.contains(query) == true) ||
                (detection.manufacturer?.lowercase()?.contains(query) == true) ||
                (detection.userNote?.lowercase()?.contains(query) == true)
        }

        // Combine threat+type with AND/OR logic (existing behavior)
        val threatTypePass = if (state.filterMatchAll) {
            // AND: both conditions must match
            threatPass && typePass
        } else {
            // OR: either condition can match (if both are set)
            if (state.filterThreatLevels.isNotEmpty() && state.filterDeviceTypes.isNotEmpty()) {
                threatPass || typePass
            } else {
                // If only one filter type is set, just use that
                threatPass && typePass
            }
        }

        // All other filters are always AND-ed together
        fpPass && reviewPass && minThreatPass && baselinePass && threatTypePass && protocolPass && timePass && signalPass && activePass && searchPass
    }

    // Apply sorting. The time orders use the first-seen time ([Detection.timestamp]), which never
    // changes, so a device seen again keeps its place and its time-group header (plan: history
    // orders by first seen; see DetectionListArrangement.kt). The row shows its last-seen time
    // (lastSeenRowLabel) as the cue that a device is still around.
    // Ties are broken by id so the order is total and stable.
    return when (state.sortOrder) {
        SortOrder.NEWEST_FIRST -> filtered.sortedWith(
            compareByDescending<Detection> { it.timestamp }.thenBy { it.id }
        )
        SortOrder.OLDEST_FIRST -> filtered.sortedWith(
            compareBy<Detection> { it.timestamp }.thenBy { it.id }
        )
        SortOrder.THREAT_SCORE_DESC -> filtered.sortedByDescending { it.threatScore }
        SortOrder.SIGNAL_STRENGTH_DESC -> filtered.sortedByDescending { it.rssi }
        SortOrder.SEEN_COUNT_DESC -> filtered.sortedByDescending { it.seenCount }
    }
}

// ---- Sensor anomaly filters ----
// One pure implementation per sensor, taking MainUiState, shared by the feature slices
// (MainFeatureFlows.kt) and the extension functions below that screens still call.

/**
 * Returns RF anomalies filtered based on advanced mode.
 * Low-confidence anomalies (interference, spectrum anomalies, unusual activity)
 * are hidden from non-advanced users to reduce noise.
 */
fun MainViewModel.getFilteredRfAnomalies(): List<RfSignalAnalyzer.RfAnomaly> =
    modeFilteredRfAnomalies(_uiState.value)

/** RF anomalies visible in the current mode: advanced-only ones need advanced mode. Pure. */
internal fun modeFilteredRfAnomalies(state: MainUiState): List<RfSignalAnalyzer.RfAnomaly> =
    if (state.advancedMode) state.rfAnomalies else state.rfAnomalies.filter { !it.isAdvancedOnly }

/** Detections of [protocol] the FP filter hides ([isHiddenAsFalsePositive]). */
private fun fpDetections(state: MainUiState, protocol: DetectionProtocol): List<Detection> =
    state.detections.filter { detection ->
        detection.protocol == protocol && detection.isHiddenAsFalsePositive(state.fpFilterThreshold)
    }

/**
 * Returns cellular anomalies filtered to exclude those marked as false positives.
 * Matches anomalies to detections by timestamp proximity and type.
 */
fun MainViewModel.getFilteredCellularAnomalies(): List<CellularMonitor.CellularAnomaly> =
    filteredCellularAnomalies(_uiState.value)

internal fun filteredCellularAnomalies(state: MainUiState): List<CellularMonitor.CellularAnomaly> {
    if (!state.effectiveHideFalsePositives) return state.cellularAnomalies
    val fpCellularDetections = fpDetections(state, DetectionProtocol.CELLULAR)
    if (fpCellularDetections.isEmpty()) return state.cellularAnomalies

    // Filter out anomalies that match FP detections (by timestamp within 5 seconds and similar characteristics)
    return state.cellularAnomalies.filter { anomaly ->
        val matchesFpDetection = fpCellularDetections.any { detection ->
            // The stored detection carries the anomaly's id (in macAddress); fall back to time + exact cell id.
            if (detection.macAddress == anomaly.id) return@any true
            val cellId = anomaly.cellId ?: return@any false
            val timeDiff = kotlin.math.abs(anomaly.timestamp - detection.timestamp)
            timeDiff < 5000 && detection.manufacturer == "Cell: $cellId"
        }
        !matchesFpDetection
    }
}

/**
 * Returns GNSS anomalies filtered to exclude those marked as false positives.
 */
fun MainViewModel.getFilteredGnssAnomalies(): List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly> =
    filteredGnssAnomalies(_uiState.value)

internal fun filteredGnssAnomalies(state: MainUiState): List<com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly> {
    if (!state.effectiveHideFalsePositives) return state.gnssAnomalies
    val fpGnssDetections = fpDetections(state, DetectionProtocol.GNSS)
    if (fpGnssDetections.isEmpty()) return state.gnssAnomalies

    return state.gnssAnomalies.filter { anomaly ->
        val matchesFpDetection = fpGnssDetections.any { detection ->
            // The stored detection carries the anomaly's id (in macAddress); fall back to time + anomaly type so
            // an unrelated GNSS anomaly raised at the same moment is not hidden with it.
            if (detection.macAddress == anomaly.id) return@any true
            val timeDiff = kotlin.math.abs(anomaly.timestamp - detection.timestamp)
            timeDiff < 5000 && detection.deviceName?.contains(anomaly.type.displayName) == true
        }
        !matchesFpDetection
    }
}

/**
 * Returns satellite anomalies filtered to exclude those marked as false positives.
 */
fun MainViewModel.getFilteredSatelliteAnomalies(): List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly> =
    filteredSatelliteAnomalies(_uiState.value)

internal fun filteredSatelliteAnomalies(state: MainUiState): List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly> {
    if (!state.effectiveHideFalsePositives) return state.satelliteAnomalies
    val fpSatelliteDetections = fpDetections(state, DetectionProtocol.SATELLITE)
    if (fpSatelliteDetections.isEmpty()) return state.satelliteAnomalies

    return state.satelliteAnomalies.filter { anomaly ->
        val matchesFpDetection = fpSatelliteDetections.any { detection ->
            val timeDiff = kotlin.math.abs(anomaly.timestamp - detection.timestamp)
            timeDiff < 5000 &&
                com.flockyou.detection.handler.SatelliteDetectionHandler
                    .detectionMatchesAnomalyType(detection, anomaly.type)
        }
        !matchesFpDetection
    }
}

/**
 * Returns ultrasonic anomalies filtered to exclude those marked as false positives.
 */
fun MainViewModel.getFilteredUltrasonicAnomalies(): List<UltrasonicDetector.UltrasonicAnomaly> =
    filteredUltrasonicAnomalies(_uiState.value)

internal fun filteredUltrasonicAnomalies(state: MainUiState): List<UltrasonicDetector.UltrasonicAnomaly> {
    if (!state.effectiveHideFalsePositives) return state.ultrasonicAnomalies
    val fpUltrasonicDetections = fpDetections(state, DetectionProtocol.AUDIO)
    if (fpUltrasonicDetections.isEmpty()) return state.ultrasonicAnomalies

    return state.ultrasonicAnomalies.filter { anomaly ->
        val matchesFpDetection = fpUltrasonicDetections.any { detection ->
            val timeDiff = kotlin.math.abs(anomaly.timestamp - detection.timestamp)
            // Match by frequency stored in ssid field
            val freqMatch = detection.ssid?.contains(anomaly.frequency.toString()) == true
            timeDiff < 5000 && freqMatch
        }
        !matchesFpDetection
    }
}

/**
 * Returns rogue WiFi anomalies filtered to exclude those marked as false positives.
 */
fun MainViewModel.getFilteredRogueWifiAnomalies(): List<RogueWifiMonitor.WifiAnomaly> =
    filteredRogueWifiAnomalies(_uiState.value)

internal fun filteredRogueWifiAnomalies(state: MainUiState): List<RogueWifiMonitor.WifiAnomaly> {
    if (!state.effectiveHideFalsePositives) return state.rogueWifiAnomalies
    val fpWifiDetections = fpDetections(state, DetectionProtocol.WIFI)
    if (fpWifiDetections.isEmpty()) return state.rogueWifiAnomalies

    return state.rogueWifiAnomalies.filter { anomaly ->
        val matchesFpDetection = fpWifiDetections.any { detection ->
            val timeDiff = kotlin.math.abs(anomaly.timestamp - detection.timestamp)
            // Match by BSSID/MAC or SSID
            val bssidMatch = detection.macAddress?.equals(anomaly.bssid, ignoreCase = true) == true
            val ssidMatch = detection.ssid?.equals(anomaly.ssid, ignoreCase = true) == true
            timeDiff < 10000 && (bssidMatch || ssidMatch)
        }
        !matchesFpDetection
    }
}

/**
 * Returns RF anomalies filtered based on advanced mode AND false positive status.
 */
fun MainViewModel.getFilteredRfAnomaliesWithFp(): List<RfSignalAnalyzer.RfAnomaly> =
    filteredRfAnomaliesWithFp(_uiState.value)

internal fun filteredRfAnomaliesWithFp(state: MainUiState): List<RfSignalAnalyzer.RfAnomaly> {
    // First apply advanced mode filter
    val advancedFiltered = modeFilteredRfAnomalies(state)
    if (!state.effectiveHideFalsePositives) return advancedFiltered
    val fpRfDetections = fpDetections(state, DetectionProtocol.RF)
    if (fpRfDetections.isEmpty()) return advancedFiltered

    return advancedFiltered.filter { anomaly ->
        val matchesFpDetection = fpRfDetections.any { detection ->
            // Require the same anomaly type, not just "any RF detection within 5 seconds"
            val timeDiff = kotlin.math.abs(anomaly.timestamp - detection.timestamp)
            timeDiff < 5000 && detection.deviceName?.contains(anomaly.type.displayName) == true
        }
        !matchesFpDetection
    }
}
