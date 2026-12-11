package com.flockyou.ui.screens.cellhistory

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.CellSightingEntity
import com.flockyou.data.repository.CellSightingRepository
import com.flockyou.service.CellSighting
import com.flockyou.service.CellularMonitor
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.ui.components.sensor.MapPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

@Immutable
data class CellTowerDetailUiState(
    val cellId: String = "",
    val tower: CellularMonitor.SeenCellTower? = null,
    val isLoading: Boolean = true,
    val sightings: List<TowerSightingUi> = emptyList(),
    val sightingCount: Int = 0,
    val sightingPoints: List<MapPoint> = emptyList(),
    val selectedSightingId: String? = null,
    val isLoadingMoreSightings: Boolean = false,
    val sightingsEndReached: Boolean = true,
    val events: List<TimelineItem> = emptyList(),
    val eventCount: Int = 0,
    val isLoadingMoreEvents: Boolean = false,
    val eventsEndReached: Boolean = true,
    val ephemeral: Boolean = false
)

/**
 * Tower detail (Route.CellTower): the tower record, its events and the places the phone was when the tower
 * served it. The tower and its events come from the scanning service over IPC (seen towers and the event
 * timeline it holds). Sightings are the stored sighting history of this tower (`cell_sightings`, written by
 * the scanning service, read here from the database and so kept across service restarts) together with the
 * located events of this tower; always the user's position, never a tower lookup. Private mode stores no
 * sightings and reads none. The tower id is read from the SavedStateHandle key "cellId" (Route.CellTower.cellId).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class CellTowerDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    serviceConnection: ScanningServiceConnection,
    privacySettingsRepository: PrivacySettingsRepository,
    cellSightingRepository: CellSightingRepository
) : ViewModel() {

    private val cellId: String = savedStateHandle.get<String>("cellId").orEmpty()
    private val sightingLimit = MutableStateFlow(CELL_PAGE_SIZE)
    private val eventLimit = MutableStateFlow(CELL_PAGE_SIZE)
    private val selectedSighting = MutableStateFlow<String?>(null)
    private val ephemeral = privacySettingsRepository.settings.map { it.ephemeralModeEnabled }.distinctUntilChanged()

    private data class Source(
        val tower: CellularMonitor.SeenCellTower?,
        val rows: List<CellEventRow>,
        val sightings: List<TowerSightingUi>,
        val points: List<MapPoint>
    )

    // Ids of every sighting row, in list order (the list itself is paged)
    @Volatile private var allSightingIds: List<String> = emptyList()

    private val storedSightings = ephemeral.flatMapLatest { eph ->
        if (eph || cellId.isEmpty()) flowOf(emptyList())
        else cellSightingRepository.observeForCell(cellId).catch { emit(emptyList()) }
    }

    private val source = combine(
        serviceConnection.cellularEvents, serviceConnection.seenCellTowers, storedSightings
    ) { events, towers, stored ->
        val towerMap = towers.associateBy { it.cellId }
        val tower = towerMap[cellId]
        val rows = newestFirstUnique(events)
            .filter { it.cellId == cellId || it.previousCellId == cellId }
            .map { toRow(it, towerMap) }
        val sightings = sightingsOf(rows, tower, stored)
        // A stored sighting made without a location fix is listed but has no marker
        val points = sightings.mapNotNull {
            MapPoint(id = it.id, lat = it.sighting.latitude ?: return@mapNotNull null,
                lon = it.sighting.longitude ?: return@mapNotNull null,
                tone = com.flockyou.ui.components.StatusTone.INFO, label = it.sighting.networkType)
        }
        allSightingIds = sightings.map { it.id }
        Source(tower, rows, sightings, points)
    }.flowOn(Dispatchers.Default)

    private val paged = combine(source, sightingLimit, eventLimit) { s, sLimit, eLimit ->
        val eventPage = s.rows.take(eLimit)
        Triple(s, groupByDay(eventPage, keyPrefix = "tower-"), eventPage.size >= s.rows.size) to sLimit
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<CellTowerDetailUiState> = combine(paged, selectedSighting, ephemeral) { p, selected, eph ->
        val (triple, sLimit) = p
        val (s, events, eventsEnd) = triple
        CellTowerDetailUiState(
            cellId = cellId,
            tower = s.tower,
            isLoading = false,
            sightings = s.sightings.take(sLimit),
            sightingCount = s.sightings.size,
            sightingPoints = s.points,
            selectedSightingId = selected,
            sightingsEndReached = sLimit >= s.sightings.size,
            events = events,
            eventCount = s.rows.size,
            eventsEndReached = eventsEnd,
            ephemeral = eph
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CellTowerDetailUiState(cellId = cellId))

    fun selectSighting(id: String) {
        selectedSighting.update { if (it == id) null else id }
    }

    fun selectMapPoint(id: String) {
        selectedSighting.value = id
        // Page the list far enough to hold the selected row (points and rows share ids)
        val index = allSightingIds.indexOf(id)
        if (index >= 0) sightingLimit.update { maxOf(it, index + 1) }
    }

    fun loadMoreSightings() {
        sightingLimit.update { it + CELL_PAGE_SIZE }
    }

    fun loadMoreEvents() {
        eventLimit.update { it + CELL_PAGE_SIZE }
    }
}

/** A located event this close in time to a stored sighting is the same observation: listed once. */
internal const val SIGHTING_EVENT_DEDUPE_MS = 60_000L

/**
 * Sightings of the tower, newest first: the [stored] sighting history plus the located events of the tower
 * that no stored sighting already covers. When no row has a position, the tower's last recorded position is
 * added so the map still has a marker.
 */
internal fun sightingsOf(
    rows: List<CellEventRow>,
    tower: CellularMonitor.SeenCellTower?,
    stored: List<CellSightingEntity> = emptyList()
): List<TowerSightingUi> {
    val storedRows = stored.map { TowerSightingUi(id = "sighting-db-${it.id}", sighting = it.toSighting()) }
    val storedTimes = stored.map { it.timestamp }.sorted()
    val fromEvents = rows.mapNotNull { row ->
        val e = row.event
        val lat = e.latitude ?: return@mapNotNull null
        val lon = e.longitude ?: return@mapNotNull null
        if (hasTimeWithin(storedTimes, e.timestamp, SIGHTING_EVENT_DEDUPE_MS)) return@mapNotNull null
        TowerSightingUi(
            id = "sighting-${e.id}",
            sighting = CellSighting(
                cellId = e.cellId ?: return@mapNotNull null,
                timestamp = e.timestamp,
                latitude = lat,
                longitude = lon,
                accuracyM = e.locationAccuracyM,
                dbm = e.signalStrength ?: tower?.lastSignal ?: 0,
                rsrp = null, rsrq = null, sinr = null, timingAdvance = null,
                networkType = e.networkType.orEmpty(),
                networkGeneration = e.networkGeneration ?: row.generation.orEmpty(),
                simSlot = e.simSlot,
                pci = e.pci,
                arfcn = e.arfcn
            )
        )
    }
    val all = (storedRows + fromEvents).sortedByDescending { it.sighting.timestamp }
    if (all.any { it.sighting.latitude != null && it.sighting.longitude != null } ||
        tower?.latitude == null || tower.longitude == null
    ) return all
    return (all + listOf(
        TowerSightingUi(
            id = "sighting-last-${tower.cellId}",
            sighting = CellSighting(
                cellId = tower.cellId, timestamp = tower.lastSeen, latitude = tower.latitude, longitude = tower.longitude,
                accuracyM = null, dbm = tower.lastSignal, rsrp = tower.lastRsrp, rsrq = tower.lastRsrq,
                sinr = tower.lastSinr, timingAdvance = tower.lastTimingAdvance, networkType = tower.networkType,
                networkGeneration = tower.networkGeneration, simSlot = tower.simSlot, pci = tower.pci ?: tower.psc,
                arfcn = tower.arfcn
            )
        )
    )).sortedByDescending { it.sighting.timestamp }
}

/** Whether the ascending [sortedTimes] hold a value within [windowMs] of [time]. */
internal fun hasTimeWithin(sortedTimes: List<Long>, time: Long, windowMs: Long): Boolean {
    if (sortedTimes.isEmpty()) return false
    val at = sortedTimes.binarySearch(time)
    if (at >= 0) return true
    val insertion = -(at + 1)
    val after = sortedTimes.getOrNull(insertion)
    val before = sortedTimes.getOrNull(insertion - 1)
    return (after != null && after - time <= windowMs) || (before != null && time - before <= windowMs)
}
