/**
 * Weather sensor decoders (Acurite 592TXR, Acurite 606TX, LaCrosse
 * TX141TH-Bv2) - SubGhzProtocol glue around weather_codec.c.
 *
 * Receive-only. 433.92 MHz, OOK: the stock SubGhzPresetOok650 /
 * SubGhzPresetOok270 presets are what these sensors need.
 *
 * A sensor repeats its frame 3 to 12 times in one transmission. Only the first
 * good copy is reported: the same reading within WEATHER_REPEAT_MS is dropped.
 */

#include "flock_subghz_decoders.h"
#include "weather_codec.h"

#include <furi.h>
#include <lib/subghz/protocols/base.h>
#include <stdlib.h>
#include <string.h>

// The longest transmission is the TX141TH-Bv2's 12 repeats, about 0.4 s
#define WEATHER_REPEAT_MS 1000

typedef bool (*FlockWeatherFeed)(WeatherReceiver* rx, bool level, uint32_t duration);

typedef struct {
    SubGhzProtocolDecoderBase base;
    FlockWeatherFeed feed;
    WeatherReceiver rx;
    WeatherReading reported; // Last reading passed on
    uint32_t reported_tick;
    bool has_reported;
} FlockDecoderWeather;

static void* flock_decoder_weather_alloc(const SubGhzProtocol* protocol, FlockWeatherFeed feed) {
    FlockDecoderWeather* instance = malloc(sizeof(FlockDecoderWeather));
    instance->base.protocol = protocol;
    instance->feed = feed;
    weather_receiver_reset(&instance->rx);
    instance->has_reported = false;
    return instance;
}

static void* flock_decoder_acurite_592txr_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    return flock_decoder_weather_alloc(&flock_protocol_acurite_592txr, acurite_592txr_feed);
}

static void* flock_decoder_acurite_606tx_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    return flock_decoder_weather_alloc(&flock_protocol_acurite_606tx, acurite_606tx_feed);
}

static void* flock_decoder_lacrosse_tx141thbv2_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    return flock_decoder_weather_alloc(
        &flock_protocol_lacrosse_tx141thbv2, lacrosse_tx141thbv2_feed);
}

static void flock_decoder_weather_free(void* context) {
    furi_assert(context);
    free(context);
}

static void flock_decoder_weather_reset(void* context) {
    furi_assert(context);
    FlockDecoderWeather* instance = context;
    // The repeat filter is kept: a reset (lost pulses) in the middle of a
    // transmission must not let its next copy through as a new reading
    weather_receiver_reset(&instance->rx);
}

static void flock_decoder_weather_feed(void* context, bool level, uint32_t duration) {
    furi_assert(context);
    FlockDecoderWeather* instance = context;
    if(!instance->feed(&instance->rx, level, duration)) return;

    const WeatherReading* reading = &instance->rx.reading;
    uint32_t now = furi_get_tick();
    if(instance->has_reported &&
       (now - instance->reported_tick) < furi_ms_to_ticks(WEATHER_REPEAT_MS) &&
       reading->id == instance->reported.id && reading->channel == instance->reported.channel &&
       reading->temperature_dc == instance->reported.temperature_dc &&
       reading->humidity == instance->reported.humidity &&
       reading->battery_ok == instance->reported.battery_ok) {
        return;
    }
    instance->reported = *reading;
    instance->reported_tick = now;
    instance->has_reported = true;

    if(instance->base.callback) {
        instance->base.callback(&instance->base, instance->base.context);
    }
}

static uint8_t flock_decoder_weather_get_hash_data(void* context) {
    furi_assert(context);
    FlockDecoderWeather* instance = context;
    const WeatherReading* reading = &instance->reported;
    return (uint8_t)(reading->id ^ (reading->id >> 8) ^ reading->channel ^
                     (uint16_t)reading->temperature_dc ^ reading->humidity);
}

static void flock_decoder_weather_get_string(void* context, FuriString* output) {
    furi_assert(context);
    FlockDecoderWeather* instance = context;
    char text[72]; // Longest text is 61 characters
    weather_reading_format(
        instance->base.protocol->name, &instance->reported, text, sizeof(text));
    furi_string_set_str(output, text);
}

// Saving to / loading from a .sub file is not supported (nothing can be sent)
static SubGhzProtocolStatus flock_decoder_weather_serialize(
    void* context,
    FlipperFormat* flipper_format,
    SubGhzRadioPreset* preset) {
    UNUSED(context);
    UNUSED(flipper_format);
    UNUSED(preset);
    return SubGhzProtocolStatusError;
}

static SubGhzProtocolStatus
    flock_decoder_weather_deserialize(void* context, FlipperFormat* flipper_format) {
    UNUSED(context);
    UNUSED(flipper_format);
    return SubGhzProtocolStatusError;
}

#define FLOCK_WEATHER_PROTOCOL(symbol, protocol_name, alloc_fn)                           \
    static const SubGhzProtocolDecoder symbol##_decoder = {                               \
        .alloc = alloc_fn,                                                                \
        .free = flock_decoder_weather_free,                                               \
        .feed = flock_decoder_weather_feed,                                               \
        .reset = flock_decoder_weather_reset,                                             \
        .get_hash_data = flock_decoder_weather_get_hash_data,                             \
        .get_string = flock_decoder_weather_get_string,                                   \
        .serialize = flock_decoder_weather_serialize,                                     \
        .deserialize = flock_decoder_weather_deserialize,                                 \
    };                                                                                    \
    const SubGhzProtocol symbol = {                                                       \
        .name = protocol_name,                                                            \
        .type = SubGhzProtocolWeatherStation,                                             \
        .flag = SubGhzProtocolFlag_433 | SubGhzProtocolFlag_AM |                          \
                SubGhzProtocolFlag_Decodable | FLOCK_SUBGHZ_FLAG_WEATHER,                 \
        .encoder = NULL,                                                                  \
        .decoder = &symbol##_decoder,                                                     \
    }

FLOCK_WEATHER_PROTOCOL(
    flock_protocol_acurite_592txr,
    FLOCK_PROTOCOL_ACURITE_592TXR_NAME,
    flock_decoder_acurite_592txr_alloc);
FLOCK_WEATHER_PROTOCOL(
    flock_protocol_acurite_606tx,
    FLOCK_PROTOCOL_ACURITE_606TX_NAME,
    flock_decoder_acurite_606tx_alloc);
FLOCK_WEATHER_PROTOCOL(
    flock_protocol_lacrosse_tx141thbv2,
    FLOCK_PROTOCOL_LACROSSE_TX141THBV2_NAME,
    flock_decoder_lacrosse_tx141thbv2_alloc);
