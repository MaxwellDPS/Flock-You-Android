package com.flockyou.service

import android.os.Bundle
import androidx.compose.runtime.Immutable
import com.flockyou.detection.handler.LearnedSignature
import com.flockyou.detection.handler.LearnedSignatureCodec
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Small service-process flags the Home screen shows (advanced-data-manifest section 15c),
 * carried over IPC in [ScanningServiceIpc.MSG_SERVICE_FLAGS].
 *
 * - [microphoneForegroundRefused]: ultrasonic detection is on but the system refused the
 *   microphone foreground-service type (ScanningServiceState.microphoneForegroundRefused).
 * - [databaseAvailable]: false when the encrypted database could not be opened and the
 *   service keeps detections in memory only (ScanningServiceState.isDatabaseAvailable).
 * - [highActivityDevices]: MACs whose BLE advertising rate crossed the high-activity threshold
 *   (ScanningServiceState.highActivityDevices).
 * - [shannonDiagStatus]: Shannon modem diag session status (OEM only, Idle elsewhere). Its
 *   payload (Error code/message, PermissionDenied permission, Paused reason) survives IPC.
 * - [wifiMonitorStatus]: WiFi monitor-mode capture (OEM images with the sniffer daemon; Idle
 *   elsewhere), = ScanningServiceState.wifiMonitorStatus. Payload survives IPC as for Shannon.
 * - [espSnifferStatus]: USB sniffer boards (ScanningServiceState.espSnifferStatus): running,
 *   per-board status (at most [ServiceFlagsCodec.MAX_ESP_BOARDS]), waiting for USB permission,
 *   Zigbee/Thread device count and keys (at most [ServiceFlagsCodec.MAX_ZIGBEE_KEYS]).
 * - [sessionLearnedDevices]: devices learned in ephemeral mode. They exist only in the service's
 *   memory, so this is the only way the UI process can list and confirm them; empty otherwise.
 */
@Immutable
data class ServiceFlags(
    val microphoneForegroundRefused: Boolean = false,
    val databaseAvailable: Boolean = true,
    val highActivityDevices: List<String> = emptyList(),
    val shannonDiagStatus: SubsystemStatus = SubsystemStatus.Idle,
    val wifiMonitorStatus: SubsystemStatus = SubsystemStatus.Idle,
    val espSnifferStatus: EspSnifferStatus = EspSnifferStatus(),
    val sessionLearnedDevices: List<LearnedSignature> = emptyList()
)

/**
 * This value with the hardware fields ([ServiceFlags.espSnifferStatus],
 * [ServiceFlags.wifiMonitorStatus]) and the session's learned devices (addresses, shown only in
 * Developer) reset to their defaults.
 *
 * The sniffer status carries per-board record counters that change about once per second
 * while a board captures. Consumers that do not show hardware status (MainUiState, Home) must
 * take flags through this, so a sniffer tick does not give them a new, unequal value. Only
 * the HardwareState flow (hardwareStateFlow) reads the raw flags.
 */
fun ServiceFlags.withoutHardwareStatus(): ServiceFlags =
    if (espSnifferStatus == DEFAULT_ESP_SNIFFER_STATUS && wifiMonitorStatus == SubsystemStatus.Idle &&
        sessionLearnedDevices.isEmpty()
    ) this
    else copy(
        espSnifferStatus = DEFAULT_ESP_SNIFFER_STATUS,
        wifiMonitorStatus = SubsystemStatus.Idle,
        sessionLearnedDevices = emptyList()
    )

/**
 * [withoutHardwareStatus] of each value, emitted only when a non-hardware flag changes.
 * Use this for every serviceFlags consumer except the HardwareState flow.
 */
fun Flow<ServiceFlags>.withoutHardwareStatus(): Flow<ServiceFlags> =
    map { it.withoutHardwareStatus() }.distinctUntilChanged()

private val DEFAULT_ESP_SNIFFER_STATUS = EspSnifferStatus()

/**
 * Pure encode/decode of [ServiceFlags] to a flat key/value form a Bundle can hold.
 *
 * SubsystemStatus uses the same string form as the other subsystem statuses on the wire
 * ([SubsystemStatus.toIpcString] / [SubsystemStatus.fromIpcString]). Decoding never throws:
 * a missing or wrongly typed value gives that field's default. The sniffer status travels as
 * a JSON string built and read field by field (no reflection, so R8 cannot break it).
 */
object ServiceFlagsCodec {
    const val KEY_MIC_FOREGROUND_REFUSED = "svc_flags_mic_fgs_refused"
    const val KEY_DATABASE_AVAILABLE = "svc_flags_database_available"
    const val KEY_HIGH_ACTIVITY_DEVICES = "svc_flags_high_activity_devices"
    const val KEY_SHANNON_DIAG_STATUS = "svc_flags_shannon_diag_status"
    const val KEY_WIFI_MONITOR_STATUS = "svc_flags_wifi_monitor_status"
    const val KEY_ESP_SNIFFER_STATUS_JSON = "svc_flags_esp_sniffer_status_json"
    const val KEY_SESSION_LEARNED_JSON = "svc_flags_session_learned_json"

    /** Bound on the high-activity list so one message can never get near the binder limit. */
    const val MAX_HIGH_ACTIVITY_DEVICES = 256

    /** Bound on the sniffer boards carried (one phone has a handful of USB ports at most). */
    const val MAX_ESP_BOARDS = 16

    /** Bound on the Zigbee/Thread device keys carried. */
    const val MAX_ZIGBEE_KEYS = 256

    /** Flat form: Boolean, Boolean, ArrayList<String>, String, String, String, String. */
    fun encode(flags: ServiceFlags): Map<String, Any> = mapOf(
        KEY_MIC_FOREGROUND_REFUSED to flags.microphoneForegroundRefused,
        KEY_DATABASE_AVAILABLE to flags.databaseAvailable,
        KEY_HIGH_ACTIVITY_DEVICES to ArrayList(flags.highActivityDevices.takeLast(MAX_HIGH_ACTIVITY_DEVICES)),
        KEY_SHANNON_DIAG_STATUS to flags.shannonDiagStatus.toIpcString(),
        KEY_WIFI_MONITOR_STATUS to flags.wifiMonitorStatus.toIpcString(),
        KEY_ESP_SNIFFER_STATUS_JSON to espStatusToJson(flags.espSnifferStatus),
        KEY_SESSION_LEARNED_JSON to LearnedSignatureCodec.encode(flags.sessionLearnedDevices)
    )

    /** Decodes from any key lookup (a Bundle, a Map...). Garbage gives the defaults. */
    fun decode(lookup: (String) -> Any?): ServiceFlags {
        val defaults = ServiceFlags()
        fun value(key: String): Any? = try { lookup(key) } catch (e: Exception) { null }
        val devices = when (val raw = value(KEY_HIGH_ACTIVITY_DEVICES)) {
            is Collection<*> -> raw.filterIsInstance<String>()
            is Array<*> -> raw.filterIsInstance<String>()
            else -> defaults.highActivityDevices
        }
        fun status(key: String, default: SubsystemStatus): SubsystemStatus = (value(key) as? String)
            ?.let { runCatching { SubsystemStatus.fromIpcString(it) }.getOrNull() }
            ?: default
        val esp = (value(KEY_ESP_SNIFFER_STATUS_JSON) as? String)
            ?.let { espStatusFromJson(it) }
            ?: defaults.espSnifferStatus
        return ServiceFlags(
            microphoneForegroundRefused = value(KEY_MIC_FOREGROUND_REFUSED) as? Boolean
                ?: defaults.microphoneForegroundRefused,
            databaseAvailable = value(KEY_DATABASE_AVAILABLE) as? Boolean ?: defaults.databaseAvailable,
            highActivityDevices = devices.take(MAX_HIGH_ACTIVITY_DEVICES),
            shannonDiagStatus = status(KEY_SHANNON_DIAG_STATUS, defaults.shannonDiagStatus),
            wifiMonitorStatus = status(KEY_WIFI_MONITOR_STATUS, defaults.wifiMonitorStatus),
            espSnifferStatus = esp,
            sessionLearnedDevices = LearnedSignatureCodec.decode(value(KEY_SESSION_LEARNED_JSON) as? String)
        )
    }

    fun decode(map: Map<String, Any?>?): ServiceFlags = decode { key -> map?.get(key) }

    /** Bundle adapter for the service side. */
    fun toBundle(flags: ServiceFlags): Bundle = Bundle().apply {
        val encoded = encode(flags)
        putBoolean(KEY_MIC_FOREGROUND_REFUSED, encoded[KEY_MIC_FOREGROUND_REFUSED] as Boolean)
        putBoolean(KEY_DATABASE_AVAILABLE, encoded[KEY_DATABASE_AVAILABLE] as Boolean)
        @Suppress("UNCHECKED_CAST")
        putStringArrayList(KEY_HIGH_ACTIVITY_DEVICES, encoded[KEY_HIGH_ACTIVITY_DEVICES] as ArrayList<String>)
        putString(KEY_SHANNON_DIAG_STATUS, encoded[KEY_SHANNON_DIAG_STATUS] as String)
        putString(KEY_WIFI_MONITOR_STATUS, encoded[KEY_WIFI_MONITOR_STATUS] as String)
        putString(KEY_ESP_SNIFFER_STATUS_JSON, encoded[KEY_ESP_SNIFFER_STATUS_JSON] as String)
    }

    /** Bundle adapter for the client side. A null bundle gives the defaults. */
    fun fromBundle(bundle: Bundle?): ServiceFlags {
        if (bundle == null) return ServiceFlags()
        return decode { key ->
            if (!bundle.containsKey(key)) null
            else when (key) {
                KEY_MIC_FOREGROUND_REFUSED, KEY_DATABASE_AVAILABLE -> bundle.getBoolean(key)
                KEY_HIGH_ACTIVITY_DEVICES -> bundle.getStringArrayList(key)
                KEY_SHANNON_DIAG_STATUS, KEY_WIFI_MONITOR_STATUS, KEY_ESP_SNIFFER_STATUS_JSON ->
                    bundle.getString(key)
                else -> null
            }
        }
    }

    // ---- Sniffer status JSON ----

    private const val J_RUNNING = "running"
    private const val J_BOARDS = "boards"
    private const val J_WAITING = "waitingForPermission"
    private const val J_ZIGBEE_COUNT = "zigbeeThreadDevices"
    private const val J_ZIGBEE_KEYS = "zigbeeThreadDeviceKeys"
    private const val J_154_LISTENING = "ieee154Listening"
    private const val J_154_NEEDS_BOARD = "ieee154NeedsAnotherBoard"
    private const val J_PORT = "port"
    private const val J_CHIP = "chip"
    private const val J_FIRMWARE = "firmware"
    private const val J_DOING = "doing"
    private const val J_CAPTURING = "capturing"
    private const val J_RECEIVED = "recordsReceived"
    private const val J_DROPPED = "recordsDropped"
    private const val J_WIFI_24 = "wifiFrames24"
    private const val J_WIFI_5 = "wifiFrames5"
    private const val J_WIFI_OTHER = "wifiFramesOtherBand"
    private const val J_BLE = "bleAdverts"
    private const val J_CAPTURES_WIFI = "capturesWifi"

    /** JSON form of [status], boards and keys bounded. */
    fun espStatusToJson(status: EspSnifferStatus): String = JsonObject().apply {
        addProperty(J_RUNNING, status.running)
        add(J_BOARDS, JsonArray().apply {
            status.boards.take(MAX_ESP_BOARDS).forEach { b ->
                add(JsonObject().apply {
                    addProperty(J_PORT, b.port)
                    addProperty(J_CHIP, b.chip)
                    addProperty(J_FIRMWARE, b.firmware)
                    addProperty(J_DOING, b.doing)
                    addProperty(J_CAPTURING, b.capturing)
                    addProperty(J_RECEIVED, b.recordsReceived)
                    addProperty(J_DROPPED, b.recordsDropped)
                    addProperty(J_WIFI_24, b.wifiFrames24)
                    addProperty(J_WIFI_5, b.wifiFrames5)
                    addProperty(J_WIFI_OTHER, b.wifiFramesOtherBand)
                    addProperty(J_BLE, b.bleAdverts)
                    addProperty(J_CAPTURES_WIFI, b.capturesWifi)
                })
            }
        })
        addProperty(J_WAITING, status.waitingForPermission)
        addProperty(J_ZIGBEE_COUNT, status.zigbeeThreadDevices)
        addProperty(J_154_LISTENING, status.ieee154Listening)
        addProperty(J_154_NEEDS_BOARD, status.ieee154NeedsAnotherBoard)
        add(J_ZIGBEE_KEYS, JsonArray().apply {
            status.zigbeeThreadDeviceKeys.take(MAX_ZIGBEE_KEYS).forEach { add(it) }
        })
    }.toString()

    /**
     * Reads [espStatusToJson] output. Never throws: garbage gives null (the caller uses the
     * default), and a missing, null or wrongly typed field inside gives that field's default.
     */
    fun espStatusFromJson(json: String): EspSnifferStatus? = try {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) null else {
            val o = root.asJsonObject
            val defaults = EspSnifferStatus()
            val boards = o.arr(J_BOARDS)
                ?.mapNotNull { e -> (e as? JsonObject)?.let(::boardFromJson) }
                ?.take(MAX_ESP_BOARDS)
                ?: defaults.boards
            val keys = o.arr(J_ZIGBEE_KEYS)
                ?.mapNotNull { e -> e.str() }
                ?.take(MAX_ZIGBEE_KEYS)
                ?: defaults.zigbeeThreadDeviceKeys
            EspSnifferStatus(
                running = o.get(J_RUNNING).bool() ?: defaults.running,
                boards = boards,
                waitingForPermission = o.get(J_WAITING).bool() ?: defaults.waitingForPermission,
                zigbeeThreadDevices = o.get(J_ZIGBEE_COUNT).num()?.toInt() ?: defaults.zigbeeThreadDevices,
                zigbeeThreadDeviceKeys = keys,
                ieee154Listening = o.get(J_154_LISTENING).bool() ?: defaults.ieee154Listening,
                ieee154NeedsAnotherBoard = o.get(J_154_NEEDS_BOARD).bool() ?: defaults.ieee154NeedsAnotherBoard
            )
        }
    } catch (e: Exception) {
        null
    }

    private fun boardFromJson(o: JsonObject): EspBoardStatus = EspBoardStatus(
        port = o.get(J_PORT).str() ?: "",
        chip = o.get(J_CHIP).str() ?: "",
        firmware = o.get(J_FIRMWARE).str() ?: "",
        doing = o.get(J_DOING).str() ?: "",
        capturing = o.get(J_CAPTURING).bool() ?: false,
        recordsReceived = o.get(J_RECEIVED).num()?.toLong() ?: 0L,
        recordsDropped = o.get(J_DROPPED).num()?.toLong() ?: 0L,
        wifiFrames24 = o.get(J_WIFI_24).num()?.toLong() ?: 0L,
        wifiFrames5 = o.get(J_WIFI_5).num()?.toLong() ?: 0L,
        wifiFramesOtherBand = o.get(J_WIFI_OTHER).num()?.toLong() ?: 0L,
        bleAdverts = o.get(J_BLE).num()?.toLong() ?: 0L,
        capturesWifi = o.get(J_CAPTURES_WIFI).bool() ?: false
    )

    private fun JsonObject.arr(key: String): JsonArray? = get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonElement?.prim() = this?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive

    private fun JsonElement?.str(): String? = prim()?.takeIf { it.isString }?.asString

    private fun JsonElement?.bool(): Boolean? = prim()?.takeIf { it.isBoolean }?.asBoolean

    private fun JsonElement?.num(): Number? =
        prim()?.takeIf { it.isNumber }?.let { runCatching { it.asNumber }.getOrNull() }
}
