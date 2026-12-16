/**
 * Itron ERT SCM receiver - pure logic. Sources and format: ert_scm_codec.h.
 */

#include "ert_scm_codec.h"

#include <stdio.h>
#include <string.h>

// One chip is 1e6 / 32768 = 30.52 us. A pulse is one or two chips long
// (Manchester); the limits sit halfway between the nominal lengths.
#define ERT_CHIP_MIN_US      15 // below: a glitch
#define ERT_CHIP_ONE_MAX_US  45 // 1 chip: 15..45, nominal 30.5
#define ERT_CHIP_TWO_MAX_US  76 // 2 chips: 46..76, nominal 61

uint16_t ert_scm_checksum(const uint8_t* data, size_t length) {
    uint16_t remainder = 0;
    for(size_t i = 0; i < length; i++) {
        remainder ^= (uint16_t)(data[i] << 8);
        for(int bit = 0; bit < 8; bit++) {
            if(remainder & 0x8000) {
                remainder = (uint16_t)((remainder << 1) ^ ERT_SCM_BCH_POLY);
            } else {
                remainder = (uint16_t)(remainder << 1);
            }
        }
    }
    return remainder;
}

bool ert_scm_parse(const uint8_t b[12], ErtScmFrame* frame) {
    // Bits 0-20: preamble
    uint32_t preamble = ((uint32_t)b[0] << 13) | ((uint32_t)b[1] << 5) | (b[2] >> 3);
    if(preamble != ERT_SCM_PREAMBLE) return false;
    // The checksum covers bytes 2-11 (rtlamr, rtl_433)
    if(ert_scm_checksum(&b[2], 10) != 0) return false;

    // Bits 21-22: the two most significant ID bits; bit 23 is reserved
    frame->id = ((uint32_t)(b[2] & 0x06) << 23) | ((uint32_t)b[7] << 16) |
                ((uint32_t)b[8] << 8) | b[9];
    frame->tamper_phy = (uint8_t)(b[3] >> 6);
    frame->type = (uint8_t)((b[3] >> 2) & 0x0F);
    frame->tamper_enc = (uint8_t)(b[3] & 0x03);
    frame->consumption = ((uint32_t)b[4] << 16) | ((uint32_t)b[5] << 8) | b[6];
    frame->checksum = (uint16_t)((b[10] << 8) | b[11]);
    return frame->id != 0;
}

void ert_scm_receiver_reset(ErtScmReceiver* rx) {
    memset(rx, 0, sizeof(*rx));
}

static void ert_scm_drop(ErtScmReceiver* rx) {
    rx->phase[0].valid = 0;
    rx->phase[1].valid = 0;
    rx->chip_index = 0;
}

static bool ert_scm_phase_bit(ErtScmReceiver* rx, ErtScmPhase* phase, bool bit) {
    phase->word[0] = (phase->word[0] << 1) | (phase->word[1] >> 31);
    phase->word[1] = (phase->word[1] << 1) | (phase->word[2] >> 31);
    phase->word[2] = (phase->word[2] << 1) | (bit ? UINT32_C(1) : UINT32_C(0));
    if(phase->valid < ERT_SCM_BITS) phase->valid++;
    if(phase->valid < ERT_SCM_BITS) return false;

    // Cheap test first: the preamble is the top 21 bits
    if((phase->word[0] >> 11) != ERT_SCM_PREAMBLE) return false;

    uint8_t bytes[12];
    for(int i = 0; i < 3; i++) {
        bytes[4 * i + 0] = (uint8_t)(phase->word[i] >> 24);
        bytes[4 * i + 1] = (uint8_t)(phase->word[i] >> 16);
        bytes[4 * i + 2] = (uint8_t)(phase->word[i] >> 8);
        bytes[4 * i + 3] = (uint8_t)(phase->word[i]);
    }
    return ert_scm_parse(bytes, &rx->frame);
}

static bool ert_scm_chip(ErtScmReceiver* rx, bool chip) {
    bool ready = false;
    if(rx->chip_index > 0) {
        // This chip completes a pair for one of the two alignments
        ErtScmPhase* phase = &rx->phase[rx->chip_index & 1];
        if(chip != rx->last_chip) {
            // A bit is its first chip: high-low = 1, low-high = 0
            ready = ert_scm_phase_bit(rx, phase, rx->last_chip);
        } else {
            // Two equal chips are not a Manchester bit in this alignment
            phase->valid = 0;
        }
    }
    rx->last_chip = chip;
    // Only the parity of the index matters; keep it from wrapping to 0
    rx->chip_index = (uint8_t)(rx->chip_index == 0xFF ? 2 : rx->chip_index + 1);
    return ready;
}

bool ert_scm_receiver_feed(ErtScmReceiver* rx, bool level, uint32_t duration, int32_t high_bias) {
    int32_t length;
    if(duration > UINT32_C(100000)) {
        length = 100000;
    } else {
        length = (int32_t)duration + (level ? high_bias : -high_bias);
    }

    if(length < ERT_CHIP_MIN_US) {
        ert_scm_drop(rx);
        return false;
    }
    if(length <= ERT_CHIP_ONE_MAX_US) {
        return ert_scm_chip(rx, level);
    }
    if(length <= ERT_CHIP_TWO_MAX_US) {
        bool ready = ert_scm_chip(rx, level);
        return ert_scm_chip(rx, level) || ready;
    }

    // Longer than two chips: not Manchester data. A low of this kind is the
    // silence after a transmission, whose first 30 us may be the last chip of
    // the last bit (a low-high... high-low bit ends low): take that chip, then
    // start over.
    bool ready = false;
    if(!level) ready = ert_scm_chip(rx, false);
    ert_scm_drop(rx);
    return ready;
}

size_t ert_scm_frame_format(const ErtScmFrame* frame, char* out, size_t out_size) {
    int written = snprintf(
        out,
        out_size,
        "ERT-SCM\nID:%lu\nType:%u\nTamper:%u/%u\nConsumption:%lu",
        (unsigned long)frame->id,
        (unsigned)frame->type,
        (unsigned)frame->tamper_phy,
        (unsigned)frame->tamper_enc,
        (unsigned long)frame->consumption);
    if(written < 0) return 0;
    if((size_t)written >= out_size) return out_size ? out_size - 1 : 0;
    return (size_t)written;
}
