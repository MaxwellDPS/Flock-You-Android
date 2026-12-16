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

/**
 * TPMS (flock_tpms.c: Ford, Toyota): 2-FSK, deviation 38 kHz, RX filter
 * 270 kHz, 19.19 kBaud. EXPERIMENTAL - never tried on hardware.
 *
 * Use: preset_data = flock_subghz_preset_tpms, report preset
 * SubGhzPreset2FSKDev476, frequency FLOCK_SUBGHZ_FREQ_TPMS_315 or _433,
 * receiver filter FLOCK_SUBGHZ_FLAG_TPMS (see the pulse rate note below).
 *
 * Why a table of its own: the sensors send one chip every 52 us (rtl_433
 * src/devices/tpms_ford.c and tpms_toyota.c: ".modulation = FSK_PULSE_PCM,
 * .short_width = 52"), i.e. 1e6 / 52 = 19231 chips per second. The stock
 * 2-FSK presets are programmed for 4.8 kBaud, and in asynchronous mode the
 * data output is sampled at 8 times the programmed rate (see the ERT note
 * above): every 26 us, half a chip. They cannot deliver this signal.
 *
 * The table is the SDK's subghz_device_cc1101_preset_2fsk_dev47_6khz_async_regs
 * (lib/subghz/devices/cc1101_configs.c) with two registers changed, computed
 * with the CC1101 datasheet (SWRS061) formulas, f_xosc = 26 MHz:
 *
 * - Data rate = (256 + DRATE_M) * 2^DRATE_E / 2^28 * f_xosc.
 *   Stock: MDMCFG3 0x83 (DRATE_M = 131), MDMCFG4 0x67 (DRATE_E = 7):
 *   387 * 2^7 / 2^28 * 26e6 = 4797.9 Baud, the SDK's "4.79794 kBaud".
 *   Here: DRATE_E = 9, DRATE_M = 131 unchanged: 387 * 2^9 / 2^28 * 26e6 =
 *   19191.7 Baud, 0.2 % under the chip rate. MDMCFG4 = 0x69, MDMCFG3 = 0x83.
 *   The output is then sampled every 1 / (8 * 19191.7) = 6.51 us.
 * - RX filter bandwidth = f_xosc / (8 * (4 + CHANBW_M) * 2^CHANBW_E), the
 *   upper four bits of MDMCFG4: 0x6_ is CHANBW_E = 1, CHANBW_M = 2:
 *   26e6 / (8 * 6 * 2) = 270.8 kHz, unchanged from the stock table (its
 *   "Rx BW filter is 270.833333 kHz"). The signal needs about 2 * (38 + 9.6)
 *   = 95 kHz (Carson); the rest is room for the frequency error of sensor
 *   and receiver, which is not compensated (FOCCFG as in the stock table).
 * - Deviation = f_xosc / 2^17 * (8 + DEVIATION_M) * 2^DEVIATION_E.
 *   Stock: DEVIATN 0x47 (E = 4, M = 7): 198.36 * 15 * 16 = 47607 Hz, the
 *   SDK's "47.60742 kHz". Here: DEVIATN 0x44 (E = 4, M = 4): 198.36 * 12 * 16
 *   = 38086 Hz. Measured in the recordings by rtl_433 25.12 (the ";freq1" /
 *   ";freq2" lines of its -w out.ook output, half the difference): Ford
 *   gfile059 433939200 / 433859840 Hz = +-39.7 kHz, the other Ford packets
 *   +-36 to +-42 kHz; Toyota PMV-C210 +-24 to +-39 kHz. (FCC data quoted in
 *   rtl_433_tests/tests/Toyota_TPMS/03/readme.txt for another Toyota sensor,
 *   the PMV-107J: "Freq Deviation : 40kHz".) In the datasheet this field sets
 *   the deviation the 2-FSK demodulator expects; how much a mismatch costs in
 *   asynchronous mode is not known here, which is why the value was put
 *   between the two sensors instead of keeping 47.6 kHz.
 *
 * Not known without a radio on the bench:
 * - whether the CC1101 demodulator output follows 52 us chips cleanly at this
 *   setting. The decoder (tpms_codec.c) rounds each pulse to whole chips and
 *   so tolerates less than +-26 us of error per pulse; after the 6.5 us
 *   sampling grid and the 16 us capture skew (flock_tpms.c) the host test
 *   leaves about +-13 us. Edge jitter from noise comes out of that;
 * - the pulse rate without a signal. A 2-FSK demodulator has no squelch: on
 *   an empty channel the output toggles on noise all the time, and at four
 *   times the stock data rate about four times as often as with the stock FSK
 *   presets. Feed only the TPMS decoders
 *   (subghz_receiver_set_filter(receiver, FLOCK_SUBGHZ_FLAG_TPMS)), as for
 *   the ERT profile, and expect pulse queue overruns to be the first thing
 *   to look at if nothing decodes;
 * - the level polarity of the output (the decoder accepts both);
 * - range: a sensor sends a few milliwatts from inside a wheel, a few times
 *   per minute while driving and rarely when parked (rtl_433 tpms_ford.c:
 *   "atrest: once after stopping, and every 6h thereafter").
 * Until someone has seen it decode, present the probe as experimental.
 */
extern const uint8_t flock_subghz_preset_tpms[];

/**
 * rtl_433 src/devices/tpms_ford.c: "Seen on 315.00 MHz (United States). Seen
 * on 433.92 MHz." The Toyota recordings are named *_433.92M_250k (PMV-C210,
 * rtl_433_tests/tests/Toyota_TPMS/02) and g001_315M_250k (.../03/others).
 */
#define FLOCK_SUBGHZ_FREQ_TPMS_315 315000000UL
#define FLOCK_SUBGHZ_FREQ_TPMS_433 433920000UL

#ifdef __cplusplus
}
#endif
