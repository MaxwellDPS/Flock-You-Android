package com.flockyou.service

/**
 * Text of the scanning foreground notification. Pure, so the wording and the rule for each
 * notice are unit tested (`ScanningStatusTextTest`).
 *
 * Notices that change what the phone itself is doing come first: the collapsed notification
 * shows one line and cuts the end off.
 */
internal object ScanningStatusText {

    /** Shown only while monitor-mode capture is streaming; the phone has no WiFi connection then. */
    const val MONITOR_MODE_NOTICE = "Monitor mode on: WiFi connection paused"

    private const val SEPARATOR = " | "

    /**
     * Capture is streaming right now. Both signals must agree: the status alone is also
     * "not Active" while the daemon is missing, refuses or is being reconnected, and in those
     * states the chip is back with the WiFi framework, so there is nothing to explain.
     */
    fun monitorCapturing(monitorStatus: SubsystemStatus, ownsRadio: Boolean): Boolean =
        ownsRadio && monitorStatus is SubsystemStatus.Active

    fun build(
        detectionCount: Int,
        ble: SubsystemStatus,
        wifi: SubsystemStatus,
        monitorCapturing: Boolean,
        /** USB sniffer boards that are capturing right now (EspSnifferSubsystem.kt). */
        snifferBoards: Int = 0
    ): String {
        val parts = mutableListOf<String>()
        if (monitorCapturing) parts.add(MONITOR_MODE_NOTICE)
        parts.add("Detections: $detectionCount")
        if (snifferBoards > 0) parts.add(if (snifferBoards == 1) "USB sniffer board on" else "$snifferBoards USB sniffer boards on")

        when (ble) {
            is SubsystemStatus.Error -> parts.add("BLE: Error ${ble.code}")
            is SubsystemStatus.PermissionDenied -> parts.add("BLE: No permission")
            is SubsystemStatus.Disabled -> parts.add("BLE: Disabled")
            else -> {}
        }

        when (wifi) {
            is SubsystemStatus.Error -> parts.add("WiFi: Error")
            is SubsystemStatus.PermissionDenied -> parts.add("WiFi: No permission")
            is SubsystemStatus.Disabled -> parts.add("WiFi: Disabled")
            is SubsystemStatus.Paused -> parts.add("WiFi: Paused (device idle)")
            else -> {}
        }

        return parts.joinToString(SEPARATOR)
    }
}
