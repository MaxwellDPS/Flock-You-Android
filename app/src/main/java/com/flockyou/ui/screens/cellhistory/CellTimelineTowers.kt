package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.theme.FlockTheme

/*
 * "Towers in view" card of the tower timeline (docs/ui-rework/designs/CellTimeline.dc.html): the towers named by
 * the events the list currently holds (so it follows search and filters), newest first, each opening Tower detail.
 */

/** Rows shown in the card; the full set is one tap away in each tower's detail and in the list itself. */
internal const val TOWERS_IN_VIEW_MAX = 8

/** One tower of the "Towers in view" card, summarised from the loaded events. */
@Immutable
internal data class TowerInViewUi(
    val cellId: String,
    /** Radio label, e.g. "GSM" or "NR n41"; null when no event named one. */
    val radio: String?,
    val eventCount: Int,
    val firstEventAt: Long,
    val lastEventAt: Long,
    /** Some loaded event reports this tower as newly discovered / as a return to a trusted tower. */
    val firstSeenInView: Boolean,
    val trustedInView: Boolean,
    val anomalies: Int
)

/**
 * Summarises [items] per tower in one pass. [items] arrive newest first from the ViewModel, so the first time a
 * tower appears is its latest event and insertion order is already recency order (no sorting).
 * Call it inside `remember(items)` (it runs once per page list, never per frame).
 */
internal fun towersInView(items: List<TimelineItem>, max: Int = Int.MAX_VALUE): List<TowerInViewUi> {
    val byCell = LinkedHashMap<String, TowerInViewUi>()
    for (item in items) {
        val event = (item as? TimelineItem.Event)?.row?.event ?: continue
        val cellId = event.cellId ?: continue
        val current = byCell[cellId]
        if (current == null && byCell.size >= max) continue
        val radio = listOfNotNull(event.networkType?.takeIf { it.isNotBlank() }, event.band?.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifEmpty { event.networkGeneration }
        val isNew = event.type == CellularMonitor.CellularEventType.NEW_CELL_DISCOVERED
        val isTrusted = event.type == CellularMonitor.CellularEventType.RETURNED_TO_TRUSTED
        byCell[cellId] = if (current == null) {
            TowerInViewUi(
                cellId = cellId,
                radio = radio,
                eventCount = 1,
                firstEventAt = event.timestamp,
                lastEventAt = event.timestamp,
                firstSeenInView = isNew,
                trustedInView = isTrusted,
                anomalies = if (event.isAnomaly) 1 else 0
            )
        } else {
            current.copy(
                radio = current.radio ?: radio,
                eventCount = current.eventCount + 1,
                firstEventAt = minOf(current.firstEventAt, event.timestamp),
                lastEventAt = maxOf(current.lastEventAt, event.timestamp),
                firstSeenInView = current.firstSeenInView || isNew,
                trustedInView = current.trustedInView || isTrusted,
                anomalies = current.anomalies + if (event.isAnomaly) 1 else 0
            )
        }
    }
    return byCell.values.toList()
}

/** "3 events · first 13:58 · new tower" in the design's tone. */
private fun towerSubtitle(tower: TowerInViewUi, advanced: Boolean): String = buildList {
    add("${tower.eventCount} ${if (tower.eventCount == 1) "event" else "events"}")
    add("first ${UiTimeFormat.format(tower.firstEventAt, if (advanced) "d MMM HH:mm:ss" else "HH:mm")}")
    if (advanced) add("last ${UiTimeFormat.format(tower.lastEventAt, "d MMM HH:mm:ss")}")
    if (tower.anomalies > 0) add("${tower.anomalies} ${if (tower.anomalies == 1) "anomaly" else "anomalies"}")
    when {
        tower.firstSeenInView -> add("never seen before")
        tower.trustedInView -> add("trusted")
    }
}.joinToString(" · ")

/** Section heading, styled as the day headers ("TOWERS IN VIEW"). */
@Composable
internal fun TowersInViewHeader() {
    Text(
        text = "TOWERS IN VIEW",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                top = FlockTheme.spacing.lg,
                bottom = FlockTheme.spacing.sm
            )
            .semantics { heading() }
    )
}

/** The card: one row per tower, chevron to Tower detail. */
@Composable
internal fun TowersInViewCard(towers: List<TowerInViewUi>, onOpenTower: (String) -> Unit) {
    val advanced = LocalAdvancedMode.current
    Surface(
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg)
    ) {
        Column {
            towers.forEachIndexed { index, tower ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.rowMinHeight)
                        .clickable(role = Role.Button, onClickLabel = "Open tower detail") { onOpenTower(tower.cellId) }
                        .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                    ) {
                        Text(
                            text = listOfNotNull("CID ${tower.cellId}", tower.radio).joinToString(" · "),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = towerSubtitle(tower, advanced),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    when {
                        tower.firstSeenInView -> NeutralBadge(TowerTrust.NEW.label)
                        tower.trustedInView -> NeutralBadge(TowerTrust.TRUSTED.label)
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                }
                if (index < towers.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}
