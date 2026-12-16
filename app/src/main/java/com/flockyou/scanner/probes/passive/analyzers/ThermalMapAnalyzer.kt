package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.detection.tpms.TpmsFrameParser
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import java.util.Locale
import kotlin.math.abs

/**
 * `thermal_map`: lists temperature sensors and their latest / lowest / highest reading.
 *
 * Text format (passive-probes contract, "Decoder text formats", custom weather sensors):
 * ```
 * <ProtocolName>
 * Id:<hex>
 * Ch:<n>
 * Temp:<signed, one decimal>C
 * Hum:<n>%        (omitted if the sensor has none)
 * Batt:<0|1>      (1 = ok)
 * ```
 * Only `Temp` is required. A sensor is keyed by protocol + Id + channel; a frame without an
 * Id is keyed by protocol + channel. Frames the firmware classed as tyre sensors are left
 * out (they also carry a temperature).
 *
 * A sensor gets a hit when it is first heard, when its temperature moved by
 * [temperatureStepC] since its last hit, when it crosses the hot-spot threshold, and
 * otherwise every [refreshIntervalMs].
 */
class ThermalMapAnalyzer(
    private val hotSpotC: Double = HOT_SPOT_C,
    private val hotSpotClearC: Double = hotSpotC - HOT_SPOT_HYSTERESIS_C,
    private val temperatureStepC: Double = TEMPERATURE_STEP_C,
    private val refreshIntervalMs: Long = REFRESH_INTERVAL_MS
) : PassiveProbeAnalyzer {

    private class Sensor(first: Double) {
        var frames = 0
        var min = first
        var max = first
        var reported = first
        var lastHitMs = 0L
        var hot = false
    }

    private val sensors = BoundedMap<String, Sensor>(MAX_SENSORS)

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.SubGhzDecoded) return emptyList()
        val frame = message.frame
        if (frame.protocolId == TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS) return emptyList()

        val fields = DecoderText.fields(frame.text)
        val temperature = parseTemperatureC(fields["temp"] ?: fields["temperature"]) ?: return emptyList()
        val protocol = DecoderText.displayName(frame).ifEmpty { "Sensor" }
        val id = fields["id"]?.removePrefix("0x")?.removePrefix("0X")
            ?.takeIf { HEX_ID.matches(it) }?.uppercase(Locale.ROOT)
        val channel = DecoderText.leadingDecimal(fields["ch"] ?: fields["channel"])
        val humidity = DecoderText.leadingDecimal(fields["hum"] ?: fields["humidity"])?.takeIf { it in 0..100 }
        val batteryOk = when (fields["batt"] ?: fields["battery"]) {
            "1" -> true
            "0" -> false
            else -> null
        }

        val key = listOf(protocol, id ?: "?", channel?.toString() ?: "?").joinToString("/")
        val known = sensors[key]
        val sensor = known ?: Sensor(temperature).also { sensors[key] = it }
        sensor.frames++
        if (temperature < sensor.min) sensor.min = temperature
        if (temperature > sensor.max) sensor.max = temperature

        val wasHot = sensor.hot
        // Hysteresis: hot from hotSpotC upwards, normal again only below hotSpotClearC
        sensor.hot = if (wasHot) temperature >= hotSpotClearC else temperature >= hotSpotC
        val becameHot = sensor.hot && !wasHot
        val cooledDown = wasHot && !sensor.hot

        val due = known == null || becameHot || cooledDown ||
            abs(temperature - sensor.reported) >= temperatureStepC ||
            timestampMs - sensor.lastHitMs >= refreshIntervalMs
        if (!due) return emptyList()
        sensor.reported = temperature
        sensor.lastHitMs = timestampMs

        val name = buildString {
            append(protocol)
            if (id != null) append(' ').append(id)
            if (channel != null) append(" ch ").append(channel)
        }
        val parts = ArrayList<String>()
        parts += "${formatOneDecimal(temperature)} °C " +
            "(lowest ${formatOneDecimal(sensor.min)}, highest ${formatOneDecimal(sensor.max)} this session)"
        humidity?.let { parts += "humidity $it %" }
        batteryOk?.let { parts += if (it) "battery ok" else "battery low" }
        if (sensor.hot) parts += "at or above the ${formatOneDecimal(hotSpotC)} °C hot-spot mark"
        if (cooledDown) parts += "back below the hot-spot mark"
        parts += if (sensor.frames == 1) "first frame" else "${sensor.frames} frames"

        return listOf(
            PassiveProbeHit(
                probeId = PROBE_ID,
                timestampMs = timestampMs,
                title = if (sensor.hot) "Hot spot: $name" else name,
                detail = parts.joinToString(" · "),
                identifier = key,
                frequencyHz = frame.frequency.takeIf { it > 0 },
                rssi = frame.rssi
            )
        )
    }

    override fun reset() = sensors.clear()

    private fun parseTemperatureC(value: String?): Double? {
        val match = TEMPERATURE.matchEntire(value ?: return null) ?: return null
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val celsius = if (match.groupValues[2].equals("f", ignoreCase = true)) (number - 32.0) * 5.0 / 9.0 else number
        // Outside what an air-temperature sensor can report: a damaged frame
        return celsius.takeIf { it in MIN_PLAUSIBLE_C..MAX_PLAUSIBLE_C }
    }

    companion object {
        const val PROBE_ID = "thermal_map"

        /**
         * A reading at or above this is marked "hot spot". This is the app's own mark, not a
         * standard: 35 °C is clearly above any room that is cooled or lived in, so in a
         * server room or a plant room it points at failed cooling or a sensor next to an
         * exhaust, while an outdoor sensor on a summer day can reach it too (the hit only
         * says the reading is at or above the mark). Change it here or pass another value.
         */
        const val HOT_SPOT_C = 35.0

        /** A hot sensor is normal again only this far below the mark, so it cannot flicker. */
        const val HOT_SPOT_HYSTERESIS_C = 1.0

        /** A change since the sensor's last hit that is worth a new one. */
        const val TEMPERATURE_STEP_C = 0.5

        /**
         * A steady sensor is listed again after this long. Such sensors send every half
         * minute to a minute; five minutes shows it is still there with a dozen hits an hour.
         */
        const val REFRESH_INTERVAL_MS = 5 * 60_000L

        private const val MIN_PLAUSIBLE_C = -60.0
        private const val MAX_PLAUSIBLE_C = 125.0
        private const val MAX_SENSORS = 500
        private val HEX_ID = Regex("[0-9A-Fa-f]{1,16}")
        private val TEMPERATURE = Regex("([+-]?\\d{1,3}(?:[.,]\\d{1,2})?)\\s*°?\\s*([CcFf])?")
    }
}
