/**
 * Passive listeners - Sub-GHz profiles (FlockMsgTypeSubGhzConfig, 0x20)
 *
 * Selects a listener profile (scanners/subghz/subghz_profiles.c) on the
 * detection scheduler, or returns it to default hopping.
 *
 * Replies (FlockPassiveStatusCode), one per config:
 *  - stop (probe_type 0xFF)            -> stopped, also when nothing was running
 *  - LoJack (2)                        -> frequency not supported, always
 *  - frequency override outside the CC1101 bands, or one the radio refuses
 *                                      -> frequency not supported
 *  - probe type without a profile      -> not implemented
 *  - Sub-GHz off, external radio selected, scanners not running
 *                                      -> hardware missing
 *  - otherwise                         -> listening
 * "Listening" means accepted: the scheduler thread loads the preset and
 * retunes within one tick. While an active probe holds the radio the profile
 * is kept and applied when the probe is done. One profile at a time: a new
 * one replaces the old.
 *
 * Listening only. Nothing here transmits, and nothing here asks for the
 * probe arm switch (probes_armed): that guards transmitters.
 *
 * The `modulation` byte of the config is not used: the profile decides the
 * preset.
 */

#include "passive.h"
#include "../../scanners/scheduler/detection_scheduler.h"
#include "../../scanners/subghz/subghz_profiles.h"
#include <furi.h>

#define TAG "FlockPassiveSubGhz"

uint8_t flock_passive_subghz_config(FlockBridgeApp* app, const FlockSubGhzConfigPayload* config) {
    if (!app || !config) return FlockPassiveInvalidRequest;

    // Stop: back to default hopping
    if (config->probe_type == FlockSubGhzProbeStop) {
        if (app->detection_scheduler) {
            detection_scheduler_clear_subghz_profile(app->detection_scheduler);
        }
        return FlockPassiveStopped;
    }

    // LoJack / SVR: 173.075 MHz is outside every CC1101 band (300-348,
    // 387-464, 779-928 MHz). Permanently refused, whatever frequency is sent.
    if (config->probe_type == FlockSubGhzProbeLoJack) {
        return FlockPassiveFreqUnsupported;
    }

    // A requested frequency the CC1101 cannot tune to
    if (config->frequency != 0 && !subghz_profile_frequency_supported(config->frequency)) {
        FURI_LOG_W(TAG, "Frequency %lu Hz is outside the CC1101 bands", config->frequency);
        return FlockPassiveFreqUnsupported;
    }

    const SubGhzProfile* profile = subghz_profile_get(config->probe_type);
    if (!profile) {
        // Unknown probe type
        return FlockPassiveNotImplemented;
    }

    if (!app->detection_scheduler) {
        return FlockPassiveHardwareMissing;
    }

    switch (detection_scheduler_set_subghz_profile(
        app->detection_scheduler, profile, config->frequency)) {
    case SubGhzProfileSetOk:
        return FlockPassiveListening;
    case SubGhzProfileSetNoRadio:
        return FlockPassiveHardwareMissing;
    case SubGhzProfileSetBadFrequency:
        return FlockPassiveFreqUnsupported;
    case SubGhzProfileSetNotReady:
    default:
        return FlockPassiveNotImplemented;
    }
}
