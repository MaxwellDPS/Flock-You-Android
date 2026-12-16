/**
 * Sub-GHz listener profile table.
 *
 * FOUNDATION PLACEHOLDER: every entry below has an empty frequency list, so
 * the firmware answers "not implemented" for it. The agent that implements a
 * probe fills in that probe's entry: a `static const uint32_t` frequency list,
 * the preset, the dwell time and (activity mode) the RSSI threshold. Every
 * frequency must come from a cited source and pass
 * subghz_profile_frequency_supported().
 */

#include "subghz_profiles.h"

#define PROFILE_PLACEHOLDER(type, profile_name, profile_mode) \
    {                                                         \
        .probe_type = (type),                                 \
        .name = (profile_name),                               \
        .mode = (profile_mode),                               \
        .preset = SubGhzPresetOok650,                         \
        .preset_data = NULL,                                  \
        .frequencies = NULL,                                  \
        .frequency_count = 0,                                 \
        .dwell_ms = 0,                                        \
        .activity_threshold_dbm = -85,                        \
    }

static const SubGhzProfile subghz_profiles[] = {
    // --- decode profiles ---
    PROFILE_PLACEHOLDER(FlockSubGhzProbeTpms, "TPMS", SubGhzProfileModeDecode),
    PROFILE_PLACEHOLDER(FlockSubGhzProbePager, "Pager", SubGhzProfileModeDecode),
    PROFILE_PLACEHOLDER(FlockSubGhzProbePowerGrid, "PowerGrid", SubGhzProfileModeDecode),
    PROFILE_PLACEHOLDER(FlockSubGhzProbeThermal, "Thermal", SubGhzProfileModeDecode),
    PROFILE_PLACEHOLDER(FlockSubGhzProbeBlindSpotter, "BlindSpotter", SubGhzProfileModeDecode),
    // --- activity profiles ---
    PROFILE_PLACEHOLDER(FlockSubGhzProbeP25, "P25", SubGhzProfileModeActivity),
    PROFILE_PLACEHOLDER(FlockSubGhzProbeCrane, "Crane", SubGhzProfileModeActivity),
    PROFILE_PLACEHOLDER(FlockSubGhzProbeEsl, "ESL", SubGhzProfileModeActivity),
    PROFILE_PLACEHOLDER(FlockSubGhzProbeLoRaWan, "LoRaWAN", SubGhzProfileModeActivity),
    PROFILE_PLACEHOLDER(FlockSubGhzProbeMicCheck, "MicCheck", SubGhzProfileModeActivity),
    // FlockSubGhzProbeLoJack has no entry on purpose: 173.075 MHz is outside
    // every CC1101 band, the config is refused (handlers/passive/passive_subghz.c).
};

#define SUBGHZ_PROFILE_COUNT (sizeof(subghz_profiles) / sizeof(subghz_profiles[0]))

const SubGhzProfile* subghz_profile_get(uint8_t probe_type) {
    for (size_t i = 0; i < SUBGHZ_PROFILE_COUNT; i++) {
        if (subghz_profiles[i].probe_type == probe_type) {
            return &subghz_profiles[i];
        }
    }
    return NULL;
}

bool subghz_profile_is_ready(const SubGhzProfile* profile) {
    return profile && profile->frequencies && profile->frequency_count > 0 &&
           profile->frequency_count <= SUBGHZ_PROFILE_MAX_FREQUENCIES;
}

bool subghz_profile_frequency_supported(uint32_t frequency_hz) {
    return (frequency_hz >= 300000000UL && frequency_hz <= 348000000UL) ||
           (frequency_hz >= 387000000UL && frequency_hz <= 464000000UL) ||
           (frequency_hz >= 779000000UL && frequency_hz <= 928000000UL);
}
