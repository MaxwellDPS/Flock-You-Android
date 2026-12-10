package com.flockyou.locate

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/** Haptic and audio ticks for the proximity gauge. Each call to [tick] is one short pulse. */
class LocateFeedback(context: Context) {

    private val appContext = context.applicationContext

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (e: Exception) {
        null
    }

    private var toneGenerator: ToneGenerator? = null

    val hasVibrator: Boolean get() = vibrator?.hasVibrator() == true

    fun tick(haptic: Boolean, audio: Boolean) {
        if (haptic) {
            try {
                vibrator?.vibrate(VibrationEffect.createOneShot(HAPTIC_TICK_MS, VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (e: Exception) {
                Log.w(TAG, "Vibration failed", e)
            }
        }
        if (audio) {
            try {
                val generator = toneGenerator
                    ?: ToneGenerator(AudioManager.STREAM_MUSIC, TONE_VOLUME).also { toneGenerator = it }
                generator.startTone(ToneGenerator.TONE_PROP_BEEP, AUDIO_TICK_MS)
            } catch (e: Exception) {
                // ToneGenerator throws RuntimeException when the audio system has no free track.
                Log.w(TAG, "Tone failed", e)
            }
        }
    }

    fun release() {
        try {
            toneGenerator?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Releasing tone generator failed", e)
        }
        toneGenerator = null
    }

    companion object {
        private const val TAG = "LocateFeedback"
        private const val HAPTIC_TICK_MS = 25L
        private const val AUDIO_TICK_MS = 40
        private const val TONE_VOLUME = 70
    }
}
