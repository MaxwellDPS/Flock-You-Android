package com.flockyou.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.flockyou.DeepLink
import com.flockyou.MainActivity
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.scanner.flipper.FlipperAlertManager
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Extras for the MainActivity intent started by "Open detection": the detection id under the key
 * [DeepLink.parse] reads, so MainActivity opens that detection's detail. An invalid, blank or
 * missing id adds nothing (MainActivity then just opens its main screen).
 */
internal fun buildViewDetailsExtras(detectionId: String?): Map<String, String> =
    if (DeepLink.isValidId(detectionId)) {
        mapOf(FlipperAlertManager.EXTRA_DETECTION_ID to detectionId!!)
    } else {
        emptyMap()
    }

/**
 * The alert is not a Hilt entry point (plain ComponentActivity); this reads the app-wide
 * Advanced mode switch for it.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface EmergencyAlertEntryPoint {
    fun detectionSettingsRepository(): DetectionSettingsRepository
}

/** What the alert shows: the parsed content plus every extra the intent carried (Technical details). */
private data class AlertState(
    val content: EmergencyAlertContent,
    val rawExtras: Map<String, Any?>
)

/**
 * Full-screen emergency alert styled after CMAS/WEA (Wireless Emergency Alerts).
 *
 * Shown above the lock screen with the screen turned on, an alarm tone and vibration. It never
 * dismisses the keyguard by itself: only "Open detection" asks the user to unlock, and the app's
 * own lock still applies in MainActivity. Back is ignored; the user picks an action. The UI is
 * [EmergencyAlertScreen]; this class handles the window, sound and vibration.
 */
class EmergencyAlertActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_DEVICE_TYPE = "extra_device_type"
        const val EXTRA_THREAT_LEVEL = "extra_threat_level"
        const val EXTRA_DETECTION_ID = "extra_detection_id"
        const val EXTRA_TIMESTAMP = "extra_timestamp"
        const val EXTRA_PLAY_SOUND = "extra_play_sound"
        const val EXTRA_VIBRATE = "extra_vibrate"
        const val EXTRA_HEADLINE = "extra_headline"
        const val EXTRA_FIELD_LABELS = "extra_field_labels"
        const val EXTRA_FIELD_VALUES = "extra_field_values"
        const val EXTRA_RSSI = "extra_rssi"
        const val EXTRA_SIGNAL_LABEL = "extra_signal_label"
        const val EXTRA_THREAT_SCORE = "extra_threat_score"
        const val EXTRA_PROTOCOL = "extra_protocol"
        const val EXTRA_DETECTION_METHOD = "extra_detection_method"
        const val EXTRA_DEVICE_TYPE_RAW = "extra_device_type_raw"

        private const val STATE_SILENCED = "state_silenced"

        /** The alert intent carrying [extras] (see [buildEmergencyAlertExtras]). */
        fun createIntent(context: Context, extras: Map<String, Any>): Intent =
            Intent(context, EmergencyAlertActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                extras.forEach { (key, value) ->
                    when (value) {
                        is String -> putExtra(key, value)
                        is Long -> putExtra(key, value)
                        is Int -> putExtra(key, value)
                        is Boolean -> putExtra(key, value)
                        is Array<*> -> putExtra(key, value.map { it?.toString().orEmpty() }.toTypedArray())
                        else -> putExtra(key, value.toString())
                    }
                }
            }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null

    // Alarm stream volume before the alert forced it to maximum; restored when the sound stops
    private var previousAlarmVolume: Int? = null

    // Compose state so a new alert delivered to this singleTop activity replaces what is shown
    private val alertState = mutableStateOf<AlertState?>(null)
    private val silenced = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge like MainActivity (dark-only app: light icons on transparent bars).
        // The alert content pads itself with safeDrawing so its buttons clear the nav bar.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        configureWindow()

        // Back must not dismiss the alert (CMAS/WEA behaviour). With predictive back enabled in
        // the manifest, onBackPressed() is no longer called on API 33+, so use the dispatcher.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Intentionally ignored - the user must pick an action
            }
        })

        // A recreated alert (rotation) that was already silenced stays silent
        val wasSilenced = savedInstanceState?.getBoolean(STATE_SILENCED) == true
        showAlert(intent, startAlarm = !wasSilenced)
        if (wasSilenced) silenced.value = true

        val settingsRepository = EntryPointAccessors
            .fromApplication(applicationContext, EmergencyAlertEntryPoint::class.java)
            .detectionSettingsRepository()

        setContent {
            FlockYouTheme {
                ProvideAdvancedMode(repository = settingsRepository) {
                    alertState.value?.let { state ->
                        EmergencyAlertScreen(
                            content = state.content,
                            rawExtras = state.rawExtras,
                            silenced = silenced.value,
                            onSilence = { silence() },
                            onOpenDetection = { openDetection() },
                            onDismiss = { dismissAlert() }
                        )
                    }
                }
            }
        }
    }

    /**
     * A second alert while one is on screen arrives here (singleTop + CLEAR_TOP) instead of
     * creating a new activity. Show it rather than dropping it; the content is swapped in place.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showAlert(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SILENCED, silenced.value)
    }

    private fun showAlert(intent: Intent, startAlarm: Boolean = true) {
        val content = readEmergencyAlertContent(
            getString = { key -> intent.getStringExtra(key) },
            getLong = { key -> if (intent.hasExtra(key)) intent.getLongExtra(key, 0L) else null },
            getInt = { key -> if (intent.hasExtra(key)) intent.getIntExtra(key, 0) else null },
            getBoolean = { key -> if (intent.hasExtra(key)) intent.getBooleanExtra(key, true) else null },
            getStringArray = { key -> intent.getStringArrayExtra(key) }
        )
        alertState.value = AlertState(content = content, rawExtras = allExtras(intent))

        // Start alert sound and vibration (only once if an alert is already active). A new alert
        // after "Silence" alerts again.
        if (!startAlarm) return
        var started = false
        if (content.playSound && mediaPlayer == null) { startAlertSound(); started = true }
        if (content.vibrate && vibrator == null) { startVibration(); started = true }
        if (started) silenced.value = false
        else if (!content.playSound && !content.vibrate) silenced.value = true
    }

    /** Every extra the intent carried, unfiltered, for the advanced-mode raw fields. */
    private fun allExtras(intent: Intent): Map<String, Any?> {
        val bundle = intent.extras ?: return emptyMap()
        return try {
            bundle.keySet().sorted().associateWith { key ->
                try {
                    @Suppress("DEPRECATION")
                    bundle.get(key)
                } catch (e: Exception) {
                    "<unreadable: ${e.javaClass.simpleName}>"
                }
            }
        } catch (e: Exception) {
            mapOf("<extras>" to "<unreadable: ${e.javaClass.simpleName}>")
        }
    }

    /** Show above the lock screen and turn the screen on; never dismiss the keyguard here. */
    private fun configureWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        // Keep screen on and fullscreen
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
    }

    private fun startAlertSound() {
        var player: MediaPlayer? = null
        try {
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@EmergencyAlertActivity, alarmUri)
                isLooping = true
            }

            // Set volume to max for emergency (restored in stopAlertSound)
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            if (previousAlarmVolume == null) {
                previousAlarmVolume = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            }
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVolume, 0)

            mediaPlayer = player
            player.prepare()
            player.start()
        } catch (e: Exception) {
            android.util.Log.w("EmergencyAlert", "Alert sound failed: ${e.message}")
            // Do not leak the player or leave the alarm volume at maximum
            try { player?.release() } catch (_: Exception) { }
            mediaPlayer = null
            stopAlertSound()
        }
    }

    private fun startVibration() {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        // Emergency vibration pattern: long-short-long-short repeating
        val pattern = longArrayOf(0, 1000, 200, 1000, 200, 1000, 500)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(pattern, 0)
        }
    }

    private fun stopAlertSound() {
        try {
            mediaPlayer?.apply {
                if (isPlaying) stop()
                release()
            }
        } catch (e: Exception) {
            android.util.Log.w("EmergencyAlert", "Stopping alert sound failed: ${e.message}")
        }
        mediaPlayer = null

        // Put the user's alarm volume back
        previousAlarmVolume?.let { volume ->
            try {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0)
            } catch (e: Exception) {
                android.util.Log.w("EmergencyAlert", "Restoring alarm volume failed: ${e.message}")
            }
        }
        previousAlarmVolume = null
    }

    private fun stopVibration() {
        vibrator?.cancel()
        vibrator = null
    }

    /** "Silence": stop sound and vibration, keep the alert on screen. */
    private fun silence() {
        stopAlertSound()
        stopVibration()
        silenced.value = true
    }

    /** "Dismiss": stop and close. The keyguard stays as it is. */
    private fun dismissAlert() {
        silence()
        finish()
    }

    /**
     * "Open detection". On a locked device the user is asked to unlock first; the detail opens
     * only when that succeeds, and a cancelled or failed unlock leaves the alert on screen.
     */
    private fun openDetection() {
        silence()
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && keyguardManager?.isKeyguardLocked == true) {
            keyguardManager.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    if (!isFinishing && !isDestroyed) launchDetectionAndFinish()
                }

                override fun onDismissCancelled() {
                    // Stay on the alert
                }

                override fun onDismissError() {
                    // Stay on the alert
                }
            })
        } else {
            launchDetectionAndFinish()
        }
    }

    private fun launchDetectionAndFinish() {
        // Navigate to main app and open this detection's detail. SINGLE_TOP delivers the intent
        // to a running MainActivity's onNewIntent, which parses the deep link.
        val detectionId = alertState.value?.content?.detectionId
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            buildViewDetailsExtras(detectionId).forEach { (key, value) -> putExtra(key, value) }
        }
        startActivity(mainIntent)
        finish()
    }

    /**
     * Leaving the alert without a button (Home, power, another app) must not leave the alarm
     * looping at maximum volume: stop it and restore the volume. The alert stays on screen
     * (and in the notification) for when the user comes back.
     */
    override fun onStop() {
        super.onStop()
        // A configuration change (rotation) recreates the activity; do not stop for that
        if (!isChangingConfigurations) {
            stopAlertSound()
            stopVibration()
            silenced.value = true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAlertSound()
        stopVibration()
    }
}
