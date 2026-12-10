package com.flockyou.service

import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.rssiToSignalStrength

/**
 * Validity of a WiFi RSSI reading, shared by the whole WiFi path ([RogueWifiMonitor] and
 * [com.flockyou.detection.handler.WifiDetectionHandler]).
 *
 * A scan result can carry level 0 (seen in a real drive: one of two BSSIDs of the same router
 * reported 0 while its sibling reported -88). 0 dBm is not a reading a phone ever measures from
 * an access point; it means "no measurement". It used to be taken at face value: it was stored
 * as "0 dBm (Excellent)" and went into the evil-twin signal maths as "Signal difference: 88dBm".
 * An absent or out-of-range value is unknown: it never counts as strong, weak or as a difference.
 */
object WifiRssi {
    /** Weakest value accepted as a measurement (same window the monitor always filtered with). */
    const val MIN_VALID_DBM = -120

    /** Strongest value accepted as a measurement. */
    const val MAX_VALID_DBM = -10

    /**
     * What is written into [com.flockyou.data.model.Detection.rssi] (a non-null column) when there
     * is no measurement. It is always paired with [SignalStrength.UNKNOWN], which is the marker
     * readers must check; 0 / UNKNOWN is the convention already used by sweep notes and
     * known-camera alerts.
     */
    const val UNKNOWN_STORED_VALUE = 0

    /** True when [rssi] is a real measurement. 0, null, -127 (INVALID_RSSI) and the like are not. */
    fun isMeasured(rssi: Int?): Boolean =
        rssi != null && rssi != 0 && rssi in MIN_VALID_DBM..MAX_VALID_DBM

    /** [rssi] when it is a real measurement, otherwise null. */
    fun measuredOrNull(rssi: Int?): Int? = rssi?.takeIf { isMeasured(it) }

    /** Value for the stored detection row: the measurement, or [UNKNOWN_STORED_VALUE]. */
    fun storedValue(rssi: Int?): Int = measuredOrNull(rssi) ?: UNKNOWN_STORED_VALUE

    /** Signal bucket for the stored row; [SignalStrength.UNKNOWN] when there is no measurement. */
    fun signalStrength(rssi: Int?): SignalStrength =
        measuredOrNull(rssi)?.let { rssiToSignalStrength(it) } ?: SignalStrength.UNKNOWN
}
