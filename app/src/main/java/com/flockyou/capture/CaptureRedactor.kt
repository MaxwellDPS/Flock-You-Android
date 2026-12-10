package com.flockyou.capture

import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Makes a capture shareable: identifiers are replaced with keyed hashes, location is dropped
 * or coarsened, and everything the detection logic keys on is kept.
 *
 * The hash is HMAC-SHA256 with a random per-capture [salt] that is never written to the file.
 * Within one capture the mapping is stable (the same device keeps the same pseudonym, so
 * rate, following and evil-twin logic still see one device); across captures it is not.
 *
 * What is kept so a redacted capture still replays to the same detections:
 * - MAC addresses: the OUI (first three octets) of globally administered addresses, which is
 *   what OUI matching uses. Locally administered (randomised) addresses carry no vendor, so
 *   all of their bits are hashed; only the two type bits and the local/unicast bits are kept.
 * - SSIDs and BLE names that match a built-in detection pattern ([keepSsid]/[keepBleName]):
 *   they name a product, not a person. Everything else becomes `net-xxxxxxxx` / `dev-xxxxxxxx`.
 * - BLE service UUIDs, manufacturer (company) ids and the first [KEPT_PAYLOAD_PREFIX_BYTES]
 *   bytes of each manufacturer payload (frame type / length / flags). The rest of the payload
 *   (keys, serials) is replaced by hash bytes of the same length.
 * - MCC/MNC, network type and signal strength of a cell. Cell id, LAC and TAC are hashed.
 *
 * What is lost: the raw advertising bytes (dropped), and with [CaptureLocationMode.NONE] or
 * [CaptureLocationMode.COARSE] any detection that depends on distance travelled.
 */
class CaptureRedactor(
    salt: ByteArray,
    private val locationMode: CaptureLocationMode,
    private val keepSsid: (String) -> Boolean = { false },
    private val keepBleName: (String) -> Boolean = { false }
) {
    companion object {
        const val KEPT_PAYLOAD_PREFIX_BYTES = 4
        const val SALT_BYTES = 32

        /** Fast Pair model ids are 3 bytes and identify a product, not a device. */
        private const val FAST_PAIR_MODEL_ID_HEX_CHARS = 6

        fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { java.security.SecureRandom().nextBytes(it) }
    }

    private val key = SecretKeySpec(salt.copyOf(), "HmacSHA256")

    private fun hmac(domain: String, value: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        mac.update(domain.toByteArray(Charsets.UTF_8))
        mac.update(0)
        return mac.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    private fun hex(bytes: ByteArray, count: Int = bytes.size): String {
        val sb = StringBuilder(count * 2)
        for (i in 0 until count) sb.append("%02X".format(Locale.ROOT, bytes[i].toInt() and 0xFF))
        return sb.toString()
    }

    /**
     * Apply redaction to [event].
     * @return the redacted event, or null when the event must not be recorded at all
     */
    fun redact(event: CaptureEvent): CaptureEvent? = when (event) {
        is CaptureEvent.Ble -> event.copy(
            address = redactMac(event.address),
            name = event.name?.let { redactBleName(it) },
            manufacturerData = event.manufacturerData.mapValues { (id, payload) -> redactPayload(id, payload) },
            fastPairServiceData = event.fastPairServiceData?.let { redactFastPair(it) },
            rawHex = null
        )
        is CaptureEvent.Wifi -> event.copy(
            accessPoints = event.accessPoints.map { ap ->
                ap.copy(ssid = redactSsid(ap.ssid), bssid = redactMac(ap.bssid))
            }
        )
        is CaptureEvent.Cell -> event.copy(
            cellId = event.cellId?.let { redactCellId(it) },
            lac = event.lac?.let { redactAreaCode("lac", it) },
            tac = event.tac?.let { redactAreaCode("tac", it) }
        )
        is CaptureEvent.Location -> redactLocation(event)
        is CaptureEvent.Gnss -> event
        is CaptureEvent.Ultrasonic -> event
    }

    fun redactLocation(event: CaptureEvent.Location): CaptureEvent.Location? = when (locationMode) {
        CaptureLocationMode.NONE -> null
        CaptureLocationMode.FULL -> event
        CaptureLocationMode.COARSE -> event.copy(
            latitude = Math.round(event.latitude * 100.0) / 100.0,
            longitude = Math.round(event.longitude * 100.0) / 100.0,
            accuracyM = null
        )
    }

    /** Pseudonym for a MAC address in `AA:BB:CC:DD:EE:FF` form. */
    fun redactMac(mac: String): String {
        val octets = parseMac(mac)
        val digest = hmac("mac", octets?.let { hex(it) } ?: mac.uppercase(Locale.ROOT))
        val out = ByteArray(6)
        if (octets != null && (octets[0].toInt() and 0x02) == 0) {
            // Globally administered: keep the vendor OUI, hash the device part
            System.arraycopy(octets, 0, out, 0, 3)
            System.arraycopy(digest, 0, out, 3, 3)
        } else {
            System.arraycopy(digest, 0, out, 0, 6)
            // Keep the address-type bits (BLE static / resolvable / non-resolvable), mark it
            // locally administered and unicast like the original
            val typeBits = (octets?.get(0)?.toInt() ?: 0) and 0xC0
            out[0] = ((out[0].toInt() and 0x3C) or typeBits or 0x02).toByte()
        }
        return out.joinToString(":") { "%02X".format(Locale.ROOT, it.toInt() and 0xFF) }
    }

    fun redactSsid(ssid: String): String = when {
        ssid.isEmpty() -> ssid // hidden network stays hidden
        keepSsid(ssid) -> ssid
        else -> "net-" + hex(hmac("ssid", ssid), 4).lowercase(Locale.ROOT)
    }

    fun redactBleName(name: String): String = when {
        name.isEmpty() -> name
        keepBleName(name) -> name
        else -> "dev-" + hex(hmac("name", name), 4).lowercase(Locale.ROOT)
    }

    /** Keep the frame prefix of a manufacturer payload, replace the rest with hash bytes. */
    fun redactPayload(companyId: Int, payloadHex: String): String {
        val keepChars = KEPT_PAYLOAD_PREFIX_BYTES * 2
        if (payloadHex.length <= keepChars) return payloadHex
        val tailBytes = (payloadHex.length - keepChars) / 2
        return payloadHex.substring(0, keepChars) + pseudoBytes("mfr$companyId", payloadHex, tailBytes)
    }

    private fun redactFastPair(hexData: String): String {
        if (hexData.length <= FAST_PAIR_MODEL_ID_HEX_CHARS) return hexData
        // Longer data is an account-key filter + salt: keep the flags byte only
        return hexData.substring(0, 2) + pseudoBytes("fp", hexData, hexData.length / 2 - 1)
    }

    /** [count] deterministic bytes (as hex) derived from [value]. */
    private fun pseudoBytes(domain: String, value: String, count: Int): String {
        val sb = StringBuilder(count * 2)
        var block = 0
        while (sb.length < count * 2) {
            sb.append(hex(hmac("$domain#$block", value)))
            block++
        }
        return sb.substring(0, count * 2)
    }

    /** Stable pseudonym in the 28-bit range every radio technology's cell id fits in. */
    fun redactCellId(cellId: Long): Long {
        val d = hmac("cid", cellId.toString())
        val v = ((d[0].toLong() and 0x0F) shl 24) or ((d[1].toLong() and 0xFF) shl 16) or
            ((d[2].toLong() and 0xFF) shl 8) or (d[3].toLong() and 0xFF)
        return v.coerceAtLeast(1L)
    }

    /** Stable pseudonym in 1..65533 (0, 0xFFFE and 0xFFFF are reserved LAC/TAC values). */
    private fun redactAreaCode(domain: String, code: Int): Int {
        val d = hmac(domain, code.toString())
        val v = ((d[0].toInt() and 0xFF) shl 8) or (d[1].toInt() and 0xFF)
        return v % 65533 + 1
    }

    private fun parseMac(mac: String): ByteArray? {
        val parts = mac.split(':', '-')
        if (parts.size != 6) return null
        val out = ByteArray(6)
        for (i in 0 until 6) {
            if (parts[i].length != 2) return null
            out[i] = (parts[i].toIntOrNull(16) ?: return null).toByte()
        }
        return out
    }
}
