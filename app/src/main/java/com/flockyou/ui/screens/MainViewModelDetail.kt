package com.flockyou.ui.screens

import android.util.Log
import androidx.compose.runtime.Immutable
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.data.model.Detection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// Per-id state of the Detection detail screen (extension functions on MainViewModel, see the
// split convention in CLAUDE.md). Stateless per id: every call builds its own cold flow, so two
// stacked detail screens never share or overwrite each other's data. The old detail sheet keeps
// using loadRelatedDetections / relatedDetections / selectedEnrichedData unchanged.

@Immutable
data class DetectionDetailUiState(
    /** True until the detection is found or known to be missing. */
    val isLoading: Boolean = true,
    /** Null with isLoading = false: not found (deleted, or an unknown id). */
    val detection: Detection? = null,
    /** Enriched detector data (every key is shown in advanced mode). */
    val enrichedData: EnrichedDetectorData? = null,
    /** All related detections, not capped (advanced view shows them all; manifest 3h / 15b). */
    val related: List<Detection> = emptyList(),
    /** Where the detection stands at a saved place, if it is tagged. */
    val placeTag: BaselineAssessment? = null,
    val canMarkOwnDevice: Boolean = false,
    val isOwnDevice: Boolean = false,
    /** AI analysis of this detection is running. */
    val isAnalyzing: Boolean = false,
    /** This detection was prioritized for enrichment. */
    val isEnrichmentQueued: Boolean = false,
    val aiAvailable: Boolean = false,
    /**
     * The sightings the scanning service holds in memory for this detection (timeline dots and
     * map track). Null: the service did not answer. See [sightingsLoaded].
     */
    val sightings: com.flockyou.service.SightingSeriesReply? = null,
    /** False until the first answer (or its timeout) arrived. */
    val sightingsLoaded: Boolean = false
)

/**
 * Smallest per-category limit passed to the repository for the detail screen. The real limit is
 * the number of stored detections (see [relatedQueryLimit]), so nothing related is ever cut off.
 */
internal const val DETAIL_RELATED_MIN_QUERY_LIMIT = 100

/**
 * The live detail state of detection [id].
 *
 * - detection: the live row from the list; while it is absent, the active store (Room or the
 *   ephemeral list) is asked once ([findDetectionForDeepLink]). A row that was seen live and then
 *   disappears is reported as deleted.
 * - enrichedData: the local cache, else the scanning service, else the encrypted database.
 * - related: fetched once per id, from Room, or from the in-memory list in ephemeral mode (or
 *   when Room fails).
 */
fun MainViewModel.detectionDetailState(id: String): Flow<DetectionDetailUiState> = channelFlow {
    val lookup = MutableStateFlow<DetailLookupResult>(DetailLookupResult.Loading)
    val enriched = MutableStateFlow(enrichedDataCache.get(id))
    val related = MutableStateFlow<List<Detection>>(emptyList())

    launch {
        val resolver = DetailDetectionResolver()
        observeDetection(id).collect { live ->
            if (resolver.needsFallback(live)) {
                resolver.onFallback(findDetectionForDeepLink(id))
            }
            lookup.value = resolver.resolve(live)
        }
    }

    if (enriched.value == null) {
        launch { fetchEnrichedData(id)?.let { enriched.value = it } }
    }

    launch {
        val detection = lookup.mapNotNull { (it as? DetailLookupResult.Found)?.detection }.first()
        related.value = loadAllRelated(detection)
    }

    // Sighting series: asked once the row is known, and again (debounced) when it is seen again
    val sightings = MutableStateFlow<SightingsLoad>(SightingsLoad(null, false))
    launch {
        lookup.mapNotNull { (it as? DetailLookupResult.Found)?.detection?.seenCount }
            .distinctUntilChanged()
            .collectLatest {
                if (sightings.value.loaded) kotlinx.coroutines.delay(SIGHTINGS_REFRESH_DELAY_MS)
                sightings.value = SightingsLoad(fetchSightingSeries(id), true)
            }
    }

    val placeTag = uiState.map { it.placeTags[id] }.distinctUntilChanged()
    // Rule-based analysis is always available as a fallback, so the action is offered even when
    // no LLM engine is ready (as the old History list did).
    val fallbackAvailable = isAiAnalysisAvailable()
    val ai = uiState
        .map {
            DetailAiInputs(
                analyzing = it.analyzingDetectionId == id,
                available = detailAiAvailable(it.isAiAnalysisAvailable, fallbackAvailable)
            )
        }
        .distinctUntilChanged()
    val queued = prioritizedEnrichmentIds.map { id in it }.distinctUntilChanged()

    val core = combine(lookup, enriched, related, placeTag, ownDeviceKeys) { result, data, rel, tag, keys ->
        val d = (result as? DetailLookupResult.Found)?.detection
        DetectionDetailUiState(
            isLoading = result is DetailLookupResult.Loading,
            detection = d,
            enrichedData = data,
            related = rel,
            placeTag = tag,
            canMarkOwnDevice = d != null && canMarkAsOwnDevice(d),
            isOwnDevice = d != null && isOwnDevice(d, keys)
        )
    }
    combine(core, ai, queued, sightings) { state, aiInputs, isQueued, series ->
        state.copy(
            isAnalyzing = aiInputs.analyzing,
            isEnrichmentQueued = isQueued,
            aiAvailable = aiInputs.available,
            sightings = series.reply,
            sightingsLoaded = series.loaded
        )
    }
        .distinctUntilChanged()
        .collect { send(it) }
}
    .distinctUntilChanged()
    .flowOn(Dispatchers.Default)

private data class SightingsLoad(val reply: com.flockyou.service.SightingSeriesReply?, val loaded: Boolean)

/** Wait before the series is asked for again after the row was seen again (it is seen in bursts). */
private const val SIGHTINGS_REFRESH_DELAY_MS = 4_000L

/** One request to the service for the sighting series of [id]; null when it did not answer. */
private suspend fun MainViewModel.fetchSightingSeries(id: String): com.flockyou.service.SightingSeriesReply? =
    try {
        suspendCancellableCoroutine { cont ->
            // The callback runs exactly once, on a background thread
            serviceConnection.getSightingSeries(id) { reply -> if (cont.isActive) cont.resume(reply) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MainViewModel", "Sighting series request failed: ${e.javaClass.simpleName}")
        null
    }

/**
 * The detector's readings of [id]: from the service, else the copy it stored in the encrypted
 * database (the service was restarted, is not running, or saw the device long ago).
 */
internal suspend fun MainViewModel.fetchEnrichedData(id: String): EnrichedDetectorData? =
    requestReadingsFromService(id) ?: enrichedDataCache.load(id)

/** One request to the service for the enriched data of [id]; null when it has none. */
private suspend fun MainViewModel.requestReadingsFromService(id: String): EnrichedDetectorData? =
    try {
        suspendCancellableCoroutine { cont ->
            // The callback runs exactly once, on a background thread
            serviceConnection.getEnrichedData(id) { data -> if (cont.isActive) cont.resume(data) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MainViewModel", "Enriched data request failed for $id: ${e.message}")
        null
    }

/**
 * Every related detection of [detection], self excluded, distinct, not capped (manifest 3h / 15b:
 * advanced mode lists all of them). The repository takes a per-category LIMIT; it is set to the
 * number of stored detections, which no related set can exceed, so the list is never truncated.
 * The in-memory fallback is not capped either.
 */
private suspend fun MainViewModel.loadAllRelated(detection: Detection): List<Detection> {
    val inMemory = { relatedFromList(detection, uiState.value.detections, Int.MAX_VALUE) }
    if (ephemeralModeActive) return inMemory()
    return try {
        val limit = relatedQueryLimit(repository.getTotalDetectionCount())
        dedupeRelated(detection.id, repository.getRelatedDetections(detection, limit = limit))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MainViewModel", "Related detections from the database failed: ${e.message}")
        inMemory()
    }
}

private data class DetailAiInputs(val analyzing: Boolean, val available: Boolean)

// ---- Pure helpers (tested in DetectionDetailStateTest) ----

/**
 * Whether the detail screen offers "Analyze with AI": an LLM engine is ready, or the rule-based
 * fallback is (always, see MainViewModel.isAiAnalysisAvailable()).
 */
internal fun detailAiAvailable(engineAvailable: Boolean, fallbackAvailable: Boolean): Boolean =
    engineAvailable || fallbackAvailable

/** Where the detail screen's detection stands. */
internal sealed class DetailLookupResult {
    object Loading : DetailLookupResult()
    object NotFound : DetailLookupResult()
    data class Found(val detection: Detection) : DetailLookupResult()
}

/**
 * Chooses between the live row and a one-time store lookup. Not thread-safe; one per flow.
 *
 * - live row present: it wins (and is remembered as seen).
 * - live row absent, never seen live: the store lookup is made once and its result is used.
 * - live row absent after it was seen live: the detection was deleted.
 */
internal class DetailDetectionResolver {
    private var seenLive = false
    private var fallbackTried = false
    private var fallback: Detection? = null

    fun needsFallback(live: Detection?): Boolean = live == null && !seenLive && !fallbackTried

    fun onFallback(found: Detection?) {
        fallbackTried = true
        fallback = found
    }

    fun resolve(live: Detection?): DetailLookupResult {
        if (live != null) {
            seenLive = true
            return DetailLookupResult.Found(live)
        }
        if (seenLive) return DetailLookupResult.NotFound
        val f = fallback
        return when {
            f != null -> DetailLookupResult.Found(f)
            fallbackTried -> DetailLookupResult.NotFound
            else -> DetailLookupResult.Loading
        }
    }
}

/**
 * The repository LIMIT that returns every related detection: the stored-detection count (a related
 * set never exceeds it), at least [DETAIL_RELATED_MIN_QUERY_LIMIT] so a row inserted between the
 * count and the query is not lost, and kept well below Int.MAX_VALUE because the repository adds
 * to it (DetectionRepository.getRelatedDetections, same-type step).
 */
internal fun relatedQueryLimit(totalStored: Int): Int =
    totalStored.coerceIn(DETAIL_RELATED_MIN_QUERY_LIMIT, Int.MAX_VALUE / 4) +
        DETAIL_RELATED_MIN_QUERY_LIMIT

/** [related] without [selfId] and without repeated ids, first occurrence kept. */
internal fun dedupeRelated(selfId: String, related: List<Detection>): List<Detection> {
    val seen = HashSet<String>()
    seen += selfId
    return related.filter { seen.add(it.id) }
}

/** ~500 m at mid-latitudes, as DetectionRepository.getRelatedDetections. */
private const val RELATED_RADIUS_DEGREES = 0.0045

/**
 * Related detections from an in-memory list, in the same order of relevance as
 * DetectionRepository.getRelatedDetections: same MAC, then nearby location, then same
 * manufacturer and device type, then same device type. Self excluded, distinct, at most [limit].
 */
internal fun relatedFromList(detection: Detection, all: List<Detection>, limit: Int): List<Detection> {
    val others = all.filter { it.id != detection.id }
    val sameMac = detection.macAddress?.let { mac ->
        others.filter { it.macAddress != null && it.macAddress.equals(mac, ignoreCase = true) }
    } ?: emptyList()
    val lat = detection.latitude
    val lon = detection.longitude
    val nearby = if (lat != null && lon != null) {
        others.filter { o ->
            val oLat = o.latitude
            val oLon = o.longitude
            oLat != null && oLon != null &&
                kotlin.math.abs(oLat - lat) <= RELATED_RADIUS_DEGREES &&
                kotlin.math.abs(oLon - lon) <= RELATED_RADIUS_DEGREES
        }
    } else emptyList()
    val sameMaker = detection.manufacturer?.let { m ->
        others.filter { it.manufacturer == m && it.deviceType == detection.deviceType }
    } ?: emptyList()
    val sameType = others.filter { it.deviceType == detection.deviceType }
    val byRecency = compareByDescending<Detection> { it.timestamp }.thenBy { it.id }
    return dedupeRelated(
        detection.id,
        sameMac.sortedWith(byRecency) + nearby.sortedWith(byRecency) +
            sameMaker.sortedWith(byRecency) + sameType.sortedWith(byRecency)
    ).take(limit)
}
