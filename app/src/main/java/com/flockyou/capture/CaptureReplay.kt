package com.flockyou.capture

import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.detection.handler.BleDetectionContext
import com.flockyou.detection.handler.WifiDetectionContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Receiver of replayed events. The `:scanning` service implements it on top of the real
 * detection handlers (ServiceCaptureHooks.kt); the JVM regression harness implements it on
 * top of the handlers' pure entry points.
 */
interface CaptureReplaySink {
    suspend fun onBle(event: CaptureEvent.Ble, advertisingRate: Float)
    suspend fun onWifi(event: CaptureEvent.Wifi)
    suspend fun onCell(event: CaptureEvent.Cell)
    suspend fun onLocation(event: CaptureEvent.Location)

    /** Called after each event (replayed or not) with the number of events done so far. */
    suspend fun onProgress(done: Int, total: Int) {}
}

/**
 * Feeds a capture to a [CaptureReplaySink] in recorded order, waiting the recorded interval
 * between events divided by the speed factor.
 *
 * GNSS and ultrasonic events are diagnostic records only and are skipped.
 */
object CaptureReplayer {

    /** Speed value meaning "no waiting at all". */
    const val SPEED_MAX = 0f

    /** A gap longer than this in the recording is shortened to it (after scaling it is at most this). */
    const val MAX_WAIT_MS = 30_000L

    data class Result(val replayed: Int, val skipped: Int)

    /**
     * @param speed 1 = real time, 5 = five times faster, [SPEED_MAX] (or anything <= 0) = no waits
     */
    suspend fun replay(
        events: List<CaptureEvent>,
        sink: CaptureReplaySink,
        speed: Float = 1f
    ): Result {
        val rates = CaptureRateTracker()
        var lastT = events.firstOrNull()?.t ?: 0L
        var replayed = 0
        var skipped = 0
        events.forEachIndexed { index, event ->
            coroutineContext.ensureActive()
            val wait = waitMs(event.t - lastT, speed)
            if (wait > 0) delay(wait)
            lastT = event.t
            when (event) {
                is CaptureEvent.Ble -> { sink.onBle(event, rates.track(event.address, event.t)); replayed++ }
                is CaptureEvent.Wifi -> { sink.onWifi(event); replayed++ }
                is CaptureEvent.Cell -> { sink.onCell(event); replayed++ }
                is CaptureEvent.Location -> { sink.onLocation(event); replayed++ }
                is CaptureEvent.Gnss, is CaptureEvent.Ultrasonic -> skipped++
            }
            sink.onProgress(index + 1, events.size)
        }
        return Result(replayed, skipped)
    }

    /** How long to wait for a recorded gap of [gapMs] at [speed]. */
    fun waitMs(gapMs: Long, speed: Float): Long {
        if (speed <= 0f || gapMs <= 0L) return 0L
        return (gapMs / speed).toLong().coerceIn(0L, MAX_WAIT_MS)
    }
}

/**
 * Advertising rate per BLE address computed from capture time, with the same window and
 * formula as ScanningServiceState.trackPacket(). Using recorded time instead of the wall
 * clock keeps the rate (the Axon Signal spike input) correct at any replay speed.
 */
class CaptureRateTracker(private val windowMs: Long = WINDOW_MS) {
    companion object {
        /** Same as ScanningServiceState.PACKET_RATE_WINDOW_MS. */
        const val WINDOW_MS = 5_000L
        private const val MAX_TRACKED = 2_000
    }

    private val packets = HashMap<String, ArrayDeque<Long>>()

    /** Record a packet from [address] at capture time [t]; returns packets per second. */
    fun track(address: String, t: Long): Float {
        if (packets.size > MAX_TRACKED) {
            packets.entries.removeAll { (it.value.lastOrNull() ?: 0L) < t - windowMs }
        }
        val times = packets.getOrPut(address) { ArrayDeque() }
        times.addLast(t)
        while (times.isNotEmpty() && times.first() < t - windowMs) times.removeFirst()
        return if (times.size > 1) times.size.toFloat() / (windowMs / 1000f) else 0f
    }
}

/**
 * Marks detections produced by a replay as test data, the same way test mode marks its rows:
 * the repositories treat any row whose `matchedPatterns` starts with
 * [DetectionUpsertPolicy.TEST_MODE_MARKER] (bare, or as the first JSON element) as test data (never merged with a real row,
 * removed by "purge test detections").
 */
object ReplayMarker {
    /** First element of `matchedPatterns` of every replayed detection. */
    const val TAG = "[TEST_MODE,REPLAY]"

    fun isMarked(detection: Detection): Boolean = DetectionUpsertPolicy.isTestMode(detection)

    fun mark(detection: Detection): Detection {
        if (DetectionUpsertPolicy.isTestMode(detection)) return detection
        return detection.copy(matchedPatterns = markPatterns(detection.matchedPatterns))
    }

    /**
     * `matchedPatterns` is a JSON array of strings; keep it one by putting the tag in as its
     * first element. Free-form text (some monitors write a comma list) becomes a second element.
     */
    fun markPatterns(patterns: String?): String {
        val quotedTag = "\"$TAG\""
        val trimmed = patterns?.trim().orEmpty()
        return when {
            trimmed.isEmpty() || trimmed == "[]" -> "[$quotedTag]"
            trimmed.startsWith("[\"") && trimmed.endsWith("]") -> "[$quotedTag," + trimmed.substring(1)
            else -> "[$quotedTag,\"" + trimmed.replace("\\", "\\\\").replace("\"", "\\\"") + "\"]"
        }
    }
}

/** Conversions from capture events to the detection handlers' input types. */
object CaptureContexts {

    fun bleContext(
        event: CaptureEvent.Ble,
        advertisingRate: Float,
        latitude: Double?,
        longitude: Double?,
        timestamp: Long = System.currentTimeMillis()
    ): BleDetectionContext = BleDetectionContext(
        macAddress = event.address,
        deviceName = event.name,
        rssi = event.rssi,
        serviceUuids = event.serviceUuids.mapNotNull { parseUuid(it) },
        manufacturerData = event.manufacturerData,
        advertisingRate = advertisingRate,
        timestamp = timestamp,
        latitude = latitude,
        longitude = longitude,
        fastPairServiceData = event.fastPairServiceData,
        // Only an unredacted capture holds the payload the service data is read from
        serviceData16 = com.flockyou.detection.handler.BleDetectionHandler.serviceData16FromRawHex(event.rawHex),
        serviceData128 = com.flockyou.detection.handler.BleDetectionHandler.serviceData128FromRawHex(event.rawHex),
        isConnectable = event.connectable,
        advertiseFlags = com.flockyou.detection.handler.BleDetectionHandler.advertiseFlagsFromRawHex(event.rawHex)
    )

    fun wifiContext(
        ap: CaptureWifiAp,
        latitude: Double?,
        longitude: Double?,
        timestamp: Long = System.currentTimeMillis()
    ): WifiDetectionContext = WifiDetectionContext(
        ssid = ap.ssid,
        bssid = ap.bssid,
        rssi = ap.level,
        frequency = ap.frequency,
        channel = frequencyToChannel(ap.frequency),
        capabilities = ap.capabilities,
        isHidden = ap.hidden || ap.ssid.isEmpty(),
        timestamp = timestamp,
        latitude = latitude,
        longitude = longitude
    )

    private fun parseUuid(value: String): UUID? = try {
        UUID.fromString(value)
    } catch (e: IllegalArgumentException) {
        null
    }

    /** WiFi channel number for a centre frequency in MHz (2.4 / 5 / 6 GHz), 0 if unknown. */
    fun frequencyToChannel(frequencyMhz: Int): Int = when (frequencyMhz) {
        2484 -> 14
        in 2412..2472 -> (frequencyMhz - 2407) / 5
        in 5160..5885 -> (frequencyMhz - 5000) / 5
        in 5955..7115 -> (frequencyMhz - 5950) / 5
        else -> 0
    }
}
