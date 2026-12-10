package com.flockyou.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.LocationPrecision
import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.ui.components.toColor
import java.text.DateFormat
import java.util.Date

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
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var tab by remember { mutableStateOf(0) }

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
            if (uiState.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (tab == 0) CreateTab(uiState, viewModel) else OpenTab(uiState, viewModel)
        }
    }
}

/** One list item whose children are stacked with consistent spacing. */
private fun LazyListScope.section(content: @Composable ColumnScope.() -> Unit) {
    item { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content) }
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
        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        section {
            Text(
                "One encrypted file with the selected detections (all stored fields and raw data), a timeline, " +
                    "a readable report, and details of this app and phone. For a lawyer, journalist or advocate. " +
                    "It is saved where you choose; the app uploads nothing.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (uiState.ephemeralMode) {
            section {
                Text(
                    "Ephemeral mode is on: only detections held in memory since scanning started can be included.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        section {
            Text("Which detections", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
            SwitchRow("Only detections I confirmed as threats", uiState.confirmedOnly, viewModel::setConfirmedOnly)
        }

        section {
            Text("Privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
            SwitchRow("Include my notes on detections", uiState.includeNotes, viewModel::setIncludeNotes)
            OutlinedTextField(
                value = caseNote,
                onValueChange = { caseNote = it.take(500) },
                label = { Text("Note for the recipient (optional)") },
                modifier = Modifier.fillMaxWidth()
            )
        }

        section {
            Text("Passphrase", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "The recipient needs this passphrase to open the file. Give it to them separately from the file " +
                    "(in person or by phone). It cannot be recovered if lost.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PassphraseField(passphrase, { passphrase = it }, "Passphrase")
            PassphraseField(confirmation, { confirmation = it }, "Repeat passphrase")
            if (passphraseProblem != null && (passphrase.isNotEmpty() || confirmation.isNotEmpty())) {
                Text(passphraseProblem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }

        section {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = canCreate,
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
                    Icon(Icons.Default.Lock, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Save encrypted file")
                }
                OutlinedButton(
                    enabled = canCreate,
                    onClick = {
                        takePassphrase()
                        viewModel.finishCreate(null)
                    }
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Share")
                }
            }
        }

        section {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${uiState.selectedCount} of ${uiState.candidates.size} selected",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { viewModel.selectAll(true) }) { Text("All") }
                TextButton(onClick = { viewModel.selectAll(false) }) { Text("None") }
            }
        }
        if (uiState.loading) {
            item { CircularProgressIndicator() }
        } else if (uiState.candidates.isEmpty()) {
            section {
                Text(
                    "No detections match these filters.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(uiState.candidates, key = { it.id }) { detection ->
            SelectableDetectionRow(detection, detection.id in uiState.selectedIds) { viewModel.toggle(detection.id) }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SelectableDetectionRow(detection: Detection, selected: Boolean, onToggle: () -> Unit) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })
        Column(Modifier.weight(1f)) {
            Text(
                RouteSweepGenerator.labelOf(detection),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${detection.deviceType.displayName} · ${format.format(Date(detection.lastSeenTimestamp))}" +
                    if (detection.confirmedThreat) " · confirmed" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(detection.threatLevel.displayName, style = MaterialTheme.typography.labelMedium, color = detection.threatLevel.toColor())
    }
}

@Composable
private fun OpenTab(uiState: EvidenceUiState, viewModel: EvidenceBundleViewModel) {
    var passphrase by remember { mutableStateOf("") }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.loadImport(uri)
    }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) viewModel.saveDecryptedZip(uri)
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        section {
            Text(
                "Open a bundle (.fyeb) to check that it decrypts and that every file inside matches its recorded " +
                    "hash. Someone without this app can do the same with scripts/open_evidence_bundle.py; the format " +
                    "is documented in docs/EVIDENCE_BUNDLE_FORMAT.md.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        section {
            OutlinedButton(
                enabled = !uiState.busy,
                onClick = {
                    try {
                        pickFile.launch(arrayOf("*/*"))
                    } catch (e: ActivityNotFoundException) {
                        // Nothing to fall back to: without a document picker no file can be chosen.
                    }
                }
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (uiState.importFileSha256 == null) "Choose a bundle file" else "Choose another file")
            }
        }

        val sha = uiState.importFileSha256
        if (sha != null) {
            section {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Encrypted file", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("${uiState.importFileSize} bytes", style = MaterialTheme.typography.bodyMedium)
                        Text("SHA-256 of the file", style = MaterialTheme.typography.labelMedium)
                        Text(sha, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        val opened = uiState.opened
        if (sha != null && opened == null) {
            section {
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
            item { OpenedCard(opened) }
            section {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Files in the bundle", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        opened.checks.forEach { check ->
                            val ok = check.status == EvidenceBundle.MemberStatus.OK
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (ok) Icons.Default.CheckCircle else Icons.Default.Error,
                                    contentDescription = null,
                                    tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(check.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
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
            section {
                Text(
                    "Saving the decrypted archive writes the content unencrypted to the place you choose.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        }
                    }) { Text("Save decrypted ZIP") }
                    TextButton(onClick = viewModel::closeImport) { Text("Close") }
                }
            }
        }
    }
}

@Composable
private fun OpenedCard(opened: OpenedEvidence) {
    val good = opened.intact
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (good) "Decrypted and verified" else "Decrypted, but the content does not match its manifest",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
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
