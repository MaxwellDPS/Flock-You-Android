package com.flockyou.ui.screens.cellhistory

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.sensor.MapPoint
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Models of the tower timeline and Tower detail pages, and the pure (off-main-thread) list building shared by
// CellHistoryViewModel and CellTowerDetailViewModel. Unit testable without Android.

/** Event categories offered as a filter chip. */
enum class CellEventCategory { HANDOVER, NEW_TOWER, GENERATION_CHANGE, LAC_TAC_CHANGE, SIGNAL_CHANGE, ANOMALY, MONITORING }

/** Tower trust as the timeline filters it. */
enum class CellTrustFilter { NEW, KNOWN, TRUSTED }

/** One timeline row: the stored event plus what the filters derived from it. */
@Immutable
data class CellEventRow(
    val event: CellularMonitor.CellularEvent,
    val category: CellEventCategory,
    /** Trust of the event's tower at the time the list was built; null when the event names no tower. */
    val trust: CellTrustFilter?,
    /** "2G".."5G", or null when unknown. */
    val generation: String?
)

/** Day-grouped list entries. Keys are unique within one list. */
@Immutable
sealed interface TimelineItem {
    val key: String

    @Immutable
    data class DayHeader(override val key: String, val label: String, val count: Int) : TimelineItem

    @Immutable
    data class Event(override val key: String, val row: CellEventRow) : TimelineItem
}

/** Active search and filters of the tower timeline. Empty sets mean "no restriction". */
@Immutable
data class CellHistoryFilter(
    val text: String = "",
    val generations: Set<String> = emptySet(),
    val trust: Set<CellTrustFilter> = emptySet(),
    val anomaliesOnly: Boolean = false,
    val sims: Set<Int> = emptySet(),
    val dateFrom: Long? = null,
    val dateTo: Long? = null,
    val categories: Set<CellEventCategory> = emptySet()
)

@Immutable
data class CellHistoryUiState(
    val items: List<TimelineItem> = emptyList(),
    val mapPoints: List<MapPoint> = emptyList(),
    val selectedEventId: String? = null,
    val selectedCellId: String? = null,
    val isLoadingMore: Boolean = false,
    val endReached: Boolean = true,
    val ephemeral: Boolean = false,
    /** 0-based SIM slots that appear in the history. */
    val availableSims: List<Int> = emptyList(),
    val filter: CellHistoryFilter = CellHistoryFilter()
)

internal const val CELL_PAGE_SIZE = 100
private const val DAY_MS = 24 * 60 * 60 * 1000L

internal fun CellularEventType.category(): CellEventCategory = when (this) {
    CellularEventType.CELL_HANDOFF, CellularEventType.RETURNED_TO_TRUSTED -> CellEventCategory.HANDOVER
    CellularEventType.NEW_CELL_DISCOVERED -> CellEventCategory.NEW_TOWER
    CellularEventType.NETWORK_CHANGE, CellularEventType.NETWORK_UPGRADE,
    CellularEventType.ENCRYPTION_DOWNGRADE -> CellEventCategory.GENERATION_CHANGE
    CellularEventType.LAC_TAC_CHANGE -> CellEventCategory.LAC_TAC_CHANGE
    CellularEventType.SIGNAL_CHANGE -> CellEventCategory.SIGNAL_CHANGE
    CellularEventType.ANOMALY_DETECTED -> CellEventCategory.ANOMALY
    CellularEventType.MONITORING_STARTED, CellularEventType.MONITORING_STOPPED -> CellEventCategory.MONITORING
}

/** "2G".."5G" from the stored generation, else from the network type name; null when unknown. */
internal fun generationOf(event: CellularMonitor.CellularEvent): String? {
    event.networkGeneration?.takeIf { it in setOf("2G", "3G", "4G", "5G") }?.let { return it }
    val type = event.networkType?.uppercase(Locale.US) ?: return null
    return when {
        type.contains("NR") || type.contains("5G") -> "5G"
        type.contains("LTE") || type.contains("4G") -> "4G"
        type.contains("UMTS") || type.contains("HSPA") || type.contains("WCDMA") || type.contains("3G") ||
            type.contains("EVDO") || type.contains("TD_SCDMA") || type.contains("TD-SCDMA") -> "3G"
        type.contains("GSM") || type.contains("EDGE") || type.contains("GPRS") || type.contains("CDMA") ||
            type.contains("1XRTT") || type.contains("2G") -> "2G"
        else -> null
    }
}

internal fun trustOf(event: CellularMonitor.CellularEvent, towers: Map<String, CellularMonitor.SeenCellTower>): CellTrustFilter? {
    val cellId = event.cellId ?: return null
    val tower = towers[cellId]
    return when {
        tower?.isTrusted == true -> CellTrustFilter.TRUSTED
        event.type == CellularEventType.NEW_CELL_DISCOVERED -> CellTrustFilter.NEW
        tower == null || tower.seenCount <= 1 -> CellTrustFilter.NEW
        else -> CellTrustFilter.KNOWN
    }
}

internal fun toRow(event: CellularMonitor.CellularEvent, towers: Map<String, CellularMonitor.SeenCellTower>) =
    CellEventRow(event = event, category = event.type.category(), trust = trustOf(event, towers), generation = generationOf(event))

/** True when [row] passes every active part of [filter]. */
internal fun CellHistoryFilter.matches(row: CellEventRow): Boolean {
    val e = row.event
    if (anomaliesOnly && !e.isAnomaly) return false
    if (generations.isNotEmpty() && row.generation !in generations) return false
    if (trust.isNotEmpty() && row.trust !in trust) return false
    if (sims.isNotEmpty() && e.simSlot !in sims) return false
    if (categories.isNotEmpty() && row.category !in categories) return false
    dateFrom?.let { if (e.timestamp < it) return false }
    // The picker gives the start of the last day; the whole day is included
    dateTo?.let { if (e.timestamp >= it + DAY_MS) return false }
    val q = text.trim()
    if (q.isNotEmpty()) {
        val haystack = listOfNotNull(
            e.cellId, e.previousCellId, e.mcc, e.mnc, e.mcc?.let { m -> e.mnc?.let { "$m-$it" } },
            e.lac?.toString(), e.tac?.toString(), e.pci?.toString(), e.arfcn?.toString(), e.band,
            e.operatorName, e.networkType, e.networkGeneration, e.title, e.description, e.type.displayName
        )
        if (haystack.none { it.contains(q, ignoreCase = true) }) return false
    }
    return true
}

/** Newest first, duplicates (same id) dropped. */
internal fun newestFirstUnique(events: List<CellularMonitor.CellularEvent>): List<CellularMonitor.CellularEvent> {
    val seen = HashSet<String>(events.size * 2)
    return events.sortedByDescending { it.timestamp }.filter { seen.add(it.id) }
}

/** Day-grouped items for [rows] (already newest first). Headers count the rows of their day in [rows]. */
internal fun groupByDay(rows: List<CellEventRow>, keyPrefix: String = "", now: Long = System.currentTimeMillis()): List<TimelineItem> {
    if (rows.isEmpty()) return emptyList()
    val cal = Calendar.getInstance()
    val dayKeyFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    val labelFormat = SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault())
    val today = dayKeyFormat.format(Date(now))
    cal.timeInMillis = now
    cal.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = dayKeyFormat.format(cal.time)

    val groups = LinkedHashMap<String, MutableList<CellEventRow>>()
    for (row in rows) groups.getOrPut(dayKeyFormat.format(Date(row.event.timestamp))) { ArrayList() } += row
    val out = ArrayList<TimelineItem>(rows.size + groups.size)
    for ((day, dayRows) in groups) {
        val label = when (day) {
            today -> "Today"
            yesterday -> "Yesterday"
            else -> labelFormat.format(Date(dayRows.first().event.timestamp))
        }
        out += TimelineItem.DayHeader(key = "${keyPrefix}day-$day", label = label, count = dayRows.size)
        dayRows.forEach { out += TimelineItem.Event(key = "${keyPrefix}event-${it.event.id}", row = it) }
    }
    return out
}

internal fun threatTone(level: ThreatLevel): StatusTone = when {
    level.severity >= ThreatLevel.HIGH.severity -> StatusTone.ERROR
    level.severity >= ThreatLevel.LOW.severity -> StatusTone.WARNING
    else -> StatusTone.INFO
}

/** One marker per located event (the user's position at the time, never a tower position). */
internal fun eventMapPoints(rows: List<CellEventRow>): List<MapPoint> = rows.mapNotNull { row ->
    val e = row.event
    val lat = e.latitude ?: return@mapNotNull null
    val lon = e.longitude ?: return@mapNotNull null
    MapPoint(id = e.id, lat = lat, lon = lon, tone = threatTone(e.threatLevel), label = e.title)
}
