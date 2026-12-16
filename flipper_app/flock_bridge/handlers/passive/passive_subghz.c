/**
 * Passive listeners - Sub-GHz profiles (FlockMsgTypeSubGhzConfig, 0x20)
 *
 * Selects a listener profile (scanners/subghz/subghz_profiles.c) on the
 * detection scheduler, or returns it to default hopping. This file is complete:
 * a probe becomes available by filling in its profile table entry (and, for
 * activity profiles, the detector in scanners/subghz/subghz_activity.c).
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
