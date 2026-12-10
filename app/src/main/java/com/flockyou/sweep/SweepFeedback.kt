package com.flockyou.sweep

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

/**
 * Geiger-counter style feedback for the magnetometer sweep: short ticks whose rate and
 * strength grow with the deviation. The caller decides when to tick
 * ([MagneticSweepProcessor.feedbackIntervalMs]).
 */
class SweepFeedback(context: Context) {

    @Suppress("DEPRECATION") // VibratorManager needs API 31; minSdk is 26.
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private var tone: ToneGenerator? = null

    val canVibrate: Boolean get() = vibrator?.hasVibrator() == true

    /**
     * Emit one tick. [intensity] is 0..1.
     * @return the vibration length in ms (0 when no vibration was produced), so the caller
     * can ignore magnetometer samples disturbed by the vibration motor.
     */
    fun tick(intensity: Float, haptic: Boolean, sound: Boolean): Long {
        val clamped = intensity.coerceIn(0f, 1f)
        var vibrationMs = 0L
        if (haptic && canVibrate) {
            val duration = (12 + 13 * clamped).toLong()
            val amplitude = if (vibrator?.hasAmplitudeControl() == true) {
                (60 + 195 * clamped).toInt().coerceIn(1, 255)
            } else {
                VibrationEffect.DEFAULT_AMPLITUDE
            }
            try {
                vibrator?.vibrate(VibrationEffect.createOneShot(duration, amplitude))
                vibrationMs = duration
            } catch (e: Exception) {
                Log.w(TAG, "Vibration failed", e)
            }
        }
        if (sound) {
            try {
                val generator = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { tone = it }
                generator.startTone(ToneGenerator.TONE_PROP_BEEP, 25)
            } catch (e: RuntimeException) {
                // ToneGenerator can fail to initialise when audio resources are exhausted.
                Log.w(TAG, "Tone failed", e)
            }
        }
        return vibrationMs
    }

    fun release() {
        try { vibrator?.cancel() } catch (e: Exception) { Log.w(TAG, "cancel", e) }
        try { tone?.release() } catch (e: Exception) { Log.w(TAG, "tone release", e) }
        tone = null
    }

    private companion object {
        const val TAG = "SweepFeedback"
    }
}
