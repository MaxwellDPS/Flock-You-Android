package com.flockyou.benchmark

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import kotlin.math.cos

/**
 * Deterministic synthetic detections for the Macrobenchmarks (BENCHMARK-ONLY source set).
 *
 * Every row is clearly synthetic: id prefix [ID_PREFIX], device names prefixed "Benchmark",
 * locally administered MAC addresses (02:...), and "[TEST_MODE]" in matchedPatterns, the marker
 * test-mode detections use (see TestModeOrchestrator). Positions are spread over roughly
 * +/- [SPREAD_METERS] around a fixed point so the map shows a few hundred markers.
 */
internal object BenchmarkSeedData {

    const val COUNT = 300
    const val ID_PREFIX = "benchmark-seed-"

    // Fixed reference point (downtown Seattle); not tied to any real detection.
    private const val CENTER_LAT = 47.6062
    private const val CENTER_LON = -122.3321
    private const val SPREAD_METERS = 3_000.0
    private const val METERS_PER_DEG_LAT = 111_320.0

    private data class Template(
        val protocol: DetectionProtocol,
        val method: DetectionMethod,
        val deviceType: DeviceType,
        val source: DetectionSource,
        val name: String,
        val hasMac: Boolean,
        val ssid: String? = null,
        val serviceUuids: String? = null,
        val manufacturer: String? = null
    )

    private val templates = listOf(
        Template(DetectionProtocol.WIFI, DetectionMethod.SSID_PATTERN, DeviceType.FLOCK_SAFETY_CAMERA,
            DetectionSource.NATIVE_WIFI, "Flock camera", hasMac = true, ssid = "Flock-BENCH", manufacturer = "Benchmark Wi-Fi"),
        Template(DetectionProtocol.BLUETOOTH_LE, DetectionMethod.BLE_DEVICE_NAME, DeviceType.AIRTAG,
            DetectionSource.NATIVE_BLE, "AirTag", hasMac = true, manufacturer = "Benchmark BLE"),
        Template(DetectionProtocol.BLUETOOTH_LE, DetectionMethod.BLE_SERVICE_UUID, DeviceType.BODY_CAMERA,
            DetectionSource.NATIVE_BLE, "Body camera", hasMac = true,
            serviceUuids = "0000180a-0000-1000-8000-00805f9b34fb,0000180f-0000-1000-8000-00805f9b34fb"),
        Template(DetectionProtocol.CELLULAR, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DeviceType.STINGRAY_IMSI,
            DetectionSource.CELLULAR, "Cell site simulator", hasMac = false),
        Template(DetectionProtocol.GNSS, DetectionMethod.GNSS_SPOOFING, DeviceType.GNSS_SPOOFER,
            DetectionSource.GNSS, "GNSS spoofer", hasMac = false),
        Template(DetectionProtocol.AUDIO, DetectionMethod.ULTRASONIC_TRACKING_BEACON, DeviceType.ULTRASONIC_BEACON,
            DetectionSource.AUDIO, "Ultrasonic beacon", hasMac = false),
        Template(DetectionProtocol.RF, DetectionMethod.RF_JAMMER, DeviceType.RF_JAMMER,
            DetectionSource.FLIPPER_SUBGHZ, "RF jammer", hasMac = false),
        Template(DetectionProtocol.RF, DetectionMethod.RF_DRONE, DeviceType.DRONE,
            DetectionSource.NATIVE_WIFI, "Drone", hasMac = true),
        Template(DetectionProtocol.SATELLITE, DetectionMethod.SAT_UNEXPECTED_CONNECTION, DeviceType.SATELLITE_NTN,
            DetectionSource.UNKNOWN, "Satellite NTN", hasMac = false),
        Template(DetectionProtocol.WIFI, DetectionMethod.WIFI_HIDDEN_CAMERA, DeviceType.HIDDEN_CAMERA,
            DetectionSource.NATIVE_WIFI, "Hidden camera", hasMac = true, ssid = "IPCAM-BENCH"),
        Template(DetectionProtocol.WIFI, DetectionMethod.SSID_PATTERN, DeviceType.WIFI_PINEAPPLE,
            DetectionSource.NATIVE_WIFI, "WiFi Pineapple", hasMac = true, ssid = "Pineapple-BENCH")
    )

    // Declaration order is CRITICAL..INFO; the base score sits inside each level's band
    // (ThreatScoring.reconcile aligns it on insert anyway).
    private val levels = listOf(
        ThreatLevel.CRITICAL to 95,
        ThreatLevel.HIGH to 80,
        ThreatLevel.MEDIUM to 60,
        ThreatLevel.LOW to 40,
        ThreatLevel.INFO to 15
    )

    fun idFor(index: Int): String = ID_PREFIX + index.toString().padStart(3, '0')

    fun build(nowMillis: Long): List<Detection> = (0 until COUNT).map { i -> row(i, nowMillis) }

    private fun row(i: Int, nowMillis: Long): Detection {
        val t = templates[i % templates.size]
        val (level, score) = levels[(i / templates.size) % levels.size]
        val rssi = -35 - (i * 7) % 60
        // Deterministic pseudo-random spread (no java.util.Random seed drift across versions)
        val dx = unit(i * 2 + 1) * SPREAD_METERS
        val dy = unit(i * 2 + 2) * SPREAD_METERS
        val lat = CENTER_LAT + dy / METERS_PER_DEG_LAT
        val lon = CENTER_LON + dx / (METERS_PER_DEG_LAT * cos(Math.toRadians(CENTER_LAT)))
        // Newest first, one row every 2 minutes over the last ~10 hours
        val seen = nowMillis - i * 120_000L
        return Detection(
            id = idFor(i),
            timestamp = seen - 60_000L * (i % 5),
            protocol = t.protocol,
            detectionMethod = t.method,
            deviceType = t.deviceType,
            deviceName = "Benchmark ${t.name} #$i",
            macAddress = if (t.hasMac) mac(i) else null,
            ssid = t.ssid?.let { "$it-$i" },
            rssi = rssi,
            signalStrength = if (t.hasMac) rssiToSignalStrength(rssi) else SignalStrength.UNKNOWN,
            latitude = lat,
            longitude = lon,
            threatLevel = level,
            threatScore = score,
            manufacturer = t.manufacturer,
            serviceUuids = t.serviceUuids,
            matchedPatterns = "[TEST_MODE] benchmark seed",
            rawData = if (t.hasMac) "0201061AFF4C00%04X".format(i) else null,
            seenCount = 1 + i % 9,
            lastSeenTimestamp = seen,
            detectionSource = t.source
        )
    }

    /** Locally administered unicast MAC (02:...), unique per index. */
    private fun mac(i: Int): String =
        "02:BE:4E:%02X:%02X:%02X".format((i shr 16) and 0xFF, (i shr 8) and 0xFF, i and 0xFF)

    /** Deterministic value in [-1, 1) from an integer (64-bit mix, splitmix64 finaliser). */
    private fun unit(seed: Int): Double {
        var z = seed.toLong() * -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        return ((z ushr 11).toDouble() / (1L shl 53).toDouble()) * 2.0 - 1.0
    }
}
