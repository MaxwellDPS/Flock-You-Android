/**
 * Honeywell 5800 / 2GIG alarm sensor receiver - pure logic.
 * Source and format: honeywell5800_codec.h.
 */

#include "honeywell5800_codec.h"

#include <stdio.h>
#include <string.h>

// A pulse is one or two half-bits ("chips") of nominally 136 us. In the
// recordings the carrier-on chips are about 165-190 us and the off chips
// 110-130 us, so the limits are generous.
#define HW5800_CHIP_MIN_US     60
#define HW5800_CHIP_ONE_MAX_US 230
#define HW5800_CHIP_TWO_MAX_US 400

#define HW5800_PREAMBLE_MASK 0x0FFFU
#define HW5800_MIN_BITS      60 // 12 preamble + 48 data

uint16_t honeywell5800_crc16(const uint8_t* data, size_t length, uint16_t polynomial) {
    uint16_t remainder = 0;
    for(size_t i = 0; i < length; i++) {
        remainder ^= (uint16_t)(data[i] << 8);
        for(int bit = 0; bit < 8; bit++) {
            if(remainder & 0x8000) {
                remainder = (uint16_t)((remainder << 1) ^ polynomial);
            } else {
                remainder = (uint16_t)(remainder << 1);
            }
        }
    }
    return remainder;
}

bool honeywell5800_parse(const uint8_t b[6], Honeywell5800Frame* frame) {
    uint8_t channel = b[0] >> 4;
    uint32_t id = ((uint32_t)(b[0] & 0x0F) << 16) | ((uint32_t)b[1] << 8) | b[2];
    uint16_t crc = (uint16_t)((b[4] << 8) | b[5]);
    if(id == 0 && crc == 0) return false;

    bool is_2gig = channel == 0x2 || channel == 0x4 || channel == 0x9 || channel == 0xA ||
                   channel == 0xC;
    if(honeywell5800_crc16(b, 4, is_2gig ? 0x8050 : 0x8005) != crc) return false;

    frame->id = id;
    frame->channel = channel;
    frame->event = b[3];
    frame->crc = crc;
    return true;
}

void honeywell5800_receiver_reset(Honeywell5800Receiver* rx) {
    memset(rx, 0, sizeof(*rx));
    // As after a gap (see honeywell5800_receiver_feed)
    rx->last_chip = false;
    rx->chip_index = 1;
}

static void honeywell5800_drop(Honeywell5800Receiver* rx) {
    rx->phase[0].valid = 0;
    rx->phase[1].valid = 0;
    rx->chip_index = 0;
}

static bool honeywell5800_phase_bit(Honeywell5800Receiver* rx, Honeywell5800Phase* phase, bool bit) {
    phase->bits = (phase->bits << 1) | (bit ? 1U : 0U);
    if(phase->valid < 64) phase->valid++;
    // The first preamble bits are often lost while the receiver settles:
    // like rtl_433 (which searches for 11 ones and the zero), accept the
    // packet once the last 12 preamble bits and the 48 data bits are in
    if(phase->valid < HW5800_MIN_BITS) return false;
    if(((phase->bits >> 48) & HW5800_PREAMBLE_MASK) !=
       (HONEYWELL5800_PREAMBLE & HW5800_PREAMBLE_MASK)) {
        return false;
    }

    uint8_t bytes[6];
    for(int i = 0; i < 6; i++) bytes[i] = (uint8_t)(phase->bits >> (40 - 8 * i));
    if(!honeywell5800_parse(bytes, &rx->frame)) return false;
    // One packet per match: the next repeat has to bring its own 64 bits
    phase->valid = 0;
    return true;
}

static bool honeywell5800_chip(Honeywell5800Receiver* rx, bool chip) {
    bool ready = false;
    if(rx->chip_index > 0) {
        Honeywell5800Phase* phase = &rx->phase[rx->chip_index & 1];
        if(chip != rx->last_chip) {
            // A bit is its second chip: low-high = 1, high-low = 0
            ready = honeywell5800_phase_bit(rx, phase, chip);
        } else {
            phase->valid = 0;
        }
    }
    rx->last_chip = chip;
    rx->chip_index = (uint8_t)(rx->chip_index == 0xFF ? 2 : rx->chip_index + 1);
    return ready;
}

bool honeywell5800_receiver_feed(Honeywell5800Receiver* rx, bool level, uint32_t duration) {
    if(duration < HW5800_CHIP_MIN_US) {
        honeywell5800_drop(rx);
        return false;
    }
    if(duration <= HW5800_CHIP_ONE_MAX_US) {
        return honeywell5800_chip(rx, level);
    }
    if(duration <= HW5800_CHIP_TWO_MAX_US) {
        bool ready = honeywell5800_chip(rx, level);
        return honeywell5800_chip(rx, level) || ready;
    }
    // Longer: the gap between repeats. Its beginning may be the last (off)
    // chip of the packet.
    bool ready = false;
    if(!level) ready = honeywell5800_chip(rx, false);
    honeywell5800_drop(rx);
    if(!level) {
        // A packet starts with a 1 = off chip, on chip. Its off chip cannot be
        // told from the silence before it, so the end of a gap counts as one.
        rx->last_chip = false;
        rx->chip_index = 1;
    }
    return ready;
}

size_t honeywell5800_frame_format(const Honeywell5800Frame* frame, char* out, size_t out_size) {
    int written = snprintf(
        out,
        out_size,
        "Honeywell-5800\nId:%05lX\nCh:%u\nEvent:%02X\nOpen:%u\nTamper:%u\nAlarm:%u\nBatt:%u\n"
        "Heartbeat:%u",
        (unsigned long)frame->id,
        (unsigned)frame->channel,
        (unsigned)frame->event,
        (frame->event & 0x80) ? 1U : 0U,
        (frame->event & 0x40) ? 1U : 0U,
        (frame->event & 0x10) ? 1U : 0U,
        (frame->event & 0x08) ? 0U : 1U,
        (frame->event & 0x04) ? 1U : 0U);
    if(written < 0) return 0;
    if((size_t)written >= out_size) return out_size ? out_size - 1 : 0;
    return (size_t)written;
}
