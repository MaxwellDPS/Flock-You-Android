package com.flockyou.detection.tpms

/** What a TPMS frame says about its sensor. */
data class TpmsReading(
    /** 8 upper-case hex digits. */
    val sensorId: String,
    val protocol: String,
    val pressureKpa: Double?,
    val temperatureC: Double?
)

/**
 * Reads a TPMS sensor out of a decoded Sub-GHz frame from the Flipper.
 *
 * What arrives is the decoder's name and the text the firmware's protocol decoder printed
 * for the frame (`subghz_protocol_decoder_base_get_string()`, passed through unchanged by
 * the Flock Bridge app). There is no binary TPMS structure on the wire, and the text layout
 * belongs to whichever decoder the installed firmware has, so this parser looks for labelled
 * fields instead of fixed positions:
 *
 *  - `Id:0x1A2B3C4D` (or `ID: 1A2B3C4D`): the sensor ID, 6-8 hex digits;
 *  - a pressure with its unit, either order: `Bar:2.3`, `PSI: 33`, `230 kPa`;
 *  - `Temp:21 C` / `Temperature: 70 F`.
 *
 * A frame is taken as TPMS when the firmware classed it so (protocol ID
 * [FLIPPER_PROTOCOL_ID_TPMS]), when the decoder name says so ("TPMS", or "Schrader", a
 * manufacturer of tyre sensors only), or when it carries both an ID and a tyre pressure,
 * which weather and utility sensors do not. A frame without a readable ID is dropped:
 * there is nothing to track.
 *
 * The Flipper firmware's own Sub-GHz registry has no TPMS decoder. Flock Bridge adds two
 * (Ford and Toyota PMV-C210, `flipper_app/flock_bridge/scanners/subghz/protocols/
 * tpms_codec.c`), whose text is, lines separated by LF and the `Temp` line only when the
 * frame carries a temperature:
 * ```
 * TPMS-Ford\nId:45BB320F\nkPa:182.7\nTemp:19C\nFlags:46
 * ```
 * The other layouts above are accepted for firmware builds with other decoders; they could
 * not be checked against any source.
 */
object TpmsFrameParser {

    /** `SubGhzProtoTPMS` in flipper_app/flock_bridge/scanners/subghz/subghz_scanner.h. */
    const val FLIPPER_PROTOCOL_ID_TPMS = 15

    private val NAME_HINT = Regex("(?i)tpms|schrader")
    private val ID_FIELD = Regex("(?i)(?<![a-z0-9])id\\s*[:=]\\s*(?:0x)?([0-9a-f]{6,8})(?![0-9a-f])")
    private val PRESSURE_LABEL_FIRST = Regex("(?i)(?<![a-z])(bar|psi|kpa)\\s*[:=]\\s*(-?\\d+(?:[.,]\\d+)?)")
    private val PRESSURE_VALUE_FIRST = Regex("(?i)(-?\\d+(?:[.,]\\d+)?)\\s*(bar|psi|kpa)(?![a-z])")
    private val TEMPERATURE = Regex("(?i)(?<![a-z])temp(?:erature)?\\s*[:=]\\s*(-?\\d+(?:[.,]\\d+)?)\\s*°?\\s*([cf])?(?![a-z])")

    private const val KPA_PER_BAR = 100.0
    private const val KPA_PER_PSI = 6.894757

    fun parse(protocolId: Int, protocolName: String, text: String): TpmsReading? {
        val idDigits = ID_FIELD.find(text)?.groupValues?.get(1) ?: return null
        val idValue = idDigits.toLongOrNull(16) ?: return null
        // All-zero and all-one IDs are decoder noise, not sensors
        if (idValue == 0L || idValue == 0xFFFFFFFFL) return null

        val pressureKpa = parsePressureKpa(text)
        val isTpms = protocolId == FLIPPER_PROTOCOL_ID_TPMS ||
            NAME_HINT.containsMatchIn(protocolName) ||
            pressureKpa != null
        if (!isTpms) return null

        return TpmsReading(
            sensorId = "%08X".format(idValue),
            protocol = protocolName.trim().ifEmpty { "TPMS" },
            pressureKpa = pressureKpa,
            temperatureC = parseTemperatureC(text)
        )
    }

    private fun parsePressureKpa(text: String): Double? {
        val (value, unit) = PRESSURE_LABEL_FIRST.find(text)?.let { it.groupValues[2] to it.groupValues[1] }
            ?: PRESSURE_VALUE_FIRST.find(text)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: return null
        val number = value.replace(',', '.').toDoubleOrNull() ?: return null
        val kpa = when (unit.lowercase()) {
            "bar" -> number * KPA_PER_BAR
            "psi" -> number * KPA_PER_PSI
            else -> number
        }
        // Outside what a road tyre holds (up to ~9 bar on heavy trucks): not a tyre pressure
        return kpa.takeIf { it in 0.0..1200.0 }
    }

    private fun parseTemperatureC(text: String): Double? {
        val match = TEMPERATURE.find(text) ?: return null
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val celsius = if (match.groupValues[2].equals("f", ignoreCase = true)) (number - 32.0) * 5.0 / 9.0 else number
        return celsius.takeIf { it in -60.0..200.0 }
    }
}
