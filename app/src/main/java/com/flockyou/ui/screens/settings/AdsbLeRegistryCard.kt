package com.flockyou.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.flockyou.adsb.detect.LeAircraftRegistry
import com.flockyou.adsb.detect.LeRegistryInfo
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** "1,383 aircraft · FAA registry, 2026-12-17": the chip line of the built-in list. */
internal fun leRegistryCountText(info: LeRegistryInfo): String =
    String.format(Locale.US, "%,d aircraft", info.lawEnforcement) + " · " + info.sourceText

/** What the built-in list is and what it misses (design card "aircraft watch lists", built-in section). */
internal const val LE_REGISTRY_EXPLANATION =
    "Aircraft registered to US police, sheriff, state patrol and federal law-enforcement agencies, picked out of " +
        "the public FAA aircraft registry by the registrant's name, plus government aircraft registered at the same " +
        "address as those (a city often registers part of its police fleet under its own name). A second list, from " +
        "the volunteer-run plane-alert-db, adds police aircraft of other countries and US aircraft registered to " +
        "companies documented as fronts of the Department of Justice. Built into the app: nothing is downloaded or " +
        "looked up online. A match is rated Medium, High when the aircraft also circles over you or flies a " +
        "speed-enforcement pattern. Other government aircraft are named on the map and are not a detection."

internal const val LE_REGISTRY_LIMITS =
    "An aircraft registered to a front company nobody has documented is on neither list. The same-address rule is " +
        "an inference and can include another department's aircraft. Community data can be out of date; its US " +
        "entries were checked against the FAA registry when the list was built. The broadcast address can be faked. " +
        "The switch is with the other aircraft detections in the RF detection settings."

/**
 * The built-in law-enforcement list on the watch-list page: source, date and size, read from
 * the asset's header (a few lines; the list itself is loaded only by the scanning service).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LeRegistryCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var info by remember { mutableStateOf<LeRegistryInfo?>(null) }
    var communityInfo by remember { mutableStateOf<LeRegistryInfo?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        info = withContext(Dispatchers.IO) {
            try {
                context.assets.open(LeAircraftRegistry.ASSET).bufferedReader().use { LeAircraftRegistry.readInfo(it) }
            } catch (e: Exception) {
                null
            }
        }
        communityInfo = withContext(Dispatchers.IO) {
            try {
                context.assets.open(LeAircraftRegistry.COMMUNITY_ASSET).bufferedReader().use { LeAircraftRegistry.readInfo(it) }
            } catch (e: Exception) {
                null
            }
        }
        loaded = true
    }
    Card(modifier = modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                Icon(Icons.Default.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    "Law-enforcement aircraft (built in)",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).headingSemantics()
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                StatusChip("Built in", StatusTone.ACTIVE)
                info?.let { StatusChip(leRegistryCountText(it), StatusTone.INFO) }
                communityInfo?.let { StatusChip(leRegistryCountText(it), StatusTone.INFO) }
                if (loaded && info == null) StatusChip("List not readable", StatusTone.WARNING)
            }
            Text(LE_REGISTRY_EXPLANATION, style = MaterialTheme.typography.bodySmall)
            Text(
                LE_REGISTRY_LIMITS,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
