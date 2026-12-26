package com.flockyou.data.model

/**
 * Names of roadside speed displays and traffic sensors, from the makers' manuals
 * ([DetectionPattern.sourceUrl]). None was checked against a real device.
 *
 * LOW: this is road equipment that measures speed and counts vehicles. It takes no pictures and
 * does not identify anyone.
 *
 * Left out:
 * - Bluetooth names of Traffic Logix ("SP 600-xxxx") and Kustom Signals ("RNBT-xxxx"): both appear to
 *   use Bluetooth Classic, which this app does not scan, and RNBT is the default name of a module
 *   found in many other products.
 * - Stalker and TraffiCalm: the name is a bare serial number.
 */
internal object RoadsideSignatures {

    const val SCORE = 40

    val ssidEntries: List<DetectionPattern> = listOf(
        // "RS-xxxxxx (the 'x' sequence is the 6 digit serial number of your sign)"
        DetectionPattern(
            type = PatternType.SSID_REGEX,
            pattern = "(?i)^rs-[0-9]{6}$",
            deviceType = DeviceType.TRAFFIC_SENSOR,
            manufacturer = "Radarsign",
            threatScore = SCORE,
            description = "Name form of a Radarsign speed display",
            sourceUrl = "https://www.radarsign.com/wp-content/uploads/2024/03/Radarsign-Operation-Manual-All-Models_MN0040-v24.01.pdf"
        )
    )

    val bleNameEntries: List<DetectionPattern> = listOf(
        // "advertise it's Bluetooth name as SpeedCheckXXXXX by default"
        DetectionPattern(
            type = PatternType.BLE_NAME_REGEX,
            pattern = "(?i)^speedcheck-?[0-9a-z]{5,6}$",
            deviceType = DeviceType.TRAFFIC_SENSOR,
            manufacturer = "Carmanah",
            threatScore = SCORE,
            description = "Carmanah SpeedCheck speed display by Bluetooth name",
            sourceUrl = "https://support.carmanah.com/connecting-to-speedcheck-15-18"
        )
    )
}
