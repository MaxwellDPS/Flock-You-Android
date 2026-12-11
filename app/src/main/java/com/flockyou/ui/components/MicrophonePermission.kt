package com.flockyou.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.PrivacySettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/*
 * Microphone permission asked in context: only when the user switches Ultrasonic detection on (plan Phase 5,
 * "Microphone only when Ultrasonic is enabled"). Nothing here requests anything at composition time; callers
 * call [MicrophonePermissionRequest.launch] from a user action.
 */

/**
 * A denial that comes back faster than this was answered by the system without showing the dialog: the user
 * chose "Don't ask again" earlier (or the policy forbids the permission).
 */
const val MIC_INSTANT_DENIAL_MS = 400L

/**
 * True when a microphone request result looks like a permanent denial: not granted, Android would not show a
 * rationale, and the answer came back within [MIC_INSTANT_DENIAL_MS] (no dialog was on screen).
 *
 * A negative [elapsedMs] (no recorded start, clock oddities) never counts as permanent.
 */
fun micLooksPermanentlyDenied(elapsedMs: Long, granted: Boolean, rationale: Boolean): Boolean =
    !granted && !rationale && elapsedMs in 0 until MIC_INSTANT_DENIAL_MS

/** The microphone permission as shown in advanced mode ("Microphone permission" row). */
enum class MicPermissionState(val label: String) {
    GRANTED("granted"),
    DENIED("denied"),
    PERMANENTLY_DENIED("permanently denied");

    companion object {
        fun of(granted: Boolean, permanentlyDenied: Boolean): MicPermissionState = when {
            granted -> GRANTED
            permanentlyDenied -> PERMANENTLY_DENIED
            else -> DENIED
        }
    }
}

/** Handle returned by [rememberMicrophonePermissionRequest]. */
@Stable
class MicrophonePermissionRequest internal constructor(
    private val context: Context,
    private val launcher: ManagedActivityResultLauncher<String, Boolean>,
    private val clock: RequestClock
) {
    /** RECORD_AUDIO is granted right now. */
    fun isGranted(): Boolean = isMicrophoneGranted(context)

    /** Shows the system microphone dialog. Call from a user action only. */
    fun launch() {
        clock.startedAt = SystemClock.elapsedRealtime()
        try {
            launcher.launch(Manifest.permission.RECORD_AUDIO)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No activity handles the permission request", e)
            clock.startedAt = NOT_STARTED
        }
    }
}

/** Start time of the pending request. A plain holder: writing it must not recompose anything. */
internal class RequestClock {
    var startedAt: Long = NOT_STARTED
}

private const val NOT_STARTED = -1L
private const val TAG = "MicrophonePermission"

/**
 * Remembers a RECORD_AUDIO request with the system dialog. [onResult] gets whether it was granted and whether the
 * denial looks permanent ([micLooksPermanentlyDenied]); on a permanent denial offer [openAppPermissionSettings].
 */
@Composable
fun rememberMicrophonePermissionRequest(
    onResult: (granted: Boolean, permanentlyDenied: Boolean) -> Unit
): MicrophonePermissionRequest {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val clock = remember { RequestClock() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val started = clock.startedAt
        clock.startedAt = NOT_STARTED
        val elapsed = if (started == NOT_STARTED) -1L else SystemClock.elapsedRealtime() - started
        val rationale = context.findActivity()?.let { activity ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
        } ?: false
        currentOnResult(granted, micLooksPermanentlyDenied(elapsed, granted, rationale))
    }
    return remember(context, launcher, clock) { MicrophonePermissionRequest(context, launcher, clock) }
}

/** RECORD_AUDIO is granted. */
fun isMicrophoneGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** Opens this app's page in system Settings, where a permanently denied permission can be allowed again. */
fun openAppPermissionSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    if (context.findActivity() == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "App details settings unavailable", e)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface MicrophoneConsentEntryPoint {
    fun privacySettingsRepository(): PrivacySettingsRepository
}

/**
 * Whether the user has given the ultrasonic (microphone) consent, read from the multi-process privacy DataStore.
 * False until the first value is read, so callers fall back to the consent path. For screens whose ViewModel
 * does not expose privacy settings.
 */
@Composable
fun rememberUltrasonicConsentAcknowledged(): Boolean {
    val appContext = LocalContext.current.applicationContext
    val flow = remember(appContext) {
        EntryPointAccessors.fromApplication(appContext, MicrophoneConsentEntryPoint::class.java)
            .privacySettingsRepository()
            .settings
            .map { it.ultrasonicConsentAcknowledged }
            .distinctUntilChanged()
    }
    val consent by flow.collectAsStateWithLifecycle(initialValue = false)
    return consent
}
