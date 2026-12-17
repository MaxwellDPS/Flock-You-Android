package com.flockyou.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.sigpack.InstalledPack
import com.flockyou.data.sigpack.PackVerification
import com.flockyou.data.sigpack.SignaturePackState
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.screens.PackEntriesDialog
import com.flockyou.ui.screens.PackImportDialog
import com.flockyou.ui.screens.SignaturePacksViewModel
import com.flockyou.ui.screens.unverifiedWarning
import com.flockyou.ui.theme.FlockTheme

/**
 * Settings > Aircraft receiver > Watch lists (design card "aircraft watch lists"). A watch list
 * is a signature pack whose entries are aircraft addresses (`icao_address`,
 * docs/SIGNATURE_PACKS.md): imported, verified, switched and removed through the same store
 * and trust model as every pack ([SignaturePacksViewModel]); this page shows only the packs
 * that hold aircraft addresses.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdsbWatchListScreen(
    onNavigateBack: () -> Unit,
    onOpenSignaturePacks: () -> Unit,
    viewModel: SignaturePacksViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pendingImport by viewModel.pendingImport.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var viewing by remember { mutableStateOf<InstalledPack?>(null) }
    var removing by remember { mutableStateOf<InstalledPack?>(null) }
    var enablingUnverified by remember { mutableStateOf<InstalledPack?>(null) }
    val lists = remember(state) { watchLists(state) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::onPackPicked)
    }
    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.messageShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Watch lists") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back") }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            item(key = "intro") {
                Text(
                    "An aircraft whose address is on a list you imported is flagged when the receiver hears it. " +
                        "Lists are files you choose; nothing is downloaded or looked up online.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item(key = "builtin") { LeRegistryCard() }
            item(key = "header") {
                SectionHeader(
                    title = "Imported lists",
                    action = {
                        if (lists.isNotEmpty()) {
                            Button(onClick = { picker.launch(arrayOf("*/*")) }) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                                Spacer(Modifier.width(FlockTheme.spacing.xs))
                                Text("Import watch list")
                            }
                        }
                    }
                )
            }
            if (lists.isEmpty()) {
                item(key = "empty") {
                    EmptyStateView(
                        icon = Icons.Default.Flight,
                        title = "No watch lists",
                        message = "Without a list, aircraft are flagged by the built-in law-enforcement list and " +
                            "by how they fly (circling over you, speed-enforcement passes). Import a list of aircraft " +
                            "addresses to also flag the aircraft on it.",
                        actionLabel = "Import watch list",
                        actionIcon = Icons.Default.Add,
                        primaryAction = true,
                        onAction = { picker.launch(arrayOf("*/*")) }
                    )
                }
            }
            items(lists, key = { "list:" + it.pack.id }, contentType = { "list" }) { installed ->
                WatchListCard(
                    installed = installed,
                    onToggle = { enabled ->
                        if (enabled && installed.verification.isUnverified && !installed.acknowledged) {
                            enablingUnverified = installed
                        } else {
                            viewModel.setEnabled(installed.pack.id, enabled)
                        }
                    },
                    onView = { viewing = installed },
                    onRemove = { removing = installed }
                )
            }
            items(state.brokenFiles, key = { "broken:$it" }, contentType = { "broken" }) { broken ->
                UnreadableListCard(broken)
            }
            if (lists.isNotEmpty()) {
                item(key = "honesty") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                        modifier = Modifier.padding(top = FlockTheme.spacing.sm)
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "ADS-B is not authenticated. Any transmitter can send an address that is on your list, " +
                                "so a match is an indication, not proof.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item(key = "keys") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .clickable(role = Role.Button, onClick = onOpenSignaturePacks)
                        .padding(vertical = FlockTheme.spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text("Trusted publisher keys", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${countText(state.trustedKeys.size, "key")} · shared with signature packs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null)
                }
            }
        }
    }

    pendingImport?.let { pending ->
        PackImportDialog(pending = pending, onConfirm = viewModel::confirmImport, onDismiss = viewModel::cancelImport)
    }
    viewing?.let { PackEntriesDialog(installed = it, onDismiss = { viewing = null }) }
    removing?.let { installed ->
        ConfirmDialog(
            title = "Remove watch list?",
            message = "${installed.pack.name} and its ${countText(installed.pack.aircraftEntries.size, "aircraft address")} " +
                "will be removed. Detections already made are kept.",
            confirmLabel = "Remove",
            onConfirm = { viewModel.deletePack(installed.pack.id); removing = null },
            onDismiss = { removing = null },
            destructive = true,
            icon = Icons.Default.Delete
        )
    }
    enablingUnverified?.let { installed ->
        ConfirmDialog(
            title = "Use unverified list?",
            message = unverifiedWarning(installed.verification),
            confirmLabel = "Use anyway",
            onConfirm = {
                viewModel.setEnabled(installed.pack.id, enabled = true, acceptUnverified = true)
                enablingUnverified = null
            },
            onDismiss = { enablingUnverified = null },
            destructive = true,
            icon = Icons.Default.Warning
        )
    }
}

/** The installed packs that hold aircraft addresses. */
internal fun watchLists(state: SignaturePackState): List<InstalledPack> =
    state.packs.filter { it.pack.aircraftEntries.isNotEmpty() }

/** "2 lists · 424 aircraft" / "None imported": the row on the Aircraft receiver page. */
internal fun watchListSummary(state: SignaturePackState): String {
    val lists = watchLists(state)
    if (lists.isEmpty()) return "None imported"
    val aircraft = lists.sumOf { it.pack.aircraftEntries.size }
    return "${countText(lists.size, "list")} · $aircraft aircraft"
}

/** What a match on [installed] is rated, in words (design card "States of a list"). */
internal fun watchListRating(installed: InstalledPack): String =
    if (installed.pack.surveillance) "A match is rated High. Circling over you or a speed-enforcement pattern as well stays High."
    else "A match is rated Medium, High when the aircraft also circles over you or flies a speed-enforcement pattern."

private fun countText(n: Int, noun: String): String = if (n == 1) "1 $noun" else "$n ${noun}s"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchListCard(
    installed: InstalledPack,
    onToggle: (Boolean) -> Unit,
    onView: () -> Unit,
    onRemove: () -> Unit
) {
    val pack = installed.pack
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg, end = FlockTheme.spacing.lg,
                top = FlockTheme.spacing.lg, bottom = FlockTheme.spacing.xs
            ),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                Icon(Icons.Default.Flight, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(pack.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingSemantics())
                    Text(
                        "v${pack.version} · ${pack.created} · by ${pack.author}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = installed.active,
                    onCheckedChange = onToggle,
                    enabled = installed.verification !is PackVerification.Invalid,
                    modifier = Modifier.semantics { contentDescription = "Use watch list ${pack.name}" }
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                if (pack.surveillance) StatusChip("Surveillance list", StatusTone.WARNING, icon = Icons.Default.Warning)
                else StatusChip("Other list", StatusTone.INACTIVE)
                when (val v = installed.verification) {
                    is PackVerification.Verified -> StatusChip("Verified · ${v.keyName}", StatusTone.ACTIVE, icon = Icons.Default.VerifiedUser)
                    is PackVerification.Invalid -> StatusChip("Invalid signature", StatusTone.ERROR, icon = Icons.Default.ErrorOutline)
                    else -> StatusChip("Unverified", StatusTone.WARNING, icon = Icons.Default.Warning)
                }
                StatusChip("${pack.aircraftEntries.size} aircraft", StatusTone.INFO)
            }
            Text(watchListRating(installed), style = MaterialTheme.typography.bodySmall)
            if (installed.enabled && !installed.active) {
                Text(
                    "Not matching: the list is no longer verified. Switch it on to accept it as unverified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (pack.radioEntries.isNotEmpty()) {
                Text(
                    "This file also holds ${pack.radioEntries.size} WiFi / Bluetooth patterns; they are listed under Signature packs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                TextButton(onClick = onView, modifier = Modifier.semantics { contentDescription = "View aircraft of ${pack.name}" }) {
                    Text("View aircraft")
                }
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.semantics { contentDescription = "Remove watch list ${pack.name}" },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(Modifier.width(FlockTheme.spacing.xs))
                    Text("Remove")
                }
            }
        }
    }
}

@Composable
private fun UnreadableListCard(broken: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    ) {
        Row(modifier = Modifier.padding(FlockTheme.spacing.lg), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.ErrorOutline, contentDescription = null)
            Spacer(Modifier.width(FlockTheme.spacing.md))
            Column(Modifier.weight(1f)) {
                Text("Unreadable list (not loaded)", style = MaterialTheme.typography.titleSmall)
                Text(broken, style = MaterialTheme.typography.bodySmall)
                Text("Remove it under Signature packs.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
