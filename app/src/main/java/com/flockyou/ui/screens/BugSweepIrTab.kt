package com.flockyou.ui.screens

import com.flockyou.util.CopyText
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.flockyou.sweep.IrTint
import com.flockyou.ui.theme.FlockTheme
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The camera and control fields of [IrUiState]. Unlike the frame, result and spots, they change only on
 * user action or camera start / stop, so the tab around the preview does not recompose per frame.
 */
private data class IrChrome(
    val cameraAvailable: Boolean,
    val hasFrontCamera: Boolean,
    val hasBackCamera: Boolean,
    val backHasFlash: Boolean,
    val useFront: Boolean,
    val torchOn: Boolean,
    val running: Boolean,
    val error: String?
)

private fun IrUiState.chrome() = IrChrome(
    cameraAvailable = cameraAvailable,
    hasFrontCamera = hasFrontCamera,
    hasBackCamera = hasBackCamera,
    backHasFlash = backHasFlash,
    useFront = useFront,
    torchOn = torchOn,
    running = running,
    error = error
)

@Composable
internal fun BugSweepIrTab(viewModel: BugSweepViewModel) {
    // The State object, not its value: per-frame fields are read only by IrPreview / IrStatus.
    val irState = viewModel.ir.collectAsStateWithLifecycle()
    val state by remember(irState) { derivedStateOf { irState.value.chrome() } }
    val liveState: () -> IrUiState = remember(irState) { { irState.value } }
    val context = LocalContext.current
    val resumeTick by rememberResumeTick()
    var permissionTick by remember { mutableStateOf(0) }
    var askedOnce by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }

    // Re-read after returning from system settings and after the permission dialog.
    val hasPermission = remember(resumeTick, permissionTick) { viewModel.hasCameraPermission() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { permissionTick++ }

    // Frames are produced in sensor orientation; tell the camera how the display is turned.
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration.orientation, resumeTick) {
        val degrees = when (view.display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        viewModel.setDisplayRotation(degrees)
    }

    if (state.cameraAvailable && hasPermission) {
        WhileResumed(key = "ir", onStart = viewModel::startIr, onStop = viewModel::stopIr)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        when {
            !state.cameraAvailable -> SweepInfoCard(
                title = "No camera",
                points = listOf("This device has no camera, so the IR spotter cannot run.")
            )

            !hasPermission -> Card(
                modifier = Modifier.fillMaxWidth(),
                shape = FlockTheme.shapes.md,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(FlockTheme.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    Text(
                        "Camera access needed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        "The IR spotter shows a live camera view and marks bright infrared points. " +
                            "The camera is used only while this tab is open. Frames are analysed in memory: " +
                            "no photo or video is ever saved or sent.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            askedOnce = true
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Allow camera") }
                    if (askedOnce) {
                        Text(
                            "If the system dialog no longer appears, camera access was denied before. " +
                                "Allow it under Permissions in the app's system settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }) { Text("Open app settings") }
                    }
                }
            }

            else -> {
                IrPreview(liveState)
                IrStatus(liveState)
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                    if (state.hasFrontCamera && state.hasBackCamera) {
                        OutlinedButton(onClick = viewModel::switchCamera, modifier = Modifier.weight(1f)) {
                            Text(if (state.useFront) "Use back camera" else "Use front camera")
                        }
                    }
                    if (!state.useFront && state.backHasFlash) {
                        OutlinedButton(
                            onClick = { viewModel.setTorch(!state.torchOn) },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (state.torchOn) "Torch off" else "Torch on (lens glint)") }
                    }
                }
                if (state.error != null) {
                    OutlinedButton(onClick = viewModel::startIr, modifier = Modifier.fillMaxWidth()) {
                        Text("Retry camera")
                    }
                }
                Button(
                    onClick = { showSave = true },
                    enabled = state.running,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save finding") }
                if (!state.running) {
                    Text(
                        "Saving is available while the camera is running.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        SweepInfoCard(
            title = "How to look for infrared LEDs",
            points = listOf(
                "Make the room as dark as you can: lights off, curtains closed, screens off. " +
                    "Night-vision LEDs only switch on in the dark.",
                "Use the front camera first: it usually has a weaker infrared filter than the main camera.",
                "Sweep slowly across clocks, smoke detectors, chargers, vents, shelves and anything facing the bed or shower.",
                "An infrared LED appears as a steady white or pink-violet point on screen that you cannot see " +
                    "with your own eyes. Circles mark candidates; always compare with the naked eye.",
                "Check that it works: point a TV remote at the camera and press a button. If you see no flash, " +
                    "this camera filters infrared and the tool cannot help; try the other camera."
            )
        )
        SweepInfoCard(
            title = "Lens glint check (lights on or off)",
            points = listOf(
                "Camera lenses reflect light straight back. Switch to the back camera, turn the torch on, " +
                    "hold the phone next to your eye and scan the room slowly.",
                "A lens shows as a small sharp glint that stays put as you move, often bluish or violet. " +
                    "Glass, screws and foil glint too, so inspect each spot up close.",
                "The automatic circles are tuned for a dark room; with the torch on, trust your eyes."
            )
        )
        SweepInfoCard(
            title = "What this can and cannot tell you",
            points = listOf(
                "It only finds cameras that are lighting the scene with infrared right now. Cameras without " +
                    "night vision, or with it switched off, show nothing.",
                "Many phone cameras block infrared well, especially main cameras. 940 nm LEDs are fainter than 850 nm ones.",
                "Other things glow in infrared: remote controls, motion sensors, face-unlock emitters on phones, " +
                    "robot vacuums, some alarm sensors. A marked point is a place to inspect, not a verdict.",
                "Small ordinary lights (standby LEDs, reflections) can be circled too. Red, green, blue and amber " +
                    "points are filtered out; white ones cannot be told apart by colour.",
                "Frames are analysed on the device, shown on screen and discarded. Nothing is stored or sent."
            )
        )
    }

    if (showSave) {
        IrSaveDialog(
            spotCount = { liveState().spots.size },
            onSave = {
                showSave = false
                viewModel.saveIrFinding(it)
            },
            onDismiss = { showSave = false }
        )
    }
}

/** Save dialog; reads the live spot count in its own scope. */
@Composable
private fun IrSaveDialog(spotCount: () -> Int, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    SaveFindingDialog(
        summary = "Infrared source seen with the camera (${CopyText.count(spotCount(), "point")} currently marked).",
        onSave = onSave,
        onDismiss = onDismiss
    )
}

/**
 * Live camera preview. The frame and the spots are read in the draw phase, so a new frame redraws the
 * canvas without recomposing; composition only follows the coarse values (has a frame, aspect, spot count).
 */
@Composable
private fun IrPreview(liveState: () -> IrUiState) {
    val hasFrame by remember(liveState) { derivedStateOf { liveState().bitmap != null } }
    val aspect by remember(liveState) {
        derivedStateOf { liveState().bitmap?.let { it.width.toFloat() / it.height } ?: (3f / 4f) }
    }
    val spotCount by remember(liveState) { derivedStateOf { liveState().spots.size } }
    val error by remember(liveState) { derivedStateOf { liveState().error } }
    // Marks sit on a live camera image, not a themed surface: two status hues that stay apart for
    // colour-blind users, each over a dark halo so they read on bright and dark frames alike.
    val violetMark = MaterialTheme.colorScheme.tertiary
    val neutralMark = FlockTheme.colors.statusDisabled
    val halo = MaterialTheme.colorScheme.scrim
    val description = "Camera preview, $spotCount possible infrared sources marked"
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(FlockTheme.shapes.md)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        if (!hasFrame) {
            Text(
                text = error ?: "Starting camera…",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(FlockTheme.spacing.lg)
            )
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Read in the draw phase: each frame (new frameSequence) redraws the reused bitmap.
                val state = liveState()
                val bitmap = state.bitmap ?: return@Canvas
                if (state.frameSequence >= 0) {
                    drawImage(
                        image = bitmap.asImageBitmap(),
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    )
                }
                state.spots.forEach { spot ->
                    val center = Offset(spot.x * size.width, spot.y * size.height)
                    // Canvas geometry (minimum ring radius and stroke widths), not layout spacing.
                    val radius = max(spot.radius * size.width * 2f, 14.dp.toPx())
                    val color = if (spot.tint == IrTint.VIOLET) violetMark else neutralMark
                    drawCircle(halo, radius + 1.5.dp.toPx(), center, style = Stroke(4.dp.toPx()))
                    drawCircle(color, radius, center, style = Stroke(2.dp.toPx()))
                }
            }
        }
    }
}

/** Status line; recomposes only when the wording changes, not per frame. */
@Composable
private fun IrStatus(liveState: () -> IrUiState) {
    val status by remember(liveState) { derivedStateOf { irStatusText(liveState()) } }
    val (text, warn) = status
    // Polite live region: the advice changes only on real status changes (too bright, points found)
    val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (warn) {
        Row(modifier = live) { WarningText(text) }
    } else {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = live
        )
    }
}

private fun irStatusText(state: IrUiState): Pair<String, Boolean> {
    val result = state.result
    return when {
        state.error != null -> state.error to true
        result == null -> "Waiting for the camera…" to false
        state.torchOn -> "Torch on: look for small sharp glints that stay put as you move. " +
            "The automatic circles are for a dark room." to false
        result.sceneWashedOut -> "Too much light in view to pick out point sources. Darken the room." to true
        !result.sceneDarkEnough ->
            "The room is too bright for a reliable check (night-vision LEDs are off in the light). Darken it." to true
        state.spots.isEmpty() -> "Dark enough. No steady infrared-like points in view. Keep sweeping slowly." to false
        else -> "${CopyText.count(state.spots.size, "steady bright point")} marked. Check each one with your own eyes: " +
            "invisible to the eye but bright on screen means infrared. Blue circles: pink-violet tint, " +
            "typical of infrared. Amber circles: plain white point." to false
    }
}
