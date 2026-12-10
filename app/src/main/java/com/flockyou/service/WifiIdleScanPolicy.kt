package com.flockyou.service

/**
 * WiFi scanning while the device is in deep doze ("device idle"). Pure logic, no Android
 * types, so it can be unit tested. Used by [WifiScanController].
 *
 * What the platform does (AOSP packages/modules/Wifi, branch android16-qpr2-release):
 *
 * - `WifiServiceImpl.startScan()` (service/java/com/android/server/wifi/WifiServiceImpl.java,
 *   lines 1236-1258) returns false for EVERY caller while `mInIdleMode` is set, before any
 *   permission is looked at: no exemption for NETWORK_SETTINGS / NETWORK_STACK holders, the
 *   device-idle allowlist, a wake lock or a foreground service. It sends a
 *   SCAN_RESULTS_AVAILABLE broadcast with EXTRA_RESULTS_UPDATED=false and remembers
 *   `mScanPending`.
 * - `mInIdleMode` follows `PowerManager.isDeviceIdleMode()` (same file, lines 984 and
 *   1320-1333, driven by ACTION_DEVICE_IDLE_MODE_CHANGED), i.e. deep doze only. Light doze
 *   does not block scans. When idle ends (including a maintenance window) WifiService runs one
 *   full scan itself if a request was refused meanwhile (lines 1326-1341).
 * - The refusal lives only in WifiServiceImpl. `WifiScanningServiceImpl.startScan()`
 *   (service/java/com/android/server/wifi/scanner/WifiScanningServiceImpl.java, lines
 *   384-411), the service behind the `android.net.wifi.WifiScanner` system API, has no
 *   device-idle check. Its permission rule (`enforcePermission`, lines 633-647, and
 *   `WifiPermissionsUtil.enforceCanAccessScanResultsForWifiScanner`,
 *   service/java/com/android/server/wifi/util/WifiPermissionsUtil.java, lines 642-671) is:
 *   NETWORK_STACK, or NETWORK_SETTINGS / NETWORK_SETUP_WIZARD, or (location on +
 *   ACCESS_FINE_LOCATION + LOCATION_HARDWARE + the WiFi-scan app-op).
 * - Results of any full-band single scan, whoever asked for it, are cached and announced by
 *   `ScanRequestProxy.GlobalScanListener.onResults()`
 *   (service/java/com/android/server/wifi/ScanRequestProxy.java, lines 133-193): a
 *   SCAN_RESULTS_AVAILABLE broadcast with EXTRA_RESULTS_UPDATED=true, after which
 *   `WifiManager.getScanResults()` returns them. So a scan started through WifiScanner (by
 *   this app or by the system) reaches the normal results receiver.
 *
 * Consequences implemented here:
 *
 * - Builds that may call WifiScanner ([WifiIdleScanPathSelector]) keep scanning through it
 *   while idle, no faster than [IDLE_MIN_INTERVAL_MS]. If that path fails
 *   [MAX_PRIVILEGED_FAILURES] times in a row it is dropped and tried again after
 *   [PRIVILEGED_RETRY_AFTER_MS] (or when the idle period ends).
 * - Everyone else is paused: no request is made (it cannot succeed), nothing is counted as a
 *   scan error, results broadcast by other scans are still consumed, and a scan is requested
 *   as soon as idle ends.
 */
internal class WifiIdleScanPolicy(private val idlePath: WifiIdleScanPath) {

    companion object {
        /**
         * Floor for the scan interval on the privileged path while idle. Deep doze means the
         * device has been still with the screen off, so the surroundings change slowly; 30 s is
         * the cadence a sideload build gets while awake (4 scans / 2 min).
         */
        const val IDLE_MIN_INTERVAL_MS = 30_000L

        /** Consecutive privileged-path failures after which it is dropped for this idle period. */
        const val MAX_PRIVILEGED_FAILURES = 2

        /**
         * How long a WifiScanner request may stay unanswered before it counts as failed.
         * Measured on a Pixel 9 Pro XL in forced deep idle: results arrive about 6.4 s after
         * the request (v0.0.8 test), so the next request falling due is not a sign of failure.
         */
        const val PRIVILEGED_RESULT_TIMEOUT_MS = 20_000L

        /** A dropped privileged path is tried again after this long within the same idle period. */
        const val PRIVILEGED_RETRY_AFTER_MS = 5 * 60_000L

        /**
         * After idle ends, WifiService clears its own idle flag only when it has handled the
         * same broadcast this app received. A request refused inside this window is that race,
         * not a scan error.
         */
        const val IDLE_EXIT_GRACE_MS = 10_000L

        /** Delay before retrying a request that lost the idle-exit race. */
        const val IDLE_EXIT_RETRY_MS = 2_000L
    }

    enum class Action {
        /** Not idle: request through WifiManager.startScan() as usual. */
        SCAN_NORMAL,

        /** Idle, privileged path usable: request through WifiScanner. */
        SCAN_PRIVILEGED,

        /** Idle and no way to scan: make no request. */
        PAUSED
    }

    enum class Transition { NONE, ENTERED_IDLE, EXITED_IDLE }

    enum class FailureKind {
        /** Refused because the device is idle. Not an error; pause. */
        IDLE_REFUSAL,

        /** Refused just after idle ended. Not an error; retry shortly. */
        IDLE_EXIT_RACE,

        /** A real failure: count it and back off. */
        REAL
    }

    private var idle = false
    private var idleSince = 0L
    private var idleExitedAt = 0L
    private var privilegedFailures = 0
    private var privilegedDroppedAt = 0L
    private var privilegedDroppedThisIdle = false
    private var lastIdle: IdlePeriod? = null

    /** A finished idle period. [paused] = WiFi scanning was paused at its end. */
    data class IdlePeriod(val startedAtMs: Long, val endedAtMs: Long, val paused: Boolean) {
        val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)
    }

    /** The most recent finished idle period, null if there was none since start. */
    val lastIdlePeriod: IdlePeriod?
        @Synchronized get() = lastIdle

    val deviceIdle: Boolean
        @Synchronized get() = idle

    /** Wall-clock time the current idle period was first observed, or null when not idle. */
    val idleSinceMs: Long?
        @Synchronized get() = if (idle) idleSince else null

    /** True when scans are being made through the privileged path during this idle period. */
    val privilegedPathInUse: Boolean
        @Synchronized get() = idle && privilegedUsable()

    /** Feed the current `PowerManager.isDeviceIdleMode()` value. */
    @Synchronized
    fun onIdleState(deviceIdleNow: Boolean, now: Long): Transition {
        if (deviceIdleNow == idle) return Transition.NONE
        idle = deviceIdleNow
        return if (deviceIdleNow) {
            idleSince = now
            // Each idle period gets a fresh try of the privileged path
            privilegedFailures = 0
            privilegedDroppedThisIdle = false
            Transition.ENTERED_IDLE
        } else {
            idleExitedAt = now
            lastIdle = IdlePeriod(idleSince, now, paused = !privilegedUsable())
            Transition.EXITED_IDLE
        }
    }

    @Synchronized
    fun action(now: Long = System.currentTimeMillis()): Action {
        if (privilegedDroppedThisIdle && now - privilegedDroppedAt >= PRIVILEGED_RETRY_AFTER_MS) {
            // Never give up for a whole idle period (it can last hours): try the path again
            privilegedDroppedThisIdle = false
            privilegedFailures = 0
        }
        return when {
            !idle -> Action.SCAN_NORMAL
            privilegedUsable() -> Action.SCAN_PRIVILEGED
            else -> Action.PAUSED
        }
    }

    /**
     * What to do about a WifiScanner request made at [requestedAt] that has not been answered:
     * keep waiting ([PendingVerdict.WAIT], with the remaining time), give up on it without
     * blame because idle ended ([PendingVerdict.ABANDON]; the results still arrive through the
     * broadcast), or count it as failed ([PendingVerdict.FAILED]).
     */
    @Synchronized
    fun pendingPrivilegedVerdict(requestedAt: Long, now: Long): Pair<PendingVerdict, Long> {
        val age = now - requestedAt
        return when {
            !idle -> PendingVerdict.ABANDON to 0L
            age < 0L -> PendingVerdict.FAILED to 0L // wall clock moved backwards
            age < PRIVILEGED_RESULT_TIMEOUT_MS -> PendingVerdict.WAIT to (PRIVILEGED_RESULT_TIMEOUT_MS - age)
            else -> PendingVerdict.FAILED to 0L
        }
    }

    enum class PendingVerdict { WAIT, ABANDON, FAILED }

    /** Scan interval on the privileged path while idle. */
    fun idleIntervalMs(configuredIntervalMs: Long): Long =
        configuredIntervalMs.coerceAtLeast(IDLE_MIN_INTERVAL_MS)

    /**
     * A WifiManager.startScan() request failed. [deviceIdleNow] is the idle state read after
     * the failure (the request may have raced the idle transition either way).
     */
    @Synchronized
    fun classifyFailure(deviceIdleNow: Boolean, now: Long): FailureKind = when {
        deviceIdleNow || idle -> FailureKind.IDLE_REFUSAL
        idleExitedAt > 0L && now >= idleExitedAt && now - idleExitedAt < IDLE_EXIT_GRACE_MS ->
            FailureKind.IDLE_EXIT_RACE
        else -> FailureKind.REAL
    }

    /** A privileged-path scan failed. Returns true when the path was dropped as a result. */
    @Synchronized
    fun onPrivilegedFailure(now: Long = System.currentTimeMillis()): Boolean {
        if (privilegedDroppedThisIdle) return false
        privilegedFailures++
        if (privilegedFailures >= MAX_PRIVILEGED_FAILURES) {
            privilegedDroppedThisIdle = true
            privilegedDroppedAt = now
            return true
        }
        return false
    }

    /** Fresh scan results arrived. */
    @Synchronized
    fun onScanSuccess() {
        privilegedFailures = 0
    }

    @Synchronized
    fun reset() {
        idle = false
        idleSince = 0L
        idleExitedAt = 0L
        privilegedFailures = 0
        privilegedDroppedThisIdle = false
        lastIdle = null
    }

    private fun privilegedUsable(): Boolean =
        idlePath == WifiIdleScanPath.WIFI_SCANNER && !privilegedDroppedThisIdle
}

/**
 * Tells the detector watchdog that missing WiFi results are expected. Without it the WiFi and
 * rogue-WiFi detectors look stalled two minutes into an idle period, get "restarted" (the
 * rogue-WiFi monitor loses its state) and burn their restart budget for nothing.
 * Process-local; written by [WifiScanController].
 */
internal object WifiIdleStallGuard {
    /** After idle ends the first results need a scan to complete; excuse the gap. */
    const val RESUME_GRACE_MS = 60_000L

    @Volatile
    private var idle = false

    @Volatile
    private var idleEndedAt = 0L

    fun onIdleEntered() {
        idle = true
    }

    fun onIdleExited(now: Long) {
        idle = false
        idleEndedAt = now
    }

    fun reset() {
        idle = false
        idleEndedAt = 0L
    }

    /** True when [detectorName] depends on WiFi scans and none are expected right now. */
    fun excusesStall(detectorName: String, now: Long): Boolean {
        if (detectorName != DetectorHealthStatus.DETECTOR_WIFI &&
            detectorName != DetectorHealthStatus.DETECTOR_ROGUE_WIFI
        ) return false
        if (idle) return true
        val ended = idleEndedAt
        return ended > 0L && now >= ended && now - ended < RESUME_GRACE_MS
    }
}

/** How WiFi scans can be requested while the device is idle. */
internal enum class WifiIdleScanPath {
    /** No path: scanning pauses while idle. */
    NONE,

    /** The `android.net.wifi.WifiScanner` system API, which WifiService's idle check does not cover. */
    WIFI_SCANNER
}

/** What decides whether the WifiScanner path may be used. */
internal data class WifiIdleScanCapabilities(
    /** Running as a system / OEM (privileged) install. */
    val privileged: Boolean,
    /** NETWORK_SETTINGS (signature) is granted. */
    val hasNetworkSettings: Boolean,
    /** LOCATION_HARDWARE (signature|privileged) is granted. The manifest does not request it. */
    val hasLocationHardware: Boolean,
    /** The WifiScanner service and the methods used were resolved (not blocked as hidden API). */
    val wifiScannerReachable: Boolean
)

internal object WifiIdleScanPathSelector {
    /**
     * WifiScanner accepts a single-scan request from a caller holding NETWORK_SETTINGS, or
     * LOCATION_HARDWARE together with fine location (see [WifiIdleScanPolicy] for the source
     * lines). Sideload builds hold neither. A privileged install that was granted neither
     * (a priv-app that is not platform-signed, with the manifest as it is) gets NONE as well.
     */
    fun select(caps: WifiIdleScanCapabilities): WifiIdleScanPath = when {
        !caps.privileged -> WifiIdleScanPath.NONE
        !caps.wifiScannerReachable -> WifiIdleScanPath.NONE
        caps.hasNetworkSettings || caps.hasLocationHardware -> WifiIdleScanPath.WIFI_SCANNER
        else -> WifiIdleScanPath.NONE
    }
}

/**
 * Text for the idle state on the Service Health screen. [nowMs] and [lastSuccessMs] are
 * wall-clock times; [lastSuccessMs] is null when no scan has succeeded yet.
 */
internal object WifiIdleStatusText {
    const val PAUSED_TITLE = "WiFi scanning paused by the system while the device is idle"
    const val PRIVILEGED_TITLE = "Device idle: WiFi scanning continues on the privileged path"

    fun lastScanLabel(lastSuccessMs: Long?, nowMs: Long): String {
        if (lastSuccessMs == null) return "No successful scan yet"
        return "Last successful scan ${elapsedLabel(nowMs - lastSuccessMs)} ago"
    }

    /**
     * What to say about idle on the Service Health screen, or null when there is nothing to
     * say. While the device is idle the screen is off, so what a user normally sees is the
     * note about the pause that just ended.
     */
    fun notice(
        idleSinceMs: Long?,
        privilegedScan: Boolean,
        lastIdleEndMs: Long?,
        lastIdleDurationMs: Long,
        lastIdlePaused: Boolean,
        lastSuccessMs: Long?,
        nowMs: Long
    ): Notice? = when {
        idleSinceMs != null && privilegedScan ->
            Notice(NoticeKind.SCANNING_PRIVILEGED, PRIVILEGED_TITLE, lastScanLabel(lastSuccessMs, nowMs))
        idleSinceMs != null ->
            Notice(NoticeKind.PAUSED, PAUSED_TITLE, lastScanLabel(lastSuccessMs, nowMs))
        lastIdleEndMs != null && lastIdlePaused ->
            Notice(
                kind = NoticeKind.RESUMED,
                title = "WiFi scanning was paused by the system for ${elapsedLabel(lastIdleDurationMs)} " +
                    "while the device was idle",
                detail = "Resumed ${elapsedLabel(nowMs - lastIdleEndMs)} ago. " + lastScanLabel(lastSuccessMs, nowMs)
            )
        else -> null
    }

    enum class NoticeKind { PAUSED, SCANNING_PRIVILEGED, RESUMED }

    data class Notice(val kind: NoticeKind, val title: String, val detail: String)

    fun elapsedLabel(elapsedMs: Long): String {
        val seconds = (elapsedMs.coerceAtLeast(0L)) / 1000L
        return when {
            seconds < 60L -> "${seconds}s"
            seconds < 3600L -> "${seconds / 60L} min"
            else -> "${seconds / 3600L} h ${(seconds % 3600L) / 60L} min"
        }
    }
}
