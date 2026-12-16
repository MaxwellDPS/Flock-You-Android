#pragma once

/**
 * POCSAG (ITU-R M.584 "Radiopaging Code No. 1") receiver - pure logic.
 *
 * No Furi / SDK dependency: this file and pocsag_codec.c compile on the host
 * (tests/unit/test_subghz_decoders.c). The Sub-GHz glue is flock_pocsag.c.
 *
 * Input is the demodulated NRZ data line as (level, duration in microseconds)
 * pulses, i.e. what the CC1101 asynchronous serial output delivers in a 2-FSK
 * preset. Three bit clocks (512, 1200 and 2400 baud) are tracked in parallel;
 * the first one that finds the frame synchronisation codeword owns the
 * transmission until it ends.
 *
 * Sources (looked up, not from memory):
 * - The code is standardised as Recommendation ITU-R M.584-2 "Codes and
 *   formats for radio paging" (https://www.itu.int/rec/R-REC-M.584-2-199711-I/en).
 *   Its content was taken from the summary in
 *   https://en.wikipedia.org/wiki/Radio-paging_code_No._1 : +-4.5 kHz shift,
 *   "the high frequency represents a 0 and the low frequency a 1"; a preamble
 *   of at least 576 alternating bits; batches of one sync codeword
 *   (0x7CD215D8) and 16 codewords, unused ones filled with the idle codeword
 *   (0x7A89C197); an address codeword has 18 address bits (30-13) and 2
 *   function bits (12-11), the 3 low address bits being the number of the
 *   codeword pair it is sent in; bits 31-1 are a BCH(31,21) code, bit 0 even
 *   parity; numeric messages are 4-bit BCD, text is 7-bit, least significant
 *   bit first.
 * - multimon-ng (GPL-2.0-or-later), used as the cross-check for the constants:
 *   pocsag.c  POCSAG_SYNC 0x7cd215d8, POCSAG_IDLE 0x7a89c197, the numeric
 *             character table "084 2.6]195-3U7[" (indexed by the nibble as
 *             received, i.e. 0xA '.', 0xB 'U', 0xC ' ', 0xD '-', 0xE ']',
 *             0xF '[' after bit reversal);
 *   bch.c     POCSAG generator polynomial 0x769 (x^10+x^9+x^8+x^6+x^5+x^3+1).
 *   https://github.com/EliasOenal/multimon-ng
 * - The Flipper "POCSAG Pager" application (GPL-3.0), for how the signal looks
 *   on this radio: bit = !level, bit times 1953 / 833 / 417 us.
 *   https://github.com/xMasterX/all-the-plugins/blob/dev/base_pack/pocsag_pager/protocols/pocsag.c
 * Nothing was copied from those programs; the code is written from the
 * description above and checked against multimon-ng's generator (gen-ng) and
 * its recorded test samples (tests/fixtures/subghz/pocsag_*.pulses).
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define POCSAG_SYNC_CODEWORD UINT32_C(0x7CD215D8)
#define POCSAG_IDLE_CODEWORD UINT32_C(0x7A89C197)
#define POCSAG_BCH_GENERATOR UINT32_C(0x769)

// Longest message text kept. The whole decoder text has to fit in
// FLOCK_SUBGHZ_DECODED_TEXT_MAX (160) together with the header lines
// (at most 52 characters), so longer messages are cut here.
#define POCSAG_TEXT_MAX 100

#define POCSAG_LANE_COUNT 3

typedef enum {
    PocsagTypeTone = 0, // Address codeword only
    PocsagTypeNumeric,  // Function 0: 4-bit BCD digits
    PocsagTypeAlpha,    // Function 1-3: 7-bit characters
} PocsagType;

typedef struct {
    uint32_t ric;      // 21-bit address (radio identity code)
    uint16_t baud;     // 512, 1200 or 2400
    uint8_t function;  // 0-3
    uint8_t type;      // PocsagType
    uint8_t length;    // strlen(text)
    bool truncated;    // The message was longer than POCSAG_TEXT_MAX
    char text[POCSAG_TEXT_MAX + 1];
} PocsagMessage;

typedef struct {
    uint32_t shift;    // Last 32 bits, as received (before polarity fix)
    int32_t carry;     // Bit clock remainder, 1/256 us
    uint8_t state;     // PocsagLaneState
    uint8_t bit_count; // Bits of the codeword being collected
    uint8_t word_index; // 0-15 = codeword of the batch, 16 = sync expected
    uint8_t bad_words; // Consecutive uncorrectable codewords
    bool inverted;     // Sync was found with inverted polarity
} PocsagLane;

typedef struct {
    PocsagLane lane[POCSAG_LANE_COUNT];
    int8_t owner; // Lane that is synchronised, -1 = none

    // Message being assembled
    bool open;
    bool address_corrected; // Its address codeword needed error correction
    uint8_t word_count;     // Message codewords received
    uint8_t char_bits;
    uint8_t char_data;
    PocsagMessage current;

    // Last finished message (valid after a feed call returned true)
    PocsagMessage done;
} PocsagReceiver;

/** True if `codeword` is a valid POCSAG codeword (BCH remainder 0, even parity). */
bool pocsag_codeword_valid(uint32_t codeword);

/**
 * Validate a codeword, correcting a single bit error.
 * @return 0 = valid as received, 1 = one bit corrected, -1 = uncorrectable
 */
int pocsag_codeword_correct(uint32_t* codeword);

void pocsag_receiver_reset(PocsagReceiver* rx);

/**
 * Feed one pulse of the data line.
 * @param level     line level during the pulse (true = high)
 * @param duration  length of the pulse in microseconds
 * @return true when a message was finished by this pulse: read it from
 *         rx->done before the next call
 */
bool pocsag_receiver_feed(PocsagReceiver* rx, bool level, uint32_t duration);

/**
 * Text of a message in the format the phone parses:
 *   POCSAG\nRIC:<decimal>\nFunc:<0-3>\nBaud:<512|1200|2400>\nType:<ALPHA|NUM|TONE>\nMsg:<text>
 * @return number of characters written (excluding the terminator)
 */
size_t pocsag_message_format(const PocsagMessage* message, char* out, size_t out_size);

#ifdef __cplusplus
}
#endif
