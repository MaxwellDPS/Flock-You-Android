#pragma once

/**
 * Stable identity of a decoded Sub-GHz transmitter.
 *
 * The phone wants to know "is this the same remote / sensor as before", not
 * its code. The decoder text of a remote-control protocol is not sent to the
 * phone at all (subghz_decoder.c), so the identity is computed here and only
 * a hash leaves the Flipper: FNV-1a 64 over the decoder's name and the part of
 * the frame that does not change from one transmission to the next.
 *
 * What counts as stable is read from the labelled fields the decoders print
 * (subghz_protocol_decoder_base_get_string()), in this order:
 *   1. a serial number or ID field ("Sn:", "Serial:", "Id:")
 *   2. the fixed part of a rolling code ("Fix:": serial and button)
 *   3. the whole key ("Key:") - only for a static-code protocol with a key of
 *      at least SUBGHZ_IDENTITY_MIN_KEY_BITS bits. A rolling code's key
 *      changes with every press, and a short static key (12-bit DIP switch
 *      remotes) is shared by many remotes.
 * Counters, hop codes, button and sensor values are never part of it. A frame
 * with none of the fields has no identity; nothing is guessed.
 *
 * No Furi dependency: host tested (tests/unit/test_subghz_identity.c).
 */

#include <stdbool.h>
#include <stdint.h>

// flags of SubGhzIdentity, as sent to the phone (identity tail of the scan
// result, protocol/flock_protocol.h). Never renumber.
#define SUBGHZ_IDENTITY_FLAG_PRESENT 0x01 // hash is valid
#define SUBGHZ_IDENTITY_FLAG_SERIAL  0x02 // from a serial number / ID field
#define SUBGHZ_IDENTITY_FLAG_FIX     0x04 // from the fixed part of a rolling code
#define SUBGHZ_IDENTITY_FLAG_KEY     0x08 // the whole key of a static-code protocol
// The value has fewer than SUBGHZ_IDENTITY_STRONG_BITS significant bits (e.g.
// the 8-bit ID of a weather sensor, however many zeros it is printed with):
// many transmitters share the value, so it tells devices apart at one place
// but not across places.
#define SUBGHZ_IDENTITY_FLAG_WEAK    0x10
#define SUBGHZ_IDENTITY_FLAG_ROLLING 0x20 // rolling-code protocol

#define SUBGHZ_IDENTITY_MIN_KEY_BITS  24
// A value below 0x10000 (what fewer than five significant hex digits hold) is
// weak. Judged from the value, not the printed width: a zero-padded short ID
// must not count as strong. A wide field whose value happens to be small is
// marked weak too (1 in 32768 for a random 32-bit ID); weak still identifies
// the transmitter at one place.
#define SUBGHZ_IDENTITY_STRONG_BITS 17

typedef enum {
    SubGhzIdentityCodeUnknown = 0, // neither known static nor known rolling
    SubGhzIdentityCodeStatic,      // SubGhzProtocolTypeStatic
    SubGhzIdentityCodeRolling,     // SubGhzProtocolTypeDynamic
} SubGhzIdentityCodeKind;

typedef struct {
    uint8_t flags; // SUBGHZ_IDENTITY_FLAG_*; 0 = no identity
    uint64_t hash; // valid when SUBGHZ_IDENTITY_FLAG_PRESENT is set, never 0 then
} SubGhzIdentity;

/**
 * Compute the identity of a decoded frame.
 *
 * @param protocol_name decoder name (part of the hash: two protocols with the
 *                      same serial are two transmitters)
 * @param text          the decoder's text for the frame
 * @param kind          static / rolling / unknown code
 * @param out           always written; flags == 0 when there is no identity
 * @return true when an identity was found
 */
bool subghz_identity_compute(
    const char* protocol_name,
    const char* text,
    SubGhzIdentityCodeKind kind,
    SubGhzIdentity* out);
