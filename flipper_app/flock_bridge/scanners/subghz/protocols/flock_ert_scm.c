/**
 * Itron ERT SCM (utility meter) decoder - SubGhzProtocol glue around
 * ert_scm_codec.c.
 *
 * Receive-only. EXPERIMENTAL: the bit logic is tested on the host against
 * real recordings, but nothing here has been tried on a Flipper, and whether
 * the radio delivers usable pulses at this chip rate is not known. It can only
 * work with flock_subghz_preset_ert_scm - read flock_subghz_presets.h.
 *
 * What the SDK's pulse capture does with 30.5 us chips
 * ----------------------------------------------------
 * Flipper firmware 1.5.1, targets/f7/furi_hal/furi_hal_subghz.c,
 * furi_hal_subghz_start_async_rx()
 * (https://github.com/flipperdevices/flipperzero-firmware/blob/1.5.1/targets/f7/furi_hal/furi_hal_subghz.c):
 * - TIM2 counts microseconds (prescaler 64 at 64 MHz), so the resolution is
 *   not the limit.
 * - The rising edge (channel 2, which also resets the counter) goes through
 *   an input filter: "LL_TIM_IC_FILTER_FDIV32_N8 // Capture filter:
 *   1/(64000000/64/4/32*8) = 16us". The falling edge (channel 1) has none.
 *   A rising edge is therefore seen 16 us late and a falling edge on time:
 *   every high pulse is reported about 16 us short, every low pulse about
 *   16 us long, and a high shorter than 16 us is not seen at all.
 * A 30.5 us chip arrives as roughly 14.5 us high / 46.5 us low, two chips as
 * 45 / 77. That is still separable once the 16 us are put back, which is what
 * ERT_SCM_FLIPPER_HIGH_BIAS_US does. Because this is derived from the source
 * and not measured, a second receiver runs without the correction; a frame
 * passes the checksum in at most one of them.
 */

#include "flock_subghz_decoders.h"
#include "ert_scm_codec.h"

#include <furi.h>
#include <lib/subghz/protocols/base.h>
#include <stdlib.h>

#define ERT_SCM_FLIPPER_HIGH_BIAS_US 16

#define ERT_SCM_RECEIVERS 2
static const int8_t flock_ert_scm_bias[ERT_SCM_RECEIVERS] = {ERT_SCM_FLIPPER_HIGH_BIAS_US, 0};

typedef struct {
    SubGhzProtocolDecoderBase base;
    ErtScmReceiver rx[ERT_SCM_RECEIVERS];
    ErtScmFrame frame; // Last decoded frame
} FlockDecoderErtScm;

static void* flock_decoder_ert_scm_alloc(SubGhzEnvironment* environment) {
    UNUSED(environment);
    FlockDecoderErtScm* instance = malloc(sizeof(FlockDecoderErtScm));
    instance->base.protocol = &flock_protocol_ert_scm;
    for(size_t i = 0; i < ERT_SCM_RECEIVERS; i++) ert_scm_receiver_reset(&instance->rx[i]);
    return instance;
}

static void flock_decoder_ert_scm_free(void* context) {
    furi_assert(context);
    free(context);
}

static void flock_decoder_ert_scm_reset(void* context) {
    furi_assert(context);
    FlockDecoderErtScm* instance = context;
    for(size_t i = 0; i < ERT_SCM_RECEIVERS; i++) ert_scm_receiver_reset(&instance->rx[i]);
}

static void flock_decoder_ert_scm_feed(void* context, bool level, uint32_t duration) {
    furi_assert(context);
    FlockDecoderErtScm* instance = context;
    bool ready = false;
    for(size_t i = 0; i < ERT_SCM_RECEIVERS; i++) {
        if(ert_scm_receiver_feed(&instance->rx[i], level, duration, flock_ert_scm_bias[i]) &&
           !ready) {
            instance->frame = instance->rx[i].frame;
            ready = true;
        }
    }
    if(ready && instance->base.callback) {
        instance->base.callback(&instance->base, instance->base.context);
    }
}

static uint8_t flock_decoder_ert_scm_get_hash_data(void* context) {
    furi_assert(context);
    FlockDecoderErtScm* instance = context;
    uint32_t mix = instance->frame.id ^ instance->frame.consumption;
    return (uint8_t)(mix ^ (mix >> 8) ^ (mix >> 16) ^ (mix >> 24));
}

static void flock_decoder_ert_scm_get_string(void* context, FuriString* output) {
    furi_assert(context);
    FlockDecoderErtScm* instance = context;
    char text[72]; // Longest text is 62 characters
    ert_scm_frame_format(&instance->frame, text, sizeof(text));
    furi_string_set_str(output, text);
}

// Saving to / loading from a .sub file is not supported (nothing can be sent)
static SubGhzProtocolStatus flock_decoder_ert_scm_serialize(
    void* context,
    FlipperFormat* flipper_format,
    SubGhzRadioPreset* preset) {
    UNUSED(context);
    UNUSED(flipper_format);
    UNUSED(preset);
    return SubGhzProtocolStatusError;
}

static SubGhzProtocolStatus
    flock_decoder_ert_scm_deserialize(void* context, FlipperFormat* flipper_format) {
    UNUSED(context);
    UNUSED(flipper_format);
    return SubGhzProtocolStatusError;
}

static const SubGhzProtocolDecoder flock_protocol_ert_scm_decoder = {
    .alloc = flock_decoder_ert_scm_alloc,
    .free = flock_decoder_ert_scm_free,
    .feed = flock_decoder_ert_scm_feed,
    .reset = flock_decoder_ert_scm_reset,
    .get_hash_data = flock_decoder_ert_scm_get_hash_data,
    .get_string = flock_decoder_ert_scm_get_string,
    .serialize = flock_decoder_ert_scm_serialize,
    .deserialize = flock_decoder_ert_scm_deserialize,
};

const SubGhzProtocol flock_protocol_ert_scm = {
    .name = FLOCK_PROTOCOL_ERT_SCM_NAME,
    .type = SubGhzProtocolTypeStatic,
    // The SDK has no 915 MHz flag; _868 is its flag for the 779-928 MHz band
    .flag = SubGhzProtocolFlag_868 | SubGhzProtocolFlag_AM | SubGhzProtocolFlag_Decodable |
            FLOCK_SUBGHZ_FLAG_ERT,
    .encoder = NULL,
    .decoder = &flock_protocol_ert_scm_decoder,
};
