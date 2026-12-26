package com.flockyou.testmode

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager

/**
 * The newest fix the system already holds, or null (no permission, none cached). Reads only the
 * cache: it starts no provider and never asks for a position.
 */
@SuppressLint("MissingPermission") // checked first
internal fun lastKnownFix(context: Context): Location? = try {
    val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    if (!granted || manager == null) {
        null
    } else {
        manager.getProviders(true).orEmpty()
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }
} catch (e: Exception) {
    null
}
