/**
 * Stable identity of a decoded Sub-GHz transmitter (see subghz_identity.h).
 * Plain C, no Furi dependency.
 */

#include "subghz_identity.h"

#include <stddef.h>

#define IDENTITY_MAX_DIGITS 32

typedef enum {
    FieldNone = 0,
    FieldSerial,
    FieldFix,
    FieldKey,
} IdentityField;

typedef struct {
    bool found;
    char digits[IDENTITY_MAX_DIGITS + 1]; // upper case, leading zeros removed
    // Bits of the value itself (position of its highest set bit + 1). Not the
    // printed width: a decoder that zero-pads a short field ("Id:0000003F")
    // would otherwise make an 8-bit ID look as wide as a 32-bit one.
    uint8_t significant_bits;
} IdentityValue;

static bool is_alpha(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
}

static bool is_digit(char c) {
    return c >= '0' && c <= '9';
}

static bool is_hex(char c) {
    return is_digit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
}

static char to_lower(char c) {
    return (c >= 'A' && c <= 'Z') ? (char)(c - 'A' + 'a') : c;
}

static char to_upper(char c) {
    return (c >= 'a' && c <= 'z') ? (char)(c - 'a' + 'A') : c;
}

// Case-insensitive comparison of text[0..len) with a lower-case word
static bool label_is(const char* text, size_t len, const char* word) {
    size_t i = 0;
    for (; i < len; i++) {
        if (word[i] == '\0' || to_lower(text[i]) != word[i]) return false;
    }
    return word[i] == '\0';
}

static IdentityField classify_label(const char* label, size_t len) {
    if (label_is(label, len, "sn") || label_is(label, len, "serial") ||
        label_is(label, len, "ser") || label_is(label, len, "id")) {
        return FieldSerial;
    }
    if (label_is(label, len, "fix")) return FieldFix;
    if (label_is(label, len, "key")) return FieldKey;
    return FieldNone;
}

// Reads the hex value that follows a label's colon. Returns false when there
// is none, when it is all zeros (decoder noise, not a device) or too long.
static uint8_t hex_value(char c) {
    if (is_digit(c)) return (uint8_t)(c - '0');
    return (uint8_t)(to_upper(c) - 'A' + 10);
}

static bool read_value(const char* p, IdentityValue* value) {
    while (*p == ' ' || *p == '\t') p++;
    if (p[0] == '0' && (p[1] == 'x' || p[1] == 'X') && is_hex(p[2])) p += 2;

    uint8_t printed = 0;
    uint8_t kept = 0;
    bool leading = true;
    while (is_hex(*p)) {
        if (printed == 255) return false;
        printed++;
        if (leading && *p == '0') {
            p++;
            continue;
        }
        leading = false;
        if (kept >= IDENTITY_MAX_DIGITS) return false;
        value->digits[kept++] = to_upper(*p);
        p++;
    }
    if (printed == 0 || kept == 0) return false;

    value->digits[kept] = '\0';
    // kept >= 1 and digits[0] is not '0': 4 bits per further digit plus the
    // bits of the first one
    uint8_t first = hex_value(value->digits[0]);
    uint8_t first_bits = 0;
    while (first) {
        first_bits++;
        first >>= 1;
    }
    value->significant_bits = (uint8_t)((kept - 1) * 4 + first_bits);
    value->found = true;
    return true;
}

// Bit count of the frame from the decoder's first line ("<name> 64bit"), or 0
static uint16_t read_bit_count(const char* text) {
    for (const char* p = text; *p; p++) {
        if (!is_digit(*p)) continue;
        // Only a number that starts a token
        if (p != text && (is_alpha(p[-1]) || is_digit(p[-1]))) continue;
        uint32_t n = 0;
        const char* q = p;
        while (is_digit(*q) && n < 100000) {
            n = n * 10 + (uint32_t)(*q - '0');
            q++;
        }
        if (to_lower(q[0]) == 'b' && to_lower(q[1]) == 'i' && to_lower(q[2]) == 't' &&
            !is_alpha(q[3]) && n > 0 && n <= 4096) {
            return (uint16_t)n;
        }
        p = q - 1;
    }
    return 0;
}

static uint64_t fnv1a64_byte(uint64_t hash, uint8_t byte) {
    hash ^= byte;
    hash *= 1099511628211ULL;
    return hash;
}

bool subghz_identity_compute(
    const char* protocol_name,
    const char* text,
    SubGhzIdentityCodeKind kind,
    SubGhzIdentity* out) {

    if (!out) return false;
    out->flags = 0;
    out->hash = 0;
    if (!protocol_name || !text) return false;

    IdentityValue serial = {0};
    IdentityValue fix = {0};
    IdentityValue key = {0};

    // Every "Label:value" pair. A label is a run of letters that is not the
    // tail of a longer word or number; the first field of each class wins.
    const char* p = text;
    while (*p) {
        if (!is_alpha(*p) || (p != text && (is_alpha(p[-1]) || is_digit(p[-1])))) {
            p++;
            continue;
        }
        const char* label = p;
        while (is_alpha(*p)) p++;
        size_t label_len = (size_t)(p - label);
        if (*p != ':') continue;
        p++;

        switch (classify_label(label, label_len)) {
        case FieldSerial:
            if (!serial.found) read_value(p, &serial);
            break;
        case FieldFix:
            if (!fix.found) read_value(p, &fix);
            break;
        case FieldKey:
            if (!key.found) read_value(p, &key);
            break;
        default:
            break;
        }
    }

    const IdentityValue* chosen = NULL;
    uint8_t flags = 0;
    char class_tag = 0;
    if (serial.found) {
        chosen = &serial;
        flags = SUBGHZ_IDENTITY_FLAG_SERIAL;
        class_tag = 'S';
    } else if (fix.found) {
        chosen = &fix;
        flags = SUBGHZ_IDENTITY_FLAG_FIX;
        class_tag = 'F';
    } else if (key.found && kind == SubGhzIdentityCodeStatic &&
               read_bit_count(text) >= SUBGHZ_IDENTITY_MIN_KEY_BITS) {
        chosen = &key;
        flags = SUBGHZ_IDENTITY_FLAG_KEY;
        class_tag = 'K';
    }
    if (!chosen) return false;

    if (chosen->significant_bits < SUBGHZ_IDENTITY_STRONG_BITS) flags |= SUBGHZ_IDENTITY_FLAG_WEAK;
    if (kind == SubGhzIdentityCodeRolling) flags |= SUBGHZ_IDENTITY_FLAG_ROLLING;

    // FNV-1a 64 over: protocol name, 0, class tag, value digits
    uint64_t hash = 14695981039346656037ULL;
    for (const char* n = protocol_name; *n; n++) hash = fnv1a64_byte(hash, (uint8_t)*n);
    hash = fnv1a64_byte(hash, 0);
    hash = fnv1a64_byte(hash, (uint8_t)class_tag);
    for (const char* d = chosen->digits; *d; d++) hash = fnv1a64_byte(hash, (uint8_t)*d);
    if (hash == 0) hash = 1;

    out->flags = (uint8_t)(flags | SUBGHZ_IDENTITY_FLAG_PRESENT);
    out->hash = hash;
    return true;
}
