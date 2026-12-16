#pragma once

/**
 * CC1101 register tables for the decoders in this directory that the stock
 * presets cannot serve, in the format subghz_devices_load_preset(device,
 * FuriHalSubGhzPresetCustom, table) takes (register/value pairs, a 0,0
 * terminator, then the 8 PATABLE bytes) - i.e. what SubGhzProfile.preset_data
 * points to (../subghz_profiles.h).
 *
 * Both tables are for listening only: the PATABLE is all zero (the lowest
 * output power setting), nothing in Flock Bridge transmits with them.
 *
 * Which listener needs what
 * -------------------------
 * pager_snoops (POCSAG)        preset_data = flock_subghz_preset_pocsag,
 *                              report preset SubGhzPreset2FSKDev476 or Dev238.
 *                              Frequency: the paging channel to listen to, in
 *                              387-464 MHz. FLOCK_SUBGHZ_FREQ_POCSAG_DAPNET is
 *                              the one frequency sourced here.
 * power_grid_map (ERT SCM)     preset_data = flock_subghz_preset_ert_scm,
 *                              report preset SubGhzPresetOok650, frequency
 *                              FLOCK_SUBGHZ_FREQ_ERT_SCM, receiver filter
 *                              FLOCK_SUBGHZ_FLAG_ERT. EXPERIMENTAL, see below.
 * thermal_map (weather)        no custom table: stock SubGhzPresetOok650 (or
 *                              Ok270) at FLOCK_SUBGHZ_FREQ_WEATHER.
 * blind_spotter (Honeywell     no custom table: stock SubGhzPresetOok650 at
 * 5800 / 2GIG sensors)         FLOCK_SUBGHZ_FREQ_HONEYWELL5800.
 */

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * POCSAG: 2-FSK, deviation 9.5 kHz, RX filter 270 kHz, 4.8 kBaud.
 *
 * Source: the "FM95" custom preset of the Flipper POCSAG Pager application,
 * which receives 512/1200/2400 baud POCSAG with it on this radio
 * (pocsag_pager_app.c, "Custom_preset_data": 02 0D 0B 06 08 32 07 04 14 00 13
 * 02 12 04 11 83 10 67 15 24 18 18 19 16 1D 91 1C 00 1B 07 20 FB 22 10 21 56
 * 00 00 ...).
 * https://github.com/xMasterX/all-the-plugins/blob/dev/base_pack/pocsag_pager/pocsag_pager_app.c
 * It is the SDK's subghz_device_cc1101_preset_2fsk_dev2_38khz_async_regs with
 * DEVIATN 0x24 instead of 0x04. Only the PATABLE differs from the source
 * (0xC0 there, 0 here).
 */
extern const uint8_t flock_subghz_preset_pocsag[];

/**
 * ERT SCM: OOK, RX filter 650 kHz, 32.73 kBaud. EXPERIMENTAL - never tried on
 * hardware.
 *
 * The stock OOK presets are programmed for 3.79 kBaud. In asynchronous serial
 * mode the CC1101 still samples its data output at 8 times the programmed
 * data rate (CC1101 datasheet SWRS061, "Asynchronous Serial Operation": "The
 * MCU should tolerate a jitter of +-1/8 of a bit period as the data stream is
 * time-discrete using 8 samples per bit", https://www.ti.com/lit/gpn/CC1101,
 * wording checked in
 * https://e2e.ti.com/support/wireless-connectivity/other-wireless-group/other-wireless/f/other-wireless-technologies-forum/67311/cc1101-asynchronous-serial-operation),
 * i.e. every 33 us with the stock presets - longer than one 30.5 us ERT chip.
 * They cannot deliver this signal at all.
 *
 * This table is the SDK's subghz_device_cc1101_preset_ook_650khz_async_regs
 * with the data rate set to the chip rate: MDMCFG4 0x1A (same 650 kHz filter,
 * DRATE_E = 10), MDMCFG3 0x4A (DRATE_M = 74): (256 + 74) * 2^10 / 2^28 *
 * 26 MHz = 32.73 kBaud (the datasheet's formula; it reproduces the "3.79372
 * kBaud" and "4.79794 kBaud" the SDK quotes for its own presets). The output
 * is then sampled every 3.8 us.
 *
 * Not known without a radio on the bench:
 * - whether the OOK slicer (AGC settings taken unchanged from the stock
 *   preset) follows 30.5 us chips well enough: after the capture filter
 *   (flock_ert_scm.c) about +-15 us of error per pulse can be tolerated;
 * - the pulse rate on an empty channel. The OOK output toggles on noise at a
 *   rate that scales with the data rate, so roughly 9 times the stock
 *   presets' rate must be expected. Every pulse costs an interrupt and one
 *   feed call per decoder; with all 59 decoders the worker thread will not
 *   keep up and the pulse queue will overrun (each overrun resets the
 *   decoders). Run this profile with
 *   subghz_receiver_set_filter(receiver, FLOCK_SUBGHZ_FLAG_ERT) so that only
 *   the ERT decoder is fed, and restore SubGhzProtocolFlag_Decodable after;
 * - a meter hops over the whole 902-928 MHz band and sends one 5.9 ms frame
 *   per hop, so one fixed frequency sees a small share of the transmissions.
 * Until someone has seen it decode, the probe should be presented as carrier
 * activity with experimental decoding, not as a working meter reader.
 */
extern const uint8_t flock_subghz_preset_ert_scm[];

/** rtlamr's default centre frequency for SCM (scm/scm.go: CenterFreq 912600155). */
#define FLOCK_SUBGHZ_FREQ_ERT_SCM 912600000UL

/**
 * The frequency the recordings of all three weather sensors were made on
 * (rtl_433_tests: *_433.92M_250k) and the 433 MHz ISM centre frequency.
 */
#define FLOCK_SUBGHZ_FREQ_WEATHER 433920000UL

/**
 * Honeywell (Ademco) 5800 series and 2GIG sensors: "345.0Mhz" (rtl_433
 * src/devices/honeywell.c; rtl_433_tests/tests/honeywell/01/README.md:
 * "Operates on 345.000 Mhz").
 */
#define FLOCK_SUBGHZ_FREQ_HONEYWELL5800 345000000UL

/**
 * DAPNET, the amateur radio paging network: POCSAG 1200 baud on 439.9875 MHz
 * (https://en.wikipedia.org/wiki/DAPNET; https://hampager.de). Commercial and
 * hospital paging channels differ per country and are not listed here.
 */
#define FLOCK_SUBGHZ_FREQ_POCSAG_DAPNET 439987500UL

#ifdef __cplusplus
}
#endif
