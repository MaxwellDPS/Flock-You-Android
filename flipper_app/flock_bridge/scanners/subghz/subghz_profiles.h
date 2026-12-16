#pragma once

/**
 * Sub-GHz listener profiles.
 *
 * A profile is what the phone selects with FlockMsgTypeSubGhzConfig (0x20):
 * the frequencies to stay on, the modulation preset and whether frames are
 * decoded or only the channel activity is measured. While a profile is set
 * the scheduler hops only the profile's frequency list (see
 * detection_scheduler_set_subghz_profile()); with no profile it hops its
 * default table and cycles the presets.
 *
 * Listening only: nothing in a profile transmits.
 */

#include "subghz_scanner.h"

typedef enum {
    // Frames are decoded by the receiver (SDK registry plus
    // protocols/flock_subghz_protocols.c) and reported as usual
    // (FlockMsgTypeSubGhzScanResult / FlockMsgTypeSubGhzDecoded).
    SubGhzProfileModeDecode = 0,
    // No decoding is expected: the RSSI is sampled during each dwell and one
    // FlockMsgTypeSubGhzActivity is sent per frequency per window
    // (subghz_activity.h). Hops are never deferred in this mode.
    SubGhzProfileModeActivity = 1,
} SubGhzProfileMode;

// decoder_filter value for "no restriction"
#define SUBGHZ_PROFILE_FILTER_ALL 0

// Longest list: the 902-928 MHz sweep (44 slices of 600 kHz)
#define SUBGHZ_PROFILE_MAX_FREQUENCIES 48

typedef struct {
    uint8_t probe_type;              // FlockSubGhzProbeType
    const char* name;                // For logs
    SubGhzProfileMode mode;
    SubGhzPresetType preset;         // Preset loaded while the profile is set
    // Optional CC1101 register table for FuriHalSubGhzPresetCustom (the format
    // subghz_devices_load_preset() takes: {register, value} pairs, {0, 0},
    // 8 PATABLE bytes). NULL = the stock `preset`. When set, `preset` is only
    // what the scan status reports. Static data: an SDK table
    // (lib/subghz/devices/cc1101_configs.h) or one of ours; how a decoder's
    // table is plugged in is described in subghz_profiles.c.
    const uint8_t* preset_data;
    // Decode mode: the receiver filter while the profile is set, i.e. which
    // decoders are fed (SubGhzProtocolFlag bits; a decoder is fed when it has
    // any of them). SUBGHZ_PROFILE_FILTER_ALL (0) = every decodable protocol,
    // the scanner's default. The FLOCK_SUBGHZ_FLAG_* bits of
    // protocols/flock_subghz_decoders.h select one group of our own decoders
    // and none of the SDK's. Restored to the default when the profile is
    // cleared. Fits 16 bits: the SDK's flag enum is that wide on this target.
    uint16_t decoder_filter;
    // Decode mode: also forward the decoder text of remote-control protocols
    // (FlockMsgTypeSubGhzDecoded). Without a profile that text is not sent.
    bool forward_all_text;
    const uint32_t* frequencies;     // Hz
    uint8_t frequency_count;         // 1..SUBGHZ_PROFILE_MAX_FREQUENCIES (0 = cannot be run)
    uint16_t dwell_ms;               // Time per frequency / activity window (0 = scheduler default)
    // Activity mode: the lowest RSSI that counts as signal. The detector
    // raises it relative to the noise floor it measures (subghz_activity.h).
    int8_t activity_threshold_dbm;
} SubGhzProfile;

/**
 * Profile of a probe type, or NULL if the type has none (unknown type, the
 * stop value, or LoJack, which no CC1101 band covers).
 */
const SubGhzProfile* subghz_profile_get(uint8_t probe_type);

/** True when the profile has a frequency list, i.e. it can be run. */
bool subghz_profile_is_ready(const SubGhzProfile* profile);

/**
 * True if the CC1101 can tune to `frequency_hz`: 300-348, 387-464 or
 * 779-928 MHz (CC1101 datasheet, the bands the Flipper's radio is built for).
 */
bool subghz_profile_frequency_supported(uint32_t frequency_hz);
