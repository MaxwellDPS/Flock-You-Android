/**
 * Sub-GHz listener profile table.
 *
 * One row per probe type of FlockMsgTypeSubGhzConfig (0x20). Every frequency
 * below is taken from a source named next to it and lies inside a CC1101 band
 * (300-348, 387-464, 779-928 MHz); tests/unit/test_subghz_profiles.py compiles
 * this file on the host and checks that. Nothing here was verified on air.
 *
 * Receiving only: a profile selects where and how the radio listens.
 *
 * Presets. `preset` is one of the four stock presets the scanner knows. A
 * profile that needs other CC1101 settings sets `preset_data` to a register
 * table in the format subghz_devices_load_preset(FuriHalSubGhzPresetCustom)
 * takes: {register, value} pairs, a {0, 0} terminator, then the 8 PATABLE
 * bytes. Such a table can be
 *  - one of the tables the SDK exports (lib/subghz/devices/cc1101_configs.h),
 *    e.g. subghz_device_cc1101_preset_2fsk_dev12khz_async_regs, or
 *  - a table of our own, like subghz_profile_preset_fm95 below, or one that
 *    comes with a decoder in protocols/.
 * Each decode profile takes its table from a SUBGHZ_PROFILE_PRESET_DATA_*
 * macro (next section), so plugging in a decoder's preset is a one-line
 * change: declare the table `extern const uint8_t name[];` in the decoder's
 * header, include that header here and name the table in the macro.
 * The pointer must be to static data (the scanner keeps it).
 *
 * Receiver bandwidths used for the sweep step sizes are those of the SDK
 * presets (lib/subghz/devices/preset.h, FuriHalSubGhzPreset): "OOK, bandwidth
 * 650kHz" and "OOK, bandwidth 270kHz".
 */

#include "subghz_profiles.h"

// ============================================================================
// Custom presets
// ============================================================================

// "FM95": 2-FSK, 9.5 kHz deviation, 270 kHz receiver bandwidth, asynchronous.
// The register table of the Flipper POCSAG Pager application, copied from its
// "Custom_preset_data" string:
//   https://github.com/xMasterX/all-the-plugins
//   base_pack/pocsag_pager/pocsag_pager_app.c (the preset it names "FM95")
// Check of what it sets, with the CC1101 datasheet formulas (26 MHz crystal):
// MDMCFG2 = 0x04: 2-FSK, no sync word; DEVIATN = 0x24: 26 MHz / 2^17 * (8 + 4)
// * 2^2 = 9.52 kHz; MDMCFG4 = 0x67: 26 MHz / (8 * (4 + 2) * 2^1) = 270.8 kHz.
// The PATABLE bytes only matter for transmitting, which a listener never does.
static const uint8_t subghz_profile_preset_fm95[] = {
    0x02, 0x0D, // IOCFG0: serial data output
    0x0B, 0x06, // FSCTRL1
    0x08, 0x32, // PKTCTRL0: asynchronous serial mode
    0x07, 0x04, // PKTCTRL1
    0x14, 0x00, // MDMCFG0
    0x13, 0x02, // MDMCFG1
    0x12, 0x04, // MDMCFG2: 2-FSK, no preamble/sync
    0x11, 0x83, // MDMCFG3
    0x10, 0x67, // MDMCFG4: receiver bandwidth 270.8 kHz
    0x15, 0x24, // DEVIATN: 9.52 kHz
    0x18, 0x18, // MCSM0
    0x19, 0x16, // FOCCFG
    0x1D, 0x91, // AGCCTRL0
    0x1C, 0x00, // AGCCTRL1
    0x1B, 0x07, // AGCCTRL2
    0x20, 0xFB, // WORCTRL
    0x22, 0x10, // FREND0
    0x21, 0x56, // FREND1
    0x00, 0x00, // end of registers
    0xC0, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, // PATABLE
};

// Custom preset of each decode profile (NULL = the stock preset of the row).
// A decoder in protocols/ that needs its own CC1101 settings is plugged in
// here; see the file comment.
#define SUBGHZ_PROFILE_PRESET_DATA_TPMS          NULL
#define SUBGHZ_PROFILE_PRESET_DATA_PAGER         subghz_profile_preset_fm95
#define SUBGHZ_PROFILE_PRESET_DATA_POWER_GRID    NULL
#define SUBGHZ_PROFILE_PRESET_DATA_THERMAL       NULL
#define SUBGHZ_PROFILE_PRESET_DATA_BLIND_SPOTTER NULL

// ============================================================================
// Frequency lists (Hz)
// ============================================================================

// --- 0 TPMS -----------------------------------------------------------------
// Direct-TPMS wheel sensors transmit at 315 MHz (North America) or 433.92 MHz.
// rtl_433 src/devices/tpms_ford.c: "Seen on 315.00 MHz (United States)", "Seen
// on 433.92 MHz", modulation FSK_PULSE_PCM; tpms_toyota.c and tpms_renault.c
// are FSK as well. Same two frequencies as the app's TpmsModels.kt.
// Preset: stock 2-FSK, 47.6 kHz deviation (FuriHalSubGhzPreset2FSKDev476Async).
// Not covered: sensors that use ASK/OOK (e.g. Schrader, rtl_433 schraeder.c).
static const uint32_t tpms_frequencies[] = {
    315000000,
    433920000,
};

// --- 3 Pager (POCSAG) -------------------------------------------------------
// 439.9875 MHz: the DAPNET amateur-radio paging network
// (https://en.wikipedia.org/wiki/DAPNET; POCSAG at 1200 baud). It is the only
// POCSAG allocation inside a CC1101 band for which a source was found; the
// commercial 929-932 MHz and VHF paging bands are outside every band. Another
// frequency in 387-464 MHz can be listened to with the frequency override of
// the config message.
static const uint32_t pager_frequencies[] = {
    439987500,
};

// --- 4 PowerGrid (Itron ERT) ------------------------------------------------
// ERT meters hop in the 900 MHz ISM band. rtlamr listens at one place in it:
// scm/scm.go, `CenterFreq: 912600155`, `DataRate: 32768`
// (https://github.com/bemasher/rtlamr). The same centre is used here, rounded
// to 912.6 MHz. A meter hops pseudo-randomly, so staying on one frequency
// catches the same share of its transmissions as hopping would, and with the
// 650 kHz receiver that share is smaller than rtlamr's (2.4 MHz wide).
// Stock OOK 650 kHz preset. ERT chips are about 30 us long (rtl_433
// src/devices/ert_scm.c: OOK_PULSE_MANCHESTER_ZEROBIT, short_width = 30); if
// the stock preset cannot resolve them the ERT decoder brings its own
// (SUBGHZ_PROFILE_PRESET_DATA_POWER_GRID).
static const uint32_t power_grid_frequencies[] = {
    912600000,
};

// --- 7 Thermal (weather sensors) --------------------------------------------
// 433.92 MHz, OOK: the frequency and preset the Flipper Weather Station
// application starts with (flipperzero-good-faps weather_station/
// weather_station_app.c: preset "AM650" at
// subghz_setting_get_default_frequency(), which is 433920000 in
// flipperzero-firmware lib/subghz/subghz_setting.c). rtl_433
// src/devices/lacrosse_tx141x.c: "in the 433.92 MHz band", OOK.
// Not covered: 868 / 915 MHz sensors, and FSK ones (e.g. LaCrosse IT+).
static const uint32_t thermal_frequencies[] = {
    433920000,
};

// --- 9 BlindSpotter (alarm sensors) -----------------------------------------
// 345.0 MHz: Honeywell/Ademco and 2GIG sensors (rtl_433 src/devices/
//            honeywell.c: "Honeywell (Ademco) Door/Window Sensors (345.0Mhz)",
//            OOK_PULSE_PCM)
// 319.5 MHz: Interlogix/GE (rtl_433 src/devices/interlogix.c: "Frequency:
//            319.5 MHz", OOK_PULSE_PPM)
// 433.92 MHz: DSC (rtl_433 src/devices/dsc.c: "433 Mhz Wireless Security
//            Contacts", OOK_PULSE_RZ) and the SDK's own Magellan decoder
// 315.0 MHz: listed by the probe's specification; a default Sub-GHz frequency
//            of the Flipper firmware (lib/subghz/subghz_setting.c)
// All OOK: stock OOK 650 kHz preset. A sensor sends only when it trips, so a
// hop to another frequency can miss it: where the system is known, the app
// should pin its frequency with the override.
static const uint32_t blind_spotter_frequencies[] = {
    345000000,
    319500000,
    433920000,
    315000000,
};

// --- 1 P25 (energy only) ----------------------------------------------------
// 800 MHz band base-station (downlink) frequencies: 851-869 MHz, 47 CFR 90.613
// ("806-824/851-869 MHz band", base frequencies, channel 1 = 851.0125 MHz).
// Its 12.5 kHz channels are far too many to visit one by one, so the band is
// swept in 30 slices of 600 kHz with the 650 kHz receiver (851.3, 851.9, ...
// 868.7 MHz): a reported frequency is the centre of a slice, not a channel. A
// control channel shows as a slice with a duty cycle near 100 %.
// The 764-776 MHz P25 band is outside every CC1101 band.
static const uint32_t p25_frequencies[] = {
    851300000, 851900000, 852500000, 853100000, 853700000,
    854300000, 854900000, 855500000, 856100000, 856700000,
    857300000, 857900000, 858500000, 859100000, 859700000,
    860300000, 860900000, 861500000, 862100000, 862700000,
    863300000, 863900000, 864500000, 865100000, 865700000,
    866300000, 866900000, 867500000, 868100000, 868700000,
};

// --- 8 LoRaWAN (energy only) ------------------------------------------------
// Uplink channels of The Things Network frequency plans
// (https://github.com/TheThingsNetwork/lorawan-frequency-plans):
//  US_902_928_FSB_2.yml: 903.9 ... 905.3 MHz in 200 kHz steps (the eight
//    125 kHz uplink channels of that plan, US915 sub-band 2)
//  EU_863_870.yml: 868.1, 868.3, 868.5 and 867.1 ... 867.9 MHz
// One 125 kHz channel per entry, received with the 270 kHz preset. The other
// US915 sub-bands (902.3-914.9 MHz in all) are not visited; a single channel
// can be watched with the frequency override. LoRa is not demodulated.
static const uint32_t lorawan_frequencies[] = {
    903900000, 904100000, 904300000, 904500000,
    904700000, 904900000, 905100000, 905300000,
    868100000, 868300000, 868500000,
    867100000, 867300000, 867500000, 867700000, 867900000,
};

// --- 5 Crane (industrial radio remote controls, energy only) ----------------
// Default frequencies of the Flipper firmware (flipperzero-firmware
// lib/subghz/subghz_setting.c): 433.42, 433.92 ("LPD433 mid") and 434.42 MHz,
// which with the 650 kHz receiver cover the 433.05-434.79 MHz ISM band (ITU
// Radio Regulations 5.138, centre 433.92 MHz); 868.35 MHz; and 915.0 MHz, the
// centre of the 902-928 MHz ISM band (ITU RR 5.150). Only the middle 650 kHz
// of the 868 and 915 MHz bands is watched.
static const uint32_t crane_frequencies[] = {
    433420000,
    433920000,
    434420000,
    868350000,
    915000000,
};

// --- 6 ESL (electronic shelf labels, energy only) ---------------------------
// 433.92 MHz (centre of the 433.05-434.79 MHz ISM band, ITU RR 5.138) and
// 868.35 MHz, both default frequencies of the Flipper firmware
// (lib/subghz/subghz_setting.c). Most current labels use 2.4 GHz or infrared,
// which this radio cannot receive.
static const uint32_t esl_frequencies[] = {
    433920000,
    868350000,
};

// --- 10 MicCheck (energy only) ----------------------------------------------
// Wireless microphones that need no licence may use 902-928 MHz in the US
// (FCC consumer guide "Operation of Wireless Microphones"; 47 CFR 15.247).
// The whole band (ITU RR 5.150: 902-928 MHz, centre 915 MHz) is swept in 44
// slices with the 650 kHz receiver: 902.3 ... 927.5 MHz in 600 kHz steps, and
// 927.675 MHz for the top edge. A microphone shows as a slice with a duty
// cycle near 100 %. The 470-698 MHz microphone band is outside every CC1101
// band, and no audio is demodulated.
static const uint32_t mic_check_frequencies[] = {
    902300000, 902900000, 903500000, 904100000, 904700000,
    905300000, 905900000, 906500000, 907100000, 907700000,
    908300000, 908900000, 909500000, 910100000, 910700000,
    911300000, 911900000, 912500000, 913100000, 913700000,
    914300000, 914900000, 915500000, 916100000, 916700000,
    917300000, 917900000, 918500000, 919100000, 919700000,
    920300000, 920900000, 921500000, 922100000, 922700000,
    923300000, 923900000, 924500000, 925100000, 925700000,
    926300000, 926900000, 927500000, 927675000,
};

// ============================================================================
// Table
// ============================================================================

#define FREQUENCY_LIST(list) .frequencies = (list), .frequency_count = sizeof(list) / sizeof((list)[0])

// Activity thresholds (the lowest RSSI that counts as signal; the detector
// raises it relative to the measured noise floor, see subghz_activity.h).
// -85 dBm with the 650 kHz receiver is 5 dB above the level the scanner
// already treats as "a signal worth reporting" (SubGhzScannerConfig
// rssi_threshold, -90 dBm). The 270 kHz receiver lets in 10 * log10(650 / 270)
// = 3.8 dB less noise, so its threshold is 4 dB lower. Not calibrated on air.
#define ACTIVITY_THRESHOLD_650KHZ_DBM (-85)
#define ACTIVITY_THRESHOLD_270KHZ_DBM (-89)

static const SubGhzProfile subghz_profiles[] = {
    // --- decode profiles ---
    // Dwell: a sensor repeats its frame for well under a second, so a few
    // seconds per frequency is enough to hold one transmission. Profiles with
    // one frequency never retune (the dwell only paces the status reports).
    {
        .probe_type = FlockSubGhzProbeTpms,
        .name = "TPMS",
        .mode = SubGhzProfileModeDecode,
        .preset = SubGhzPreset2FSKDev476,
        .preset_data = SUBGHZ_PROFILE_PRESET_DATA_TPMS,
        FREQUENCY_LIST(tpms_frequencies),
        .dwell_ms = 4000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbePager,
        .name = "Pager",
        .mode = SubGhzProfileModeDecode,
        // Reported preset; the radio is loaded with the FM95 table
        .preset = SubGhzPreset2FSKDev238,
        .preset_data = SUBGHZ_PROFILE_PRESET_DATA_PAGER,
        FREQUENCY_LIST(pager_frequencies),
        .dwell_ms = 5000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbePowerGrid,
        .name = "PowerGrid",
        .mode = SubGhzProfileModeDecode,
        .preset = SubGhzPresetOok650,
        .preset_data = SUBGHZ_PROFILE_PRESET_DATA_POWER_GRID,
        FREQUENCY_LIST(power_grid_frequencies),
        .dwell_ms = 5000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbeThermal,
        .name = "Thermal",
        .mode = SubGhzProfileModeDecode,
        .preset = SubGhzPresetOok650,
        .preset_data = SUBGHZ_PROFILE_PRESET_DATA_THERMAL,
        FREQUENCY_LIST(thermal_frequencies),
        .dwell_ms = 5000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbeBlindSpotter,
        .name = "BlindSpotter",
        .mode = SubGhzProfileModeDecode,
        .preset = SubGhzPresetOok650,
        .preset_data = SUBGHZ_PROFILE_PRESET_DATA_BLIND_SPOTTER,
        FREQUENCY_LIST(blind_spotter_frequencies),
        .dwell_ms = 2000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },

    // --- activity profiles ---
    // Dwell = length of one measurement window. Sweeps use short windows (a
    // continuous carrier is seen in any window); the profiles that look for a
    // burst period use long ones, since a period is only reported from four
    // bursts inside one window.
    {
        .probe_type = FlockSubGhzProbeP25,
        .name = "P25",
        .mode = SubGhzProfileModeActivity,
        .preset = SubGhzPresetOok650,
        .preset_data = NULL,
        FREQUENCY_LIST(p25_frequencies),
        .dwell_ms = 300, // 30 slices: one sweep in about 9 s
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbeCrane,
        .name = "Crane",
        .mode = SubGhzProfileModeActivity,
        .preset = SubGhzPresetOok650,
        .preset_data = NULL,
        FREQUENCY_LIST(crane_frequencies),
        .dwell_ms = 3000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbeEsl,
        .name = "ESL",
        .mode = SubGhzProfileModeActivity,
        .preset = SubGhzPresetOok650,
        .preset_data = NULL,
        FREQUENCY_LIST(esl_frequencies),
        .dwell_ms = 3000,
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbeLoRaWan,
        .name = "LoRaWAN",
        .mode = SubGhzProfileModeActivity,
        .preset = SubGhzPresetOok270,
        .preset_data = NULL,
        FREQUENCY_LIST(lorawan_frequencies),
        .dwell_ms = 500, // 16 channels: one round in 8 s
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_270KHZ_DBM,
    },
    {
        .probe_type = FlockSubGhzProbeMicCheck,
        .name = "MicCheck",
        .mode = SubGhzProfileModeActivity,
        .preset = SubGhzPresetOok650,
        .preset_data = NULL,
        FREQUENCY_LIST(mic_check_frequencies),
        .dwell_ms = 300, // 44 slices: one sweep in about 13 s
        .activity_threshold_dbm = ACTIVITY_THRESHOLD_650KHZ_DBM,
    },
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
