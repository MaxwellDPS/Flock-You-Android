package com.flockyou.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.flockyou.export.LocationPrecision
import com.flockyou.export.ProbeRunExportRedaction
import com.flockyou.export.evidence.EvidenceContainer

/** Sensitive-safe run export: all potentially identifying plaintext opt-ins start OFF. */
@Composable
fun ActiveProbeRunExportDialog(
    runId: String,
    storeLocationWithDetections: Boolean,
    busy: Boolean,
    viewModel: ActiveProbeHistoryViewModel,
    onDismiss: () -> Unit
) {
    var passphrase by remember(runId) { mutableStateOf("") }
    var confirmation by remember(runId) { mutableStateOf("") }
    var redaction by remember(runId) { mutableStateOf(ProbeRunExportRedaction()) }
    val effectiveRedaction = redaction.copy(
        location = if (storeLocationWithDetections) redaction.location else LocationPrecision.REMOVED
    )
    val passphraseProblem = when {
        passphrase.length < EvidenceContainer.MIN_PASSPHRASE_LENGTH ->
            "Use at least ${EvidenceContainer.MIN_PASSPHRASE_LENGTH} characters."
        passphrase != confirmation -> "The two entries do not match."
        else -> null
    }
    val canExport = passphraseProblem == null && !busy

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            viewModel.finishRunExport(uri)
        } else {
            viewModel.cancelRunExport()
        }
        onDismiss()
    }

    fun begin(redactionChoice: ProbeRunExportRedaction) {
        // Compose still owns String copies; the CharArray itself is wiped by the ViewModel.
        viewModel.beginRunExport(redactionChoice, passphrase.toCharArray())
        passphrase = ""
        confirmation = ""
    }

    fun dismiss() {
        viewModel.cancelRunExport()
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text("Export encrypted run evidence") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "One .fyeb file with this run, bounded observations, only still-existing linked detections, " +
                        "an offline report and hashes. Nothing is uploaded. AES-GCM and hashes provide integrity " +
                        "for the passphrase holder, not a digital signature or proof of wake causality.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Location", style = MaterialTheme.typography.labelLarge)
                LocationPrecision.values().forEach { precision ->
                    FilterChip(
                        selected = effectiveRedaction.location == precision,
                        enabled = storeLocationWithDetections || precision == LocationPrecision.REMOVED,
                        onClick = { redaction = redaction.copy(location = precision) },
                        label = { Text(precision.displayName) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (!storeLocationWithDetections) {
                    Text(
                        "Location storage is off, so exported coordinates are always removed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                ExportOptIn(
                    "Include authorization note",
                    "Only a note deliberately stored with this run can be included.",
                    effectiveRedaction.includeAuthorizationNote,
                    !busy
                ) { redaction = redaction.copy(includeAuthorizationNote = it) }
                ExportOptIn(
                    "Include operator/detection notes",
                    "Off by default. Does not resurrect a note that was never stored.",
                    effectiveRedaction.includeUserNotes,
                    !busy
                ) { redaction = redaction.copy(includeUserNotes = it) }
                ExportOptIn(
                    "Use original identifiers",
                    "OFF uses consistent per-bundle pseudonyms for sensor, MAC, device and weak-link IDs; ON leaks originals.",
                    effectiveRedaction.includeIdentifiers,
                    !busy
                ) { redaction = redaction.copy(includeIdentifiers = it) }
                ExportOptIn(
                    "Include raw observation text",
                    "Decoder/run-log text, unknown bytes and detection raw data can contain IDs or locations.",
                    effectiveRedaction.includeRawObservationText,
                    !busy
                ) { redaction = redaction.copy(includeRawObservationText = it) }
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = { confirmation = it },
                    label = { Text("Repeat passphrase") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
                    modifier = Modifier.fillMaxWidth()
                )
                if ((passphrase.isNotEmpty() || confirmation.isNotEmpty()) && passphraseProblem != null) {
                    Text(passphraseProblem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "Give the passphrase to the recipient separately. It cannot be recovered. " +
                        "The share copy is an encrypted file and is wiped by ExportManager after its bounded lifetime.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    enabled = canExport,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        begin(effectiveRedaction)
                        viewModel.finishRunExport(null)
                        onDismiss()
                    }
                ) {
                    Text("Share encrypted file")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canExport,
                onClick = {
                    begin(effectiveRedaction)
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_TITLE, suggestedRunExportFileName(runId))
                    }
                    try {
                        createDocument.launch(intent)
                    } catch (_: ActivityNotFoundException) {
                        viewModel.finishRunExport(null)
                        onDismiss()
                    }
                }
            ) { Text(if (busy) "Exporting…" else "Save encrypted file") }
        },
        dismissButton = { TextButton(onClick = ::dismiss, enabled = !busy) { Text("Cancel") } }
    )
}

@Composable
private fun ExportOptIn(
    title: String,
    explanation: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(explanation, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
