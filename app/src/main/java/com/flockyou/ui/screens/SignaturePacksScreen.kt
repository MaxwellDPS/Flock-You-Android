package com.flockyou.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.sigpack.InstalledPack
import com.flockyou.data.sigpack.PackVerification
import com.flockyou.data.sigpack.SignaturePackVerifier
import com.flockyou.data.sigpack.TrustedKey
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.theme.FlockTheme

/**
 * Signature Packs: import (system file picker only, nothing is downloaded), list, enable /
 * disable, inspect and delete packs, and manage the trusted publisher keys they verify against.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignaturePacksScreen(
    viewModel: SignaturePacksViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pendingImport by viewModel.pendingImport.collectAsStateWithLifecycle()
    val pendingKeyText by viewModel.pendingKeyText.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var viewingPack by remember { mutableStateOf<InstalledPack?>(null) }
    var deletingPack by remember { mutableStateOf<InstalledPack?>(null) }
    var enablingUnverified by remember { mutableStateOf<InstalledPack?>(null) }
    var removingKey by remember { mutableStateOf<TrustedKey?>(null) }
    var deletingBroken by remember { mutableStateOf<String?>(null) }

    val packPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::onPackPicked)
    }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::onKeyFilePicked)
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
                title = { Text("Signature Packs") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(paddingValues),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            item(key = "signat_84", contentType = "signat_84") {
                Text(
                    text = "A pack adds extra detection patterns to the built-in database. It cannot switch off or change " +
                        "built-in detections. Packs are read from a file you choose; the app never downloads them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item(key = "signat_92", contentType = "signat_92") {
                SectionHeader(
                    title = "Installed packs",
                    action = {
                        if (state.packs.isNotEmpty()) {
                            Button(onClick = { packPicker.launch(arrayOf("*/*")) }) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                )
                                Spacer(Modifier.width(FlockTheme.spacing.xs))
                                Text("Import pack")
                            }
                        }
                    }
                )
            }
            if (state.packs.isEmpty()) {
                item(key = "signat_111", contentType = "signat_111") {
                    EmptyStateView(
                        icon = Icons.Default.Extension,
                        title = "No packs installed",
                        message = "Only the built-in patterns are in use. Import a pack file to add more.",
                        actionLabel = "Import pack",
                        actionIcon = Icons.Default.Add,
                        primaryAction = true,
                        onAction = { packPicker.launch(arrayOf("*/*")) }
                    )
                }
            }
            items(state.packs, key = { "pack:" + it.pack.id }, contentType = { "pack" }) { installed ->
                PackCard(
                    installed = installed,
                    onToggle = { enabled ->
                        if (enabled && installed.verification.isUnverified && !installed.acknowledged) {
                            enablingUnverified = installed
                        } else {
                            viewModel.setEnabled(installed.pack.id, enabled)
                        }
                    },
                    onView = { viewingPack = installed },
                    onDelete = { deletingPack = installed }
                )
            }
            items(state.brokenFiles, key = { "broken:$it" }, contentType = { "broken" }) { broken ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = FlockTheme.shapes.md,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(
                            start = FlockTheme.spacing.lg,
                            top = FlockTheme.spacing.md,
                            bottom = FlockTheme.spacing.md,
                            end = FlockTheme.spacing.xs
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null)
                        Spacer(Modifier.width(FlockTheme.spacing.md))
                        Column(Modifier.weight(1f)) {
                            Text("Unreadable pack (not loaded)", style = MaterialTheme.typography.titleSmall)
                            Text(broken, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { deletingBroken = broken }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete unreadable pack file")
                        }
                    }
                }
            }

            item(key = "signat_168", contentType = "signat_168") {
                SectionHeader(
                    title = "Trusted publisher keys",
                    modifier = Modifier.padding(top = FlockTheme.spacing.lg)
                )
                Text(
                    text = "A pack shows as verified only when its signature matches one of these keys. " +
                        "Compare the fingerprint with the one the publisher gives you through another channel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // The two buttons share the width, so a label wraps inside its button at large
                // font scales instead of being clipped
                Row(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    modifier = Modifier.padding(top = FlockTheme.spacing.sm)
                ) {
                    OutlinedButton(
                        onClick = { keyPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Import key file") }
                    OutlinedButton(
                        onClick = viewModel::startPasteKey,
                        modifier = Modifier.weight(1f)
                    ) { Text("Paste key") }
                }
            }
            if (state.trustedKeys.isEmpty()) {
                item(key = "signat_196", contentType = "signat_196") {
                    Text(
                        text = "No trusted keys. Every pack will show as unverified.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(state.trustedKeys, key = { "key:" + it.fingerprint }, contentType = { "key" }) { key ->
                Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
                    Row(
                        modifier = Modifier.padding(
                            start = FlockTheme.spacing.lg,
                            top = FlockTheme.spacing.md,
                            bottom = FlockTheme.spacing.md,
                            end = FlockTheme.spacing.xs
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(FlockTheme.spacing.md))
                        Column(Modifier.weight(1f)) {
                            Text(key.name, style = MaterialTheme.typography.titleSmall)
                            FingerprintText(key.fingerprint)
                        }
                        IconButton(onClick = { removingKey = key }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove key ${key.name}")
                        }
                    }
                }
            }
        }
    }

    pendingImport?.let { pending ->
        PackImportDialog(pending = pending, onConfirm = viewModel::confirmImport, onDismiss = viewModel::cancelImport)
    }
    pendingKeyText?.let { initialText ->
        AddTrustedKeyDialog(
            initialText = initialText,
            parse = viewModel::parseKey,
            onConfirm = viewModel::addKey,
            onDismiss = viewModel::cancelKey
        )
    }
    viewingPack?.let { PackEntriesDialog(installed = it, onDismiss = { viewingPack = null }) }
    deletingPack?.let { installed ->
        ConfirmDialog(
            title = "Delete pack?",
            message = "${installed.pack.name} and its ${installed.pack.entries.size} patterns will be removed. " +
                "Existing detections are kept.",
            confirmLabel = "Delete",
            onConfirm = { viewModel.deletePack(installed.pack.id); deletingPack = null },
            onDismiss = { deletingPack = null },
            destructive = true,
            icon = Icons.Default.Delete
        )
    }
    deletingBroken?.let { broken ->
        ConfirmDialog(
            title = "Delete unreadable pack file?",
            message = "$broken\n\nThe file was not loaded, so no patterns are lost. Import the pack again " +
                "from a good copy if you still want it.",
            confirmLabel = "Delete",
            onConfirm = { viewModel.deleteBrokenFile(broken.substringBefore(": ")); deletingBroken = null },
            onDismiss = { deletingBroken = null },
            destructive = true,
            icon = Icons.Default.Delete
        )
    }
    enablingUnverified?.let { installed ->
        ConfirmDialog(
            title = "Enable unverified pack?",
            message = unverifiedWarning(installed.verification),
            confirmLabel = "Enable anyway",
            onConfirm = {
                viewModel.setEnabled(installed.pack.id, enabled = true, acceptUnverified = true)
                enablingUnverified = null
            },
            onDismiss = { enablingUnverified = null },
            destructive = true,
            icon = Icons.Default.Warning
        )
    }
    removingKey?.let { key ->
        ConfirmDialog(
            title = "Remove trusted key?",
            message = "Packs signed with ${key.name} become unverified and stop matching until you enable them again.",
            confirmLabel = "Remove",
            onConfirm = { viewModel.removeKey(key.fingerprint); removingKey = null },
            onDismiss = { removingKey = null },
            destructive = true,
            icon = Icons.Default.Key
        )
    }
}

@Composable
private fun PackCard(
    installed: InstalledPack,
    onToggle: (Boolean) -> Unit,
    onView: () -> Unit,
    onDelete: () -> Unit
) {
    val pack = installed.pack
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                top = FlockTheme.spacing.lg,
                bottom = FlockTheme.spacing.xs
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(pack.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingSemantics())
                    Text(
                        text = "v${pack.version} · ${pack.entries.size} entries · ${pack.created}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Author (as stated by the pack): ${pack.author}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    // Shows what the scanner does: an enabled pack that lost its verification is off
                    checked = installed.active,
                    onCheckedChange = onToggle,
                    enabled = installed.verification !is PackVerification.Invalid,
                    modifier = Modifier.semantics { contentDescription = "Use pack ${pack.name}" }
                )
            }
            Spacer(Modifier.height(FlockTheme.spacing.sm))
            VerificationBadge(installed.verification)
            if (installed.enabled && !installed.active) {
                Text(
                    text = "Not matching: the pack is no longer verified. Switch it on to accept it as unverified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (pack.description.isNotEmpty()) {
                Text(
                    text = pack.description,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                )
            }
            installed.warnings.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                TextButton(
                    onClick = onView,
                    modifier = Modifier.semantics { contentDescription = "View entries of ${pack.name}" }
                ) { Text("View entries") }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.semantics { contentDescription = "Remove pack ${pack.name}" },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            }
        }
    }
}

@Composable
internal fun VerificationBadge(verification: PackVerification) {
    val verified = verification is PackVerification.Verified
    // Verified / not is carried by the glyph and the words; the colour only reinforces it
    val color = if (verified) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.error
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (verified) Icons.Default.VerifiedUser else Icons.Default.Warning,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Spacer(Modifier.width(FlockTheme.spacing.sm))
        Text(
            text = when (verification) {
                is PackVerification.Verified -> "Verified · signed by ${verification.keyName}"
                PackVerification.Unsigned -> "Unverified · not signed"
                is PackVerification.UntrustedKey -> "Unverified · signed by an unknown key"
                is PackVerification.Invalid -> "Invalid signature · not loaded"
            },
            style = MaterialTheme.typography.labelLarge,
            color = color,
            modifier = Modifier.weight(1f)
        )
    }
    if (verification is PackVerification.Verified) FingerprintText(verification.fingerprint)
    if (verification is PackVerification.UntrustedKey && verification.keyId.isNotEmpty()) FingerprintText(verification.keyId)
}

@Composable
internal fun FingerprintText(fingerprint: String) {
    Text(
        text = SignaturePackVerifier.formatFingerprint(fingerprint),
        style = FlockTheme.typography.dataSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

internal fun unverifiedWarning(verification: PackVerification): String {
    val why = when (verification) {
        is PackVerification.UntrustedKey -> "This pack is signed by a key you have not trusted"
        else -> "This pack is not signed"
    }
    return "$why, so the app cannot tell who wrote it or whether it was changed. " +
        "A bad pack can flood you with false alerts for ordinary devices. It cannot switch off built-in " +
        "detections, and its alerts are capped below Critical. Only continue if you trust where the file came from."
}

@Composable
internal fun PackImportDialog(
    pending: PendingPackImport,
    onConfirm: (acceptUnverified: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val pack = pending.preview.parsed.pack
    val verification = pending.preview.verification
    val replaces = pending.preview.replaces
    var accepted by remember { mutableStateOf(false) }
    val invalid = verification is PackVerification.Invalid
    val keyedWarnings = remember(pending.preview.parsed.warnings) {
        occurrenceKeyed(pending.preview.parsed.warnings) { "warning:$it" }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (invalid) "Pack rejected" else "Import signature pack?") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                item(key = "signat_440", contentType = "signat_440") {
                    Text(pack.name, style = MaterialTheme.typography.titleSmall)
                    Text("Version ${pack.version} · ${pack.entries.size} entries · ${pack.created}", style = MaterialTheme.typography.bodySmall)
                    Text("Author (as stated by the pack): ${pack.author}", style = MaterialTheme.typography.bodySmall)
                    Text("ID: ${pack.id}", style = MaterialTheme.typography.bodySmall)
                }
                item(key = "signat_446", contentType = "signat_446") { VerificationBadge(verification) }
                if (verification is PackVerification.Invalid) {
                    item(key = "signat_448", contentType = "signat_448") { Text(verification.reason, color = MaterialTheme.colorScheme.error) }
                }
                if (replaces != null) {
                    item(key = "signat_451", contentType = "signat_451") {
                        val older = pack.version < replaces.pack.version
                        val losesTrust = replaces.verification.isVerified && !verification.isVerified
                        Text(
                            text = "Replaces installed version ${replaces.pack.version}" +
                                (if (older) " with an OLDER version" else "") +
                                (if (losesTrust) ". The installed pack is verified; this file is not" else "") + ".",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (older || losesTrust) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                items(keyedWarnings, key = { it.first }, contentType = { "warning" }) { (_, warning) ->
                    Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
                if (verification.isUnverified) {
                    item(key = "signat_467", contentType = "signat_467") {
                        Text(unverifiedWarning(verification), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        // The row is the checkbox: one 48dp target, announced with its label
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = FlockTheme.sizes.touchTarget)
                                .toggleable(
                                    value = accepted,
                                    role = Role.Checkbox,
                                    onValueChange = { accepted = it }
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                        ) {
                            Checkbox(checked = accepted, onCheckedChange = null)
                            Text(
                                text = "I understand; import it as unverified",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!invalid) {
                TextButton(
                    onClick = { onConfirm(verification.isUnverified && accepted) },
                    enabled = verification.isVerified || accepted
                ) { Text(if (verification.isVerified) "Import" else "Import anyway") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (invalid) "Close" else "Cancel") } }
    )
}

@Composable
internal fun PackEntriesDialog(installed: InstalledPack, onDismiss: () -> Unit) {
    // An aircraft list can hold thousands of addresses; a LazyColumn keeps that cheap
    val keyedEntries = remember(installed.pack.entries) {
        occurrenceKeyed(installed.pack.entries) { "entry:${it.type.wireName}|${it.pattern}|${it.name}|${it.deviceType.name}" }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${installed.pack.name} v${installed.pack.version}") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                items(keyedEntries, key = { it.first }, contentType = { "entry" }) { (_, entry) ->
                    Column {
                        Text(entry.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${entry.type.displayName}: ${entry.pattern}",
                            style = FlockTheme.typography.dataSmall
                        )
                        Text(
                            // An aircraft address has no score of its own: the list's mark sets the level
                            text = if (entry.type == com.flockyou.data.sigpack.PackEntryType.ICAO_ADDRESS) {
                                if (installed.pack.surveillance) "Aircraft · surveillance list" else "Aircraft · other list"
                            } else "${entry.deviceType.displayName} · score ${entry.threatScore}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (entry.description.isNotEmpty()) {
                            Text(entry.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // Shown as text only: the app never opens or fetches a pack's links
                        entry.sourceUrl?.let {
                            Text("Source: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun AddTrustedKeyDialog(
    initialText: String,
    parse: (text: String, name: String) -> TrustedKey?,
    onConfirm: (TrustedKey) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf(initialText) }
    val key = remember(text, name) { if (text.isBlank()) null else parse(text, name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Trust publisher key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(80) },
                    label = { Text("Name for this publisher") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(4096) },
                    label = { Text("Public key (PEM or base64)") },
                    minLines = 3,
                    maxLines = 6,
                    textStyle = FlockTheme.typography.dataSmall,
                    modifier = Modifier.fillMaxWidth()
                )
                when {
                    key != null -> {
                        Text("Fingerprint (SHA-256). Check it against the publisher's:", style = MaterialTheme.typography.bodySmall)
                        FingerprintText(key.fingerprint)
                    }
                    text.isNotBlank() -> Text(
                        "Not an ECDSA P-256 public key.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { key?.let(onConfirm) }, enabled = key != null && name.isNotBlank()) { Text("Trust key") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * Pairs each value with a unique lazy-list key built from its domain key; a repeated domain key gets
 * an occurrence suffix ("#2", "#3") so duplicates stay visible and keys stay unique without using
 * the list index.
 */
private inline fun <T> occurrenceKeyed(values: List<T>, baseKey: (T) -> String): List<Pair<String, T>> {
    val seen = HashMap<String, Int>()
    return values.map { value ->
        val base = baseKey(value)
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        (if (n == 1) base else "$base\u0001$n") to value
    }
}
