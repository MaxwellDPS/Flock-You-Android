/**
 * POCSAG receiver - pure logic. Sources and format: pocsag_codec.h.
 */

#include "pocsag_codec.h"

#include <stdio.h>
#include <string.h>

typedef enum {
    PocsagLaneHunt = 0, // Looking for the sync codeword in the bit stream
    PocsagLaneBatch,    // Synchronised: collecting 32-bit codewords
} PocsagLaneState;

// Bit time in 1/256 us: 1e6 / baud * 256 (exact to < 1 ppm, so the bit clock
// does not drift over a transmission by rounding alone).
static const uint32_t pocsag_bit_time_256[POCSAG_LANE_COUNT] = {
    500000, // 512 baud  = 1953.125 us
    213333, // 1200 baud =  833.333 us
    106667, // 2400 baud =  416.667 us
};
static const uint16_t pocsag_baud[POCSAG_LANE_COUNT] = {512, 1200, 2400};

// A POCSAG codeword carries 10 check bits and a parity bit, so the line never
// stays at one level for long. A longer pulse is the end of the transmission
// (dead carrier or noise), not data. It also keeps an unmodulated carrier from
// being read as a stream of all-zero codewords, which are valid BCH words.
#define POCSAG_MAX_RUN_BITS 24

// The first sync codeword of a transmission is accepted with at most one bit
// error (random bits match once in about 2^26, and a false start still needs
// valid codewords behind it to produce anything). At its expected place, the
// start of the next batch, it is accepted with up to this many bit errors.
#define POCSAG_RESYNC_MAX_ERRORS 2

// Synchronisation is given up after this many uncorrectable codewords in a row
#define POCSAG_MAX_BAD_WORDS 2

// Numeric (BCD) characters, ITU-R M.584 / multimon-ng's conv_table
static const char pocsag_numeric_chars[16] = {
    '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', '.', 'U', ' ', '-', ']', '['};

// ---------------------------------------------------------------------------
// Codeword check
// ---------------------------------------------------------------------------

static bool pocsag_even_parity(uint32_t value) {
    value ^= value >> 16;
    value ^= value >> 8;
    value ^= value >> 4;
    value ^= value >> 2;
    value ^= value >> 1;
    return (value & 1) == 0;
}

bool pocsag_codeword_valid(uint32_t codeword) {
    // Bits 31..1 are the BCH(31,21) codeword: divide by the generator
    uint32_t remainder = codeword >> 1;
    for(int bit = 30; bit >= 10; bit--) {
        if(remainder & (UINT32_C(1) << bit)) {
            remainder ^= POCSAG_BCH_GENERATOR << (bit - 10);
        }
    }
    return remainder == 0 && pocsag_even_parity(codeword);
}

int pocsag_codeword_correct(uint32_t* codeword) {
    if(pocsag_codeword_valid(*codeword)) return 0;
    for(int bit = 0; bit < 32; bit++) {
        uint32_t candidate = *codeword ^ (UINT32_C(1) << bit);
        if(pocsag_codeword_valid(candidate)) {
            *codeword = candidate;
            return 1;
        }
    }
    return -1;
}

static uint8_t pocsag_bit_errors(uint32_t a, uint32_t b) {
    uint32_t diff = a ^ b;
    uint8_t count = 0;
    while(diff) {
        diff &= diff - 1;
        count++;
    }
    return count;
}

// ---------------------------------------------------------------------------
// Message assembly
// ---------------------------------------------------------------------------

static void pocsag_text_append(PocsagReceiver* rx, char c) {
    PocsagMessage* message = &rx->current;
    if(message->length >= POCSAG_TEXT_MAX) {
        message->truncated = true;
        return;
    }
    message->text[message->length++] = c;
    message->text[message->length] = '\0';
}

static void pocsag_message_open(
    PocsagReceiver* rx,
    uint32_t codeword,
    uint8_t word_index,
    uint16_t baud,
    bool corrected) {
    memset(&rx->current, 0, sizeof(rx->current));
    // 18 address bits in the codeword; the 3 low bits are the frame number
    // the codeword was sent in (2 codewords per frame)
    rx->current.ric = (((codeword >> 13) & UINT32_C(0x3FFFF)) << 3) | (uint32_t)(word_index >> 1);
    rx->current.function = (uint8_t)((codeword >> 11) & 0x3);
    rx->current.baud = baud;
    rx->current.type = PocsagTypeTone;
    rx->open = true;
    rx->address_corrected = corrected;
    rx->word_count = 0;
    rx->char_bits = 0;
    rx->char_data = 0;
}

static void pocsag_message_data(PocsagReceiver* rx, uint32_t codeword) {
    uint32_t data = (codeword >> 11) & UINT32_C(0xFFFFF); // 20 message bits, first sent = bit 19
    if(rx->word_count < UINT8_MAX) rx->word_count++;

    if(rx->current.function == 0) {
        // Numeric: five 4-bit characters, each least significant bit first
        rx->current.type = PocsagTypeNumeric;
        for(int i = 0; i < 5; i++) {
            uint8_t nibble = (uint8_t)((data >> (16 - 4 * i)) & 0xF);
            uint8_t value = (uint8_t)(((nibble & 0x1) << 3) | ((nibble & 0x2) << 1) |
                                      ((nibble & 0x4) >> 1) | ((nibble & 0x8) >> 3));
            pocsag_text_append(rx, pocsag_numeric_chars[value]);
        }
    } else {
        // Alphanumeric: 7-bit characters, least significant bit first, running
        // across codeword boundaries
        rx->current.type = PocsagTypeAlpha;
        for(int i = 19; i >= 0; i--) {
            rx->char_data >>= 1;
            if(data & (UINT32_C(1) << i)) rx->char_data |= 0x40;
            if(++rx->char_bits == 7) {
                uint8_t c = rx->char_data;
                rx->char_bits = 0;
                rx->char_data = 0;
                if(c == 0) continue; // Fill
                // The text is sent to the phone as one "Msg:" line: control
                // characters (CR, LF, EOT ...) and DEL become spaces
                pocsag_text_append(rx, (c < 0x20 || c == 0x7F) ? ' ' : (char)c);
            }
        }
    }
}

/**
 * Close the open message.
 * @param clean  it was ended by a valid codeword (idle / next address), not by
 *               the loss of the signal
 * @return true if the message was moved to rx->done
 */
static bool pocsag_message_close(PocsagReceiver* rx, bool clean) {
    if(!rx->open) return false;
    rx->open = false;

    // An address that needed error correction, with no message behind it and
    // nothing valid after it, is most likely noise at the end of a
    // transmission that happened to be one bit away from a codeword.
    if(rx->address_corrected && rx->word_count == 0 && !clean) return false;

    PocsagMessage* message = &rx->current;
    // Trailing fill (spaces) is not part of the message
    while(message->length > 0 && message->text[message->length - 1] == ' ') {
        message->text[--message->length] = '\0';
    }
    rx->done = *message;
    return true;
}

// ---------------------------------------------------------------------------
// Bit / codeword state machine (one per baud rate)
// ---------------------------------------------------------------------------

static bool pocsag_lane_lose_sync(PocsagReceiver* rx, int index) {
    PocsagLane* lane = &rx->lane[index];
    bool ready = false;
    if(rx->owner == index) {
        ready = pocsag_message_close(rx, false);
        rx->owner = -1;
    }
    lane->state = PocsagLaneHunt;
    lane->bit_count = 0;
    lane->word_index = 0;
    lane->bad_words = 0;
    return ready;
}

static bool pocsag_lane_codeword(PocsagReceiver* rx, int index, uint32_t codeword) {
    PocsagLane* lane = &rx->lane[index];
    bool ready = false;

    if(lane->word_index >= 16) {
        // A batch is 16 codewords; the next one starts with the sync codeword
        if(pocsag_bit_errors(codeword, POCSAG_SYNC_CODEWORD) <= POCSAG_RESYNC_MAX_ERRORS) {
            lane->word_index = 0;
            return false;
        }
        return pocsag_lane_lose_sync(rx, index);
    }

    uint8_t word_index = lane->word_index++;
    int corrected = pocsag_codeword_correct(&codeword);
    if(corrected < 0) {
        // Unusable codeword: whatever message was running is over
        ready = pocsag_message_close(rx, false);
        if(++lane->bad_words >= POCSAG_MAX_BAD_WORDS) {
            ready = pocsag_lane_lose_sync(rx, index) || ready;
        }
        return ready;
    }
    lane->bad_words = 0;

    if(codeword == POCSAG_IDLE_CODEWORD) {
        return pocsag_message_close(rx, true);
    }
    if((codeword & UINT32_C(0x80000000)) == 0) {
        // Address codeword: ends the previous message, starts a new one
        ready = pocsag_message_close(rx, true);
        pocsag_message_open(rx, codeword, word_index, pocsag_baud[index], corrected > 0);
        return ready;
    }
    // Message codeword (ignored when its address codeword was not received)
    if(rx->open) pocsag_message_data(rx, codeword);
    return false;
}

static bool pocsag_lane_bit(PocsagReceiver* rx, int index, bool bit) {
    PocsagLane* lane = &rx->lane[index];
    lane->shift = (lane->shift << 1) | (bit ? UINT32_C(1) : UINT32_C(0));

    if(lane->state == PocsagLaneHunt) {
        // One transmission at a time: while another bit rate is synchronised
        // a match here can only be chance
        if(rx->owner >= 0) return false;
        // The first sync codeword may have one bit wrong, in either polarity
        uint32_t diff = lane->shift ^ POCSAG_SYNC_CODEWORD;
        uint32_t diff_inverted = ~diff;
        if((diff & (diff - 1)) == 0) {
            lane->inverted = false;
        } else if((diff_inverted & (diff_inverted - 1)) == 0) {
            lane->inverted = true;
        } else {
            return false;
        }
        rx->owner = (int8_t)index;
        lane->state = PocsagLaneBatch;
        lane->bit_count = 0;
        lane->word_index = 0;
        lane->bad_words = 0;
        return false;
    }

    if(++lane->bit_count < 32) return false;
    lane->bit_count = 0;
    return pocsag_lane_codeword(rx, index, lane->inverted ? ~lane->shift : lane->shift);
}

static bool pocsag_lane_feed(PocsagReceiver* rx, int index, bool level, uint32_t duration) {
    PocsagLane* lane = &rx->lane[index];
    const uint32_t bit_time = pocsag_bit_time_256[index];

    if(duration > (POCSAG_MAX_RUN_BITS * bit_time) / 256) {
        // Not data: the transmission (if any) is over
        lane->carry = 0;
        lane->shift = 0;
        return pocsag_lane_lose_sync(rx, index);
    }

    // Bits in this pulse = elapsed time / bit time, rounded. Half of the
    // rounding remainder is carried to the next pulse: edge jitter averages
    // out, and a glitch shorter than half a bit adds its time to the pulse
    // that follows instead of being dropped.
    int32_t elapsed = (int32_t)(duration << 8) + lane->carry;
    if(elapsed < 0) elapsed = 0;
    uint32_t bits = ((uint32_t)elapsed + bit_time / 2) / bit_time;
    if(bits == 0) {
        lane->carry = elapsed;
        return false;
    }
    lane->carry = (elapsed - (int32_t)(bits * bit_time)) / 2;

    // Higher frequency = high level = binary 0 (ITU-R M.584: the higher
    // frequency represents 0). An inverted receiver is handled at sync.
    const bool bit = !level;
    bool ready = false;
    while(bits--) {
        ready = pocsag_lane_bit(rx, index, bit) || ready;
    }
    return ready;
}

// ---------------------------------------------------------------------------
// Public API
// ---------------------------------------------------------------------------

void pocsag_receiver_reset(PocsagReceiver* rx) {
    memset(rx, 0, sizeof(*rx));
    rx->owner = -1;
}

bool pocsag_receiver_feed(PocsagReceiver* rx, bool level, uint32_t duration) {
    bool ready = false;
    for(int index = 0; index < POCSAG_LANE_COUNT; index++) {
        ready = pocsag_lane_feed(rx, index, level, duration) || ready;
    }
    return ready;
}

size_t pocsag_message_format(const PocsagMessage* message, char* out, size_t out_size) {
    static const char* const type_names[] = {"TONE", "NUM", "ALPHA"};
    const char* type = message->type <= PocsagTypeAlpha ? type_names[message->type] : "TONE";
    int written = snprintf(
        out,
        out_size,
        "POCSAG\nRIC:%lu\nFunc:%u\nBaud:%u\nType:%s\nMsg:%s",
        (unsigned long)message->ric,
        (unsigned)message->function,
        (unsigned)message->baud,
        type,
        message->text);
    if(written < 0) return 0;
    if((size_t)written >= out_size) return out_size ? out_size - 1 : 0;
    return (size_t)written;
}
