/**
 * POCSAG pager decoder - SubGhzProtocol glue around pocsag_codec.c.
 *
 * Receive-only. Needs a 2-FSK preset: flock_subghz_preset_pocsag
 * (flock_subghz_presets.h).
 *
 * feed() runs on the Sub-GHz scanner's worker thread (not in the capture
 * interrupt: the scanner queues the pulses). It does integer arithmetic only
 * and no allocation; a finished message is reported from the same thread
 * through the receiver callback, which then calls get_string().
 */

#include "flock_subghz_decoders.h"
#include "pocsag_codec.h"

#include <furi.h>
#include <lib/subghz/protocols/base.h>
#include <stdlib.h>

typedef struct {
    SubGhzProtocolDecoderBase base;
    PocsagReceiver rx;
} FlockDecoderPocsag;

static void* flock_decoder_pocsag_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    FlockDecoderPocsag* instance = malloc(sizeof(FlockDecoderPocsag));
    instance->base.protocol = &flock_protocol_pocsag;
    pocsag_receiver_reset(&instance->rx);
    return instance;
}

static void flock_decoder_pocsag_free(void* context) {
    furi_assert(context);
    free(context);
}

static void flock_decoder_pocsag_reset(void* context) {
    furi_assert(context);
    FlockDecoderPocsag* instance = context;
    // Called on a frequency hop or after lost pulses: a message that was
    // being received cannot be completed
    pocsag_receiver_reset(&instance->rx);
}

static void flock_decoder_pocsag_feed(void* context, bool level, uint32_t duration) {
    furi_assert(context);
    FlockDecoderPocsag* instance = context;
    if(pocsag_receiver_feed(&instance->rx, level, duration) && instance->base.callback) {
        instance->base.callback(&instance->base, instance->base.context);
    }
}

static uint8_t flock_decoder_pocsag_get_hash_data(void* context) {
    furi_assert(context);
    FlockDecoderPocsag* instance = context;
    const PocsagMessage* message = &instance->rx.done;
    uint8_t hash = (uint8_t)(message->ric ^ (message->ric >> 8) ^ (message->ric >> 16));
    for(uint8_t i = 0; i < message->length; i++) hash ^= (uint8_t)message->text[i];
    return hash;
}

static void flock_decoder_pocsag_get_string(void* context, FuriString* output) {
    furi_assert(context);
    FlockDecoderPocsag* instance = context;
    // 52 characters of header + POCSAG_TEXT_MAX
    char text[56 + POCSAG_TEXT_MAX];
    pocsag_message_format(&instance->rx.done, text, sizeof(text));
    furi_string_set_str(output, text);
}

// Saving to / loading from a .sub file is not supported (nothing can be sent)
static SubGhzProtocolStatus flock_decoder_pocsag_serialize(
    void* context,
    FlipperFormat* flipper_format,
    SubGhzRadioPreset* preset) {
    UNUSED(context);
    UNUSED(flipper_format);
    UNUSED(preset);
    return SubGhzProtocolStatusError;
}

static SubGhzProtocolStatus
    flock_decoder_pocsag_deserialize(void* context, FlipperFormat* flipper_format) {
    UNUSED(context);
    UNUSED(flipper_format);
    return SubGhzProtocolStatusError;
}

static const SubGhzProtocolDecoder flock_protocol_pocsag_decoder = {
    .alloc = flock_decoder_pocsag_alloc,
    .free = flock_decoder_pocsag_free,
    .feed = flock_decoder_pocsag_feed,
    .reset = flock_decoder_pocsag_reset,
    .get_hash_data = flock_decoder_pocsag_get_hash_data,
    .get_string = flock_decoder_pocsag_get_string,
    .serialize = flock_decoder_pocsag_serialize,
    .deserialize = flock_decoder_pocsag_deserialize,
};

const SubGhzProtocol flock_protocol_pocsag = {
    .name = FLOCK_PROTOCOL_POCSAG_NAME,
    .type = SubGhzProtocolTypeStatic,
    .flag = SubGhzProtocolFlag_433 | SubGhzProtocolFlag_FM | SubGhzProtocolFlag_Decodable |
            FLOCK_SUBGHZ_FLAG_POCSAG,
    .encoder = NULL,
    .decoder = &flock_protocol_pocsag_decoder,
};
