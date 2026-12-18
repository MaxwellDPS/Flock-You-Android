package com.flockyou.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.adsb.detect.LeBasis
import com.flockyou.adsb.detect.LeRegistryHit
import com.flockyou.adsb.history.AircraftLookupLinks
import com.flockyou.adsb.history.AircraftSightingRecord
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.live.AircraftShape
import com.flockyou.data.repository.AircraftSightingRepository
import com.flockyou.ui.components.AircraftGlyph
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/** Which sightings the history list shows. */
enum class AircraftHistoryFilter(val label: String) {
    ALL("All"),
    LAW_ENFORCEMENT("Law enforcement"),
    GOVERNMENT("Government"),
    FLAGGED("Flagged"),
    HELICOPTERS("Helicopters"),
}

/** Pure helpers of the history page (unit tested). */
object AircraftHistory {

    fun basisOf(record: AircraftSightingRecord): LeBasis? = LeBasis.values().firstOrNull { it.name == record.basis }

    fun shapeOf(record: AircraftSightingRecord): AircraftShape = AircraftShape.of(record.category, record.aircraftType)

    fun matches(record: AircraftSightingRecord, filter: AircraftHistoryFilter): Boolean = when (filter) {
        AircraftHistoryFilter.ALL -> true
        AircraftHistoryFilter.LAW_ENFORCEMENT -> basisOf(record)?.isLawEnforcement == true
        AircraftHistoryFilter.GOVERNMENT -> basisOf(record) == LeBasis.GOVERNMENT
        AircraftHistoryFilter.FLAGGED -> record.detectionId != null
        AircraftHistoryFilter.HELICOPTERS -> shapeOf(record) == AircraftShape.HELICOPTER
    }

    /** How often each aircraft is in [records] ("heard on 4 occasions"). */
    fun occasions(records: List<AircraftSightingRecord>): Map<String, Int> = records.groupingBy { it.icaoHex }.eachCount()

    /** "N881SD · AC2320" when the title is not the address itself. */
    fun subtitle(record: AircraftSightingRecord): String = listOfNotNull(
        record.registration?.takeIf { it != record.title },
        record.icaoHex.takeIf { it != record.title },
        record.registrant,
    ).joinToString(" · ")

    /** "800 to 1,200 ft", "800 ft", or null when no altitude was heard in the air. */
    fun altitudeRange(record: AircraftSightingRecord): String? {
        val low = record.minAltitudeFt ?: return null
        val high = record.maxAltitudeFt ?: low
        return if (low == high) "${AdsbText.grouped(low)} ft" else "${AdsbText.grouped(low)} to ${AdsbText.grouped(high)} ft"
    }

    /** "for 4 min" / "for under a minute". */
    fun heardFor(record: AircraftSightingRecord): String {
        val seconds = record.durationMs / 1000
        return if (seconds < 60) "for under a minute" else "for ${AdsbText.duration(seconds)}"
    }

    const val EXPLANATION =
        "Aircraft the receiver heard, kept on this phone in the encrypted database. The list says which aircraft " +
            "were in range and when. No position is kept, neither the aircraft's nor yours. It is deleted with the " +
            "detection history and follows the same retention time; nothing is recorded in ephemeral mode."
}

@HiltViewModel
class AdsbHistoryViewModel @Inject constructor(repository: AircraftSightingRepository) : ViewModel() {
    /** Null while loading. */
    val sightings: StateFlow<List<AircraftSightingRecord>?> = repository.observeRecent()
        .map<_, List<AircraftSightingRecord>?> { rows -> rows.map { it.toRecord() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** Settings > Aircraft receiver > Aircraft heard before. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdsbHistoryScreen(onNavigateBack: () -> Unit, viewModel: AdsbHistoryViewModel = hiltViewModel()) {
    val sightings by viewModel.sightings.collectAsStateWithLifecycle()
    AdsbHistoryContent(sightings = sightings, onNavigateBack = onNavigateBack)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AdsbHistoryContent(sightings: List<AircraftSightingRecord>?, onNavigateBack: () -> Unit) {
    val spacing = FlockTheme.spacing
    var filterName by rememberSaveable { mutableStateOf(AircraftHistoryFilter.ALL.name) }
    val filter = AircraftHistoryFilter.values().firstOrNull { it.name == filterName } ?: AircraftHistoryFilter.ALL
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val all = sightings.orEmpty()
    val shown = remember(all, filter) { all.filter { AircraftHistory.matches(it, filter) } }
    val occasions = remember(all) { AircraftHistory.occasions(all) }
    val dayFormat = remember { SimpleDateFormat("EEEE, d MMM yyyy", Locale.getDefault()) }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Scaffold(topBar = { FlockTopBar(title = "Aircraft heard before", onBack = onNavigateBack) }) { padding ->
        when {
            sightings == null -> Unit
            all.isEmpty() -> EmptyStateView(
                icon = Icons.Default.History,
                title = "No aircraft recorded yet",
                modifier = Modifier.fillMaxSize().padding(padding),
                message = "Aircraft are listed here once the receiver has heard them a few times. " + AircraftHistory.EXPLANATION
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
            ) {
                item(key = "intro") {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.sm), modifier = Modifier.padding(bottom = spacing.sm)) {
                        Text(
                            AircraftHistory.EXPLANATION,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                            AircraftHistoryFilter.values().forEach { f ->
                                val count = all.count { AircraftHistory.matches(it, f) }
                                FilterChip(
                                    selected = f == filter,
                                    onClick = { filterName = f.name },
                                    label = { Text("${f.label} ($count)") }
                                )
                            }
                        }
                    }
                }
                if (shown.isEmpty()) {
                    item(key = "none") {
                        Text(
                            "No aircraft of this kind recorded.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = spacing.lg)
                        )
                    }
                }
                var lastDay: String? = null
                shown.forEach { record ->
                    val day = dayFormat.format(Date(record.lastSeenAt))
                    if (day != lastDay) {
                        lastDay = day
                        item(key = "day-$day", contentType = "header") {
                            Text(
                                day,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = spacing.md, bottom = spacing.xs).headingSemantics()
                            )
                        }
                    }
                    item(key = record.id, contentType = "row") {
                        AircraftHistoryRow(
                            record = record,
                            time = timeFormat.format(Date(record.firstSeenAt)),
                            occasions = occasions[record.icaoHex] ?: 1,
                            onClick = { openId = record.id }
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    val open = all.firstOrNull { it.id == openId }
    if (open != null) {
        ModalBottomSheet(onDismissRequest = { openId = null }) {
            AircraftHistoryDetail(
                record = open,
                others = all.filter { it.icaoHex == open.icaoHex && it.id != open.id },
            )
        }
    }
}

@Composable
private fun AircraftHistoryRow(record: AircraftSightingRecord, time: String, occasions: Int, onClick: () -> Unit) {
    val spacing = FlockTheme.spacing
    val shape = AircraftHistory.shapeOf(record)
    val basis = AircraftHistory.basisOf(record)
    val subtitle = AircraftHistory.subtitle(record)
    val line = "$time, ${AircraftHistory.heardFor(record)}" + (AircraftHistory.altitudeRange(record)?.let { " · $it" } ?: "")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(role = Role.Button, onClickLabel = "Show this aircraft", onClick = onClick)
            .padding(vertical = spacing.sm)
            .semantics(mergeDescendants = true) {
                contentDescription = "${shape.label.takeIf { shape != AircraftShape.UNKNOWN } ?: "Aircraft"} ${record.title}, " +
                    (if (subtitle.isNotEmpty()) "$subtitle, " else "") + line +
                    (if (basis?.isLawEnforcement == true) ", law enforcement" else "") +
                    (if (record.detectionId != null) ", flagged ${record.detectionLevel?.lowercase().orEmpty()}" else "")
            },
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AircraftGlyph(shape, FlockTheme.colors.mapAdsbAircraft, Modifier.size(FlockTheme.sizes.iconSm))
        Column(modifier = Modifier.weight(1f)) {
            Text(record.title, style = FlockTheme.typography.dataMedium, fontWeight = FontWeight.Medium)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            if (record.detectionId != null) StatusChip("Flagged" + (record.detectionLevel?.let { " · ${it.lowercase()}" } ?: ""), StatusTone.WARNING)
            when {
                basis?.isLawEnforcement == true -> StatusChip("Law enforcement", StatusTone.WARNING)
                basis == LeBasis.GOVERNMENT -> StatusChip("Government", StatusTone.INFO)
            }
            if (occasions > 1) StatusChip("Heard $occasions times", StatusTone.INACTIVE)
        }
    }
}

@Composable
private fun AircraftHistoryDetail(record: AircraftSightingRecord, others: List<AircraftSightingRecord>) {
    val spacing = FlockTheme.spacing
    val stamp = remember { SimpleDateFormat("d MMM yyyy, HH:mm:ss", Locale.getDefault()) }
    val basis = AircraftHistory.basisOf(record)
    val airframe by rememberAirframe(record.icaoHex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.lg)
            .padding(bottom = spacing.xl),
        verticalArrangement = Arrangement.spacedBy(spacing.xs)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
            AircraftGlyph(AircraftHistory.shapeOf(record), FlockTheme.colors.mapAdsbAircraft, Modifier.size(FlockTheme.sizes.iconMd))
            Text(record.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics())
        }
        KeyValueRow("Aircraft address", record.icaoHex)
        record.registration?.let { KeyValueRow("Registration", it) }
        record.callsign?.let { KeyValueRow("Callsign", it) }
        // A plain registry owner is shown once, on the airframe card below
        record.registrant?.takeIf { basis != null || airframe.airframe == null }?.let { registrant ->
            KeyValueRow(if (basis == LeBasis.COMMUNITY) "Listed operator" else "Registered to", registrant, mono = false)
            Text(
                listOfNotNull(basis?.let { LeRegistryHit.basisNote(it) }, record.registrantSource).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        (AdsbText.category(record.category) ?: record.aircraftType)?.let { KeyValueRow("Kind", it, mono = false, copyable = false) }
        KeyValueRow("First heard", stamp.format(Date(record.firstSeenAt)), copyable = false)
        KeyValueRow("Last heard", stamp.format(Date(record.lastSeenAt)), copyable = false)
        KeyValueRow("Messages", AdsbText.grouped(record.messageCount), copyable = false)
        KeyValueRow("Altitude heard", AircraftHistory.altitudeRange(record) ?: "none sent in the air", mono = false, copyable = false)
        KeyValueRow("Sent a position", if (record.hadPosition) "Yes (not kept)" else "No", mono = false, copyable = false)
        record.squawk?.let { KeyValueRow("Transponder code", it) }
        if (record.detectionId != null) {
            KeyValueRow(
                "Flagged", "Yes" + (record.detectionLevel?.let { ", ${it.lowercase()}" } ?: "") + ". See Detections.",
                mono = false, copyable = false
            )
        }
        if (others.isNotEmpty()) {
            Text(
                "Heard on ${others.size} other occasion${if (others.size == 1) "" else "s"}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = spacing.md).headingSemantics()
            )
            others.take(MAX_OTHER_OCCASIONS).forEach {
                Text(
                    "${stamp.format(Date(it.firstSeenAt))}, ${AircraftHistory.heardFor(it)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        AirframeSection(airframe, Modifier.padding(top = spacing.md))
        AircraftLookupSection(
            record.icaoHex, record.registration ?: airframe.airframe?.registration, Modifier.padding(top = spacing.md)
        )
    }
}

private const val MAX_OTHER_OCCASIONS = 10

/**
 * "Look it up": links to public pages about the aircraft. Each opens the browser on a tap;
 * the app fetches nothing itself. Shared by the history sheet and the live aircraft sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AircraftLookupSection(icaoHex: String, registration: String?, modifier: Modifier = Modifier) {
    val links = remember(icaoHex, registration) { AircraftLookupLinks.of(icaoHex, registration) }
    if (links.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    val spacing = FlockTheme.spacing
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        Text("Look it up", style = MaterialTheme.typography.titleSmall, modifier = Modifier.headingSemantics())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            links.forEach { link ->
                OutlinedButton(
                    onClick = { runCatching { uriHandler.openUri(link.url) } },
                    modifier = Modifier.semantics { contentDescription = "Open ${link.site} in the browser: ${link.note}" }
                ) {
                    Text(link.site)
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null,
                        modifier = Modifier.padding(start = spacing.xs).size(FlockTheme.sizes.iconSm)
                    )
                }
            }
        }
        Text(AircraftLookupLinks.NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AircraftPhotoSection(icaoHex, Modifier.padding(top = spacing.sm))
    }
}
