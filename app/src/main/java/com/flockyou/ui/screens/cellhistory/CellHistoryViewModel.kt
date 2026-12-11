package com.flockyou.ui.screens.cellhistory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.service.ScanningServiceConnection
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Tower timeline (CellTimelineScreen): the cellular events and seen towers the scanning service holds (synced
 * over IPC, restored from the database by the service; private mode keeps only this session's events), filtered,
 * day-grouped and paged here, off the main thread.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class CellHistoryViewModel @Inject constructor(
    serviceConnection: ScanningServiceConnection,
    privacySettingsRepository: PrivacySettingsRepository
) : ViewModel() {

    private val filter = MutableStateFlow(CellHistoryFilter())
    private val visibleCount = MutableStateFlow(CELL_PAGE_SIZE)
    private val selection = MutableStateFlow<Pair<String?, String?>>(null to null)
    private val _scrollToIndex = MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Position in [CellHistoryUiState.items] the list should scroll to (a map marker was tapped). */
    val scrollToIndex: SharedFlow<Int> = _scrollToIndex.asSharedFlow()

    private val ephemeral = privacySettingsRepository.settings.map { it.ephemeralModeEnabled }.distinctUntilChanged()

    private data class Built(
        val rows: List<CellEventRow>,
        val filtered: List<CellEventRow>,
        val sims: List<Int>
    )

    private val built = combine(
        serviceConnection.cellularEvents,
        serviceConnection.seenCellTowers,
        filter.debounce(SEARCH_DEBOUNCE_MS)
    ) { events, towers, f ->
        val towerMap = towers.associateBy { it.cellId }
        val rows = newestFirstUnique(events).map { toRow(it, towerMap) }
        Built(rows = rows, filtered = rows.filter { f.matches(it) }, sims = rows.mapNotNull { it.event.simSlot }.distinct().sorted())
    }.flowOn(Dispatchers.Default)

    private val paged = combine(built, visibleCount) { b, count ->
        val page = b.filtered.take(count)
        Triple(b, groupByDay(page), eventMapPoints(b.filtered)) to (page.size >= b.filtered.size)
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<CellHistoryUiState> = combine(paged, filter, selection, ephemeral) { p, f, sel, eph ->
        val (triple, endReached) = p
        val (b, items, points) = triple
        CellHistoryUiState(
            items = items,
            mapPoints = points,
            selectedEventId = sel.first,
            selectedCellId = sel.second,
            isLoadingMore = false,
            endReached = endReached,
            ephemeral = eph,
            availableSims = b.sims,
            filter = f
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CellHistoryUiState())

    fun loadMore() {
        visibleCount.update { it + CELL_PAGE_SIZE }
    }

    fun selectEvent(id: String) {
        val event = findEvent(id)
        selection.value = if (selection.value.first == id) null to null else id to event?.row?.event?.cellId
    }

    /** A map marker (event id) was tapped: select it and ask the list to scroll to it, paging it in if needed. */
    fun selectMapPoint(id: String) {
        val event = findEvent(id)
        selection.value = id to event?.row?.event?.cellId
        val index = indexOfEvent(uiState.value.items, id)
        if (index >= 0) {
            _scrollToIndex.tryEmit(index)
            return
        }
        // Not paged in yet: load everything, then scroll once the row is in the list
        visibleCount.value = Int.MAX_VALUE / 2
        viewModelScope.launch {
            withTimeoutOrNull(SCROLL_WAIT_MS) {
                uiState.first { indexOfEvent(it.items, id) >= 0 }
            }?.let { _scrollToIndex.tryEmit(indexOfEvent(it.items, id)) }
        }
    }

    private fun indexOfEvent(items: List<TimelineItem>, id: String): Int =
        items.indexOfFirst { it is TimelineItem.Event && it.row.event.id == id }

    private fun findEvent(id: String): TimelineItem.Event? =
        uiState.value.items.firstOrNull { it is TimelineItem.Event && it.row.event.id == id } as? TimelineItem.Event

    fun setText(text: String) = updateFilter { copy(text = text) }
    fun toggleGeneration(generation: String) = updateFilter { copy(generations = generations.toggle(generation)) }
    fun toggleTrust(trust: CellTrustFilter) = updateFilter { copy(trust = this.trust.toggle(trust)) }
    fun setAnomaliesOnly(on: Boolean) = updateFilter { copy(anomaliesOnly = on) }
    fun toggleSim(slot: Int) = updateFilter { copy(sims = sims.toggle(slot)) }
    fun setDateRange(from: Long?, to: Long?) = updateFilter { copy(dateFrom = from, dateTo = to) }
    fun toggleCategory(category: CellEventCategory) = updateFilter { copy(categories = categories.toggle(category)) }
    fun clearFilters() = updateFilter { CellHistoryFilter() }

    private inline fun updateFilter(change: CellHistoryFilter.() -> CellHistoryFilter) {
        filter.update { it.change() }
        visibleCount.value = CELL_PAGE_SIZE
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 150L
        const val SCROLL_WAIT_MS = 2_000L
    }
}

internal fun <T> Set<T>.toggle(value: T): Set<T> = if (value in this) this - value else this + value
