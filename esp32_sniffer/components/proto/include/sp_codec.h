/* CRC-16, COBS and packet framing. No ESP-IDF dependencies. */
#ifndef SP_CODEC_H
#define SP_CODEC_H

#include "sp_proto.h"

/* CRC-16/CCITT-FALSE: poly 0x1021, init 0xFFFF, no reflection, no final XOR.
 * "123456789" -> 0x29B1. */
uint16_t sp_crc16(const uint8_t *data, size_t len);

/* COBS. Output never contains 0x00. `out` needs len + len/254 + 1 bytes.
 * Returns the encoded length. */
size_t sp_cobs_encode(const uint8_t *in, size_t len, uint8_t *out);
/* Returns the decoded length, or -1 for malformed input (a 0x00 inside, or a
 * block running past the end). `out` needs `len` bytes. */
int sp_cobs_decode(const uint8_t *in, size_t len, uint8_t *out);

/* Builds one packet ready for the wire: COBS(type | payload | CRC) + 0x00.
 * `out` needs SP_MAX_ENCODED bytes. Returns the length written, 0 if the
 * payload is longer than SP_MAX_PAYLOAD. */
size_t sp_packet_encode(uint8_t type, const uint8_t *payload, size_t len, uint8_t *out);

/* Stream decoder: feed it the bytes as they arrive. */
typedef struct {
    uint8_t enc[SP_MAX_ENCODED];
    size_t enc_len;
    bool overflow;
    uint8_t raw[SP_MAX_ENCODED];
    /* Result of the last successful packet */
    uint8_t type;
    const uint8_t *payload;
    size_t payload_len;
    /* Counters, for tests and debugging */
    uint32_t good;
    uint32_t bad;
} sp_decoder_t;

void sp_decoder_init(sp_decoder_t *d);
/* Returns true when `byte` completed a packet with a good CRC; type, payload
 * and payload_len are then valid until the next call. Bad packets are dropped
 * silently (counted in `bad`). */
bool sp_decoder_feed(sp_decoder_t *d, uint8_t byte);

/* Little-endian field helpers */
static inline void sp_put_u16(uint8_t *p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static inline void sp_put_u32(uint8_t *p, uint32_t v)
{
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}
static inline uint16_t sp_get_u16(const uint8_t *p) { return (uint16_t)(p[0] | (p[1] << 8)); }
static inline uint32_t sp_get_u32(const uint8_t *p)
{
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

#endif
