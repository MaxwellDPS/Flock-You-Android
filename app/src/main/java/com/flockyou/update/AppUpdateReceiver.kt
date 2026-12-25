package com.flockyou.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.flockyou.BuildConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Result of an install started by [AppUpdater], and the first start of the new version.
 * Declared, unexported, in the oem and sideload manifests only.
 *
 * MY_PACKAGE_REPLACED matters beyond the notification: replacing the app stops scanning, and
 * this broadcast is what starts the process again. FlockYouApplication.onCreate then restarts the
 * scanning service if the user has it on.
 */
@AndroidEntryPoint
class AppUpdateReceiver : BroadcastReceiver() {

    @Inject lateinit var updater: AppUpdater
    @Inject lateinit var settings: AppUpdateSettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Log.i(TAG, "Now running ${BuildConfig.VERSION_NAME}")
                AppUpdateNotifier.cancel(context)
            }
            ACTION_INSTALL_STATUS -> onInstallStatus(context, intent)
        }
    }

    private fun onInstallStatus(context: Context, intent: Intent) {
        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty()
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> updater.onInstallerState(AppUpdateState.UpToDate)
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmIntent(intent) ?: return
                updater.onInstallerState(AppUpdateState.NeedsConfirmation(versionName))
                AppUpdateNotifier.confirm(context, confirm, versionName)
                if (intent.getBooleanExtra(EXTRA_USER_INITIATED, false)) {
                    // The user is waiting for it; the notification stays as the fallback.
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val message = if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                    "The update was cancelled"
                } else {
                    "Android refused the update: ${detail ?: "status $status"}"
                }
                Log.w(TAG, message)
                updater.onInstallerState(AppUpdateState.Failed(message))
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        settings.recordError(message)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private fun confirmIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    companion object {
        private const val TAG = "AppUpdateReceiver"
        const val ACTION_INSTALL_STATUS = "com.flockyou.update.INSTALL_STATUS"
        const val EXTRA_VERSION_NAME = "version_name"
        const val EXTRA_USER_INITIATED = "user_initiated"
    }
}
