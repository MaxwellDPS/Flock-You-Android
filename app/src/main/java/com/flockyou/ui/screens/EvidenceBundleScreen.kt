package com.flockyou.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.LocationPrecision
import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.theme.FlockTheme
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * Create an encrypted evidence bundle from selected detections, or open one and verify it.
 *
 * Passphrases: a Compose text field can only hold a String, which cannot be wiped. The field
 * state is therefore never saved (plain `remember`, not `rememberSaveable`), is converted to a
 * char array at the moment of use and cleared from the field at once; the array is wiped by the
 * view model after key derivation (see security/SecureMemory.kt).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EvidenceBundleScreen(
    viewModel: EvidenceBundleViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var tab by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val showMessage: (String) -> Unit = { text -> scope.launch { snackbarHostState.showSnackbar(text) } }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.shareIntents.collect { intent ->
            try {
                context.startActivity(Intent.createChooser(intent, "Share encrypted bundle"))
            } catch (e: ActivityNotFoundException) {
                snackbarHostState.showSnackbar("No app can receive this file")
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Evidence bundle") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Create") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Open and verify") })
            }
            if (uiState.busy) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Working" })
            if (tab == 0) CreateTab(uiState, viewModel) else OpenTab(uiState, viewModel, showMessage)
        }
    }
}

/** One list item whose children are stacked with consistent spacing. */
private fun LazyListScope.section(key: String, content: @Composable ColumnScope.() -> Unit) {
    item(key = key, contentType = "section") { Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm), content = content) }
}

@Composable
private fun PassphraseField(value: String, onValueChange: (String) -> Unit, label: String, enabled: Boolean = true) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateTab(uiState: EvidenceUiState, viewModel: EvidenceBundleViewModel) {
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var caseNote by remember { mutableStateOf("") }

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) viewModel.finishCreate(uri) else viewModel.cancelCreate()
    }

    val passphraseProblem = when {
        passphrase.length < EvidenceContainer.MIN_PASSPHRASE_LENGTH ->
            "Use at least ${EvidenceContainer.MIN_PASSPHRASE_LENGTH} characters. Several unrelated words work well."
        passphrase != confirmation -> "The two entries do not match."
        else -> null
    }
    val canCreate = passphraseProblem == null && uiState.selectedCount > 0 && !uiState.busy

    /** Hand the passphrase to the view model as a char array and blank the fields. */
    fun takePassphrase() {
        viewModel.beginCreate(passphrase.toCharArray(), caseNote)
        passphrase = ""
        confirmation = ""
    }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        modifier = Modifier.fillMaxSize()
    ) {
        section("evid_s165") {
            Text(
                "One encrypted file with the selected detections (all stored fields and raw data), a timeline, " +
                    "a readable report, and details of this app and phone. For a lawyer, journalist or advocate. " +
                    "It is saved where you choose; the app uploads nothing.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (uiState.ephemeralMode) {
            section("evid_s174") {
                WarningText(
                    "Ephemeral mode is on: only detections held in memory since scanning started can be included."
                )
            }
        }

        section("evid_s181") {
            SectionHeader(title = "Which detections")
            ChipRow {
                EvidenceRange.values().forEach { range ->
                    FilterChip(selected = uiState.range == range, onClick = { viewModel.setRange(range) }, label = { Text(range.label) })
                }
            }
            ChipRow {
                listOf(
                    ThreatLevel.INFO to "Any level",
                    ThreatLevel.LOW to "Low and above",
                    ThreatLevel.MEDIUM to "Medium and above",
                    ThreatLevel.HIGH to "High and above",
                    ThreatLevel.CRITICAL to "Critical only"
                ).forEach { (level, label) ->
                    FilterChip(selected = uiState.minThreat == level, onClick = { viewModel.setMinThreat(level) }, label = { Text(label) })
                }
            }
            SettingsGroup {
                SettingsSwitchRow(
                    title = "Only detections I confirmed as threats",
                    checked = uiState.confirmedOnly,
                    onCheckedChange = viewModel::setConfirmedOnly
                )
            }
        }

        section("evid_s208") {
            SectionHeader(title = "Privacy")
            ChipRow {
                LocationPrecision.values().forEach { precision ->
                    FilterChip(
                        selected = uiState.locationPrecision == precision,
                        enabled = uiState.storeLocation || precision == LocationPrecision.REMOVED,
                        onClick = { viewModel.setLocationPrecision(precision) },
                        label = { Text("Location: ${precision.displayName.lowercase()}") }
                    )
                }
            }
            if (!uiState.storeLocation) {
                Text(
                    "Location storage is off in Privacy settings, so the bundle contains no coordinates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SettingsGroup {
                SettingsSwitchRow(
                    title = "Include my notes on detections",
                    checked = uiState.includeNotes,
                    onCheckedChange = viewModel::setIncludeNotes
                )
            }
            OutlinedTextField(
                value = caseNote,
                onValueChange = { caseNote = it.take(500) },
                label = { Text("Note for the recipient (optional)") },
                modifier = Modifier.fillMaxWidth()
            )
        }

        section("evid_s242") {
            SectionHeader(title = "Passphrase")
            Text(
                "The recipient needs this passphrase to open the file. Give it to them separately from the file " +
                    "(in person or by phone). It cannot be recovered if lost.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PassphraseField(passphrase, { passphrase = it }, "Passphrase")
            PassphraseField(confirmation, { confirmation = it }, "Repeat passphrase")
            if (passphraseProblem != null && (passphrase.isNotEmpty() || confirmation.isNotEmpty())) {
                WarningText(passphraseProblem)
            }
        }

        section("evid_s257") {
            // Stacked full-width buttons: side by side they do not fit at large font sizes.
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                Button(
                    enabled = canCreate,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        takePassphrase()
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/octet-stream"
                            putExtra(Intent.EXTRA_TITLE, viewModel.suggestedFileName())
                        }
                        try {
                            createDocument.launch(intent)
                        } catch (e: ActivityNotFoundException) {
                            // No document picker on this device: the share sheet is the only way out.
                            viewModel.finishCreate(null)
                        }
                    }
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(Modifier.width(FlockTheme.spacing.sm))
                    Text("Save encrypted file")
                }
                OutlinedButton(
                    enabled = canCreate,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        takePassphrase()
                        viewModel.finishCreate(null)
                    }
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(Modifier.width(FlockTheme.spacing.sm))
                    Text("Share encrypted file")
                }
                // Say why the buttons are disabled instead of leaving them greyed out without a reason.
                val blocker = when {
                    uiState.busy || canCreate -> null
                    uiState.selectedCount == 0 -> "Select at least one detection in the list below."
                    passphraseProblem != null -> "Enter and repeat a passphrase above to continue."
                    else -> null
                }
                if (blocker != null) {
                    Text(
                        blocker,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        section("evid_s311") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${uiState.selectedCount} of ${uiState.candidates.size} selected",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).headingSemantics()
                )
                TextButton(onClick = { viewModel.selectAll(true) }) { Text("Select all") }
                TextButton(onClick = { viewModel.selectAll(false) }) { Text("Select none") }
            }
        }
        if (uiState.loading) {
            item(key = "eviden_323", contentType = "eviden_323") { LoadingState(message = "Loading detections...") }
        } else if (uiState.candidates.isEmpty()) {
            item(key = "eviden_325", contentType = "eviden_325") {
                EmptyStateView(
                    icon = Icons.Default.SearchOff,
                    title = "No detections match these filters",
                    message = "Widen the time range or lower the minimum threat level above."
                )
            }
        }
        items(uiState.candidates, key = { it.id }, contentType = { "candidate" }) { detection ->
            SelectableDetectionRow(detection, detection.id in uiState.selectedIds) { viewModel.toggle(detection.id) }
        }
    }
}

@Composable
private fun SelectableDetectionRow(detection: Detection, selected: Boolean, onToggle: () -> Unit) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Row(
        // One control: the whole row is the checkbox, so there is a single focus target.
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Column(Modifier.weight(1f)) {
            Text(
                RouteSweepGenerator.labelOf(detection),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${detection.deviceType.displayName} · ${format.format(Date(detection.lastSeenTimestamp))}" +
                    if (detection.confirmedThreat) " · confirmed" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        ThreatBadge(threatLevel = detection.threatLevel, compact = true)
    }
}

@Composable
private fun OpenTab(uiState: EvidenceUiState, viewModel: EvidenceBundleViewModel, onMessage: (String) -> Unit) {
    var passphrase by remember { mutableStateOf("") }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.loadImport(uri)
    }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) viewModel.saveDecryptedZip(uri)
    }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        modifier = Modifier.fillMaxSize()
    ) {
        section("evid_s390") {
            Text(
                "Open a bundle (.fyeb) to check that it decrypts and that every file inside matches its recorded " +
                    "hash. Someone without this app can do the same with scripts/open_evidence_bundle.py; the format " +
                    "is documented in docs/EVIDENCE_BUNDLE_FORMAT.md.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        section("evid_s398") {
            OutlinedButton(
                enabled = !uiState.busy,
                onClick = {
                    try {
                        pickFile.launch(arrayOf("*/*"))
                    } catch (e: ActivityNotFoundException) {
                        // Nothing to fall back to: without a document picker no file can be chosen.
                        onMessage("This device has no file picker, so a bundle cannot be chosen.")
                    }
                }
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Text(if (uiState.importFileSha256 == null) "Choose a bundle file" else "Choose another file")
            }
        }

        val sha = uiState.importFileSha256
        if (sha != null) {
            section("evid_s418") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = FlockTheme.shapes.md,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(FlockTheme.spacing.lg),
                        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                    ) {
                        Text("Encrypted file", style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingSemantics())
                        Text("${uiState.importFileSize} bytes", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "SHA-256 of the file (compare it with the sender's to confirm you received the same file)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(sha, style = FlockTheme.typography.dataSmall)
                    }
                }
            }
        }

        val opened = uiState.opened
        if (sha != null && opened == null) {
            section("evid_s443") {
                PassphraseField(passphrase, { passphrase = it }, "Passphrase", enabled = !uiState.busy)
                Button(
                    enabled = passphrase.isNotEmpty() && !uiState.busy,
                    onClick = {
                        viewModel.openImport(passphrase.toCharArray())
                        passphrase = ""
                    }
                ) { Text("Decrypt and verify") }
            }
        }

        if (opened != null) {
            item(key = "eviden_456", contentType = "eviden_456") { OpenedCard(opened) }
            section("evid_s457") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = FlockTheme.shapes.md,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(FlockTheme.spacing.lg),
                        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                    ) {
                        Text("Files in the bundle", style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingSemantics())
                        opened.checks.forEach { check ->
                            val ok = check.status == EvidenceBundle.MemberStatus.OK
                            Row(
                                modifier = Modifier.semantics(mergeDescendants = true) {},
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                            ) {
                                // Decorative: the word at the end of the row carries the result.
                                Icon(
                                    if (ok) Icons.Default.CheckCircle else Icons.Default.Error,
                                    contentDescription = null,
                                    tint = if (ok) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                )
                                Text(check.name, style = FlockTheme.typography.dataSmall, modifier = Modifier.weight(1f))
                                Text(
                                    when (check.status) {
                                        EvidenceBundle.MemberStatus.OK -> "matches"
                                        EvidenceBundle.MemberStatus.HASH_MISMATCH -> "does not match"
                                        EvidenceBundle.MemberStatus.MISSING -> "missing"
                                        EvidenceBundle.MemberStatus.NOT_IN_MANIFEST -> "not in manifest"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
            section("evid_s497") {
                Text(
                    "Saving the decrypted archive writes the content unencrypted to the place you choose.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                    OutlinedButton(onClick = {
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/zip"
                            putExtra(Intent.EXTRA_TITLE, viewModel.suggestedZipName())
                        }
                        try {
                            saveZip.launch(intent)
                        } catch (e: ActivityNotFoundException) {
                            // No document picker: the decrypted content stays in the app.
                            onMessage("This device has no file picker, so the archive cannot be saved.")
                        }
                    }) { Text("Save decrypted ZIP") }
                    TextButton(
                        onClick = viewModel::closeImport,
                        modifier = Modifier.semantics { contentDescription = "Close bundle" }
                    ) { Text("Close") }
                }
            }
        }
    }
}

@Composable
private fun OpenedCard(opened: OpenedEvidence) {
    val good = opened.intact
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.lg,
        colors = CardDefaults.cardColors(
            containerColor = if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
            contentColor = if (good) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
        )
    ) {
        // Polite live region: the verification result is announced when decryption finishes
        Column(
            modifier = Modifier
                .padding(FlockTheme.spacing.lg)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                // Glyph + words: the result is not carried by the card colour alone.
                Icon(
                    imageVector = if (good) Icons.Default.CheckCircle else Icons.Default.Error,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Text(
                    if (good) "Decrypted and verified" else "Decrypted, but the content does not match its manifest",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                if (good) {
                    "The file is exactly what was encrypted with this passphrase, and every file inside matches its recorded hash."
                } else {
                    "The archive was repacked or damaged before it was encrypted. Do not rely on it."
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Text("Created (UTC): ${opened.createdUtc.ifEmpty { "not recorded" }}", style = MaterialTheme.typography.bodyMedium)
            opened.detectionCount?.let { Text("Detections: $it", style = MaterialTheme.typography.bodyMedium) }
            opened.details.forEach { (name, value) ->
                Text("$name: $value", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
