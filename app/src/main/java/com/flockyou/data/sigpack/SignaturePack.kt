package com.flockyou.data.sigpack

import com.flockyou.data.model.DeviceType

/**
 * Offline signature packs: signed, versioned bundles of extra detection patterns that the
 * user imports from a file (no network). Format and trust model: docs/SIGNATURE_PACKS.md.
 *
 * A pack can only ADD patterns. It has no field that disables, replaces or re-scores a
 * built-in pattern, and its entries are only consulted for scan results that no built-in
 * signature matched (see ServiceRuleHooks).
 */
data class SignaturePack(
    val id: String,
    val name: String,
    val version: Int,
    val author: String,
    /** ISO-8601 calendar date (yyyy-MM-dd) the publisher built the pack. */
    val created: String,
    /** Lowest app versionCode that may load the pack. */
    val minAppVersion: Int,
    val description: String,
    val entries: List<PackEntry>,
    /**
     * The publisher marks its aircraft entries ([PackEntryType.ICAO_ADDRESS]) as a list of
     * surveillance aircraft: a match is rated HIGH instead of MEDIUM. Only allowed in a pack
     * that has aircraft entries.
     */
    val surveillance: Boolean = false
) {
    /** Aircraft addresses of the pack: it is (also) an aircraft watch list when not empty. */
    val aircraftEntries: List<PackEntry> get() = entries.filter { it.type == PackEntryType.ICAO_ADDRESS }

    /** WiFi / Bluetooth entries, matched by the scanner (SignaturePackMatcher). */
    val radioEntries: List<PackEntry> get() = entries.filter { it.type != PackEntryType.ICAO_ADDRESS }
}

enum class PackEntryType(val wireName: String, val displayName: String) {
    SSID_REGEX("ssid_regex", "WiFi SSID"),
    BLE_NAME_REGEX("ble_name_regex", "BLE name"),
    MAC_OUI("mac_oui", "MAC prefix"),
    BLE_SERVICE_UUID("ble_service_uuid", "BLE service UUID"),
    BLE_COMPANY_ID("ble_company_id", "BLE company ID"),
    /** 24-bit ICAO aircraft address (six hex digits), matched by the ADS-B receiver's watch list. */
    ICAO_ADDRESS("icao_address", "Aircraft address");

    val isRegex: Boolean get() = this == SSID_REGEX || this == BLE_NAME_REGEX

    companion object {
        fun fromWire(name: String?): PackEntryType? =
            name?.trim()?.lowercase()?.let { n -> values().firstOrNull { it.wireName == n } }
    }
}

data class PackEntry(
    val type: PackEntryType,
    /** Normalised: regex as written, MAC upper-case with ':', UUID lower-case full form, company ID "0x004C". */
    val pattern: String,
    val name: String,
    val deviceType: DeviceType,
    /** 0-100, already resolved from the entry's threatScore / threatLevel hints. */
    val threatScore: Int,
    val description: String,
    val sourceUrl: String?
)

/** Detached signature carried in the pack envelope. */
data class PackSignature(
    val algorithm: String,
    /** SHA-256 of the signer's public key (hex), a hint for key lookup; may be blank. */
    val keyId: String,
    val value: ByteArray
)

/** A successfully parsed and fully validated pack file. */
class ParsedPack(
    val pack: SignaturePack,
    /** The exact bytes the signature covers (after the domain-separation prefix). */
    val payload: ByteArray,
    val signature: PackSignature?,
    /** Non-fatal findings shown to the user at import (unknown device type, duplicates). */
    val warnings: List<String>
)

sealed class PackParseResult {
    class Ok(val parsed: ParsedPack) : PackParseResult()
    class Error(val message: String) : PackParseResult()
}

/** A publisher public key the user chose to trust. */
data class TrustedKey(
    val name: String,
    /** Base64 of the DER SubjectPublicKeyInfo. */
    val spkiBase64: String,
    /** SHA-256 of the DER SubjectPublicKeyInfo, lower-case hex. */
    val fingerprint: String,
    val addedAt: Long
)

sealed class PackVerification {
    /** Signature checks out against a trusted key. */
    data class Verified(val keyName: String, val fingerprint: String) : PackVerification()
    /** The file carries no signature. */
    object Unsigned : PackVerification()
    /** Signed, but by a key that is not in the trusted-keys store. */
    data class UntrustedKey(val keyId: String) : PackVerification()
    /** Signed by a trusted key id but the signature does not match (tampered), or unusable. */
    data class Invalid(val reason: String) : PackVerification()

    val isVerified: Boolean get() = this is Verified
    /** Unsigned / unknown publisher: importable only after an explicit warning. */
    val isUnverified: Boolean get() = this is Unsigned || this is UntrustedKey
}

object SignaturePackLimits {
    const val FORMAT = "flockyou-sigpack"
    const val FORMAT_VERSION = 1
    const val SIGNATURE_ALGORITHM = "ECDSA-P256-SHA256"
    /** Prefix of the signed message (domain separation), followed by the payload bytes. */
    const val SIGNING_PREFIX = "flockyou-sigpack/1\n"

    const val MAX_FILE_BYTES = 512 * 1024
    const val MAX_ENTRIES = 500
    /** Aircraft addresses ([PackEntryType.ICAO_ADDRESS]) per pack, counted apart from [MAX_ENTRIES]. */
    const val MAX_AIRCRAFT_ENTRIES = 5000
    const val MAX_REGEX_ENTRIES = 200
    const val MAX_INSTALLED_PACKS = 20
    /** Caps over all active packs together, so the scan loop's per-result work stays bounded. */
    const val MAX_ACTIVE_ENTRIES = 2000
    const val MAX_ACTIVE_REGEX_ENTRIES = 500
    const val MAX_TRUSTED_KEYS = 32
    const val MAX_KEY_TEXT_CHARS = 4096

    const val MAX_NAME_LENGTH = 80
    const val MAX_DESCRIPTION_LENGTH = 1000
    const val MAX_ENTRY_DESCRIPTION_LENGTH = 500
    const val MAX_URL_LENGTH = 300
    const val MAX_VERSION = 1_000_000

    const val DEFAULT_THREAT_SCORE = 50
    /**
     * Highest score an entry of an unverified pack can produce: HIGH. CRITICAL (>= 90) is
     * reserved for built-in detections, the user's own rules and verified packs.
     */
    const val MAX_UNVERIFIED_SCORE = 89

    val PACK_ID_FORMAT = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
}

/** Rules that decide whether an installed pack takes part in scanning. */
object SignaturePackPolicy {

    /**
     * A pack is matched by the scanner only when the user enabled it AND it is either
     * verified, or unverified with the user's acknowledgement of exactly this file
     * ([acknowledged] is keyed by the file hash, so a changed file needs a new one).
     * A pack with an invalid signature or one that needs a newer app is never active.
     */
    fun isActive(enabled: Boolean, verification: PackVerification, acknowledged: Boolean, compatible: Boolean): Boolean =
        enabled && compatible && (verification.isVerified || (verification.isUnverified && acknowledged))

    fun effectiveScore(score: Int, verified: Boolean): Int =
        if (verified) score.coerceIn(0, 100) else score.coerceIn(0, SignaturePackLimits.MAX_UNVERIFIED_SCORE)
}
