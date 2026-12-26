package com.flockyou.monitoring

import com.flockyou.detection.gnss.GnssClockAnalyzer
import java.util.Locale

/**
 * What the GNSS checks currently measure, for the service dump (ScanningServiceDump.kt): the
 * numbers that tell why a report was made. No coordinates; positions only as distances.
 */
internal fun GnssSatelliteMonitor.diagnosticLines(nowMs: Long = clock()): List<String> = synchronized(lock) {
    buildList {
        val steps = clockAnalyzer.stepsWithin(nowMs, GnssClockAnalyzer.STEP_RETENTION_MS)
        add(
            "clock: rateNsPerS=" +
                (clockAnalyzer.rateNsPerSecond()?.let { String.format(Locale.US, "%.0f", it) } ?: "unknown") +
                " rateChanges=${clockAnalyzer.rateChanges} thresholdNs=${clockAnalyzer.jumpThresholdNs}" +
                " steps5min=${steps.size} largestNs=${clockAnalyzer.maxStepNs()}"
        )
        val state = _gnssStatus.value?.detectorState
        if (state == null) {
            add("no satellite frame yet")
        } else {
            fun rows(name: String, values: Map<String, String>) {
                if (values.isNotEmpty()) add("$name: " + values.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            rows("spoofing", state.spoofing)
            rows("interference", state.interference)
            rows("position", state.positionCrossCheck)
            rows("raw", state.rawMeasurements)
            rows("dual band", state.dualBand)
            rows("barometer", state.barometer)
            rows("pending", state.pendingConfirmations.mapValues { it.value.toString() })
        }
        val reports = detectedAnomalies.groupingBy { "${it.type.name} ${it.severity.name}" }.eachCount()
        add("reports kept: " + if (reports.isEmpty()) "none" else reports.entries.joinToString { "${it.key} x${it.value}" })
    }
}
