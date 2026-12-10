package com.flockyou.ui.screens

import android.Manifest

/** Category ids used by the permission wizard that have special handling. */
internal object PermissionCategoryIds {
    const val LOCATION = "location"
    const val BACKGROUND_LOCATION = "background_location"
    const val MICROPHONE = "microphone"
}

/** API 29 (Android 10): first release with a separate ACCESS_BACKGROUND_LOCATION permission. */
internal const val BACKGROUND_LOCATION_MIN_SDK = 29

/**
 * Whether a wizard category counts as granted.
 *
 * Location is satisfied by either fine or coarse location: background location is its own
 * optional step (it does not exist below API 29 and must be requested separately on 30+).
 * Every other category needs all of its permissions.
 */
internal fun isPermissionCategoryGranted(
    categoryId: String,
    permissions: List<String>,
    isGranted: (String) -> Boolean
): Boolean = when (categoryId) {
    PermissionCategoryIds.LOCATION ->
        isGranted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
    else -> permissions.all(isGranted)
}

/**
 * Whether the wizard shows a page for a category: it must apply to this API level and build
 * (the microphone page is hidden when ultrasonic detection is compiled out) and still be missing.
 */
internal fun shouldShowPermissionCategory(
    categoryId: String,
    minSdk: Int,
    sdkInt: Int,
    ultrasonicEnabled: Boolean,
    granted: Boolean
): Boolean {
    if (sdkInt < minSdk) return false
    if (categoryId == PermissionCategoryIds.MICROPHONE && !ultrasonicEnabled) return false
    return !granted
}
