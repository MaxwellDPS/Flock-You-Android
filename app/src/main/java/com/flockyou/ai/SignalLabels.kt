package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol

/**
 * How to describe [Detection.rssi], which does not always hold RF signal strength:
 * GNSS detections store the C/N0 in dB-Hz and ultrasonic detections the amplitude in dB.
 * Only BLE, WiFi and cellular values are RSSI in dBm, so only those may be read as
 * "strong signal = close by".
 */
internal object SignalLabels {

    /**
     * True when [Detection.rssi] is an RF RSSI that was actually measured (not 0 / unknown),
     * so it may be read as distance. See [com.flockyou.data.model.isMeasuredRssi].
     */
    fun isMeasuredRfRssi(detection: Detection): Boolean =
        isRfRssi(detection.protocol) && com.flockyou.data.model.isMeasuredRssi(detection.rssi)

    /** True when [Detection.rssi] is an RF received signal strength in dBm. */
    fun isRfRssi(protocol: DetectionProtocol): Boolean = when (protocol) {
        DetectionProtocol.BLUETOOTH_LE, DetectionProtocol.WIFI, DetectionProtocol.CELLULAR -> true
        DetectionProtocol.GNSS, DetectionProtocol.AUDIO,
        DetectionProtocol.SATELLITE, DetectionProtocol.RF -> false
    }

    /** The value of [Detection.rssi] with its unit, e.g. "-62 dBm", "35 dB-Hz C/N0". */
    fun value(detection: Detection): String = when (detection.protocol) {
        DetectionProtocol.BLUETOOTH_LE, DetectionProtocol.WIFI, DetectionProtocol.CELLULAR ->
            "${detection.rssi} dBm"
        DetectionProtocol.GNSS -> "${detection.rssi} dB-Hz C/N0"
        DetectionProtocol.AUDIO -> "${detection.rssi} dB amplitude"
        DetectionProtocol.SATELLITE, DetectionProtocol.RF -> "level ${detection.rssi}"
    }

    /** Compact form for small-model prompts, e.g. "-62dBm", "35dBHz". */
    fun compactValue(detection: Detection): String = when (detection.protocol) {
        DetectionProtocol.BLUETOOTH_LE, DetectionProtocol.WIFI, DetectionProtocol.CELLULAR ->
            "${detection.rssi}dBm"
        DetectionProtocol.GNSS -> "${detection.rssi}dBHz_cn0"
        DetectionProtocol.AUDIO -> "${detection.rssi}dB_amp"
        DetectionProtocol.SATELLITE, DetectionProtocol.RF -> "lvl${detection.rssi}"
    }

    /**
     * "Excellent (-45 dBm)" for RF RSSI, where the strength bucket means something;
     * just the labelled value for GNSS / audio / other protocols.
     */
    fun describe(detection: Detection): String =
        if (isRfRssi(detection.protocol)) {
            "${detection.signalStrength.displayName} (${value(detection)})"
        } else {
            value(detection)
        }

    /** Compact counterpart of [describe]. */
    fun compactDescribe(detection: Detection): String =
        if (isRfRssi(detection.protocol)) {
            "${compactValue(detection)}(${detection.signalStrength.displayName})"
        } else {
            compactValue(detection)
        }

    /** "Very strong signal ... close proximity", only where the value is RF RSSI. */
    fun proximityIndicator(detection: Detection): String? =
        if (isMeasuredRfRssi(detection) && detection.rssi > -50) {
            "Very strong signal (${detection.rssi} dBm) indicates close proximity"
        } else {
            null
        }
}
