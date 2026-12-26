package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.ai.PeriodSummary
import com.flockyou.ai.PeriodSummaryBuilder
import com.flockyou.ai.SummaryPeriod
import com.flockyou.ai.SurveillanceSummarizer
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** State of the AI overview of the shown period. */
@Immutable
sealed interface OverviewState {
    data object None : OverviewState
    data object Writing : OverviewState
    /** [summary] holds the figures the text was written from; newer detections do not change it. */
    data class Ready(val text: String, val summary: PeriodSummary) : OverviewState
    /** No model, AI switched off, or the text did not match the figures. */
    data object Unavailable : OverviewState
}

/** Chosen period and AI overview of the Summary page; the figures come from [periodSummaryFlow]. */
@HiltViewModel
class PeriodSummaryViewModel @Inject constructor(
    private val summarizer: SurveillanceSummarizer
) : ViewModel() {

    private val _period = MutableStateFlow(SummaryPeriod.DAY)
    val period: StateFlow<SummaryPeriod> = _period.asStateFlow()

    private val _overview = MutableStateFlow<OverviewState>(OverviewState.None)
    val overview: StateFlow<OverviewState> = _overview.asStateFlow()

    private var job: Job? = null

    fun select(period: SummaryPeriod) {
        if (period == _period.value) return
        job?.cancel()
        _overview.value = OverviewState.None
        _period.value = period
    }

    fun writeOverview(summary: PeriodSummary) {
        if (_overview.value == OverviewState.Writing) return
        _overview.value = OverviewState.Writing
        job = viewModelScope.launch {
            val text = summarizer.overview(summary)
            _overview.value = if (text != null) OverviewState.Ready(text, summary) else OverviewState.Unavailable
        }
    }
}

private const val SUMMARY_REFRESH_MS = 60_000L

/**
 * The summary of the chosen period from the detections the app shows (the database, or the service's
 * memory in ephemeral mode). Built off the main thread, at most once a second. Null while loading.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun MainViewModel.periodSummaryFlow(period: Flow<SummaryPeriod>): Flow<PeriodSummary?> {
    val ticks = flow { while (true) { emit(System.currentTimeMillis()); delay(SUMMARY_REFRESH_MS) } }
    val rows = uiState.filterNot { it.isLoading }.map { it.detections }.distinctUntilChanged { a, b -> a === b }
        .conflate()
        .let { source -> flow { source.collect { emit(it); delay(1_000L) } } }
    // The clock is read again: a tick can be a minute old when new rows arrive
    return combine(rows, period, ticks) { detections, chosen, _ ->
        PeriodSummaryBuilder.build(detections, chosen, System.currentTimeMillis())
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
}
