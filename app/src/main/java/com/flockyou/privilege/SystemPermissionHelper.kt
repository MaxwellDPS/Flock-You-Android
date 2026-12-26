// These constants are compile-time ints/strings that are only compared or passed on; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.privilege

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Helper class for managing permissions in both standard and privileged modes.
 *
 * This class handles the difference between:
 * - Sideload mode: All permissions require runtime grants
 * - System/OEM mode: Many permissions are pre-granted
 */
object SystemPermissionHelper {
    private const val TAG = "SystemPermissionHelper"

    /**
     * All permissions needed for basic scanning functionality.
     */
    val CORE_PERMISSIONS = buildList {
        // Bluetooth
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.BLUETOOTH)
            add(Manifest.permission.BLUETOOTH_ADMIN)
        }

        // WiFi
        add(Manifest.permission.ACCESS_WIFI_STATE)
        add(Manifest.permission.CHANGE_WIFI_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        // Location
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)

        // Phone state for cellular monitoring
        add(Manifest.permission.READ_PHONE_STATE)
    }

    /**
     * Additional permissions for extended functionality.
     */
    val EXTENDED_PERMISSIONS = buildList {
        // Background location (requires separate request flow)
        add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

        // Notifications (Android 13+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Audio for ultrasonic detection
        add(Manifest.permission.RECORD_AUDIO)
    }

    /**
     * System/OEM privileged permissions.
     * These are only granted when app is a system app.
     */
    val PRIVILEGED_PERMISSIONS = listOf(
        "android.permission.BLUETOOTH_PRIVILEGED",
        "android.permission.PEERS_MAC_ADDRESS",
        "android.permission.LOCAL_MAC_ADDRESS",
        "android.permission.READ_PRIVILEGED_PHONE_STATE",
        "android.permission.CONNECTIVITY_INTERNAL",
        "android.permission.NETWORK_SETTINGS",
        "android.permission.PERSISTENT_ACTIVITY",
        "android.permission.START_ACTIVITIES_FROM_BACKGROUND",
        "android.permission.SATELLITE_COMMUNICATION",
        "android.permission.READ_PRECISE_PHONE_STATE",
        "android.permission.MODIFY_PHONE_STATE",
        "android.permission.READ_CELL_BROADCASTS",
        "android.permission.WATCH_APPOPS"
    )

    /**
     * Check if a specific permission is granted.
     */
    fun hasPermission(context: Context, permission: String): Boolean {
        return try {
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            Log.w(TAG, "Error checking permission $permission", e)
            false
        }
    }

    /**
     * Check if all core permissions are granted.
     */
    fun hasAllCorePermissions(context: Context): Boolean {
        return CORE_PERMISSIONS.all { hasPermission(context, it) }
    }

    /**
     * Check if background location is granted.
     */
    fun hasBackgroundLocation(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            hasPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /**
     * Check if battery optimization is disabled for this app.
     */
    fun isBatteryOptimizationDisabled(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Request to disable battery optimization.
     * Opens system settings for the user to grant this.
     */
    @Suppress("BatteryLife")
    fun requestDisableBatteryOptimization(context: Context) {
        if (!isBatteryOptimizationDisabled(context)) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to open battery optimization settings", e)
                // Fallback to general battery settings
                try {
                    val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    context.startActivity(fallbackIntent)
                } catch (e2: Exception) {
                    Log.e(TAG, "Failed to open general battery settings", e2)
                }
            }
        }
    }

    /**
     * Open app settings for manual permission grants.
     */
    fun openAppSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        context.startActivity(intent)
    }

    /**
     * Determine if app should skip runtime permission requests.
     * System apps may have all permissions pre-granted.
     */
    fun shouldSkipPermissionRequests(context: Context): Boolean {
        val mode = PrivilegeModeDetector.detect(context)
        return when (mode) {
            // Normally pre-granted, but verify: if a dangerous permission was not
            // pre-granted on this ROM or has been revoked, the UI must still be able to ask.
            is PrivilegeMode.OEM -> hasAllCorePermissions(context)
            is PrivilegeMode.System -> hasAllCorePermissions(context)  // Check if system install has them
            is PrivilegeMode.Sideload -> false  // Always need to request
        }
    }

}

