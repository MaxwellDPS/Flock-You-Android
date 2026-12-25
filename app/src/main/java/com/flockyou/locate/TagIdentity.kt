package com.flockyou.locate

import com.flockyou.locate.TrackerSoundCommands.DULT_CHARACTERISTIC_UUID
import com.flockyou.locate.TrackerSoundCommands.DULT_SERVICE_UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Maker and model a tag gave when the user asked it. Its own words, not checked against anything. */
data class TagIdentity(val manufacturer: String?, val model: String?, val readAtMs: Long)

/**
 * Asking a tag for its maker and model. Pure; the connection is in [TagIdentityClient].
 *
 *  [DULT]     draft-ietf-dult-accessory-protocol-01, table 4: Get_Manufacturer_Name 0x0004 and
 *             Get_Model_Name 0x0005 on the non-owner characteristic, answered by an indication
 *             0x0804 / 0x0805 with up to 64 bytes of UTF-8. Only while the tag is separated from
 *             its owner; otherwise it answers Command_Response / Invalid_command.
 *  [SIG]      Device Information service 0x180A, Manufacturer Name 0x2A29 and Model Number 0x2A24.
 *             AirGuard (Apache-2.0, read 2026-12-24) reads the model of a Pebblebee there.
 *
 * The tag's serial number / identifier (0x0404) and the owner lookup on the maker's web site are
 * left out on purpose: nothing about a tag leaves the phone.
 */
object TagIdentityProtocol {
    const val OPCODE_GET_MANUFACTURER = 0x0004
    const val OPCODE_GET_MODEL = 0x0005
    private const val RESPONSE_BIT = 0x0800
    private const val MAX_NAME_BYTES = 64

    val DEVICE_INFORMATION_SERVICE_UUID: UUID = UUID.fromString("0000180A-0000-1000-8000-00805F9B34FB")
    val MANUFACTURER_NAME_UUID: UUID = UUID.fromString("00002A29-0000-1000-8000-00805F9B34FB")
    val MODEL_NUMBER_UUID: UUID = UUID.fromString("00002A24-0000-1000-8000-00805F9B34FB")

    enum class Field { MANUFACTURER, MODEL }

    sealed class Step {
        abstract val field: Field
        data class Ask(override val field: Field) : Step()
        data class Read(override val field: Field) : Step()
    }

    /** What to do with a tag that has these characteristics, by service. Empty: it cannot be asked. */
    fun plan(services: Map<UUID, Set<UUID>>): List<Step> = buildList {
        if (DULT_CHARACTERISTIC_UUID in services[DULT_SERVICE_UUID].orEmpty()) {
            add(Step.Ask(Field.MANUFACTURER))
            add(Step.Ask(Field.MODEL))
        }
        val info = services[DEVICE_INFORMATION_SERVICE_UUID].orEmpty()
        if (MANUFACTURER_NAME_UUID in info) add(Step.Read(Field.MANUFACTURER))
        if (MODEL_NUMBER_UUID in info) add(Step.Read(Field.MODEL))
    }

    fun request(field: Field): ByteArray = TrackerSoundCommands.encodeDultOpcode(opcode(field))

    fun characteristic(field: Field): UUID =
        if (field == Field.MANUFACTURER) MANUFACTURER_NAME_UUID else MODEL_NUMBER_UUID

    /** The answer to [request] of [field]; null when [value] is no such answer. An empty name gives "". */
    fun parseAnswer(field: Field, value: ByteArray?): String? {
        if (value == null || value.size < 2) return null
        val got = (value[0].toInt() and 0xFF) or ((value[1].toInt() and 0xFF) shl 8)
        if (got != (opcode(field) or RESPONSE_BIT)) return null
        return cleanName(value.copyOfRange(2, value.size)).orEmpty()
    }

    /** True when [value] is the tag declining [request] of [field]. */
    fun isRefusal(field: Field, value: ByteArray?): Boolean =
        (TrackerSoundCommands.parseDultIndication(value) as? DultMessage.CommandResponse)
            ?.let { it.commandOpcode == opcode(field) && !it.isSuccess } == true

    /** Text a device sent, fit to show: up to the first zero byte, bounded, printable. Null when nothing is left. */
    fun cleanName(bytes: ByteArray?): String? {
        if (bytes == null) return null
        val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
        return String(bytes, 0, minOf(end, MAX_NAME_BYTES), Charsets.UTF_8)
            .filter { !it.isISOControl() && it != '\uFFFD' && Character.getType(it) != Character.FORMAT.toInt() }
            .trim().ifEmpty { null }
    }

    private fun opcode(field: Field) =
        if (field == Field.MANUFACTURER) OPCODE_GET_MANUFACTURER else OPCODE_GET_MODEL
}

/**
 * Maker and model read in this session, by address, for the detection and nearby pages. In
 * memory only: not stored, exported or given to the AI, and gone when the app closes.
 */
object TagIdentityMemory {
    private const val MAX = 64
    private val _identities = MutableStateFlow<Map<String, TagIdentity>>(emptyMap())
    val identities: StateFlow<Map<String, TagIdentity>> = _identities.asStateFlow()

    fun put(address: String, identity: TagIdentity) = _identities.update { map ->
        val key = address.uppercase()
        (map - key + (key to identity)).entries.toList().takeLast(MAX).associate { it.key to it.value }
    }

    fun clear() = _identities.update { emptyMap() }
}
