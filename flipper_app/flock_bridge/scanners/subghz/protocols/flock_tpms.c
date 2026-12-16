/**
 * Tyre pressure sensor decoders (Ford, Toyota PMV-C210) - SubGhzProtocol glue
 * around tpms_codec.c.
 *
 * Receive-only. EXPERIMENTAL: the bit logic is tested on the host against
 * real recordings (tests/unit/test_tpms_decoders.c), but nothing here has been
 * tried on a Flipper. 2-FSK with 52 us chips: it can only work with
 * flock_subghz_preset_tpms - read flock_subghz_presets.h - at
 * FLOCK_SUBGHZ_FREQ_TPMS_315 or FLOCK_SUBGHZ_FREQ_TPMS_433.
 *
 * Capture skew: the SDK's pulse capture reports every high pulse about 16 us
 * short and every low pulse about 16 us long (derived from the firmware
 * source, not measured - see flock_ert_scm.c). A 52 us chip then arrives as
 * 36 us high / 68 us low, which still rounds to one chip, but with only 10 us
 * to spare. As in flock_ert_scm.c two receivers run side by side, one that
 * puts the 16 us back and one that takes the durations as they are; in the
 * host test the first reads the recordings with a skew of 3..29 us, the
 * second with -13..13 us.
 *
 * A sensor sends its frame several times in one transmission (rtl_433
 * tpms_ford.c: "Typically a transmission is sent 4 times"; three copies about
 * 150 ms apart in the recordings). Only the first good copy is reported: the
 * same reading within TPMS_REPEAT_MS is dropped.
 */

#include "flock_subghz_decoders.h"
#include "tpms_codec.h"

#include <furi.h>
#include <lib/subghz/protocols/base.h>
#include <stdlib.h>

#define TPMS_FLIPPER_HIGH_BIAS_US 16

#define TPMS_RECEIVERS 2
static const int8_t flock_tpms_bias[TPMS_RECEIVERS] = {TPMS_FLIPPER_HIGH_BIAS_US, 0};

#define TPMS_REPEAT_MS 1000

typedef struct {
    SubGhzProtocolDecoderBase base;
    TpmsReceiver rx[TPMS_RECEIVERS];
    TpmsReading reported; // Last reading passed on
    uint32_t reported_tick;
    uint8_t sensor; // TpmsSensor
    bool has_reported;
} FlockDecoderTpms;

static void* flock_decoder_tpms_alloc(const SubGhzProtocol* protocol, TpmsSensor sensor) {
    FlockDecoderTpms* instance = malloc(sizeof(FlockDecoderTpms));
    instance->base.protocol = protocol;
    instance->sensor = (uint8_t)sensor;
    for(size_t i = 0; i < TPMS_RECEIVERS; i++) tpms_receiver_reset(&instance->rx[i]);
    instance->has_reported = false;
    return instance;
}

static void* flock_decoder_tpms_ford_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    return flock_decoder_tpms_alloc(&flock_protocol_tpms_ford, TpmsSensorFord);
}

static void* flock_decoder_tpms_toyota_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    return flock_decoder_tpms_alloc(&flock_protocol_tpms_toyota, TpmsSensorToyota);
}

static void flock_decoder_tpms_free(void* context) {
    furi_assert(context);
    free(context);
}

static void flock_decoder_tpms_reset(void* context) {
    furi_assert(context);
    FlockDecoderTpms* instance = context;
    // The repeat filter is kept: a reset (lost pulses) in the middle of a
    // transmission must not let its next copy through as a new reading
    for(size_t i = 0; i < TPMS_RECEIVERS; i++) tpms_receiver_reset(&instance->rx[i]);
}

static void flock_decoder_tpms_feed(void* context, bool level, uint32_t duration) {
    furi_assert(context);
    FlockDecoderTpms* instance = context;
    const TpmsReading* reading = NULL;
    for(size_t i = 0; i < TPMS_RECEIVERS; i++) {
        if(tpms_receiver_feed(
               &instance->rx[i],
               (TpmsSensor)instance->sensor,
               level,
               duration,
               flock_tpms_bias[i]) &&
           !reading) {
            reading = &instance->rx[i].reading;
        }
    }
    if(!reading) return;

    uint32_t now = furi_get_tick();
    if(instance->has_reported &&
       (now - instance->reported_tick) < furi_ms_to_ticks(TPMS_REPEAT_MS) &&
       reading->id == instance->reported.id &&
       reading->pressure_dkpa == instance->reported.pressure_dkpa &&
       reading->temperature_c == instance->reported.temperature_c &&
       reading->flags == instance->reported.flags) {
        return;
    }
    instance->reported = *reading;
    instance->reported_tick = now;
    instance->has_reported = true;

    if(instance->base.callback) {
        instance->base.callback(&instance->base, instance->base.context);
    }
}

static uint8_t flock_decoder_tpms_get_hash_data(void* context) {
    furi_assert(context);
    FlockDecoderTpms* instance = context;
    const TpmsReading* reading = &instance->reported;
    uint32_t mix = reading->id ^ (uint16_t)reading->pressure_dkpa ^
                   ((uint32_t)(uint16_t)reading->temperature_c << 8) ^ reading->flags;
    return (uint8_t)(mix ^ (mix >> 8) ^ (mix >> 16) ^ (mix >> 24));
}

static void flock_decoder_tpms_get_string(void* context, FuriString* output) {
    furi_assert(context);
    FlockDecoderTpms* instance = context;
    char text[64]; // Longest text is 52 characters
    tpms_reading_format(instance->base.protocol->name, &instance->reported, text, sizeof(text));
    furi_string_set_str(output, text);
}

// Saving to / loading from a .sub file is not supported (nothing can be sent)
static SubGhzProtocolStatus flock_decoder_tpms_serialize(
    void* context,
    FlipperFormat* flipper_format,
    SubGhzRadioPreset* preset) {
    UNUSED(context);
    UNUSED(flipper_format);
    UNUSED(preset);
    return SubGhzProtocolStatusError;
}

static SubGhzProtocolStatus
    flock_decoder_tpms_deserialize(void* context, FlipperFormat* flipper_format) {
    UNUSED(context);
    UNUSED(flipper_format);
    return SubGhzProtocolStatusError;
}

#define FLOCK_TPMS_PROTOCOL(symbol, protocol_name, alloc_fn)                              \
    static const SubGhzProtocolDecoder symbol##_decoder = {                               \
        .alloc = alloc_fn,                                                                \
        .free = flock_decoder_tpms_free,                                                  \
        .feed = flock_decoder_tpms_feed,                                                  \
        .reset = flock_decoder_tpms_reset,                                                \
        .get_hash_data = flock_decoder_tpms_get_hash_data,                                \
        .get_string = flock_decoder_tpms_get_string,                                      \
        .serialize = flock_decoder_tpms_serialize,                                        \
        .deserialize = flock_decoder_tpms_deserialize,                                    \
    };                                                                                    \
    const SubGhzProtocol symbol = {                                                       \
        .name = protocol_name,                                                            \
        .type = SubGhzProtocolTypeStatic,                                                 \
        .flag = SubGhzProtocolFlag_433 | SubGhzProtocolFlag_315 | SubGhzProtocolFlag_FM | \
                SubGhzProtocolFlag_Decodable | FLOCK_SUBGHZ_FLAG_TPMS,                    \
        .encoder = NULL,                                                                  \
        .decoder = &symbol##_decoder,                                                     \
    }

FLOCK_TPMS_PROTOCOL(
    flock_protocol_tpms_ford,
    FLOCK_PROTOCOL_TPMS_FORD_NAME,
    flock_decoder_tpms_ford_alloc);
FLOCK_TPMS_PROTOCOL(
    flock_protocol_tpms_toyota,
    FLOCK_PROTOCOL_TPMS_TOYOTA_NAME,
    flock_decoder_tpms_toyota_alloc);
