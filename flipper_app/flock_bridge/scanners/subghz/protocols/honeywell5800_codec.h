#pragma once

/**
 * Honeywell / Ademco 5800 series (and 2GIG) alarm sensor receiver - pure logic.
 *
 * No Furi / SDK dependency: compiles on the host
 * (tests/unit/test_subghz_decoders.c). The Sub-GHz glue is
 * flock_honeywell5800.c.
 *
 * These are the 345 MHz door / window contacts, motion and glass-break
 * sensors of Honeywell (Ademco) and 2GIG alarm panels. The SDK registry has
 * no decoder for them (its "Honeywell" is the wireless doorbell).
 *
 * Source (looked up, not from memory): rtl_433 (GPL-2.0-or-later)
 * src/devices/honeywell.c
 * https://github.com/merbanan/rtl_433/blob/master/src/devices/honeywell.c
 * - 345.0 MHz, on-off keyed, Manchester coded, half-bit width about 136 us;
 * - 64-bit packets, repeated several times per event:
 *     PP PP C IIIII EE SS SS
 *   P 16-bit preamble 0xFFFE, C 4-bit channel, I 20-bit serial number,
 *   E 8-bit event, S 16-bit CRC over the 4 bytes after the preamble;
 * - CRC-16, initial value 0, polynomial 0x8005 - or 0x8050 for the 2GIG
 *   channels 0x2, 0x4, 0x9, 0xA and 0xC;
 * - event bits: 0x80 contact open, 0x40 tamper, 0x20 reed switch open,
 *   0x10 alarm, 0x08 battery low, 0x04 heartbeat ("not sure if these apply
 *   to all device types");
 * - a packet with serial number 0 and CRC 0 is ignored.
 * The Manchester polarity (low-high = 1) follows from the preamble: rtl_433
 * gives its raw form as 0x555556, i.e. 01 pairs for the ones and 10 for the
 * final zero. Checked against the recordings in
 * https://github.com/merbanan/rtl_433_tests/tree/master/tests/honeywell
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define HONEYWELL5800_PREAMBLE 0xFFFEU

typedef struct {
    uint32_t id;     // 20-bit serial number
    uint16_t crc;
    uint8_t channel; // 4 bits
    uint8_t event;   // Raw event byte
} Honeywell5800Frame;

typedef struct {
    uint64_t bits;   // The last 64 Manchester bits of this chip alignment
    uint8_t valid;   // Consecutive valid bits (saturates at 64)
} Honeywell5800Phase;

typedef struct {
    Honeywell5800Phase phase[2];
    uint8_t chip_index;
    bool last_chip;
    Honeywell5800Frame frame; // Valid after a feed call returned true
} Honeywell5800Receiver;

/** CRC-16, MSB first, initial value 0. */
uint16_t honeywell5800_crc16(const uint8_t* data, size_t length, uint16_t polynomial);

/** Check and split the 48 bits after the preamble (6 bytes). */
bool honeywell5800_parse(const uint8_t b[6], Honeywell5800Frame* frame);

void honeywell5800_receiver_reset(Honeywell5800Receiver* rx);

/** Feed one pulse (level, microseconds). True = rx->frame holds a checked packet. */
bool honeywell5800_receiver_feed(Honeywell5800Receiver* rx, bool level, uint32_t duration);

/**
 * Text of a packet for the phone:
 *   Honeywell-5800\nId:<hex>\nCh:<n>\nEvent:<hex>\nOpen:<0|1>\nTamper:<0|1>\n
 *   Alarm:<0|1>\nBatt:<0|1>\nHeartbeat:<0|1>
 * Batt 1 = battery ok.
 */
size_t honeywell5800_frame_format(const Honeywell5800Frame* frame, char* out, size_t out_size);

#ifdef __cplusplus
}
#endif
