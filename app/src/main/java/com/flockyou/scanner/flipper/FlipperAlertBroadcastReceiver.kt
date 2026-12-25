package com.flockyou.scanner.flipper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Broadcast receiver for handling Flipper detection notification quick actions.
 *
 * Handles:
 * - Dismiss detection (marks as reviewed)
 * - Mark as false positive
 *
 * The detection is updated in whichever store holds it: in ephemeral mode Flipper detections
 * live only in [EphemeralDetectionRepository] (this receiver runs in the same, default,
 * process as FlipperScannerManager), otherwise in the Room database.
 */
@AndroidEntryPoint
class FlipperAlertBroadcastReceiver : BroadcastReceiver() {

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var ephemeralRepository: EphemeralDetectionRepository

    @Inject
    lateinit var alertManager: FlipperAlertManager

    companion object {
        private const val TAG = "FlipperAlertReceiver"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val detectionId = intent.getStringExtra(FlipperAlertManager.EXTRA_DETECTION_ID)
        if (detectionId == null) {
            Log.w(TAG, "Received action without detection ID")
            return
        }

        val markFalsePositive = when (intent.action) {
            FlipperAlertManager.ACTION_DISMISS_DETECTION -> false
            FlipperAlertManager.ACTION_MARK_FALSE_POSITIVE -> true
            else -> {
                Log.w(TAG, "Unknown action: ${intent.action}")
                return
            }
        }

        // Keep the process alive until the update is written
        val pending = goAsync()
        scope.launch {
            try {
                if (markFalsePositive) {
                    Log.d(TAG, "Marking detection as false positive: $detectionId")
                    markFalsePositive(detectionId)
                } else {
                    Log.d(TAG, "Dismissing detection: $detectionId")
                    markReviewed(detectionId)
                }
                alertManager.dismissNotification(detectionId)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to handle notification action for $detectionId", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun markReviewed(detectionId: String) {
        val ephemeral = ephemeralRepository.getDetectionById(detectionId)
        if (ephemeral != null) {
            ephemeralRepository.updateDetection(ephemeral.copy(isActive = false))
        } else {
            detectionRepository.markAsReviewed(detectionId)
        }
        Log.i(TAG, "Detection dismissed: $detectionId")
    }

    private suspend fun markFalsePositive(detectionId: String) {
        val ephemeral = ephemeralRepository.getDetectionById(detectionId)
        if (ephemeral != null) {
            // Same fields DetectionRepository.markAsFalsePositive writes
            ephemeralRepository.updateDetection(
                ephemeral.copy(
                    confirmedThreat = false,
                    fpScore = 1.0f,
                    fpReason = "User marked as false positive",
                    fpCategory = com.flockyou.ai.FalsePositiveAnalyzer.USER_MARKED_FP_CATEGORY,
                    analyzedAt = System.currentTimeMillis(),
                    llmAnalyzed = false,
                    isActive = false
                )
            )
        } else {
            detectionRepository.markAsFalsePositive(detectionId)
        }
        Log.i(TAG, "Detection marked as false positive: $detectionId")
    }
}
