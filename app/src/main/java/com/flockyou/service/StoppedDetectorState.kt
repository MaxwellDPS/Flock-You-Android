package com.flockyou.service

import com.flockyou.monitoring.GnssSatelliteMonitor

/**
 * What [ScanningServiceState] shows for a detector that was stopped while scanning goes on.
 *
 * The stop functions in SubsystemManager.kt cancel the collectors first, so nothing the detector
 * publishes afterwards arrives here: without this the last live reading (and "scanning: yes") of
 * a switched-off detector stayed on screen. Only the live readings are cleared. Findings
 * (anomalies, beacons, drones, seen towers) stay, and the event list is copied once more
 * because the "stopped" entry is written after the collector is gone.
 */
internal object StoppedDetectorState {

    fun cellular(events: List<CellularMonitor.CellularEvent>?) {
        ScanningServiceState.cellStatus.value = null
        ScanningServiceState.cellInfoReport.value = null
        ScanningServiceState.cellularStatus.value = SubsystemStatus.Idle
        events?.let { ScanningServiceState.cellularEvents.value = it }
    }

    fun rogueWifi(events: List<RogueWifiMonitor.WifiEvent>?) {
        ScanningServiceState.rogueWifiStatus.value = null
        events?.let { ScanningServiceState.rogueWifiEvents.value = it }
    }

    fun rf(events: List<RfSignalAnalyzer.RfEvent>?) {
        ScanningServiceState.rfStatus.value = null
        events?.let { ScanningServiceState.rfEvents.value = it }
    }

    fun ultrasonic(events: List<UltrasonicDetector.UltrasonicEvent>?) {
        ScanningServiceState.ultrasonicStatus.value = null
        events?.let { ScanningServiceState.ultrasonicEvents.value = it }
    }

    fun gnss(events: List<GnssSatelliteMonitor.GnssEvent>?) {
        ScanningServiceState.gnssStatus.value = null
        ScanningServiceState.gnssSatellites.value = emptyList()
        ScanningServiceState.gnssMeasurements.value = null
        ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.Idle
        events?.let { ScanningServiceState.gnssEvents.value = it }
    }
}
