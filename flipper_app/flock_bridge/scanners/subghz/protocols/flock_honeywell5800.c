/**
 * Honeywell 5800 series / 2GIG alarm sensor decoder - SubGhzProtocol glue
 * around honeywell5800_codec.c.
 *
 * Receive-only. 345 MHz, OOK: the stock SubGhzPresetOok650 preset.
 *
 * A sensor repeats its packet several times per event (six in the
 * recordings). Only the first good copy is reported: the same packet within
 * HONEYWELL5800_REPEAT_MS is dropped.
 */

#include "flock_subghz_decoders.h"
#include "honeywell5800_codec.h"

#include <furi.h>
#include <lib/subghz/protocols/base.h>
#include <stdlib.h>

// Six repeats take about 0.8 s in the recordings
#define HONEYWELL5800_REPEAT_MS 1500

typedef struct {
    SubGhzProtocolDecoderBase base;
    Honeywell5800Receiver rx;
    Honeywell5800Frame reported; // Last packet passed on
    uint32_t reported_tick;
    bool has_reported;
} FlockDecoderHoneywell5800;

static void* flock_decoder_honeywell5800_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    FlockDecoderHoneywell5800* instance = malloc(sizeof(FlockDecoderHoneywell5800));
    instance->base.protocol = &flock_protocol_honeywell5800;
    honeywell5800_receiver_reset(&instance->rx);
    instance->has_reported = false;
    return instance;
}

static void flock_decoder_honeywell5800_free(void* context) {
    furi_assert(context);
    free(context);
}

static void flock_decoder_honeywell5800_reset(void* context) {
    furi_assert(context);
    FlockDecoderHoneywell5800* instance = context;
    // The repeat filter is kept (see flock_weather.c)
    honeywell5800_receiver_reset(&instance->rx);
}

static void flock_decoder_honeywell5800_feed(void* context, bool level, uint32_t duration) {
    furi_assert(context);
    FlockDecoderHoneywell5800* instance = context;
    if(!honeywell5800_receiver_feed(&instance->rx, level, duration)) return;

    const Honeywell5800Frame* frame = &instance->rx.frame;
    uint32_t now = furi_get_tick();
    if(instance->has_reported &&
       (now - instance->reported_tick) < furi_ms_to_ticks(HONEYWELL5800_REPEAT_MS) &&
       frame->id == instance->reported.id && frame->channel == instance->reported.channel &&
       frame->event == instance->reported.event) {
        return;
    }
    instance->reported = *frame;
    instance->reported_tick = now;
    instance->has_reported = true;

    if(instance->base.callback) {
        instance->base.callback(&instance->base, instance->base.context);
    }
}

static uint8_t flock_decoder_honeywell5800_get_hash_data(void* context) {
    furi_assert(context);
    FlockDecoderHoneywell5800* instance = context;
    const Honeywell5800Frame* frame = &instance->reported;
    return (uint8_t)(frame->id ^ (frame->id >> 8) ^ (frame->id >> 16) ^ frame->channel ^
                     frame->event);
}

static void flock_decoder_honeywell5800_get_string(void* context, FuriString* output) {
    furi_assert(context);
    FlockDecoderHoneywell5800* instance = context;
    char text[96]; // Longest text is 83 characters
    honeywell5800_frame_format(&instance->reported, text, sizeof(text));
    furi_string_set_str(output, text);
}

// Saving to / loading from a .sub file is not supported (nothing can be sent)
static SubGhzProtocolStatus flock_decoder_honeywell5800_serialize(
    void* context,
    FlipperFormat* flipper_format,
    SubGhzRadioPreset* preset) {
    UNUSED(context);
    UNUSED(flipper_format);
    UNUSED(preset);
    return SubGhzProtocolStatusError;
}

static SubGhzProtocolStatus
    flock_decoder_honeywell5800_deserialize(void* context, FlipperFormat* flipper_format) {
    UNUSED(context);
    UNUSED(flipper_format);
    return SubGhzProtocolStatusError;
}

static const SubGhzProtocolDecoder flock_protocol_honeywell5800_decoder = {
    .alloc = flock_decoder_honeywell5800_alloc,
    .free = flock_decoder_honeywell5800_free,
    .feed = flock_decoder_honeywell5800_feed,
    .reset = flock_decoder_honeywell5800_reset,
    .get_hash_data = flock_decoder_honeywell5800_get_hash_data,
    .get_string = flock_decoder_honeywell5800_get_string,
    .serialize = flock_decoder_honeywell5800_serialize,
    .deserialize = flock_decoder_honeywell5800_deserialize,
};

const SubGhzProtocol flock_protocol_honeywell5800 = {
    .name = FLOCK_PROTOCOL_HONEYWELL5800_NAME,
    .type = SubGhzProtocolTypeStatic,
    // The SDK has no 345 MHz flag; _315 is its flag for the 300-348 MHz band
    .flag = SubGhzProtocolFlag_315 | SubGhzProtocolFlag_AM | SubGhzProtocolFlag_Decodable |
            FLOCK_SUBGHZ_FLAG_ALARM,
    .encoder = NULL,
    .decoder = &flock_protocol_honeywell5800_decoder,
};
