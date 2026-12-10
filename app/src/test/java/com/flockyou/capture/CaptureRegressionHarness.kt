package com.flockyou.capture

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.handler.BleDetectionHandler
import com.flockyou.detection.handler.WifiDetectionHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking

/**
 * JVM regression harness: runs a scan capture through the production BLE and WiFi detection
 * handlers without a device, so a threshold or pattern change can be checked against
 * recorded sessions in CI.
 *
 * What runs: `BleDetectionHandler.handleDetection` (spam, advertising-rate spike, Raven, name,
 * service UUID, OUI and tracker checks) and `WifiDetectionHandler.handlePatternMatching`
 * (SSID and OUI checks), with the handlers' default configuration and thresholds.
 * What does not: the rogue-AP monitor and cellular analysis (they need platform objects),
 * settings gates, deduplication and storage. Use the in-app replay for those.
 *
 * Usage:
 * ```
 * val result = CaptureRegressionHarness.runFixture("capture-fixtures/street-corner.fycap.jsonl")
 * assertEquals(setOf(DeviceType.FLOCK_SAFETY_CAMERA), result.deviceTypes(DetectionProtocol.WIFI))
 * ```
 * Fixtures live in `app/src/test/resources/capture-fixtures/` (plain or gzip JSONL; redacted captures
 * exported from the app can be dropped in as they are).
 */
object CaptureRegressionHarness {

    data class Result(
        val capture: CaptureCodec.Capture,
        val detections: List<Detection>
    ) {
        val deviceTypes: Set<DeviceType> get() = detections.map { it.deviceType }.toSet()

        fun deviceTypes(protocol: DetectionProtocol): Set<DeviceType> =
            detections.filter { it.protocol == protocol }.map { it.deviceType }.toSet()

        /** Device types detected for one address (BLE MAC or WiFi BSSID). */
        fun deviceTypesFor(address: String): Set<DeviceType> =
            detections.filter { it.macAddress.equals(address, ignoreCase = true) }.map { it.deviceType }.toSet()
    }

    fun loadFixture(resourcePath: String): CaptureCodec.Capture {
        val stream = javaClass.classLoader?.getResourceAsStream(resourcePath)
            ?: throw IllegalArgumentException("Capture fixture not found on the test classpath: $resourcePath")
        return CaptureCodec.read(stream)
    }

    fun runFixture(resourcePath: String): Result = run(loadFixture(resourcePath))

    /** Replay [capture] at full speed through freshly created handlers. */
    fun run(capture: CaptureCodec.Capture): Result = withAndroidLog {
        val context = mockk<Context>(relaxed = true)
        val ble = BleDetectionHandler(context)
        val wifi = WifiDetectionHandler(context)
        val detections = ArrayList<Detection>()

        val sink = object : CaptureReplaySink {
            var latitude: Double? = null
            var longitude: Double? = null

            override suspend fun onBle(event: CaptureEvent.Ble, advertisingRate: Float) {
                val context = CaptureContexts.bleContext(event, advertisingRate, latitude, longitude)
                ble.handleDetection(context)?.let { detections.add(it.detection) }
            }

            override suspend fun onWifi(event: CaptureEvent.Wifi) {
                for (ap in event.accessPoints) {
                    wifi.handlePatternMatching(
                        CaptureContexts.wifiContext(ap, latitude, longitude),
                        event.accessPoints.size
                    )?.let { detections.add(it.detection) }
                }
            }

            override suspend fun onCell(event: CaptureEvent.Cell) = Unit

            override suspend fun onLocation(event: CaptureEvent.Location) {
                latitude = event.latitude
                longitude = event.longitude
            }
        }
        runBlocking { CaptureReplayer.replay(capture.events, sink, CaptureReplayer.SPEED_MAX) }
        Result(capture, detections)
    }

    /** android.util.Log is a throwing stub in JVM unit tests; make it a no-op for [block]. */
    fun <T> withAndroidLog(block: () -> T): T {
        mockkStatic(Log::class)
        try {
            every { Log.v(any(), any()) } returns 0
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.w(any(), any<String>(), any()) } returns 0
            every { Log.w(any(), any<Throwable>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0
            return block()
        } finally {
            unmockkStatic(Log::class)
        }
    }
}
