@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.data.model.*
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.CellularMonitor
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.stringResource
import com.flockyou.R
import java.text.SimpleDateFormat
import java.util.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.flockyou.ui.components.*
import com.flockyou.ui.theme.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import kotlinx.coroutines.delay
import androidx.compose.material3.OutlinedTextFieldDefaults

// ========== Time-Grouped Detection Helpers ==========

/**
 * Cuts the list, in the order given, into time groups for sticky headers.
 *
 * Grouped by when the device was last seen: the same time the list is sorted by and the
 * row label shows, so a row labelled "43m ago" cannot sit under "Just Now".
 *
 * The order of [detections] is kept exactly (the list holds its order still while it is on
 * screen, see StableListOrder.kt): a header starts wherever the group changes from one row to
 * the next, so a group label can occur more than once until the order is refreshed.
 */
internal fun groupDetectionsByTime(
    detections: List<Detection>,
    now: Long = System.currentTimeMillis()
): List<Pair<String, List<Detection>>> {
    val groups = mutableListOf<Pair<String, MutableList<Detection>>>()
    for (detection in detections) {
        val label = timeGroupLabel(detection.lastSeenAt(), now)
        if (groups.lastOrNull()?.first == label) {
            groups.last().second.add(detection)
        } else {
            groups.add(label to mutableListOf(detection))
        }
    }
    return groups.map { (label, rows) -> label to rows.toList() }
}

/**
 * Unique LazyColumn keys for the headers of [groups]: a label that occurs twice gets a
 * numbered key the second time.
 */
internal fun timeGroupHeaderKeys(groups: List<Pair<String, List<Detection>>>): List<String> {
    val seen = HashMap<String, Int>()
    return groups.map { (label, _) ->
        val occurrence = seen.merge(label, 1, Int::plus)!! - 1
        if (occurrence == 0) "header_$label" else "header_${label}_$occurrence"
    }
}

/**
 * Sticky header for time-grouped detection list.
 */
@Composable
internal fun TimeGroupHeader(
    label: String,
    count: Int,
    highestThreat: Int
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.95f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "$count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
            if (highestThreat >= 70) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            if (highestThreat >= 90) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.tertiary,
                            shape = RoundedCornerShape(4.dp)
                        )
                )
            }
        }
    }
}

/**
 * Offered over the history list when its order has fallen behind the sorted order. Rows do
 * not move by themselves (see StableListOrder.kt); tapping this applies the sorted order.
 */
@Composable
internal fun ListOrderPill(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.padding(top = FlockTheme.spacing.sm)
    ) {
        ElevatedAssistChip(
            onClick = onClick,
            label = { Text("New activity \u00b7 Update order") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
            }
        )
    }
}

/**
 * Bottom action bar shown when batch selection mode is active.
 */
@Composable
internal fun SelectionActionBar(
    selectedCount: Int,
    totalCount: Int,
    onSelectAll: () -> Unit,
    onCancel: () -> Unit,
    onMarkReviewed: () -> Unit,
    onMarkFalsePositive: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$selectedCount of $totalCount selected",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onSelectAll) { Text("Select All") }
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
            }
            if (selectedCount > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onMarkReviewed,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Mark Reviewed")
                    }
                    OutlinedButton(
                        onClick = onMarkFalsePositive,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Mark FP")
                    }
                }
            }
        }
    }
}
