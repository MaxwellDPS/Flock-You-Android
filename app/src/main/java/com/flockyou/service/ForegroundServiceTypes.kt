package com.flockyou.service

/**
 * Which foreground-service types the scanning service asks for, in order of preference.
 * Pure (type values passed in as constants below) so it can be unit tested.
 *
 * Platform rules this follows (developer.android.com, "Restrictions on starting a foreground
 * service from the background" and Android 15 behavior changes, checked 2026-12):
 *  - On Android 14+ a foreground service that records audio must run with the `microphone`
 *    type, or capture is silenced; the type must be declared in the manifest (it is:
 *    location|connectedDevice|microphone|specialUse) and RECORD_AUDIO must be held.
 *  - `microphone` and `location` are while-in-use types: started while the app is in the
 *    background (boot, restart job, watchdog) the system throws SecurityException unless an
 *    exemption applies. The platform-signed OEM build holds START_ACTIVITIES_FROM_BACKGROUND,
 *    which is one of the listed exemptions; the sideload build has none at boot.
 *  - A BOOT_COMPLETED receiver may not launch a `microphone` foreground service at all
 *    (since Android 14; ForegroundServiceStartNotAllowedException).
 * So every attempt that includes the microphone has a fallback without it, and the caller
 * reports that ultrasonic capture is unavailable in the background instead of crashing.
 *
 * Every call to startForeground() REPLACES the service's types. Each entry point (every
 * onStartCommand, not only the first) must therefore ask for the microphone again while
 * ultrasonic detection is on; the old code re-entered with `location` only on every restart
 * intent, silently dropping the microphone type while capture kept running.
 */
internal object ForegroundServiceTypes {

    // android.content.pm.ServiceInfo values (API 29 / 30 / 34 constants, stable public API)
    const val NONE = 0
    const val LOCATION = 0x00000008
    const val MICROPHONE = 0x00000080
    const val SPECIAL_USE = 0x40000000

    private const val API_Q = 29
    private const val API_R = 30
    private const val API_U = 34

    /**
     * Type masks to try, best first. Empty mask list never happens; [NONE] means "call the
     * untyped startForeground" (below Android 10).
     *
     * @param heldMask the types the service currently runs with (Service.getForegroundServiceType(),
     *   [NONE] when it is not in the foreground). When the microphone is wanted and already
     *   held, only masks that keep it are offered: see [keepHeldOnRefusal].
     */
    fun attempts(sdkInt: Int, wantMicrophone: Boolean, heldMask: Int = NONE): List<Int> {
        if (sdkInt < API_Q) return listOf(NONE)
        // The microphone type exists from Android 11
        val mic = wantMicrophone && sdkInt >= API_R
        val keepHeld = keepHeldOnRefusal(sdkInt, wantMicrophone, heldMask)
        return buildList {
            if (mic) add(LOCATION or MICROPHONE)
            if (!keepHeld) add(LOCATION)
            if (sdkInt >= API_U) {
                if (mic) add(SPECIAL_USE or MICROPHONE)
                if (!keepHeld) add(SPECIAL_USE)
            }
        }
    }

    /**
     * True when a refused re-promotion must leave the service as it is instead of falling
     * back to a mask without the microphone.
     *
     * startForeground() replaces the types, and the microphone type can only be (re)started
     * while the app is in an eligible state (visible, or exempt). A later start command that
     * arrives while the app is in the background (restart alarm, job, sticky redelivery) is
     * refused the microphone; falling back to `location` at that point would take the
     * microphone away from a service that legitimately holds it and silence ultrasonic
     * capture. The service is already in the foreground, so no new startForeground() call is
     * owed for that start command.
     */
    fun keepHeldOnRefusal(sdkInt: Int, wantMicrophone: Boolean, heldMask: Int): Boolean =
        sdkInt >= API_R && wantMicrophone && includesMicrophone(heldMask)

    fun includesMicrophone(mask: Int): Boolean = mask and MICROPHONE != 0
}
