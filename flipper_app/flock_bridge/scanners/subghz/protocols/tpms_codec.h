#pragma once

/**
 * Tyre pressure sensor (TPMS) receivers: Ford and Toyota - pure logic.
 *
 * No Furi / SDK dependency: compiles on the host
 * (tests/unit/test_tpms_decoders.c). The Sub-GHz glue is flock_tpms.c.
 *
 * Both sensors send 2-FSK with one raw bit ("chip") every 52 us and code a
 * data bit as two chips. Everything below about the frames comes from rtl_433
 * (GPL-2.0-or-later; facts and algorithms re-implemented, sources looked up,
 * not from memory):
 *
 * Ford - https://github.com/merbanan/rtl_433/blob/master/src/devices/tpms_ford.c
 *   ".modulation = FSK_PULSE_PCM, .short_width = 52, // 12-13 samples @250k"
 *   "full preamble is 55 55 55 56 (inverted: aa aa aa a9)"; the decoder
 *   inverts the bits, searches "preamble_pattern[2] = {0xaa, 0xa9}; // 16
 *   bits" and Manchester-decodes what follows, "require 64 data bits".
 *   "Packet nibbles:  II II II II PP TT FF CC"
 *   "I = ID", "P = Pressure, as PSI * 4", "T = Temperature, as C + 56,
 *   except: When 0x80 is on, value is not temperature", "F = Flags", "0x20:
 *   9th bit of pressure", "C = Checksum, SUM bytes 0 to 6 = byte 7".
 *   Code: "int psibits = (((b[6] & 0x20) << 3) | b[4]); float pressure_psi =
 *   psibits * 0.25f;", "if ((b[5] & 0x80) == 0) { temperature_valid = 1;
 *   temperature_c = (b[5] & 0x7f) - 56; }".
 *   Flag bits: "switch (b[6] & 0x4c) { case 0x8: // In response to learn tool
 *   ... case 0x4: // At rest. ... case 0x44: // Moving. ... default: unknown =
 *   (b[6] & 0x4c);" then "unknown |= (b[6] & 0x90);" and "if (unknown != 0)
 *   { ... return 0; }" - frames with other flag combinations are refused, as
 *   there.
 *   "Seen on 315.00 MHz (United States). Seen on 433.92 MHz."
 *
 * Toyota (Pacific PMV-C210) -
 * https://github.com/merbanan/rtl_433/blob/master/src/devices/tpms_toyota.c
 *   ".modulation = FSK_PULSE_PCM, .short_width = 52"
 *   "There are 14 bits sync followed by 72 bits manchester encoded data and
 *   3 bits trailer. E.g. 01010101001111 00110011 [...64 manchester bits]
 *   00101010111"; the decoder searches "preamble_pattern[2] = {0xa9, 0xe0};
 *   // 12 bits (but pass last bit to decode)" and differential-Manchester
 *   decodes from the 12th bit on, needing 72 bits.
 *   "The first 4 bytes are the ID. Followed by 1-bit state, 8-bit values of
 *   pressure, temperature, 7-bit state, 8-bit inverted pressure and then the
 *   a CRC-8 with 0x07 truncated poly and init 0x80. The temperature is offset
 *   by 40 deg C. The pressure seems to be 1/4 PSI offset by -7 PSI (i.e. 28
 *   raw = 0 PSI)."
 *   Code: "if (crc8(b, 8, 0x07, 0x80) != crc) return 0;",
 *   "status = (b[4] & 0x80) | (b[6] & 0x7f);",
 *   "pressure1 = (b[4] & 0x7f) << 1 | b[5] >> 7;",
 *   "temp = (b[5] & 0x7f) << 1 | b[6] >> 7;", "pressure2 = b[7] ^ 0xff;",
 *   "if (pressure1 != pressure2) ... return 0;",
 *   "pressure_PSI ... pressure1*0.25-7.0", "temperature_C ... temp - 40.0".
 *
 * Shared:
 * - rtl_433 src/bitbuffer.c bitbuffer_manchester_decode ("if (bit1 == bit2)
 *   break; bitbuffer_add_bit(outbuf, bit2);") and
 *   bitbuffer_differential_manchester_decode (a level change at every bit
 *   boundary: "if (bit1 == bit2) break; // clock missing, abort"; then two
 *   equal chips are a 1, two different chips a 0).
 * - rtl_433 src/bit_util.c crc8 (MSB first, no reflection, no final XOR).
 * - rtl_433 src/r_util.c: "float psi2kpa(float psi) { return psi *
 *   6.89475729f; }" - the unit conversion used here.
 * - A chip is 1 where rtl_433 has an FSK "pulse" (the higher of the two
 *   frequencies in the recordings of
 *   https://github.com/merbanan/rtl_433_tests/tree/master/tests/Ford_TPMS and
 *   .../Toyota_TPMS). Which level the CC1101 puts out for it is not relied
 *   on: both polarities of the preamble are accepted.
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define TPMS_CHIP_US 52 // rtl_433: short_width = long_width = 52

#define TPMS_FORD_NAME   "TPMS-Ford"
#define TPMS_TOYOTA_NAME "TPMS-Toyota"

// Chips of a frame from the first chip of the searched preamble to the last
// data chip
#define TPMS_FORD_PREAMBLE        UINT32_C(0x5556) // 16 chips, as transmitted
#define TPMS_FORD_FRAME_CHIPS     (16 + 2 * 64)
#define TPMS_TOYOTA_PREAMBLE      UINT32_C(0x54F)  // 11 chips: 101 0100 1111
#define TPMS_TOYOTA_FRAME_CHIPS   (11 + 2 * 72)
#define TPMS_TOYOTA_CRC_POLY      0x07
#define TPMS_TOYOTA_CRC_INIT      0x80

#define TPMS_NO_TEMPERATURE INT16_MIN

typedef enum {
    TpmsSensorFord,
    TpmsSensorToyota,
} TpmsSensor;

typedef struct {
    uint32_t id;
    int16_t pressure_dkpa; // Tenths of a kilopascal (Toyota can read below 0)
    int16_t temperature_c; // Degrees Celsius, TPMS_NO_TEMPERATURE = none
    uint8_t flags;         // Ford: the F byte. Toyota: rtl_433's "status"
} TpmsReading;

typedef struct {
    uint32_t chips[5]; // The last 160 chips, chips[4] bit 0 = newest
    uint8_t valid;     // Chips since the last gap in the bit clock (saturates)
    TpmsReading reading; // Valid after a feed call returned true
} TpmsReceiver;

void tpms_receiver_reset(TpmsReceiver* rx);

/**
 * Feed one pulse of the FSK data line.
 * @param sensor    which frame to look for
 * @param level     the line level
 * @param duration  microseconds, as measured
 * @param high_bias microseconds to add to a high pulse and to take off a low
 *                  pulse before it is counted in chips: the measuring error
 *                  of the capture hardware (0 for true durations; see
 *                  TPMS_FLIPPER_HIGH_BIAS_US in flock_tpms.c)
 * @return true when a frame that passes all checks was completed: rx->reading
 */
bool tpms_receiver_feed(
    TpmsReceiver* rx,
    TpmsSensor sensor,
    bool level,
    uint32_t duration,
    int32_t high_bias);

/** Frame checks and field extraction (exposed for the unit test). */
bool tpms_ford_parse(const uint8_t b[8], TpmsReading* reading);
bool tpms_toyota_parse(const uint8_t b[9], TpmsReading* reading);

/** CRC-8, MSB first (rtl_433 crc8). */
uint8_t tpms_crc8(const uint8_t* data, size_t length, uint8_t polynomial, uint8_t init);

/** Tenths of a kPa for a pressure given in quarter PSI (may be negative). */
int16_t tpms_quarter_psi_to_dkpa(int32_t quarter_psi);

/**
 * Text of a reading in the format the phone parses:
 *   <name>\nId:<8 hex digits>\nkPa:<one decimal>\nTemp:<signed integer>C\nFlags:<2 hex digits>
 * The Temp line is left out when the frame carries no valid temperature.
 */
size_t tpms_reading_format(
    const char* name,
    const TpmsReading* reading,
    char* out,
    size_t out_size);

#ifdef __cplusplus
}
#endif
