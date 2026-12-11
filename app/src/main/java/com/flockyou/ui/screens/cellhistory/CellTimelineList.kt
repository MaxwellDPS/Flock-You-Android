package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.expandedStateDescription
import com.flockyou.ui.components.severityStripe
import com.flockyou.ui.theme.DesignTokens
import com.flockyou.ui.theme.FlockTheme

private const val CONTENT_TYPE_DAY = "day"
private const val CONTENT_TYPE_EVENT = "event"
private const val CONTENT_TYPE_FOOTER = "footer"

/** Time column of an event row (design: 44 px mono "14:02"); wider in advanced mode for the seconds. */
private val TIME_COLUMN_WIDTH = 44.dp
private val TIME_COLUMN_WIDTH_ADVANCED = 64.dp

/** Where a row sits in its day's card, for the card's rounded corners. */
private enum class CardEdge { SINGLE, TOP, MIDDLE, BOTTOM }

/**
 * Day-grouped cell event list (docs/ui-rework/designs/CellTimeline.dc.html): a sticky "TODAY · N EVENTS" header
 * per day and that day's events as one card of rows (time, title, identifiers, severity or trust badge).
 *
 * [items] come grouped, filtered and paged from CellHistoryViewModel; nothing is filtered or sorted here. Item
 * indices match the ViewModel's list, so its scrollToIndex can be used directly: extra rows (footer,
 * [trailingContent]) come after the items. With [filterActive] the day headers read "N EVENTS MATCH".
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CellTimelineList(
    items: List<TimelineItem>,
    selectedEventId: String?,
    isLoadingMore: Boolean,
    endReached: Boolean,
    listState: LazyListState,
    onSelect: (String) -> Unit,
    onOpenTower: (String) -> Unit,
    modifier: Modifier = Modifier,
    filterActive: Boolean = false,
    trailingContent: LazyListScope.() -> Unit = {}
) {
    LazyColumn(state = listState, modifier = modifier) {
        items.forEachIndexed { index, entry ->
            when (entry) {
                is TimelineItem.DayHeader -> stickyHeader(key = entry.key, contentType = CONTENT_TYPE_DAY) {
                    DayHeaderRow(label = entry.label, count = entry.count, filterActive = filterActive)
                }
                is TimelineItem.Event -> {
                    // Neighbour checks only (no filtering): rounds the first and last row of each day's card.
                    val first = items.getOrNull(index - 1) !is TimelineItem.Event
                    val last = items.getOrNull(index + 1) !is TimelineItem.Event
                    val edge = when {
                        first && last -> CardEdge.SINGLE
                        first -> CardEdge.TOP
                        last -> CardEdge.BOTTOM
                        else -> CardEdge.MIDDLE
                    }
                    item(key = entry.key, contentType = CONTENT_TYPE_EVENT) {
                        CellEventRowItem(
                            rowKey = entry.key,
                            row = entry.row,
                            edge = edge,
                            selected = entry.row.event.id == selectedEventId,
                            onSelect = onSelect,
                            onOpenTower = onOpenTower
                        )
                    }
                }
            }
        }
        if (isLoadingMore || (endReached && items.isNotEmpty())) {
            item(key = "timeline_footer", contentType = CONTENT_TYPE_FOOTER) {
                TimelineFooter(loading = isLoadingMore)
            }
        }
        trailingContent()
    }
}

@Composable
private fun DayHeaderRow(label: String, count: Int, filterActive: Boolean) {
    val noun = if (count == 1) "EVENT" else "EVENTS"
    val suffix = if (filterActive) " MATCH" else ""
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "${label.uppercase()} · $count $noun$suffix",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(
                    start = FlockTheme.spacing.lg,
                    end = FlockTheme.spacing.lg,
                    top = FlockTheme.spacing.md,
                    bottom = FlockTheme.spacing.sm
                )
                .semantics {
                    heading()
                    // Spoken in sentence case ("Today, 3 events"), not letter by letter
                    contentDescription = "$label, $count ${noun.lowercase()}${suffix.lowercase()}"
                }
        )
    }
}

@Composable
private fun TimelineFooter(loading: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(FlockTheme.spacing.md),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Text(
                    text = "Loading older events",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Text(
                text = "Start of history",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Trust badge of a non-anomaly event (design: neutral "NEW" / "TRUSTED" chips). Only the event types that state
 * the tower's trust carry one; anomalies show their severity instead.
 */
internal fun CellularMonitor.CellularEvent.trustBadge(): TowerTrust? = when (type) {
    CellularMonitor.CellularEventType.NEW_CELL_DISCOVERED -> TowerTrust.NEW
    CellularMonitor.CellularEventType.RETURNED_TO_TRUSTED -> TowerTrust.TRUSTED
    else -> null
}

/** Neutral upper-case badge (fy-surface-variant / fy-on-surface-variant), as the design's trust badges. */
@Composable
internal fun NeutralBadge(text: String, modifier: Modifier = Modifier) {
    Surface(shape = FlockTheme.shapes.xs, color = MaterialTheme.colorScheme.surfaceVariant, modifier = modifier) {
        Text(
            text = text.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
        )
    }
}

private fun cardShape(edge: CardEdge): Shape {
    // fy-radius-md, the card radius (FlockTheme.shapes.md), split per corner
    val radius = DesignTokens.Radius.md.dp
    return when (edge) {
        CardEdge.SINGLE -> RoundedCornerShape(radius)
        CardEdge.TOP -> RoundedCornerShape(topStart = radius, topEnd = radius)
        CardEdge.BOTTOM -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
        CardEdge.MIDDLE -> RectangleShape
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CellEventRowItem(
    rowKey: String,
    row: CellEventRow,
    edge: CardEdge,
    selected: Boolean,
    onSelect: (String) -> Unit,
    onOpenTower: (String) -> Unit
) {
    val event = row.event
    val advanced = LocalAdvancedMode.current
    val cellId = event.cellId
    val scheme = MaterialTheme.colorScheme
    // Design: anomalies carry a severity stripe; the selected row is highlighted (fy-surface-variant).
    val stripe = when {
        event.isAnomaly -> FlockTheme.colors.threat(event.threatLevel).accent
        selected -> scheme.primary
        else -> null
    }
    val container = if (selected) scheme.surfaceVariant else scheme.surface
    val showDivider = edge == CardEdge.TOP || edge == CardEdge.MIDDLE

    Surface(
        shape = cardShape(edge),
        color = container,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (stripe != null) Modifier.severityStripe(stripe, FlockTheme.sizes.severityStripe) else Modifier
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.rowMinHeight)
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = "Show on map",
                        onClick = { onSelect(event.id) },
                        onLongClickLabel = if (cellId != null) "Open tower detail" else null,
                        onLongClick = if (cellId != null) {
                            { onOpenTower(cellId) }
                        } else {
                            null
                        }
                    )
                    .semantics {
                        this.selected = selected
                        // Announced when a tap selects the row: the map centres this event
                        if (selected) stateDescription = "Selected, shown on map"
                    }
                    .padding(start = FlockTheme.spacing.lg, top = FlockTheme.spacing.sm, bottom = FlockTheme.spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = UiTimeFormat.format(event.timestamp, if (advanced) "HH:mm:ss" else "HH:mm"),
                    style = FlockTheme.typography.dataMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.width(if (advanced) TIME_COLUMN_WIDTH_ADVANCED else TIME_COLUMN_WIDTH)
                )
                EventText(event = event, advanced = advanced, modifier = Modifier.weight(1f))
                EventBadge(event)
                if (cellId != null) {
                    IconButton(onClick = { onOpenTower(cellId) }) {
                        Icon(
                            Icons.Filled.CellTower,
                            contentDescription = "Open tower $cellId",
                            tint = scheme.onSurfaceVariant
                        )
                    }
                } else {
                    Box(modifier = Modifier.width(FlockTheme.spacing.sm))
                }
            }
            if (advanced) {
                AdvancedRawFields(rowKey = rowKey, row = row)
            }
            if (showDivider) HorizontalDivider(color = scheme.outlineVariant)
        }
    }
}

@Composable
private fun EventBadge(event: CellularMonitor.CellularEvent) {
    when {
        event.isAnomaly -> ThreatBadge(threatLevel = event.threatLevel, compact = true)
        else -> event.trustBadge()?.let { NeutralBadge(it.label) }
    }
}

@Composable
private fun EventText(event: CellularMonitor.CellularEvent, advanced: Boolean, modifier: Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        Text(
            text = event.title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (event.isAnomaly) FontWeight.Medium else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        val identifiers = remember(event) { identifierLine(event) }
        if (identifiers.isNotEmpty()) {
            Text(
                text = identifiers,
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (advanced) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        val simple = remember(event) { simpleSummary(event) }
        if (simple.isNotEmpty()) {
            Text(
                text = simple,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (event.description.isNotBlank()) {
            Text(
                text = event.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (advanced) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (advanced) {
            AdvancedChips(event)
        }
    }
}

/**
 * The design's mono line under the title, e.g. "310-260 · LAC 7731 · CID 48211" or "NR n41 · PCI 211 · -88 dBm":
 * network, band, area, cell (with the previous cell on a handover) and signal, skipping what the event lacks.
 */
internal fun identifierLine(event: CellularMonitor.CellularEvent): String = buildList {
    if (event.mcc != null || event.mnc != null) add("${event.mcc ?: "?"}-${event.mnc ?: "?"}")
    val radio = listOfNotNull(event.networkType?.takeIf { it.isNotBlank() }, event.band?.takeIf { it.isNotBlank() })
        .joinToString(" ")
    if (radio.isNotEmpty()) add(radio)
    when {
        event.tac != null -> add("TAC ${event.tac}")
        event.lac != null -> add("LAC ${event.lac}")
    }
    event.pci?.let { add("PCI $it") }
    val cell = event.cellId
    val previous = event.previousCellId
    when {
        cell != null && previous != null && previous != cell -> add("CID $previous → $cell")
        cell != null -> add("CID $cell")
    }
    event.signalStrength?.let { add("$it dBm") }
}.joinToString(" · ")

/** Plain-language line: operator and generation (plus "from" generation on a change). */
private fun simpleSummary(event: CellularMonitor.CellularEvent): String {
    val generation = when {
        event.previousNetworkGeneration != null && event.networkGeneration != null &&
            event.previousNetworkGeneration != event.networkGeneration ->
            "${event.previousNetworkGeneration} → ${event.networkGeneration}"
        else -> event.networkGeneration
    }
    return listOfNotNull(event.operatorName?.takeIf { it.isNotBlank() }, generation).joinToString(" · ")
}

/** Every identifier the event carries, as mono chips. Absent values are skipped; raw fields list them all. */
private fun advancedChipTexts(event: CellularMonitor.CellularEvent): List<String> = buildList {
    add(event.type.name)
    event.cellId?.let { add("CID $it") }
    event.previousCellId?.let { add("prev CID $it") }
    if (event.mcc != null || event.mnc != null) add("${event.mcc ?: "?"}-${event.mnc ?: "?"}")
    event.lac?.let { add("LAC $it") }
    event.tac?.let { add("TAC $it") }
    event.pci?.let { add("PCI $it") }
    event.arfcn?.let { add("ARFCN $it") }
    event.band?.let { add("Band $it") }
    event.networkType?.let { add(it) }
    event.signalStrength?.let { add("$it dBm") }
    event.simSlot?.let { add(simLabel(it)) }
    if (event.latitude != null && event.longitude != null) {
        val accuracy = event.locationAccuracyM?.let { " ±${it.toInt()} m" }.orEmpty()
        add(String.format(java.util.Locale.ROOT, "%.5f, %.5f", event.latitude, event.longitude) + accuracy)
    } else {
        add("no location")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedChips(event: CellularMonitor.CellularEvent) {
    FlowRow(
        modifier = Modifier.padding(top = FlockTheme.spacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        val chips = remember(event) { advancedChipTexts(event) }
        chips.forEach { text ->
            Surface(shape = FlockTheme.shapes.xs, color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(
                    text = text,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
                )
            }
        }
    }
}

/** Advanced mode: every stored field of the row, behind a per-row toggle so long lists stay light. */
@Composable
private fun AdvancedRawFields(rowKey: String, row: CellEventRow) {
    var open by rememberSaveable(rowKey) { mutableStateOf(false) }
    Column(modifier = Modifier.padding(start = FlockTheme.spacing.lg, end = FlockTheme.spacing.lg)) {
        TextButton(
            onClick = { open = !open },
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .semantics { stateDescription = expandedStateDescription(open) }
        ) {
            Text(if (open) "Hide all fields" else "All fields")
        }
        if (open) {
            RawFieldsSection(obj = row, title = "All fields")
        }
    }
}
