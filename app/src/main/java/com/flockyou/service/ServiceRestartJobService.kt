package com.flockyou.service

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log

/**
 * JobService that acts as a backup mechanism to restart the ScanningService
 * if it gets killed by the system. JobScheduler is more resilient to Doze mode
 * than AlarmManager alone.
 */
class ServiceRestartJobService : JobService() {

    companion object {
        private const val TAG = "ServiceRestartJobService"
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        Log.d(TAG, "JobService triggered - checking service status")

        // Check if service should be running
        if (!BootReceiver.isServiceEnabled(this)) {
            Log.d(TAG, "Service is disabled, not restarting")
            return false
        }

        // Check if service is already running
        // isScanning is process-local: valid here because this JobService runs in the same
        // (:scanning) process as ScanningService. The heartbeat check catches a hung scan loop.
        if (ScanningService.isScanning.value && !ServiceRestartReceiver.isServiceSilent(this)) {
            Log.d(TAG, "Service is already running")
            return false
        }

        Log.d(TAG, "Restarting scanning service via JobService")

        when (BackgroundRestartSupport.startScanningService(this, "com.flockyou.JOB_RESTART")) {
            BackgroundRestartSupport.StartResult.STARTED ->
                Log.d(TAG, "Service restart requested via JobService")
            BackgroundRestartSupport.StartResult.NOT_ALLOWED -> {
                // Android 12+: a regular job carries no exemption to start a foreground
                // service from the background (unless the app is battery-optimisation exempt
                // or the OEM build, in which case the start above succeeded). An exact alarm
                // does carry one; without that, tell the user rather than fail silently.
                if (BackgroundRestartSupport.canScheduleExactAlarms(this)) {
                    Log.w(TAG, "Background start not allowed from job; retrying via exact alarm")
                    ServiceRestartReceiver.scheduleRestart(this)
                } else {
                    Log.w(TAG, "Background start not allowed from job; asking the user to reopen the app")
                    BackgroundRestartSupport.notifyScanningStopped(this)
                }
            }
            BackgroundRestartSupport.StartResult.FAILED ->
                Log.e(TAG, "Failed to restart service via JobService")
        }

        // Return false - we're done, no need to reschedule
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        Log.d(TAG, "JobService stopped")
        // Return true to reschedule if stopped prematurely
        return true
    }
}
