/* CRC, COBS, packet framing. */
#include "sp_codec.h"
#include "t.h"

static void crc_check_value(void)
{
    CHECK_EQ(sp_crc16((const uint8_t *)"123456789", 9), 0x29B1);
    CHECK_EQ(sp_crc16(NULL, 0), 0xFFFF);
}

static void roundtrip(const uint8_t *in, size_t n)
{
    static uint8_t enc[4096], dec[4096];
    size_t e = sp_cobs_encode(in, n, enc);
    CHECK(e <= n + n / 254 + 1);
    for (size_t i = 0; i < e; i++) {
        if (enc[i] == 0) {
            CHECK(!"zero byte in COBS output");
            break;
        }
    }
    int d = sp_cobs_decode(enc, e, dec);
    CHECK_EQ(d, n);
    if (d == (int)n) {
        CHECK_MEM(dec, in, n);
    }
}

static void cobs_known_answers(void)
{
    uint8_t out[600];
    /* Examples from the COBS paper / Wikipedia table. */
    const uint8_t a[] = {0x00};
    CHECK_EQ(sp_cobs_encode(a, 1, out), 2);
    CHECK_MEM(out, "\x01\x01", 2);
    const uint8_t b[] = {0x00, 0x00};
    CHECK_EQ(sp_cobs_encode(b, 2, out), 3);
    CHECK_MEM(out, "\x01\x01\x01", 3);
    const uint8_t c[] = {0x11, 0x22, 0x00, 0x33};
    CHECK_EQ(sp_cobs_encode(c, 4, out), 5);
    CHECK_MEM(out, "\x03\x11\x22\x02\x33", 5);
    const uint8_t d[] = {0x11, 0x00, 0x00, 0x00};
    CHECK_EQ(sp_cobs_encode(d, 4, out), 5);
    CHECK_MEM(out, "\x02\x11\x01\x01\x01", 5);
    CHECK_EQ(sp_cobs_encode(NULL, 0, out), 1);
    CHECK_EQ(out[0], 0x01);

    /* 254 non-zero bytes: FF + data, and no trailing 01. */
    uint8_t run[300];
    for (int i = 0; i < 300; i++) {
        run[i] = (uint8_t)(i % 255 + 1);
    }
    CHECK_EQ(sp_cobs_encode(run, 254, out), 255);
    CHECK_EQ(out[0], 0xFF);
    CHECK_MEM(out + 1, run, 254);
    /* 255 non-zero bytes: FF + 254 data + 02 + last byte. */
    CHECK_EQ(sp_cobs_encode(run, 255, out), 257);
    CHECK_EQ(out[0], 0xFF);
    CHECK_EQ(out[255], 0x02);
    CHECK_EQ(out[256], run[254]);
    /* 254 non-zero bytes then a zero: FF + data + 01 + 01. */
    run[254] = 0;
    CHECK_EQ(sp_cobs_encode(run, 255, out), 257);
    CHECK_EQ(out[255], 0x01);
    CHECK_EQ(out[256], 0x01);
}

static void cobs_round_trips(void)
{
    static uint8_t buf[2048];
    uint32_t seed = 12345;
    roundtrip(buf, 0);
    memset(buf, 0, sizeof(buf));
    for (size_t n = 1; n < 520; n += 37) {
        roundtrip(buf, n); /* all zeros */
    }
    memset(buf, 0xAB, sizeof(buf));
    for (size_t n = 250; n < 260; n++) {
        roundtrip(buf, n); /* around the 254-byte block limit */
    }
    roundtrip(buf, 508);
    roundtrip(buf, 509);
    roundtrip(buf, 1027); /* largest raw packet */
    for (int round = 0; round < 200; round++) {
        size_t n = (size_t)(round * 5 + 1);
        for (size_t i = 0; i < n; i++) {
            seed = seed * 1103515245u + 12345u;
            /* plenty of zeros and long non-zero runs */
            buf[i] = (round % 3 == 0 && (seed >> 16) % 4 == 0) ? 0 : (uint8_t)(seed >> 20);
        }
        roundtrip(buf, n);
    }
}

static void cobs_rejects_malformed(void)
{
    uint8_t out[16];
    CHECK_EQ(sp_cobs_decode((const uint8_t *)"\x05\x11\x22", 3, out), -1);     /* block past end */
    CHECK_EQ(sp_cobs_decode((const uint8_t *)"\x03\x11\x00\x22", 4, out), -1); /* zero inside */
    CHECK_EQ(sp_cobs_decode((const uint8_t *)"\x00", 1, out), -1);
    /* Also accepted: the non-canonical trailing 01 after a full block. */
    static uint8_t enc[300], dec[300];
    enc[0] = 0xFF;
    memset(enc + 1, 0x55, 254);
    enc[255] = 0x01;
    CHECK_EQ(sp_cobs_decode(enc, 256, dec), 254);
}

static size_t feed_all(sp_decoder_t *d, const uint8_t *p, size_t n, int *packets)
{
    size_t last = 0;
    for (size_t i = 0; i < n; i++) {
        if (sp_decoder_feed(d, p[i])) {
            (*packets)++;
            last = i;
        }
    }
    return last;
}

static void packet_encode_decode(void)
{
    static uint8_t enc[SP_MAX_ENCODED], payload[SP_MAX_PAYLOAD + 1];
    static sp_decoder_t d;
    int packets = 0;

    /* PING: type 0x83, no payload. CRC of {0x83}. */
    size_t n = sp_packet_encode(SP_T_PING, NULL, 0, enc);
    uint8_t t = SP_T_PING;
    uint16_t crc = sp_crc16(&t, 1);
    CHECK_EQ(n, 5);
    CHECK_EQ(enc[0], 0x04);
    CHECK_EQ(enc[1], 0x83);
    CHECK_EQ(enc[2], crc >> 8); /* big-endian CRC */
    CHECK_EQ(enc[3], crc & 0xFF);
    CHECK_EQ(enc[4], 0x00);

    sp_decoder_init(&d);
    feed_all(&d, enc, n, &packets);
    CHECK_EQ(packets, 1);
    CHECK_EQ(d.type, SP_T_PING);
    CHECK_EQ(d.payload_len, 0);

    /* Every payload size that matters, including the maximum. */
    for (size_t len = 0; len <= SP_MAX_PAYLOAD; len += (len < 600 ? 1 : 53)) {
        for (size_t i = 0; i < len; i++) {
            payload[i] = (uint8_t)(i * 7 + len);
        }
        n = sp_packet_encode(0x10, payload, len, enc);
        CHECK(n > 0 && n <= SP_MAX_ENCODED);
        CHECK_EQ(enc[n - 1], 0);
        packets = 0;
        feed_all(&d, enc, n, &packets);
        CHECK_EQ(packets, 1);
        CHECK_EQ(d.type, 0x10);
        CHECK_EQ(d.payload_len, len);
        CHECK_MEM(d.payload, payload, len);
    }
    n = sp_packet_encode(0x10, payload, SP_MAX_PAYLOAD, enc);
    CHECK(n > 0);
    CHECK_EQ(sp_packet_encode(0x10, payload, SP_MAX_PAYLOAD + 1, enc), 0);
}

static void packet_rejects_bad(void)
{
    static uint8_t enc[SP_MAX_ENCODED];
    static sp_decoder_t d;
    int packets = 0;
    const uint8_t hello[] = {1};

    sp_decoder_init(&d);
    size_t n = sp_packet_encode(SP_T_HELLO, hello, 1, enc);

    /* Flip one bit in each position in turn: never accepted as the same packet. */
    for (size_t i = 0; i + 1 < n; i++) {
        enc[i] ^= 0x10;
        packets = 0;
        feed_all(&d, enc, n, &packets);
        CHECK_EQ(packets, 0);
        enc[i] ^= 0x10;
    }
    CHECK(d.bad > 0);

    /* Garbage, then a good packet: resynchronises at the 0x00. */
    const uint8_t junk[] = {0x55, 0xAA, 0x13, 0x37, 0x00};
    packets = 0;
    feed_all(&d, junk, sizeof(junk), &packets);
    feed_all(&d, enc, n, &packets);
    CHECK_EQ(packets, 1);
    CHECK_EQ(d.type, SP_T_HELLO);
    CHECK_EQ(d.payload_len, 1);
    CHECK_EQ(d.payload[0], 1);

    /* Extra delimiters are skipped without counting as errors. */
    uint32_t bad = d.bad;
    packets = 0;
    feed_all(&d, (const uint8_t *)"\0\0\0", 3, &packets);
    CHECK_EQ(packets, 0);
    CHECK_EQ(d.bad, bad);

    /* Two-byte packet (no room for type + CRC). */
    feed_all(&d, (const uint8_t *)"\x02\x41\x00", 3, &packets);
    CHECK_EQ(packets, 0);

    /* Over-long run without a delimiter is discarded, then recovery. */
    for (int i = 0; i < 3000; i++) {
        sp_decoder_feed(&d, 0x42);
    }
    sp_decoder_feed(&d, 0x00);
    packets = 0;
    feed_all(&d, enc, n, &packets);
    CHECK_EQ(packets, 1);
}

void run_codec_tests(void)
{
    RUN(crc_check_value);
    RUN(cobs_known_answers);
    RUN(cobs_round_trips);
    RUN(cobs_rejects_malformed);
    RUN(packet_encode_decode);
    RUN(packet_rejects_bad);
}
