package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.detection.tpms.TpmsFrameParser
import com.flockyou.detection.tpms.TpmsReading
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * `tpms_listener`: lists the tyre pressure sensors heard while the TPMS listener profile runs.
 *
 * Frames are read with [TpmsFrameParser], the same parser the vehicle-tail detection
 * (`TpmsMonitor`, in the scanning service) uses; nothing of that detection is touched here,
 * this analyzer only reads the frames a second time in the UI process.
 *
 * Only `SubGhzDecoded` frames are used. The `SubGhzScanResult` the firmware sends for the
 * same frame carries no sensor ID, so it adds nothing.
 *
 * A sensor sends each reading as a burst of identical frames, so a sensor gets a new hit
 * only when its reading changed by a visible step or [repeatIntervalMs] passed.
 */
class TpmsListenerAnalyzer(
    private val highPressurePsi: Double = HIGH_PRESSURE_PSI,
    private val repeatIntervalMs: Long = REPEAT_INTERVAL_MS
) : PassiveProbeAnalyzer {

    private class Sensor {
        var frames = 0
        var lastHitMs = 0L
        var reportedPressureKpa: Double? = null
        var reportedTemperatureC: Double? = null
    }

    private val sensors = BoundedMap<String, Sensor>(MAX_SENSORS)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzDecoded) return emptyList()
        val frame = message.frame
        val reading = TpmsFrameParser.parse(frame.protocolId, frame.protocolName, frame.text)
            ?: return emptyList()

        val known = sensors[reading.sensorId]
        val sensor = known ?: Sensor().also { sensors[reading.sensorId] = it }
        sensor.frames++
        if (known != null && !changed(sensor, reading) && timestampMs - sensor.lastHitMs < repeatIntervalMs) {
            return emptyList()
        }
        sensor.lastHitMs = timestampMs
        sensor.reportedPressureKpa = reading.pressureKpa ?: sensor.reportedPressureKpa
        sensor.reportedTemperatureC = reading.temperatureC ?: sensor.reportedTemperatureC

        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = "Tyre sensor ${reading.sensorId}",
                detail = describe(reading, sensor.frames),
                identifier = reading.sensorId,
                frequencyHz = frame.frequency.takeIf { it > 0 },
                rssi = frame.rssi
            )
        )
    }

    override fun reset() = sensors.clear()

    private fun changed(sensor: Sensor, reading: TpmsReading): Boolean {
        val pressure = reading.pressureKpa
        val temperature = reading.temperatureC
        val reportedPressure = sensor.reportedPressureKpa
        val reportedTemperature = sensor.reportedTemperatureC
        return (pressure != null && (reportedPressure == null || abs(pressure - reportedPressure) >= PRESSURE_STEP_KPA)) ||
            (temperature != null && (reportedTemperature == null || abs(temperature - reportedTemperature) >= TEMPERATURE_STEP_C))
    }

    private fun describe(reading: TpmsReading, frames: Int): String {
        val parts = ArrayList<String>()
        parts += reading.protocol
        val kpa = reading.pressureKpa
        if (kpa != null) {
            val psi = kpa / KPA_PER_PSI
            parts += "${kpa.roundToInt()} kPa (${formatOneDecimal(psi)} PSI)"
            // Neutral on purpose: the reading is high, what vehicle it is on is not known
            if (psi > highPressurePsi + PSI_EPSILON) parts += "high pressure (above ${highPressurePsi.roundToInt()} PSI)"
        } else {
            parts += "no pressure in this frame"
        }
        reading.temperatureC?.let { parts += "${formatOneDecimal(it)} °C" }
        parts += if (frames == 1) "first frame" else "$frames frames"
        return parts.joinToString(" · ")
    }

    companion object {
        const val PROBE_ID = "tpms_listener"

        /**
         * The catalog row's ">40 PSI" mark (`ProbeCatalog.TPMS_LISTENER`). Passenger cars are
         * usually inflated below it, but so many ordinary vehicles (vans, pickups, trailers,
         * a car loaded for a trip) are above it that it is shown as a plain "high pressure"
         * note and never as a statement about the vehicle.
         */
        const val HIGH_PRESSURE_PSI = 40.0

        /**
         * A sensor with an unchanged reading is listed again after this long. Sensors repeat
         * a reading as a burst of frames and, while driving, send about once a minute; half a
         * minute keeps one hit per burst and still shows that the sensor stays in range.
         */
        const val REPEAT_INTERVAL_MS = 30_000L

        /** A pressure change worth a new hit: 5 kPa (0.7 PSI), above sensor resolution noise. */
        const val PRESSURE_STEP_KPA = 5.0

        /** A temperature change worth a new hit; sensors report whole degrees. */
        const val TEMPERATURE_STEP_C = 2.0

        /** Definition of the pound per square inch, as in [TpmsFrameParser]. */
        private const val KPA_PER_PSI = 6.894757

        /** Below the displayed resolution; keeps a reading of exactly the mark from counting as above it. */
        private const val PSI_EPSILON = 0.005

        private const val MAX_SENSORS = 500
    }
}
