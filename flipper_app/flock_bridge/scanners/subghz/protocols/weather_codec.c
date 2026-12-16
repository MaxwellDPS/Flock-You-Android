/**
 * Weather / temperature sensor receivers - pure logic. Sources: weather_codec.h.
 *
 * All three sensors are on-off keyed. A receiver looks at pulse pairs (a high
 * pulse and the low that follows it). The windows are wide on purpose: the
 * Flipper's capture reports a high pulse about 16 us short and a low about
 * 16 us long (see flock_ert_scm.c), and real sensors are off by more.
 */

#include "weather_codec.h"

#include <stdio.h>
#include <string.h>

#define IN_RANGE(value, low, high) ((value) >= (low) && (value) <= (high))

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

// rtl_433 bit_util.c lfsr_digest8(): for every message bit, MSB first, XOR the
// key into the sum if the bit is set; then shift the key right, applying the
// generator when a 1 drops out.
uint8_t weather_lfsr_digest8(const uint8_t* message, size_t length, uint8_t gen, uint8_t key) {
    uint8_t sum = 0;
    for(size_t k = 0; k < length; k++) {
        for(int bit = 7; bit >= 0; bit--) {
            if((message[k] >> bit) & 1) sum ^= key;
            key = (key & 1) ? (uint8_t)((key >> 1) ^ gen) : (uint8_t)(key >> 1);
        }
    }
    return sum;
}

// rtl_433 bit_util.c lfsr_digest8_reflect(): the mirror image - last byte
// first, LSB first, key shifted left.
uint8_t
    weather_lfsr_digest8_reflect(const uint8_t* message, size_t length, uint8_t gen, uint8_t key) {
    uint8_t sum = 0;
    for(size_t k = length; k-- > 0;) {
        for(int bit = 0; bit < 8; bit++) {
            if((message[k] >> bit) & 1) sum ^= key;
            key = (key & 0x80) ? (uint8_t)((key << 1) ^ gen) : (uint8_t)(key << 1);
        }
    }
    return sum;
}

static bool weather_even_parity(uint8_t byte) {
    byte ^= byte >> 4;
    byte ^= byte >> 2;
    byte ^= byte >> 1;
    return (byte & 1) == 0;
}

void weather_receiver_reset(WeatherReceiver* rx) {
    memset(rx, 0, sizeof(*rx));
}

static void weather_restart(WeatherReceiver* rx) {
    rx->sync_count = 0;
    rx->bit_count = 0;
    rx->collecting = false;
}

static void weather_begin(WeatherReceiver* rx) {
    rx->bit_count = 0;
    rx->collecting = true;
    memset(rx->data, 0, sizeof(rx->data));
}

static void weather_add_bit(WeatherReceiver* rx, bool bit) {
    if(rx->bit_count >= sizeof(rx->data) * 8) return;
    if(bit) rx->data[rx->bit_count / 8] |= (uint8_t)(0x80 >> (rx->bit_count % 8));
    rx->bit_count++;
}

// ---------------------------------------------------------------------------
// Acurite 592TXR tower sensor
// ---------------------------------------------------------------------------
// rtl_433 acurite.c, "Acurite 592TXR Temperature Humidity sensor decoder":
//
//   Byte 0     Byte 1     Byte 2     Byte 3     Byte 4     Byte 5     Byte 6
//   CCII IIII  IIII IIII  pB00 0100  pHHH HHHH  p??T TTTT  pTTT TTTT  KKKK KKKK
//
//   C channel (00 = C, 10 = B, 11 = A, 01 invalid), I 14-bit ID, B battery ok,
//   message type 0x04, H humidity %, T temperature = (raw - 1000) / 10 C from
//   14 bits (7 from byte 4, 7 from byte 5), p even parity, K = sum of bytes
//   0-5. Humidity 127 = no humidity sensor (592TX).
//
// r_device acurite_txr: OOK PWM, short pulse 220 us + 392 us gap, long pulse
// 408 us + 204 us gap, sync pulse 620 us + 596 us gap (four of them before the
// data), packet gap 2192 us, three repeats. A long pulse is a 1.

#define ACURITE_592TXR_BITS 56

bool acurite_592txr_parse(const uint8_t b[7], WeatherReading* reading) {
    uint8_t sum = 0;
    for(int i = 0; i < 6; i++) sum = (uint8_t)(sum + b[i]);
    if(sum != b[6]) return false;
    for(int i = 2; i <= 5; i++) {
        if(!weather_even_parity(b[i])) return false;
    }
    if((b[2] & 0x3F) != 0x04) return false; // Not a tower sensor message

    uint8_t channel_raw = b[0] >> 6;
    if(channel_raw == 1) return false;
    uint8_t humidity = b[3] & 0x7F;
    if(humidity > 100 && humidity != 127) return false;
    int32_t temperature = (int32_t)(((b[4] & 0x7F) << 7) | (b[5] & 0x7F)) - 1000;
    if(temperature < -400 || temperature > 700) return false; // Specified range

    // A = 1, B = 2, C = 3
    reading->channel = channel_raw == 3 ? 1 : (channel_raw == 2 ? 2 : 3);
    reading->id = (uint16_t)(((b[0] & 0x3F) << 8) | b[1]);
    reading->battery_ok = (b[2] & 0x40) != 0;
    reading->humidity = humidity == 127 ? WEATHER_NO_HUMIDITY : humidity;
    reading->temperature_dc = (int16_t)temperature;
    return true;
}

bool acurite_592txr_feed(WeatherReceiver* rx, bool level, uint32_t duration) {
    if(level) {
        rx->last_high = duration;
        return false;
    }
    uint32_t high = rx->last_high;
    rx->last_high = 0;

    if(IN_RANGE(high, 480, 760) && IN_RANGE(duration, 460, 760)) {
        // Sync pulse. Three of the four are enough (the first is often cut
        // short while the receiver's gain settles).
        if(rx->sync_count < 255) rx->sync_count++;
        if(rx->sync_count >= 3) weather_begin(rx);
        return false;
    }
    if(!rx->collecting) {
        rx->sync_count = 0;
        return false;
    }

    if(IN_RANGE(high, 120, 314) && IN_RANGE(duration, 280, 520)) {
        weather_add_bit(rx, false);
    } else if(IN_RANGE(high, 315, 500) && IN_RANGE(duration, 100, 300)) {
        weather_add_bit(rx, true);
    } else {
        weather_restart(rx);
        return false;
    }

    if(rx->bit_count < ACURITE_592TXR_BITS) return false;
    bool ok = acurite_592txr_parse(rx->data, &rx->reading);
    weather_restart(rx);
    return ok;
}

// ---------------------------------------------------------------------------
// Acurite 606TX
// ---------------------------------------------------------------------------
// rtl_433 acurite.c, "Acurite 606TX / Technoline TX960 Temperature sensor":
//
//   Byte 0    Byte 1    Byte 2    Byte 3
//   IIIIIIII  BbCCTTTT  TTTTTTTT  KKKKKKKK   (+ one final bit)
//
//   I ID (changes with the batteries), B battery ok, b button, C channel
//   (reported as C + 1), T temperature, 12 bits signed, 0.1 C,
//   K = lfsr_digest8(bytes 0-2, gen 0x98, key 0xF1). All-zero frames are
//   rejected. Specified range -40..70 C.
//
// r_device acurite_606: OOK PPM, short gap 2000 us = 0, long gap 4000 us = 1,
// gap limit 7000 us. In the recordings the pulses are about 480 us and a gap
// of about 9100 us precedes every repeat.

#define ACURITE_606TX_BITS 32

bool acurite_606tx_parse(const uint8_t b[4], WeatherReading* reading) {
    if(b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == 0) return false;
    if(weather_lfsr_digest8(b, 3, 0x98, 0xF1) != b[3]) return false;

    int32_t temperature = ((b[1] & 0x0F) << 8) | b[2];
    if(temperature & 0x800) temperature -= 0x1000; // Sign-extend 12 bits
    if(temperature < -400 || temperature > 700) return false;

    reading->id = b[0];
    reading->battery_ok = (b[1] & 0x80) != 0;
    reading->channel = (uint8_t)(((b[1] & 0x30) >> 4) + 1);
    reading->humidity = WEATHER_NO_HUMIDITY;
    reading->temperature_dc = (int16_t)temperature;
    return true;
}

bool acurite_606tx_feed(WeatherReceiver* rx, bool level, uint32_t duration) {
    if(level) {
        rx->last_high = duration;
        return false;
    }
    uint32_t high = rx->last_high;
    rx->last_high = 0;

    if(!IN_RANGE(high, 250, 800)) {
        weather_restart(rx);
        return false;
    }
    if(IN_RANGE(duration, 7000, 10500)) {
        // The gap before a repeat
        weather_begin(rx);
        return false;
    }
    if(!rx->collecting) return false;

    if(IN_RANGE(duration, 1400, 2800)) {
        weather_add_bit(rx, false);
    } else if(IN_RANGE(duration, 3200, 4800)) {
        weather_add_bit(rx, true);
    } else {
        weather_restart(rx);
        return false;
    }

    if(rx->bit_count < ACURITE_606TX_BITS) return false;
    bool ok = acurite_606tx_parse(rx->data, &rx->reading);
    weather_restart(rx);
    return ok;
}

// ---------------------------------------------------------------------------
// LaCrosse TX141TH-Bv2
// ---------------------------------------------------------------------------
// rtl_433 lacrosse_tx141x.c:
//
//   [id] [id] [flags] [temp] [temp] [temp] [humi] [humi] [chk] [chk]   (nibbles)
//
//   id 8 bits (new at every power-up, never 0), flags: bit 7 battery low,
//   bit 6 test button, bits 5-4 channel; temperature 12 bits = C * 10 + 500;
//   humidity 8 bits (1-100); chk = lfsr_digest8_reflect(bytes 0-3, gen 0x31,
//   key 0xF4). Temperature is accepted from -40 to 140 C.
//
// "OOK modulated PWM with fixed period of 625 us for data bits, preambled by
// four long startbit pulses" of 833 us high + 833 us low. "A logical 1 is
// 417 us of high followed by 208 us of low. A logical 0 is 208 us of high
// followed by 417 us of low." 40 data bits, 12 repeats (some variants 4).
// rtl_433 notes rebrands with slightly longer timing, and the recording in
// rtl_433_tests has a 710 us period with shorter highs, so a bit is decided
// by the share of the period that is high, not by absolute lengths.

#define LACROSSE_TX141TH_BITS 40

bool lacrosse_tx141thbv2_parse(const uint8_t b[5], WeatherReading* reading) {
    if(weather_lfsr_digest8_reflect(b, 4, 0x31, 0xF4) != b[4]) return false;
    if(b[0] == 0) return false;
    uint8_t humidity = b[3];
    if(humidity == 0 || humidity > 100) return false;
    int32_t temperature = (int32_t)(((b[1] & 0x0F) << 8) | b[2]) - 500;
    if(temperature < -400 || temperature > 1400) return false;

    reading->id = b[0];
    reading->battery_ok = (b[1] & 0x80) == 0;
    reading->channel = (b[1] & 0x30) >> 4;
    reading->humidity = humidity;
    reading->temperature_dc = (int16_t)temperature;
    return true;
}

bool lacrosse_tx141thbv2_feed(WeatherReceiver* rx, bool level, uint32_t duration) {
    if(level) {
        rx->last_high = duration;
        return false;
    }
    uint32_t high = rx->last_high;
    rx->last_high = 0;

    if(IN_RANGE(high, 600, 1000) && IN_RANGE(duration, 650, 1150)) {
        // Preamble pulse; three of the four are enough
        if(rx->sync_count < 255) rx->sync_count++;
        if(rx->sync_count >= 3) weather_begin(rx);
        return false;
    }
    if(!rx->collecting) {
        rx->sync_count = 0;
        return false;
    }

    uint32_t period = high + duration;
    if(high < 60 || !IN_RANGE(period, 480, 820)) {
        weather_restart(rx);
        return false;
    }
    // High for more than 40 % of the period = 1 (nominal: 67 % / 33 %)
    weather_add_bit(rx, high * 5 >= period * 2);

    if(rx->bit_count < LACROSSE_TX141TH_BITS) return false;
    bool ok = lacrosse_tx141thbv2_parse(rx->data, &rx->reading);
    weather_restart(rx);
    return ok;
}

// ---------------------------------------------------------------------------
// Text
// ---------------------------------------------------------------------------

size_t weather_reading_format(
    const char* name,
    const WeatherReading* reading,
    char* out,
    size_t out_size) {
    int32_t temperature = reading->temperature_dc;
    const char* sign = temperature < 0 ? "-" : "";
    if(temperature < 0) temperature = -temperature;

    int written;
    if(reading->humidity == WEATHER_NO_HUMIDITY) {
        written = snprintf(
            out,
            out_size,
            "%s\nId:%X\nCh:%u\nTemp:%s%ld.%ldC\nBatt:%u",
            name,
            (unsigned)reading->id,
            (unsigned)reading->channel,
            sign,
            (long)(temperature / 10),
            (long)(temperature % 10),
            reading->battery_ok ? 1U : 0U);
    } else {
        written = snprintf(
            out,
            out_size,
            "%s\nId:%X\nCh:%u\nTemp:%s%ld.%ldC\nHum:%u%%\nBatt:%u",
            name,
            (unsigned)reading->id,
            (unsigned)reading->channel,
            sign,
            (long)(temperature / 10),
            (long)(temperature % 10),
            (unsigned)reading->humidity,
            reading->battery_ok ? 1U : 0U);
    }
    if(written < 0) return 0;
    if((size_t)written >= out_size) return out_size ? out_size - 1 : 0;
    return (size_t)written;
}
