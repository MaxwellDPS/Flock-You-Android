#pragma once

/**
 * Itron ERT Standard Consumption Message (SCM) receiver - pure logic.
 *
 * No Furi / SDK dependency: compiles on the host
 * (tests/unit/test_subghz_decoders.c). The Sub-GHz glue is flock_ert_scm.c.
 *
 * Utility meters (electricity, gas, water) with an Itron ERT module broadcast
 * their reading in the 902-928 MHz band, hopping between channels. An SCM is
 * 96 bits, on-off keyed, Manchester coded at 32768 chips per second (one chip
 * is 30.5 us, one bit two chips).
 *
 * Sources (looked up, not from memory):
 * - rtlamr (AGPL-3.0; facts only, no code taken): scm/scm.go - 96 symbols,
 *   21-bit preamble "111110010101001100000", data rate 32768, default centre
 *   frequency 912600155 Hz, the bit positions of the fields (ID = bits 21-22
 *   and 56-79, physical tamper 24-25, type 26-29, encoder tamper 30-31,
 *   consumption 32-55, checksum 80-95) and the check: BCH remainder with
 *   polynomial 0x6F63, initial value 0, over bytes 2-11 must be 0.
 *   https://github.com/bemasher/rtlamr/blob/master/scm/scm.go
 * - rtl_433 (GPL-2.0-or-later): src/devices/ert_scm.c - the same layout and
 *   check, chip width 30 us, Manchester.
 *   https://github.com/merbanan/rtl_433/blob/master/src/devices/ert_scm.c
 * - The Manchester polarity (a bit is its first chip: high-low = 1,
 *   low-high = 0) was established with the recordings of
 *   https://github.com/merbanan/rtl_433_tests/tree/master/tests/ert/scm/01 :
 *   only that polarity yields the preamble and a passing checksum.
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ERT_SCM_BITS      96
#define ERT_SCM_PREAMBLE  UINT32_C(0x1F2A60) // 21 bits: 1 1111 0010 1010 0110 0000
#define ERT_SCM_BCH_POLY  0x6F63
#define ERT_SCM_CHIP_RATE UINT32_C(32768)

typedef struct {
    uint32_t id;          // 26-bit ERT (meter module) ID
    uint32_t consumption; // 24-bit reading, units depend on the meter type
    uint16_t checksum;
    uint8_t type;         // 4-bit ERT type
    uint8_t tamper_phy;   // 2-bit physical tamper counter
    uint8_t tamper_enc;   // 2-bit encoder tamper counter
} ErtScmFrame;

// One of the two possible chip-pair alignments
typedef struct {
    uint32_t word[3]; // The last 96 bits, word[0] bit 31 = oldest
    uint8_t valid;    // Consecutive valid Manchester bits (saturates at 96)
} ErtScmPhase;

typedef struct {
    ErtScmPhase phase[2];
    uint8_t chip_index; // Chips received (bit 0 selects the phase)
    bool last_chip;
    ErtScmFrame frame;  // Valid after a feed call returned true
} ErtScmReceiver;

/** BCH/CRC remainder (polynomial 0x6F63, initial value 0, MSB first). */
uint16_t ert_scm_checksum(const uint8_t* data, size_t length);

/**
 * Parse 12 frame bytes (96 bits, first bit = MSB of byte 0).
 * @return false if the preamble or the checksum is wrong, or the ID is 0
 */
bool ert_scm_parse(const uint8_t bytes[12], ErtScmFrame* frame);

void ert_scm_receiver_reset(ErtScmReceiver* rx);

/**
 * Feed one pulse of the OOK data line.
 * @param level     true = carrier on
 * @param duration  microseconds, as measured
 * @param high_bias microseconds to add to a high pulse and to take off a low
 *                  pulse before it is classified: the measuring error of the
 *                  capture hardware (0 for true durations; see
 *                  ERT_SCM_FLIPPER_HIGH_BIAS_US in flock_ert_scm.c)
 * @return true when a frame with a valid checksum was completed: rx->frame
 */
bool ert_scm_receiver_feed(ErtScmReceiver* rx, bool level, uint32_t duration, int32_t high_bias);

/**
 * Text of a frame in the format the phone parses:
 *   ERT-SCM\nID:<decimal>\nType:<decimal>\nTamper:<phy>/<enc>\nConsumption:<decimal>
 */
size_t ert_scm_frame_format(const ErtScmFrame* frame, char* out, size_t out_size);

#ifdef __cplusplus
}
#endif
