package com.flockyou.service

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Transparent confirmation activity for Quick Wipe.
 * Shows a dialog overlay for user confirmation before wiping data.
 */
@AndroidEntryPoint
class QuickWipeConfirmationActivity : ComponentActivity() {

    companion object {
        private const val TAG = "QuickWipeConfirmation"
    }

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var ephemeralRepository: EphemeralDetectionRepository

    @Inject
    lateinit var ownDeviceRepository: com.flockyou.data.repository.OwnDeviceRepository

    @Inject
    lateinit var placeBaselineRepository: com.flockyou.data.PlaceBaselineRepository

    @Inject
    lateinit var tpmsOwnVehicleRepository: com.flockyou.data.TpmsOwnVehicleRepository

    @Inject
    lateinit var analysisFeedbackTracker: com.flockyou.ai.AnalysisFeedbackTracker

    // IPC connection to the scanning service
    private lateinit var serviceConnection: ScanningServiceConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge like MainActivity (dark-only app: light icons on transparent bars)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        serviceConnection = ScanningServiceConnection(applicationContext)
        serviceConnection.bind()

        setContent {
            FlockYouTheme {
                // The AlertDialog gets its own window, which the platform keeps inside the safe
                // area; the root still pads with safeDrawing so anything added here later (and
                // the dialog's anchor) stays clear of the system bars and the gesture bar.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    QuickWipeConfirmationDialog(
                        onConfirm = {
                            performQuickWipe()
                        },
                        onDismiss = {
                            finish()
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::serviceConnection.isInitialized) {
            serviceConnection.unbind()
        }
    }

    private fun performQuickWipe() {
        Log.w(TAG, "Performing Quick Wipe from confirmation dialog")

        lifecycleScope.launch {
            try {
                // Fences active probes and clears their durable and session records along with
                // the other stored observations. Every stored step runs even after a failure.
                val failures = com.flockyou.data.EphemeralStoredDataPurge.purge(
                    applicationContext,
                    detectionRepository
                ).toMutableList()
                // The own-device list holds the user's own MACs/SSIDs: wipe it too
                ownDeviceRepository.clear()
                // Saved places (coordinates) and their learned baselines
                placeBaselineRepository.clearAll()

                // Own tyre sensors, learned devices, scan captures, presence check state
                failures += com.flockyou.data.QuickWipe.run(
                    com.flockyou.data.QuickWipe.recordedDataSteps(
                        applicationContext, tpmsOwnVehicleRepository, analysisFeedbackTracker
                    )
                )
                // Plaintext export copies left in the cache for the share sheet
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.flockyou.export.ExportShareFiles.wipe(cacheDir)
                }

                // Clear ephemeral storage
                ephemeralRepository.clearAll()

                // Clear service runtime data via IPC
                if (::serviceConnection.isInitialized) {
                    serviceConnection.clearSeenDevices()
                    serviceConnection.clearCellularHistory()
                    serviceConnection.clearSatelliteHistory()
                    serviceConnection.clearErrors()
                    serviceConnection.clearLearnedSignatures()
                    serviceConnection.resetDetectionCount()
                    // Ephemeral-mode detections live in the :scanning process as well
                    serviceConnection.clearEphemeralDetections()
                    // WiFi / RF anomaly lists hold SSIDs, BSSIDs and locations
                    serviceConnection.clearWifiRfAnomalies()
                }

                Log.i(TAG, "Quick Wipe steps finished")
                if (failures.isNotEmpty()) {
                    Log.e(TAG, "Quick Wipe incomplete: ${failures.joinToString(", ")}")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error during Quick Wipe", e)
            }

            finish()
        }
    }
}

@Composable
fun QuickWipeConfirmationDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    var isWiping by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isWiping) onDismiss() },
        icon = {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
        },
        title = {
            Text(
                text = "Quick Wipe",
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "This will permanently delete ALL detection history.",
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "This action cannot be undone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    isWiping = true
                    onConfirm()
                },
                enabled = !isWiping,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                )
            ) {
                if (isWiping) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.onError,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Wiping...")
                } else {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Wipe All Data")
                }
            }
        },
        dismissButton = {
            if (!isWiping) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    )
}
