#include "sp_codec.h"

#include <string.h>

uint16_t sp_crc16(const uint8_t *data, size_t len)
{
    uint16_t crc = 0xFFFF;
    for (size_t i = 0; i < len; i++) {
        crc ^= (uint16_t)data[i] << 8;
        for (int b = 0; b < 8; b++) {
            crc = (crc & 0x8000) ? (uint16_t)((crc << 1) ^ 0x1021) : (uint16_t)(crc << 1);
        }
    }
    return crc;
}

size_t sp_cobs_encode(const uint8_t *in, size_t len, uint8_t *out)
{
    size_t w = 1;        /* next write position */
    size_t code_at = 0;  /* where the current block's code byte goes */
    uint8_t code = 1;

    for (size_t i = 0; i < len; i++) {
        if (code == 0xFF) {
            /* Block is full. Open the next one only now that more input
             * exists, so a run of exactly 254 bytes gets no trailing 0x01. */
            out[code_at] = 0xFF;
            code_at = w++;
            code = 1;
        }
        if (in[i] == 0) {
            out[code_at] = code;
            code_at = w++;
            code = 1;
        } else {
            out[w++] = in[i];
            code++;
        }
    }
    out[code_at] = code;
    return w;
}

int sp_cobs_decode(const uint8_t *in, size_t len, uint8_t *out)
{
    size_t r = 0, w = 0;
    while (r < len) {
        uint8_t code = in[r++];
        if (code == 0) {
            return -1;
        }
        for (uint8_t k = 1; k < code; k++) {
            if (r >= len || in[r] == 0) {
                return -1;
            }
            out[w++] = in[r++];
        }
        if (code != 0xFF && r < len) {
            out[w++] = 0;
        }
    }
    return (int)w;
}

size_t sp_packet_encode(uint8_t type, const uint8_t *payload, size_t len, uint8_t *out)
{
    uint8_t raw[SP_MAX_RAW];
    if (len > SP_MAX_PAYLOAD) {
        return 0;
    }
    raw[0] = type;
    if (len) {
        memcpy(raw + 1, payload, len);
    }
    uint16_t crc = sp_crc16(raw, 1 + len);
    raw[1 + len] = (uint8_t)(crc >> 8); /* the CRC is big-endian */
    raw[2 + len] = (uint8_t)crc;
    size_t n = sp_cobs_encode(raw, len + 3, out);
    out[n++] = 0x00;
    return n;
}

void sp_decoder_init(sp_decoder_t *d)
{
    memset(d, 0, sizeof(*d));
}

bool sp_decoder_feed(sp_decoder_t *d, uint8_t byte)
{
    if (byte != 0x00) {
        if (d->enc_len < sizeof(d->enc)) {
            d->enc[d->enc_len++] = byte;
        } else {
            d->overflow = true; /* too long: discard up to the next 0x00 */
        }
        return false;
    }

    size_t n = d->enc_len;
    bool overflow = d->overflow;
    d->enc_len = 0;
    d->overflow = false;
    if (n == 0) {
        return false; /* empty frame (extra delimiter): not an error */
    }
    if (overflow) {
        d->bad++;
        return false;
    }
    int raw_len = sp_cobs_decode(d->enc, n, d->raw);
    if (raw_len < 3 || raw_len > SP_MAX_RAW) {
        d->bad++;
        return false;
    }
    uint16_t want = (uint16_t)((d->raw[raw_len - 2] << 8) | d->raw[raw_len - 1]);
    if (sp_crc16(d->raw, (size_t)raw_len - 2) != want) {
        d->bad++;
        return false;
    }
    d->type = d->raw[0];
    d->payload = d->raw + 1;
    d->payload_len = (size_t)raw_len - 3;
    d->good++;
    return true;
}
