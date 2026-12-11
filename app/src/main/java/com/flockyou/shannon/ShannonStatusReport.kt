package com.flockyou.shannon

/**
 * What the Shannon modem diagnostic monitor is doing, in the form that crosses the
 * Messenger IPC from the `:scanning` process to the UI (as a string, like the other
 * subsystem statuses: [toIpcString] / [fromIpcString]).
 *
 * The generic `SubsystemStatus` cannot carry this: it has no way to say "not part of this
 * build", and its `Error` case would show a sideload install, a phone without a Shannon
 * modem and a silent modem all as the same red "Error".
 */
data class ShannonStatusReport(
    val state: State,
    /** The monitor's plain-language reason, when it gave one. */
    val detail: String? = null
) {
    enum class Tone { NEUTRAL, ACTIVE, PROBLEM }

    enum class State(val label: String, val tone: Tone) {
        /** Feature flag off: every sideload and system build, or an OEM build without it. */
        FEATURE_DISABLED("Not available on this build", Tone.NEUTRAL),
        /** The user switched cellular monitoring off; the node is not opened. */
        CELLULAR_OFF("Off (cellular monitoring disabled)", Tone.NEUTRAL),
        /** The user switched modem diagnostics off (DetectionSettings.enableShannonDiagnostics). */
        USER_OFF("Off (turned off in settings)", Tone.NEUTRAL),
        IDLE("Idle", Tone.NEUTRAL),
        NO_SHANNON_MODEM("No Shannon modem", Tone.NEUTRAL),
        NO_DEVICE_NODE("Modem diagnostic node missing", Tone.PROBLEM),
        /** No read and write access to the node (image policy or node mode). */
        ACCESS_DENIED("Access denied", Tone.PROBLEM),
        NO_WRITE_ACCESS("No write access", Tone.PROBLEM),
        STARTING("Starting", Tone.NEUTRAL),
        ACTIVE("Active", Tone.ACTIVE),
        READ_ONLY("Listening read-only", Tone.ACTIVE),
        /** Node open, session requested, the modem sends nothing. */
        NO_DATA("No data from modem", Tone.PROBLEM),
        RECONNECTING("Reconnecting", Tone.PROBLEM),
        ERROR("Error", Tone.PROBLEM)
    }

    fun toIpcString(): String = if (detail.isNullOrBlank()) state.name else "${state.name}$SEPARATOR$detail"

    companion object {
        private const val SEPARATOR = "|"

        /** Before the service has said anything. */
        fun initial(featureEnabled: Boolean): ShannonStatusReport =
            ShannonStatusReport(if (featureEnabled) State.IDLE else State.FEATURE_DISABLED)

        /** Null for a missing or unreadable value, so the caller keeps what it has. */
        fun fromIpcString(str: String?): ShannonStatusReport? {
            if (str.isNullOrEmpty()) return null
            val name = str.substringBefore(SEPARATOR)
            val state = State.values().firstOrNull { it.name == name } ?: return null
            val detail = if (str.contains(SEPARATOR)) str.substringAfter(SEPARATOR).ifBlank { null } else null
            return ShannonStatusReport(state, detail)
        }

        /** The capability check failed, so the monitor was not started. */
        fun fromCapability(capability: ShannonCapabilityDetector.ShannonStatus): ShannonStatusReport =
            when (capability) {
                ShannonCapabilityDetector.ShannonStatus.FEATURE_DISABLED -> ShannonStatusReport(State.FEATURE_DISABLED)
                ShannonCapabilityDetector.ShannonStatus.NO_SHANNON_MODEM -> ShannonStatusReport(State.NO_SHANNON_MODEM)
                ShannonCapabilityDetector.ShannonStatus.NO_DEVICE_NODE -> ShannonStatusReport(State.NO_DEVICE_NODE)
                ShannonCapabilityDetector.ShannonStatus.ACCESS_DENIED ->
                    ShannonStatusReport(State.ACCESS_DENIED, capability.displayName)
                ShannonCapabilityDetector.ShannonStatus.AVAILABLE -> ShannonStatusReport(State.STARTING)
            }

        /**
         * The running monitor's status. The service starts the monitor only after the
         * capability check passed, so the monitor's UNAVAILABLE here means its own open of
         * the node was refused (`DiagHealth.ACCESS_DENIED`).
         */
        fun fromMonitor(status: ShannonDiagStatus, detail: String?): ShannonStatusReport {
            val state = when (status) {
                ShannonDiagStatus.IDLE -> State.IDLE
                ShannonDiagStatus.STARTING -> State.STARTING
                ShannonDiagStatus.ACTIVE -> State.ACTIVE
                ShannonDiagStatus.READ_ONLY -> State.READ_ONLY
                ShannonDiagStatus.NO_WRITE_ACCESS -> State.NO_WRITE_ACCESS
                ShannonDiagStatus.NO_DATA -> State.NO_DATA
                ShannonDiagStatus.RECONNECTING -> State.RECONNECTING
                ShannonDiagStatus.UNAVAILABLE -> State.ACCESS_DENIED
                ShannonDiagStatus.ERROR -> State.ERROR
            }
            return ShannonStatusReport(state, detail?.ifBlank { null })
        }

        /**
         * The monitor is not running: why. The user's own modem diagnostics switch is named
         * before the cellular switch, so "off in settings" is never shown as anything else.
         */
        fun stopped(
            featureEnabled: Boolean,
            cellularEnabled: Boolean,
            userEnabled: Boolean = true
        ): ShannonStatusReport = when {
            !featureEnabled -> ShannonStatusReport(State.FEATURE_DISABLED)
            !userEnabled -> ShannonStatusReport(State.USER_OFF)
            !cellularEnabled -> ShannonStatusReport(State.CELLULAR_OFF)
            else -> ShannonStatusReport(State.IDLE)
        }
    }
}
