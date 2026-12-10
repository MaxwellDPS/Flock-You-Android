package com.flockyou.data.model

/**
 * True when [rssi] is an RF signal measurement in dBm (non-zero, -120..-10).
 *
 * Detections without a measurement carry rssi 0 (with SignalStrength.UNKNOWN): cellular,
 * satellite and many subsystem anomalies, and WiFi anomalies built without a scan result.
 * Read as dBm, 0 is "stronger than -50", so proximity rules counted those rows as "very
 * close" and raised confidence or level on no evidence. Same shape as the WiFi branch's
 * WifiRssi check; to be unified with it at merge.
 */
fun isMeasuredRssi(rssi: Int): Boolean = rssi != 0 && rssi in -120..-10
