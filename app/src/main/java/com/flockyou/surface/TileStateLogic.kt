package com.flockyou.surface

/** What a Quick Settings tile displays. */
data class TileUiState(
    val active: Boolean,
    val label: String,
    /** Shown on Android 10+; older versions only have [label]. */
    val subtitle: String,
    /** Label for Android 7-9, where there is no subtitle line. */
    val legacyLabel: String,
    val neutralIcon: Boolean
)

/** What a tap on the scan tile must do. */
enum class ScanTileAction {
    /** Stop scanning right away. */
    STOP,
    /** Ask for the device credential first, then stop. */
    UNLOCK_THEN_STOP,
    /** Open the trampoline activity that starts the foreground service. */
    START,
    /** Unlock first, then open the trampoline activity. */
    UNLOCK_THEN_START
}

/**
 * Pure state and click logic of the two tiles (scan toggle, threat status). Unit tested in
 * TileStateLogicTest.
 */
object TileStateLogic {

    fun scanTile(scanning: Boolean, privacy: SurfacePrivacy): TileUiState {
        val discreet = privacy.detail == SurfaceDetail.DISCREET
        val label = if (discreet) "Monitor" else "Flock You scan"
        val state = when {
            discreet -> if (scanning) "On" else "Off"
            else -> if (scanning) "Scanning" else "Stopped"
        }
        return TileUiState(
            active = scanning,
            label = label,
            subtitle = state,
            legacyLabel = if (discreet) "Monitor: $state" else "Scan: $state",
            neutralIcon = discreet
        )
    }

    /**
     * The status tile never names a device, so app lock without "show detail" needs no extra
     * redaction here: the level is what the tile is for. Discreet mode replaces the wording.
     */
    fun statusTile(snapshot: SurfaceSnapshot, privacy: SurfacePrivacy): TileUiState {
        val discreet = privacy.detail == SurfaceDetail.DISCREET
        val highest = snapshot.highestLevel
        val subtitle = when {
            discreet && !snapshot.scanning && highest == null -> "Off"
            discreet -> "Level ${WidgetStateMapper.discreetLevel(highest)}" +
                if (snapshot.recentCount > 0) " · ${snapshot.recentCount} new" else ""
            highest != null -> "${highest.displayName} · ${snapshot.recentCount} recent"
            snapshot.scanning -> "No threats"
            else -> "Not scanning"
        }
        val label = if (discreet) "Status" else "Threat level"
        return TileUiState(
            // Lit only when there is something to look at
            active = highest != null,
            label = label,
            subtitle = subtitle,
            legacyLabel = if (discreet) subtitle else when {
                highest != null -> "Threat: ${highest.displayName}"
                else -> subtitle
            },
            neutralIcon = discreet
        )
    }

    /**
     * Starting needs an activity: the scanning service is a location / microphone foreground
     * service, which Android 14 only lets an app start while it is visible. Both directions
     * need the device unlocked: anyone holding a locked phone could otherwise switch the
     * scanner off (or on) from the lock-screen shade.
     */
    fun onScanTileClick(scanning: Boolean, deviceLocked: Boolean): ScanTileAction = when {
        scanning && deviceLocked -> ScanTileAction.UNLOCK_THEN_STOP
        scanning -> ScanTileAction.STOP
        deviceLocked -> ScanTileAction.UNLOCK_THEN_START
        else -> ScanTileAction.START
    }
}
