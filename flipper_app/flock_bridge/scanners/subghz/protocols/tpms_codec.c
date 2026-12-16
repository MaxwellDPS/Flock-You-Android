/**
 * TPMS receivers (Ford, Toyota) - pure logic. Sources and formats:
 * tpms_codec.h.
 */

#include "tpms_codec.h"

#include <stdio.h>
#include <string.h>

// A pulse is a whole number of 52 us chips: the limits sit halfway between.
// Manchester data has runs of 1 or 2 chips; the longest run inside a frame is
// the 4 chips at the end of the Toyota sync ("01010101001111").
#define TPMS_CHIP_MIN_US (TPMS_CHIP_US / 2) // below: a glitch
#define TPMS_MAX_RUN     4

#define TPMS_WORDS 5

// ---------------------------------------------------------------------------
// Frames
// ---------------------------------------------------------------------------

uint8_t tpms_crc8(const uint8_t* data, size_t length, uint8_t polynomial, uint8_t init) {
    uint8_t remainder = init;
    for(size_t i = 0; i < length; i++) {
        remainder ^= data[i];
        for(int bit = 0; bit < 8; bit++) {
            if(remainder & 0x80) {
                remainder = (uint8_t)((remainder << 1) ^ polynomial);
            } else {
                remainder = (uint8_t)(remainder << 1);
            }
        }
    }
    return remainder;
}

int16_t tpms_quarter_psi_to_dkpa(int32_t quarter_psi) {
    // rtl_433 r_util.c: kPa = PSI * 6.89475729, so a quarter PSI is
    // 17.2368932 tenths of a kPa. Rounded to the nearest tenth.
    int32_t scaled = quarter_psi * INT32_C(1723689); // |quarter_psi| <= 511
    scaled += scaled < 0 ? -INT32_C(50000) : INT32_C(50000);
    return (int16_t)(scaled / INT32_C(100000));
}

bool tpms_ford_parse(const uint8_t b[8], TpmsReading* reading) {
    // "C = Checksum, SUM bytes 0 to 6 = byte 7"
    uint8_t sum = 0;
    for(int i = 0; i < 7; i++) sum = (uint8_t)(sum + b[i]);
    if(sum != b[7]) return false;

    // rtl_433 refuses flag combinations it does not know: of 0x40 / 0x08 /
    // 0x04 only "learn" (0x08), "at rest" (0x04) and "moving" (0x44) - a
    // value of 0 falls through its "default: unknown = (b[6] & 0x4c)" with
    // unknown = 0 and is accepted too - and 0x80 and 0x10 must be clear
    uint8_t state = b[6] & 0x4C;
    if(state != 0x08 && state != 0x04 && state != 0x44 && state != 0x00) return false;
    if(b[6] & 0x90) return false;

    reading->id = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
    // "int psibits = (((b[6] & 0x20) << 3) | b[4]); pressure_psi = psibits * 0.25f"
    int32_t quarter_psi = (int32_t)(((uint32_t)(b[6] & 0x20) << 3) | b[4]);
    reading->pressure_dkpa = tpms_quarter_psi_to_dkpa(quarter_psi);
    // "if ((b[5] & 0x80) == 0) ... temperature_c = (b[5] & 0x7f) - 56"
    if((b[5] & 0x80) == 0) {
        reading->temperature_c = (int16_t)((b[5] & 0x7F) - 56);
    } else {
        reading->temperature_c = TPMS_NO_TEMPERATURE;
    }
    reading->flags = b[6];
    return true;
}

bool tpms_toyota_parse(const uint8_t b[9], TpmsReading* reading) {
    // "crc8(b, 8, 0x07, 0x80) != crc" -> refuse
    if(tpms_crc8(b, 8, TPMS_TOYOTA_CRC_POLY, TPMS_TOYOTA_CRC_INIT) != b[8]) return false;

    uint8_t pressure1 = (uint8_t)(((b[4] & 0x7F) << 1) | (b[5] >> 7));
    uint8_t temperature = (uint8_t)(((b[5] & 0x7F) << 1) | (b[6] >> 7));
    uint8_t pressure2 = (uint8_t)(b[7] ^ 0xFF);
    // "if (pressure1 != pressure2) ... return 0"
    if(pressure1 != pressure2) return false;

    reading->id = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
    // "pressure1*0.25-7.0" PSI = (pressure1 - 28) quarter PSI
    reading->pressure_dkpa = tpms_quarter_psi_to_dkpa((int32_t)pressure1 - 28);
    // "temp - 40.0"
    reading->temperature_c = (int16_t)((int16_t)temperature - 40);
    // "status = (b[4] & 0x80) | (b[6] & 0x7f)"
    reading->flags = (uint8_t)((b[4] & 0x80) | (b[6] & 0x7F));
    return true;
}

// ---------------------------------------------------------------------------
// Chip stream
// ---------------------------------------------------------------------------

void tpms_receiver_reset(TpmsReceiver* rx) {
    memset(rx, 0, sizeof(*rx));
}

// Chip number `age` counted back from the newest (0 = newest, at most 159)
static inline uint32_t tpms_chip(const TpmsReceiver* rx, unsigned age) {
    return (rx->chips[TPMS_WORDS - 1 - (age >> 5)] >> (age & 31)) & 1;
}

// The newest 144 chips: 16 preamble chips, then 64 Manchester bits
static bool tpms_ford_check(TpmsReceiver* rx) {
    if(rx->valid < TPMS_FORD_FRAME_CHIPS) return false;
    uint32_t preamble = rx->chips[0] & 0xFFFF;
    // Polarity: with the chips as rtl_433 has them (before its
    // bitbuffer_invert) a data bit is its first chip; with all chips inverted
    // it is the second one. `flip` turns either case into "first chip".
    uint32_t flip;
    if(preamble == TPMS_FORD_PREAMBLE) {
        flip = 0;
    } else if(preamble == (TPMS_FORD_PREAMBLE ^ 0xFFFF)) {
        flip = 1;
    } else {
        return false;
    }

    uint8_t bytes[8];
    unsigned age = 2 * 64; // One past the oldest data chip
    for(int i = 0; i < 8; i++) {
        uint8_t byte = 0;
        for(int bit = 0; bit < 8; bit++) {
            uint32_t first = tpms_chip(rx, --age);
            uint32_t second = tpms_chip(rx, --age);
            if(first == second) return false; // Not Manchester
            byte = (uint8_t)((byte << 1) | (first ^ flip));
        }
        bytes[i] = byte;
    }
    return tpms_ford_parse(bytes, &rx->reading);
}

// The newest 155 chips: 11 sync chips, then 72 differential Manchester bits
static bool tpms_toyota_check(TpmsReceiver* rx) {
    if(rx->valid < TPMS_TOYOTA_FRAME_CHIPS) return false;
    uint32_t preamble = (rx->chips[0] >> 16) & 0x7FF;
    uint32_t previous; // The chip before the data: the last sync chip
    if(preamble == TPMS_TOYOTA_PREAMBLE) {
        previous = 1;
    } else if(preamble == (TPMS_TOYOTA_PREAMBLE ^ 0x7FF)) {
        previous = 0;
    } else {
        return false;
    }

    uint8_t bytes[9];
    unsigned age = 2 * 72;
    for(int i = 0; i < 9; i++) {
        uint8_t byte = 0;
        for(int bit = 0; bit < 8; bit++) {
            uint32_t first = tpms_chip(rx, --age);
            uint32_t second = tpms_chip(rx, --age);
            if(first == previous) return false; // No level change at the bit boundary
            byte = (uint8_t)((byte << 1) | (first == second ? 1U : 0U));
            previous = second;
        }
        bytes[i] = byte;
    }
    return tpms_toyota_parse(bytes, &rx->reading);
}

static bool tpms_push(TpmsReceiver* rx, TpmsSensor sensor, bool chip) {
    for(int i = 0; i < TPMS_WORDS - 1; i++) {
        rx->chips[i] = (rx->chips[i] << 1) | (rx->chips[i + 1] >> 31);
    }
    rx->chips[TPMS_WORDS - 1] = (rx->chips[TPMS_WORDS - 1] << 1) | (chip ? UINT32_C(1) : UINT32_C(0));
    if(rx->valid < 0xFF) rx->valid++;
    return sensor == TpmsSensorFord ? tpms_ford_check(rx) : tpms_toyota_check(rx);
}

bool tpms_receiver_feed(
    TpmsReceiver* rx,
    TpmsSensor sensor,
    bool level,
    uint32_t duration,
    int32_t high_bias) {
    int32_t length;
    if(duration > UINT32_C(100000)) {
        length = 100000;
    } else {
        length = (int32_t)duration + (level ? high_bias : -high_bias);
    }

    if(length < TPMS_CHIP_MIN_US) {
        rx->valid = 0;
        return false;
    }

    int32_t run = (length + TPMS_CHIP_US / 2) / TPMS_CHIP_US;
    if(run > TPMS_MAX_RUN) {
        // Not part of a frame. Its first chip may still be the last chip of
        // one (the transmission ends and the line stays where it was): take
        // that chip, then start over.
        bool ready = tpms_push(rx, sensor, level);
        rx->valid = 0;
        return ready;
    }

    bool ready = false;
    for(int32_t i = 0; i < run; i++) {
        if(tpms_push(rx, sensor, level)) ready = true;
    }
    return ready;
}

// ---------------------------------------------------------------------------
// Text
// ---------------------------------------------------------------------------

size_t tpms_reading_format(
    const char* name,
    const TpmsReading* reading,
    char* out,
    size_t out_size) {
    int32_t pressure = reading->pressure_dkpa;
    const char* sign = pressure < 0 ? "-" : "";
    if(pressure < 0) pressure = -pressure;

    int written;
    if(reading->temperature_c == TPMS_NO_TEMPERATURE) {
        written = snprintf(
            out,
            out_size,
            "%s\nId:%08lX\nkPa:%s%ld.%ld\nFlags:%02X",
            name,
            (unsigned long)reading->id,
            sign,
            (long)(pressure / 10),
            (long)(pressure % 10),
            (unsigned)reading->flags);
    } else {
        written = snprintf(
            out,
            out_size,
            "%s\nId:%08lX\nkPa:%s%ld.%ld\nTemp:%dC\nFlags:%02X",
            name,
            (unsigned long)reading->id,
            sign,
            (long)(pressure / 10),
            (long)(pressure % 10),
            (int)reading->temperature_c,
            (unsigned)reading->flags);
    }
    if(written < 0) return 0;
    if((size_t)written >= out_size) return out_size ? out_size - 1 : 0;
    return (size_t)written;
}
