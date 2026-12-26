package com.flockyou.service

import android.os.PowerManager
import com.flockyou.BuildConfig
import com.flockyou.data.quietedTrackerTypes
import com.flockyou.detection.framework.DeviceMotionMonitor
import com.flockyou.detection.framework.DistinctPlaces
import com.flockyou.monitoring.diagnosticLines
import java.io.PrintWriter

/**
 * Diagnostics of the scanning process for
 * `adb shell dumpsys activity service com.flockyou/.service.ScanningService`.
 *
 * The platform only lets callers holding android.permission.DUMP (the shell, system) run a
 * service dump, and the text goes to that caller's file descriptor: nothing leaves the
 * device. It still carries no coordinates, addresses, names or identifiers of anything
 * detected: places are given as distances from a device's first place.
 */
internal fun ScanningService.writeDiagnostics(pw: PrintWriter) {
    val now = System.currentTimeMillis()
    fun ago(t: Long?): String = when {
        t == null -> "unknown"
        t <= 0L -> "never"
        else -> "${(now - t) / 1000}s ago"
    }
    fun section(title: String, body: () -> Unit) {
        pw.println()
        pw.println("== $title ==")
        try { body() } catch (e: Exception) { pw.println("(failed: ${e.javaClass.simpleName}: ${e.message})") }
    }

    pw.println("Flock You scanning service diagnostics")
    section("Build") {
        pw.println("version=${BuildConfig.VERSION_NAME} oemBuild=${BuildConfig.IS_OEM_BUILD} debug=${BuildConfig.DEBUG}")
        pw.println("privilegeMode=${scannerModeHelper.privilegeMode.javaClass.simpleName}")
    }
    section("Service") {
        pw.println("scanning=${ScanningServiceState.isScanning.value} enabledFlag=${BootReceiver.isServiceEnabled(this)}")
        pw.println("ble=${ScanningServiceState.bleStatus.value} wifi=${ScanningServiceState.wifiStatus.value}")
        pw.println("location=${ScanningServiceState.locationStatus.value} cellular=${ScanningServiceState.cellularStatus.value}")
        pw.println("satellite=${ScanningServiceState.satelliteStatus.value}")
        pw.println("detections=${ScanningServiceState.detectionCount.value} batteryMode=${ScanningServiceState.currentBatteryMode.value.id}")
        pw.println(ServiceRestartReceiver.diagnostics(this, now))
    }
    section("Power") {
        val pm = getSystemService(PowerManager::class.java)
        pw.println("batterySaver=${pm.isPowerSaveMode} deviceIdle=${pm.isDeviceIdleMode} " +
            "ignoringBatteryOptimizations=${pm.isIgnoringBatteryOptimizations(packageName)}")
    }
    section("Raw WiFi capture (monitor mode)") {
        val scanner = wifiMonitorScanner
        if (scanner == null) {
            pw.println("not started since the service started")
        } else {
            val s = scanner.stats.snapshot(now)
            pw.println("state=${scanner.state.value.javaClass.simpleName} running=${scanner.isRunning} sessions=${s.sessions}")
            pw.println("request: dwellMs=${s.dwellMs} frequencies=${if (s.requestedFrequencies == 0) "daemon list" else s.requestedFrequencies.toString()} iface=${s.interfaceName}")
            pw.println("session: started=${ago(s.sessionStartMs)} frames=${s.sessionFrames} unusable=${s.sessionUnusable} " +
                "rate=${com.flockyou.scanner.monitor.MonitorCaptureStats.rateText(s.framesPerSecond)} lastFrame=${ago(s.lastFrameMs)}")
            pw.println("total frames=${s.totalFrames} lastEnd=${s.lastEnd ?: "none"}")
            pw.println("frames by MHz: " + s.framesByFrequency.entries.joinToString(" ") { "${it.key}=${it.value}" })
        }
    }
    section("Location and motion") {
        val fix = currentLocation
        pw.println("fix=" + if (fix == null) "none" else
            "provider=${fix.provider} accuracyM=${if (fix.hasAccuracy()) fix.accuracy else "unknown"} age=${ago(fix.time)}")
        pw.println("lastSignificantMotion=${ago(DeviceMotionMonitor.lastMotionAtOrNull())}")
    }
    section("GNSS checks") {
        val monitor = gnssSatelliteMonitor
        if (monitor == null) pw.println("not running") else {
            pw.println("status=${ScanningServiceState.gnssMonitorStatus.value}")
            monitor.diagnosticLines().forEach { pw.println(it) }
        }
    }
    section("Quiet trackers") {
        pw.println("quieted=${currentDetectionSettings.quietedTrackerTypes().joinToString { it.name }.ifEmpty { "none" }}")
    }
    section("Tracker following ledger") {
        val devices = bleDetectionHandler.trackerLedger.summaries()
        pw.println("devices=${devices.size} (following needs ${bleDetectionHandler.MIN_LOCATIONS_FOR_FOLLOWING} places; built-in 3, lowered or raised by the tracking slider)")
        devices.sortedByDescending { it.distinctPlaces }.take(40).forEach { d ->
            pw.println("${d.deviceKey}: addresses=${d.addresses.size} sightings=${d.sightings.size} " +
                "places=${d.distinctPlaces} firstSeen=${ago(d.firstSeen)} lastSeen=${ago(d.lastSeen)}")
            val origin = d.places.firstOrNull()
            d.places.forEach { p ->
                val distance = if (origin?.latitude != null && origin.longitude != null && p.latitude != null && p.longitude != null) {
                    DistinctPlaces.haversineMeters(origin.latitude, origin.longitude, p.latitude, p.longitude).toInt()
                } else null
                pw.println("    place at=${ago(p.timestamp)} fromFirstM=$distance accuracyM=${p.accuracyMeters} " +
                    "lastMotion=${p.lastMotionAt?.let { m -> if (m <= 0L) "never" else "${(p.timestamp - m) / 1000}s before" } ?: "unknown"}")
            }
        }
    }
}
