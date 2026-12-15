package com.flockyou.scanner.monitor

/**
 * When monitor-mode capture may take the WiFi chip.
 *
 * Capture ends the phone's WiFi connectivity, so with "Raw frame capture" switched on it runs
 * only while WiFi is of no use to the user anyway:
 *
 * - **Enter**: WiFi has not been connected (off, or on without a network) for [graceMs]
 *   without a break. The wait keeps the chip from being taken in the middle of a connect or
 *   a roam.
 * - **Stay**: once entered, capture is wanted until the user leaves. What happens to WiFi
 *   meanwhile is the daemon's doing (`START` switches the WiFi framework off, a closed
 *   session gives it back for a moment) and is ignored.
 * - **Leave**: the user switches WiFi on, or presses the notification's button. The caller
 *   then sends `STOP wifi=on`; the daemon brings WiFi back, the app never toggles it.
 * - **Do not fight the user**: after leaving, capture is not entered again while WiFi stays
 *   on. It is armed again when WiFi connects (a later disconnect starts the wait), or when
 *   the user switches WiFi off.
 *
 * Pure Kotlin, no Android classes: the service feeds it connectivity and WiFi-switch events
 * and asks [wanted] on its periodic pass. All times are wall-clock milliseconds supplied by
 * the caller. Unit tested in `WifiMonitorAutoPolicyTest`.
 */
class WifiMonitorAutoPolicy(
    private val graceMs: Long = GRACE_MS,
    private val settleMs: Long = SETTLE_MS
) {
    companion object {
        /** WiFi must be unconnected this long before capture takes the chip. */
        const val GRACE_MS = 30_000L

        /**
         * After a capture session ends, the daemon hands the chip back and the WiFi framework
         * changes state by itself. On ChaOS that is usually 3 to 5 s; when the interface does
         * not come up the daemon toggles WiFi again at 15 s and can retry once more, about
         * 35 s in the worst case (figures from the daemon's maintainer). WiFi-switch events
         * in this window are not the user's.
         */
        const val SETTLE_MS = 45_000L
    }

    private var connected = false
    private var notConnectedSinceMs: Long? = null
    private var engaged = false
    private var userLeft = false
    private var capturing = false
    private var capturedThisEngagement = false
    private var settleUntilMs = 0L

    /** Capture is wanted and stays wanted until the user leaves. */
    val isEngaged: Boolean @Synchronized get() = engaged

    /**
     * Forget everything; called while the switch is off or scanning is stopped. The wait
     * starts over at [nowMs]. Repeated calls keep the earliest start, so calling this on
     * every pass while the switch is off does not push the wait out.
     */
    @Synchronized
    fun reset(nowMs: Long) {
        val wasIdle = !engaged && !userLeft && !capturing
        engaged = false
        userLeft = false
        capturing = false
        capturedThisEngagement = false
        settleUntilMs = 0L
        if (connected) {
            notConnectedSinceMs = null
        } else if (!wasIdle || notConnectedSinceMs == null) {
            notConnectedSinceMs = nowMs
        }
    }

    /** A WiFi network became available (true) or the last one was lost (false). */
    @Synchronized
    fun onWifiConnected(isConnected: Boolean, nowMs: Long) {
        connected = isConnected
        if (engaged) {
            // WiFi came up and connected before capture ever ran (daemon missing, busy or
            // refusing): the user is on WiFi, so stand down. Once capture has run, a
            // connection in a gap between sessions is the daemon handing the chip back.
            if (isConnected && !capturing && !capturedThisEngagement) {
                engaged = false
                notConnectedSinceMs = null
            }
            return
        }
        if (isConnected) {
            // Connected again: the "left by the user" hold ends, a later disconnect counts
            userLeft = false
            notConnectedSinceMs = null
        } else if (notConnectedSinceMs == null) {
            notConnectedSinceMs = nowMs
        }
    }

    /**
     * The WiFi switch changed: [on] for ENABLING / ENABLED, false for DISABLING / DISABLED.
     * @return true when this is the user leaving monitor mode; the caller must then stop
     *   capture with `STOP wifi=on`.
     */
    @Synchronized
    fun onWifiSwitch(on: Boolean, nowMs: Long): Boolean {
        if (engaged) {
            // While streaming the daemon only ever switches WiFi off, so "on" is the user.
            // Between sessions the daemon gives WiFi back by itself: wait out the settle time.
            if (on && (capturing || nowMs >= settleUntilMs)) {
                leave(nowMs)
                return true
            }
            return false
        }
        if (!on && nowMs >= settleUntilMs) {
            // The user switched WiFi off: armed again, with a fresh wait
            userLeft = false
            notConnectedSinceMs = nowMs
        }
        return false
    }

    /**
     * The user asked for WiFi back (notification button).
     * @return true when capture was wanted and must now be stopped with `STOP wifi=on`
     */
    @Synchronized
    fun onUserAskedForWifi(nowMs: Long): Boolean {
        if (!engaged) return false
        leave(nowMs)
        return true
    }

    private fun leave(nowMs: Long) {
        engaged = false
        userLeft = true
        capturing = false
        capturedThisEngagement = false
        settleUntilMs = nowMs + settleMs
    }

    /** The daemon is streaming frames: the chip is in monitor mode. */
    @Synchronized
    fun onCaptureStarted() {
        capturing = true
        if (engaged) capturedThisEngagement = true
    }

    /** Streaming ended (stopped, lost or held for a presence check). */
    @Synchronized
    fun onCaptureEnded(nowMs: Long) {
        if (!capturing) return
        capturing = false
        settleUntilMs = nowMs + settleMs
    }

    /** Whether capture should run now. Enters when the wait is over. */
    @Synchronized
    fun wanted(nowMs: Long): Boolean {
        if (engaged) return true
        if (userLeft || connected) return false
        val since = notConnectedSinceMs ?: return false
        // A clock set backwards must not hold the wait open for ever
        if (nowMs < since) {
            notConnectedSinceMs = nowMs
            return false
        }
        if (nowMs - since < graceMs) return false
        engaged = true
        capturedThisEngagement = false
        return true
    }
}
