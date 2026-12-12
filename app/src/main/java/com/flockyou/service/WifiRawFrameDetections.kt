package com.flockyou.service

import android.util.Log
import com.flockyou.capture.CaptureTaps
import com.flockyou.data.WifiPattern
import com.flockyou.detection.remoteid.RemoteIdAdvertisement
import com.flockyou.scanner.monitor.MonitorBatch
import com.flockyou.scanner.monitor.RawFrameDetectors

/**
 * Service side of the raw-frame detectors (`scanner/monitor/`): turns one batch of captured
 * frames into findings and reports them through the paths that already exist.
 *
 *  - karma responder, beacon inconsistency: `RogueWifiMonitor.reportAnomaly`
 *    (KARMA_ATTACK / EVIL_TWIN), like every other rogue access point finding;
 *  - RTS/CTS channel flood, probe request for a surveillance network: `handleDetection`,
 *    which applies the pattern toggles ([WifiPattern.CHANNEL_RESERVATION_FLOOD],
 *    [WifiPattern.PROBE_REQUEST_MATCH]), privacy settings and alert policy;
 *  - drone Remote ID in beacons and NAN frames: [handleRemoteIdFrame], the path of the
 *    platform-scan receivers, under the same toggle ([WifiPattern.DRONE_REMOTE_ID]).
 *
 * Hidden network names need nothing here: the aggregator fills the name in on the access
 * point itself, so the ordinary WiFi rules see it.
 *
 * Receive-only. Nothing here transmits, and nothing leaves the device.
 */

private const val RAW_FRAME_TAG = "WifiRawFrameDetections"

/**
 * One set of detectors for the service, whichever source the frames come from. Their history
 * expires by time, so it needs no reset when capture stops and starts.
 */
private val rawFrameDetectors = RawFrameDetectors()

/** The one entry point: call once per [MonitorBatch], from any frame source. */
internal suspend fun ScanningService.processRawFrameFindings(batch: MonitorBatch, source: String = "") {
    if (!ScanningServiceState.currentSettings.value.enableWifi) return
    val now = System.currentTimeMillis()
    // Client devices are left alone while a capture is replayed, as the station check is
    val findings = rawFrameDetectors.evaluate(batch, now, matchProbes = !CaptureTaps.replayActive, source = source)

    if (!findings.isEmpty) {
        rogueWifiMonitor?.let { monitor ->
            val anomalies = findings.karmaResponders.map { WifiRawFrameReports.karma(it) } +
                findings.beaconInconsistencies.map { WifiRawFrameReports.inconsistency(it) }
            for (a in anomalies) {
                monitor.reportAnomaly(
                    type = a.type, description = a.description, technicalDetails = a.technicalDetails,
                    ssid = a.ssid, bssid = a.bssid, rssi = a.rssi, confidence = a.confidence,
                    contributingFactors = a.factors, cooldownKey = a.cooldownKey
                )
            }
        }
        val location = currentLocation
        for (flood in findings.reservationFloods) {
            handleDetection(WifiRawFrameReports.floodDetection(flood, location?.latitude, location?.longitude, now))
        }
        for (match in findings.probeMatches) {
            handleDetection(WifiRawFrameReports.probeDetection(match, location?.latitude, location?.longitude, now))
        }
        for (match in findings.flockStations) {
            handleDetection(WifiRawFrameReports.flockStationDetection(match, location?.latitude, location?.longitude, now))
        }
    }

    val remoteId = batch.rawFrames.remoteId
    if (remoteId.isNotEmpty() && WifiPattern.DRONE_REMOTE_ID in currentDetectionSettings.enabledWifiPatterns) {
        for (seen in remoteId) {
            try {
                handleRemoteIdFrame(seen.transport, seen.address, seen.signalDbm, seen.frame, seen.ssid)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(RAW_FRAME_TAG, "Could not handle a Remote ID frame: ${e.message}")
            }
        }
    }
}

/**
 * Remote ID from the raw bytes of a Bluetooth advertisement (the AD structures as they were
 * on air), for a frame source that is not the Android BLE scanner. Same toggle, parser and
 * tracker as [processRemoteIdBle].
 *
 * @param address transmitter address of the advertisement
 * @param rssi signal in dBm, null when the source reports none
 * @param isLegacy true for Bluetooth 4 legacy advertising, false for Bluetooth 5 extended;
 *   null = decide by length (a legacy advertisement holds at most 31 bytes)
 * @return true when the advertisement was a Remote ID broadcast and has been handled
 */
internal suspend fun ScanningService.processRemoteIdBleAdvertisement(
    advertisement: ByteArray,
    address: String,
    rssi: Int?,
    isLegacy: Boolean? = null
): Boolean {
    val serviceData = RemoteIdAdvertisement.serviceData(advertisement) ?: return false
    return processRemoteIdBleServiceData(
        serviceData, address, rssi,
        isLegacy ?: (advertisement.size <= RemoteIdAdvertisement.LEGACY_ADVERTISEMENT_MAX_BYTES)
    )
}
