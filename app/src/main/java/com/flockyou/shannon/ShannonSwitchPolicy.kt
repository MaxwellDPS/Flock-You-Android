package com.flockyou.shannon

/**
 * Whether the Shannon modem diagnostic monitor runs, from the four things that decide it:
 * the build flag, the device (capability check), the user's "Modem diagnostics" switch
 * (`DetectionSettings.enableShannonDiagnostics`) and the cellular master switch.
 *
 * Pure, so the whole table is unit tested. The scanning service asks [decide] every time it
 * is about to start the monitor; the settings screen asks [switchVisible].
 */
object ShannonSwitchPolicy {

    enum class Decision {
        /** Start (or keep) the diag session. */
        RUN,
        /** Not compiled into this build. */
        FEATURE_DISABLED,
        /** This phone has no Shannon modem; the user's switch is not shown and means nothing. */
        NO_SHANNON_MODEM,
        /** The user switched modem diagnostics off. */
        USER_OFF,
        /** Cellular monitoring is off, and the diag session is part of it. */
        CELLULAR_OFF,
        /** The user's switch has not been read from storage yet: wait rather than assume "on". */
        SETTINGS_PENDING,
        /** Shannon modem, but the node is missing or not readable and writable. */
        NODE_UNAVAILABLE
    }

    /**
     * @param userEnabled the stored switch; null while the settings have not loaded. The
     *   node is not opened on a guess: a user who switched it off must not get a session
     *   for the moment between service start and the first settings read.
     *
     * The user's switch is checked before the cellular switch and before the node check, so
     * a monitor the user turned off always reads "off in settings", never "access denied"
     * or "node missing".
     */
    fun decide(
        featureEnabled: Boolean,
        cellularEnabled: Boolean,
        userEnabled: Boolean?,
        capability: ShannonCapabilityDetector.ShannonStatus
    ): Decision = when {
        !featureEnabled || capability == ShannonCapabilityDetector.ShannonStatus.FEATURE_DISABLED ->
            Decision.FEATURE_DISABLED
        capability == ShannonCapabilityDetector.ShannonStatus.NO_SHANNON_MODEM -> Decision.NO_SHANNON_MODEM
        userEnabled == false -> Decision.USER_OFF
        !cellularEnabled -> Decision.CELLULAR_OFF
        userEnabled == null -> Decision.SETTINGS_PENDING
        capability != ShannonCapabilityDetector.ShannonStatus.AVAILABLE -> Decision.NODE_UNAVAILABLE
        else -> Decision.RUN
    }

    /** What the UI is told while the monitor is not running for [decision]. */
    fun report(decision: Decision, capability: ShannonCapabilityDetector.ShannonStatus): ShannonStatusReport =
        when (decision) {
            Decision.RUN -> ShannonStatusReport(ShannonStatusReport.State.STARTING)
            Decision.FEATURE_DISABLED -> ShannonStatusReport(ShannonStatusReport.State.FEATURE_DISABLED)
            Decision.NO_SHANNON_MODEM -> ShannonStatusReport(ShannonStatusReport.State.NO_SHANNON_MODEM)
            Decision.USER_OFF -> ShannonStatusReport(ShannonStatusReport.State.USER_OFF)
            Decision.CELLULAR_OFF -> ShannonStatusReport(ShannonStatusReport.State.CELLULAR_OFF)
            Decision.SETTINGS_PENDING -> ShannonStatusReport(ShannonStatusReport.State.IDLE)
            Decision.NODE_UNAVAILABLE -> ShannonStatusReport.fromCapability(capability)
        }

    /**
     * Show the "Modem diagnostics" switch only where the monitor can exist: flag compiled in
     * and a Shannon modem with its diagnostic node. A node this app may not open still shows
     * the switch (the status row says "Access denied"); no modem or no node hides it.
     */
    fun switchVisible(
        featureEnabled: Boolean,
        capability: ShannonCapabilityDetector.ShannonStatus
    ): Boolean = featureEnabled && when (capability) {
        ShannonCapabilityDetector.ShannonStatus.AVAILABLE,
        ShannonCapabilityDetector.ShannonStatus.ACCESS_DENIED -> true
        ShannonCapabilityDetector.ShannonStatus.FEATURE_DISABLED,
        ShannonCapabilityDetector.ShannonStatus.NO_SHANNON_MODEM,
        ShannonCapabilityDetector.ShannonStatus.NO_DEVICE_NODE -> false
    }
}
