package com.flockyou.ui.screens

import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.service.CorrelatedThreatPayload
import com.flockyou.service.SightingSeriesReply
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.buildDetectionRowModel
import com.flockyou.ui.components.listedPatternMembers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// State of the linked-pattern screens. Patterns live in the scanning service's memory: they come and
// go with each analysis pass, and a pattern gets a new id when its members change. Only the id is in
// the navigation route; what was shown is kept in memory, never in saved state.

// ---- Overview ----

/**
 * @property first HIGH, CRITICAL and following patterns
 * @property other the rest
 * @property dismissed patterns the user dismissed that the app still finds
 * @property quietedCount patterns made only of quieted trackers (the same number whether shown or not)
 * @property limitReached the service sends at most this many patterns, so there may be more
 */
@Immutable
data class LinkedPatternsUiState(
    val isLoading: Boolean = true,
    val isScanning: Boolean = false,
    val first: List<LinkedPatternModel> = emptyList(),
    val other: List<LinkedPatternModel> = emptyList(),
    val dismissed: List<LinkedPatternModel> = emptyList(),
    val quietedCount: Int = 0,
    val showQuieted: Boolean = false,
    val limitReached: Boolean = false
) {
    val isEmpty: Boolean get() = first.isEmpty() && other.isEmpty()
}

/** Patterns made only of quieted trackers, by the rule the Detections list uses. */
private fun MainUiState.quietedPatternIds(all: List<CorrelatedThreat>): Set<String> {
    val visible = copy(showQuietedTrackers = false).correlationsWithoutQuietedCards(all).mapTo(HashSet()) { it.id }
    return all.mapNotNullTo(HashSet()) { t -> t.id.takeIf { it !in visible } }
}

internal fun MainUiState.toLinkedPatternsUiState(now: Long): LinkedPatternsUiState {
    val all = correlatedThreats.distinctBy { it.id }.sortedWith(linkedPatternOrder)
    val quieted = quietedPatternIds(all)
    val shown = if (showQuietedTrackers) all else all.filterNot { it.id in quieted }
    val hiddenMembers = quietedMemberIds(shown)
    val byId = detections.associateBy { it.id }
    val (dismissed, active) = shown.partition { it.id in dismissedCorrelationIds }
    val (first, other) = active
        .map { linkedPatternModel(it, now, hiddenMembers) { id -> byId[id] } }
        .partition { it.prominent }
    return LinkedPatternsUiState(
        isLoading = false,
        isScanning = isScanning,
        first = first,
        other = other,
        dismissed = dismissed.map { linkedPatternModel(it, now, hiddenMembers) { id -> byId[id] } },
        quietedCount = quieted.size,
        showQuieted = showQuietedTrackers,
        limitReached = all.size >= CorrelatedThreatPayload.MAX_THREATS
    )
}

/** Only the fields the linked-pattern screens read, so an IPC tick does not rebuild them. */
private data class PatternInputs(
    val detections: List<Detection>,
    val threats: List<CorrelatedThreat>,
    val dismissed: Set<String>,
    val quietedTypes: Set<com.flockyou.data.model.DeviceType>,
    val showQuieted: Boolean,
    val isScanning: Boolean
) {
    fun toState() = MainUiState(
        detections = detections,
        correlatedThreats = threats,
        dismissedCorrelationIds = dismissed,
        quietedTrackerTypes = quietedTypes,
        showQuietedTrackers = showQuieted,
        isScanning = isScanning
    )
}

private fun MainViewModel.patternInputs(): Flow<PatternInputs> = uiState.map {
    PatternInputs(
        it.detections, it.correlatedThreats, it.dismissedCorrelationIds,
        it.quietedTrackerTypes, it.showQuietedTrackers, it.isScanning
    )
}.distinctUntilChanged()

/** Keeps "2m ago" true while a screen is open. */
private fun clockTicks(): Flow<Long> = flow {
    while (true) {
        emit(System.currentTimeMillis())
        delay(CLOCK_TICK_MS)
    }
}

/** Call once per screen, inside `remember(viewModel)`. */
internal fun MainViewModel.linkedPatternsFlow(): Flow<LinkedPatternsUiState> =
    combine(patternInputs(), clockTicks()) { inputs, now -> inputs.toState().toLinkedPatternsUiState(now) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

// ---- One pattern ----

/** Where the opened pattern stands in the current analysis. */
enum class LinkedPatternStatus {
    /** Not in the list yet; the scanning service may still be answering. */
    LOADING,
    CURRENT,
    /** The members changed since it was opened; the current version is shown. */
    UPDATED,
    /** The app no longer finds it; the last version is shown. */
    ENDED,
    NOT_FOUND
}

/** A member with its list row. */
@Immutable
data class LinkedPatternMember(val detection: Detection, val row: DetectionRowModel)

/** Everything the page of one pattern draws. */
@Immutable
data class LinkedPatternDetail(
    val threat: CorrelatedThreat,
    val summary: LinkedPatternModel,
    val facts: List<LinkFact>,
    val limits: List<String>,
    val timeline: PatternTimeline?,
    val places: PatternPlaces,
    val members: List<LinkedPatternMember>,
    /** Set when the service did not send every member. */
    val omittedNote: String?,
    val safeTargets: List<Detection>,
    val confirmedCount: Int,
    val quietedCount: Int,
    /** The one device of a following pattern, when the user can mark it as theirs. */
    val ownCandidate: Detection? = null,
    val isOwnDevice: Boolean = false
)

@Immutable
data class LinkedPatternDetailUiState(
    val status: LinkedPatternStatus = LinkedPatternStatus.LOADING,
    val dismissed: Boolean = false,
    val detail: LinkedPatternDetail? = null
)

/**
 * Follows one opened pattern through the analysis passes. The id of a pattern is made from its
 * members, so one more device gives it a new id; the page then moves on to the pattern of the same
 * type that shares at least half of the smaller member list, and says that it changed.
 */
internal class LinkedPatternResolver(private val openedId: String) {
    @Volatile
    private var last: CorrelatedThreat? = null

    fun resolve(threats: List<CorrelatedThreat>): Pair<LinkedPatternStatus, CorrelatedThreat?> {
        val known = last
        val found = threats.firstOrNull { it.id == (known?.id ?: openedId) }
            ?: threats.firstOrNull { it.id == openedId }
            ?: known?.let { successorOf(it, threats) }
        if (found != null) {
            last = found
            return (if (found.id == openedId) LinkedPatternStatus.CURRENT else LinkedPatternStatus.UPDATED) to found
        }
        return (if (known != null) LinkedPatternStatus.ENDED else LinkedPatternStatus.NOT_FOUND) to known
    }

    private fun successorOf(old: CorrelatedThreat, threats: List<CorrelatedThreat>): CorrelatedThreat? {
        val oldIds = old.detections.mapTo(HashSet()) { it.id }
        return threats
            .filter { it.correlationType == old.correlationType }
            .map { t -> t to t.detections.count { it.id in oldIds } }
            .filter { (t, shared) -> shared > 0 && shared * 2 >= minOf(oldIds.size, t.detections.size) }
            .maxByOrNull { it.second }
            ?.first
    }
}

internal fun MainUiState.toLinkedPatternDetail(
    threat: CorrelatedThreat,
    now: Long,
    sightings: SightingSeriesReply? = null,
    sightingsLoaded: Boolean = true,
    canMarkOwn: (Detection) -> Boolean = { false },
    isOwn: (Detection) -> Boolean = { false }
): LinkedPatternDetail {
    val memberIds = threat.detections.mapTo(HashSet()) { it.id }
    val stored = detections.filter { it.id in memberIds }.associateBy { it.id }
    val hidden = quietedMemberIds(listOf(threat))
    val listed = listedPatternMembers(threat.detections, hidden).map { stored[it.id] ?: it }
    val following = threat.correlationType == CorrelationType.FOLLOWING_PATTERN
    val single = listed.singleOrNull()?.takeIf { following }
    return LinkedPatternDetail(
        threat = threat,
        summary = linkedPatternModel(threat, now, hidden) { stored[it] },
        facts = linkFacts(threat),
        limits = linkLimits(threat),
        timeline = patternTimeline(listed),
        places = if (single != null) {
            followingPlaces(single, threat.metadata?.locationCount, sightings, sightingsLoaded)
        } else memberPlaces(listed),
        members = listed.map { LinkedPatternMember(it, buildDetectionRowModel(it, now)) },
        omittedNote = omittedMembersLabel(threat),
        safeTargets = markSafeTargets(listed, stored.keys),
        confirmedCount = listed.count { it.confirmedThreat },
        quietedCount = hidden.size,
        ownCandidate = single?.takeIf { canMarkOwn(it) || isOwn(it) },
        isOwnDevice = single != null && isOwn(single)
    )
}

private data class PatternSightingsLoad(val reply: SightingSeriesReply? = null, val loaded: Boolean = false)

internal fun MainViewModel.linkedPatternDetailFlow(resolver: LinkedPatternResolver): Flow<LinkedPatternDetailUiState> =
    channelFlow {
        val waited = MutableStateFlow(false)
        launch {
            delay(FIRST_ANSWER_WAIT_MS)
            waited.value = true
        }
        val resolved = patternInputs()
            .map { it to resolver.resolve(it.threats) }
            .shareIn(this, SharingStarted.Eagerly, replay = 1)

        // The places of a following pattern: asked once, and again when the device is seen again
        val sightings = MutableStateFlow(PatternSightingsLoad())
        launch {
            resolved.map { (inputs, result) ->
                result.second?.takeIf { it.correlationType == CorrelationType.FOLLOWING_PATTERN }
                    ?.detections?.singleOrNull()
                    ?.let { m -> m.id to (inputs.detections.firstOrNull { it.id == m.id } ?: m).seenCount }
            }.distinctUntilChanged().collectLatest { key ->
                if (key == null) return@collectLatest
                if (sightings.value.loaded) delay(SIGHTINGS_REFRESH_MS)
                sightings.value = PatternSightingsLoad(patternSightings(key.first), loaded = true)
            }
        }

        combine(resolved, clockTicks(), waited, sightings, ownDeviceKeys) { (inputs, result), now, done, series, keys ->
            val (status, threat) = result
            LinkedPatternDetailUiState(
                status = if (status == LinkedPatternStatus.NOT_FOUND && !done) LinkedPatternStatus.LOADING else status,
                dismissed = threat != null && threat.id in inputs.dismissed,
                detail = threat?.let {
                    inputs.toState().toLinkedPatternDetail(
                        it, now, series.reply, series.loaded,
                        canMarkOwn = { d -> canMarkAsOwnDevice(d) },
                        isOwn = { d -> isOwnDevice(d, keys) }
                    )
                }
            )
        }.distinctUntilChanged().collect { send(it) }
    }.flowOn(Dispatchers.Default)

private suspend fun MainViewModel.patternSightings(id: String): SightingSeriesReply? =
    try {
        suspendCancellableCoroutine { cont ->
            serviceConnection.getSightingSeries(id) { reply -> if (cont.isActive) cont.resume(reply) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MainViewModel", "Pattern sightings request failed: ${e.javaClass.simpleName}")
        null
    }

/** Keeps the page of one pattern alive for its navigation entry, e.g. while a member is open above it. */
internal class LinkedPatternStateHolder : ViewModel() {
    private var shared: StateFlow<LinkedPatternDetailUiState>? = null

    /** One holder per pattern id (it is keyed by it), so [source] is only used the first time. */
    fun state(source: () -> Flow<LinkedPatternDetailUiState>): StateFlow<LinkedPatternDetailUiState> =
        shared ?: source()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LinkedPatternDetailUiState())
            .also { shared = it }

    companion object {
        val Factory = viewModelFactory { initializer { LinkedPatternStateHolder() } }
    }
}

// ---- Actions ----

/** Marks each of [targets] as a false positive (as Safe on its page does) and dismisses the pattern. */
internal fun MainViewModel.markPatternSafe(patternId: String, targets: List<Detection>) {
    targets.forEach { markAsFalsePositive(it) }
    dismissCorrelation(patternId)
}

/** Undo of [markPatternSafe]; [targets] are the rows as they were before it. */
internal fun MainViewModel.undoMarkPatternSafe(patternId: String, targets: List<Detection>) {
    targets.forEach { undoMarkDetection(it) }
    showCorrelation(patternId)
}

private const val CLOCK_TICK_MS = 30_000L
private const val FIRST_ANSWER_WAIT_MS = 5_000L
private const val SIGHTINGS_REFRESH_MS = 4_000L
