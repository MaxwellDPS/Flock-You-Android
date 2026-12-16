#pragma once

/**
 * Weather / temperature sensor receivers - pure logic.
 *
 * No Furi / SDK dependency: compiles on the host
 * (tests/unit/test_subghz_decoders.c). The Sub-GHz glue is flock_weather.c.
 *
 * The SDK's Sub-GHz registry has no weather sensors at all (the Flipper
 * "Weather Station" is a separate application with its own decoders), so
 * three 433.92 MHz OOK sensors of the two brands the probe names are decoded
 * here - the ones for which rtl_433_tests has recordings to test against:
 *
 * - Acurite 592TXR "tower" (also 06002RM): temperature + humidity
 * - Acurite 606TX (also Technoline TX960): temperature
 * - LaCrosse TX141TH-Bv2 (also TFA 30.3221.02): temperature + humidity
 *
 * Sources (looked up, not from memory):
 * - rtl_433 (GPL-2.0-or-later) src/devices/acurite.c and lacrosse_tx141x.c:
 *   frame layouts, pulse timings, integrity checks, field scaling. Each
 *   receiver below quotes what it uses.
 *   https://github.com/merbanan/rtl_433/blob/master/src/devices/acurite.c
 *   https://github.com/merbanan/rtl_433/blob/master/src/devices/lacrosse_tx141x.c
 * - rtl_433 src/bit_util.c: the definitions of lfsr_digest8 and
 *   lfsr_digest8_reflect (re-implemented here from the algorithm).
 * - Flipper "Weather Station" (GPL-3.0) protocols/acurite_592txr.c,
 *   acurite_606tx.c, lacrosse_tx141thbv2.c: how the same frames are sliced
 *   from this radio's pulse output.
 *   https://github.com/flipperdevices/flipperzero-good-faps/tree/dev/weather_station/protocols
 * - Pulse timings were checked against the recordings in
 *   https://github.com/merbanan/rtl_433_tests (tests/acurite/Acurite_592TXR,
 *   tests/acurite/Acurite_606TX/05, tests/lacrosse/04).
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define WEATHER_NO_HUMIDITY 0xFF

typedef struct {
    uint16_t id;
    int16_t temperature_dc; // Tenths of a degree Celsius
    uint8_t channel;
    uint8_t humidity;       // Percent, WEATHER_NO_HUMIDITY = sensor has none
    bool battery_ok;
} WeatherReading;

// Shared pulse-pair state: a frame is collected most significant bit first
typedef struct {
    uint32_t last_high;  // Length of the last high pulse (0 = none)
    uint8_t sync_count;
    uint8_t bit_count;
    bool collecting;
    uint8_t data[7];
    WeatherReading reading; // Valid after a feed call returned true
} WeatherReceiver;

void weather_receiver_reset(WeatherReceiver* rx);

/** Feed one pulse (level, microseconds). True = rx->reading holds a new, checked reading. */
bool acurite_592txr_feed(WeatherReceiver* rx, bool level, uint32_t duration);
bool acurite_606tx_feed(WeatherReceiver* rx, bool level, uint32_t duration);
bool lacrosse_tx141thbv2_feed(WeatherReceiver* rx, bool level, uint32_t duration);

/** Frame checks and field extraction (exposed for the unit test). */
bool acurite_592txr_parse(const uint8_t b[7], WeatherReading* reading);
bool acurite_606tx_parse(const uint8_t b[4], WeatherReading* reading);
bool lacrosse_tx141thbv2_parse(const uint8_t b[5], WeatherReading* reading);

uint8_t weather_lfsr_digest8(const uint8_t* message, size_t length, uint8_t gen, uint8_t key);
uint8_t weather_lfsr_digest8_reflect(const uint8_t* message, size_t length, uint8_t gen, uint8_t key);

/**
 * Text of a reading in the format the phone parses:
 *   <name>\nId:<hex>\nCh:<n>\nTemp:<signed, one decimal>C\nHum:<n>%\nBatt:<0|1>
 * The Hum line is left out for a sensor without humidity. Batt 1 = battery ok.
 */
size_t weather_reading_format(
    const char* name,
    const WeatherReading* reading,
    char* out,
    size_t out_size);

#ifdef __cplusplus
}
#endif
