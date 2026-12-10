/* Record layouts, byte for byte against the tables in
 * docs/ESP32_SNIFFER_PROTOCOL.md, and the 802.11 frame decisions. */
#include "sp_codec.h"
#include "sp_dot11.h"
#include "sp_radio.h"
#include "sp_records.h"
#include "t.h"

static void layout_wifi(void)
{
    uint8_t out[64];
    const uint8_t frame[] = {0x80, 0x00, 0xDE, 0xAD};
    size_t n = sp_rec_wifi(out, 0x04030201, 5180, -67, -95, SP_WF_TRUNCATED, 9, 0x0123, frame, 4);
    const uint8_t want[] = {
        0x01, 0x02, 0x03, 0x04, /*  0 ts_ms, little-endian */
        0x3C, 0x14,             /*  4 5180 MHz */
        0xBD,                   /*  6 RSSI -67 */
        0xA1,                   /*  7 noise floor -95 */
        0x04,                   /*  8 flags: truncated */
        0x09,                   /*  9 held back by thinning */
        0x23, 0x01,             /* 10 length on air */
        0x80, 0x00, 0xDE, 0xAD, /* 12 frame */
    };
    CHECK_EQ(n, sizeof(want));
    CHECK_MEM(out, want, sizeof(want));
    CHECK_EQ(SP_WIFI_HDR, 12);
}

static void layout_ble(void)
{
    uint8_t out[64];
    const uint8_t addr[6] = {0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF};
    const uint8_t data[] = {0x02, 0x01, 0x06};
    size_t n = sp_rec_ble(out, 0x04030201, addr, 1, SP_BP_CONNECTABLE | SP_BP_SCANNABLE | SP_BP_LEGACY,
                          -70, 127, 1, 0, 255, 3, data, 3);
    const uint8_t want[] = {
        0x01, 0x02, 0x03, 0x04,             /*  0 ts_ms */
        0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF, /*  4 address as written */
        0x01,                               /* 10 address type: random */
        0x13,                               /* 11 properties */
        0xBA,                               /* 12 RSSI -70 */
        0x7F,                               /* 13 TX power not present */
        0x01,                               /* 14 primary PHY 1M */
        0x00,                               /* 15 secondary PHY none */
        0xFF,                               /* 16 set id none */
        0x03, 0x00,                         /* 17 data length */
        0x03,                               /* 19 held back by thinning */
        0x02, 0x01, 0x06,                   /* 20 advertising data */
    };
    CHECK_EQ(n, sizeof(want));
    CHECK_MEM(out, want, sizeof(want));
    CHECK_EQ(SP_BLE_HDR, 20);
}

static void layout_154(void)
{
    uint8_t out[32];
    const uint8_t frame[] = {0x03, 0x08, 0xA5, 0xFF, 0xFF, 0xFF, 0xFF, 0x07};
    size_t n = sp_rec_154(out, 0x04030201, 15, -60, 200, frame, 8);
    const uint8_t want[] = {
        0x01, 0x02, 0x03, 0x04, /* 0 ts_ms */
        0x0F,                   /* 4 channel */
        0xC4,                   /* 5 RSSI -60 */
        0xC8,                   /* 6 link quality */
        0x08,                   /* 7 frame length */
        0x03, 0x08, 0xA5, 0xFF, 0xFF, 0xFF, 0xFF, 0x07,
    };
    CHECK_EQ(n, sizeof(want));
    CHECK_MEM(out, want, sizeof(want));
}

static void layout_subghz_nrf24(void)
{
    uint8_t out[160];
    size_t n = sp_rec_subghz(out, 0x04030201, 433920000, -48, -91, 50);
    const uint8_t want[] = {
        0x01, 0x02, 0x03, 0x04, /*  0 ts_ms */
        0x00, 0x18, 0xDD, 0x19, /*  4 433920000 Hz = 0x19DD1800 */
        0xD0,                   /*  8 highest RSSI -48 */
        0xA5,                   /*  9 average RSSI -91 */
        0x32, 0x00,             /* 10 dwell 50 ms */
    };
    CHECK_EQ(n, sizeof(want));
    CHECK_MEM(out, want, sizeof(want));

    uint8_t counts[126];
    for (int i = 0; i < 126; i++) {
        counts[i] = (uint8_t)i;
    }
    n = sp_rec_nrf24(out, 0x04030201, 0, 126, 16, counts);
    const uint8_t head[] = {0x01, 0x02, 0x03, 0x04, 0x00, 0x7E, 0x10};
    CHECK_EQ(n, 7 + 126);
    CHECK_MEM(out, head, 7);
    CHECK_MEM(out + 7, counts, 126);
}

static void layout_stats(void)
{
    uint8_t out[40];
    sp_stats_t s = {
        .ts_ms = 0x04030201,
        .wifi_rx = 0x11121314,
        .wifi_dropped = 0x21222324,
        .ble_rx = 0x31323334,
        .ble_dropped = 0x41424344,
        .other_dropped = 0x51525354,
        .wifi_freq_mhz = 2437,
        .noise = -96,
        .free_heap_kb = 142,
    };
    size_t n = sp_rec_stats(out, &s);
    const uint8_t want[] = {
        0x01, 0x02, 0x03, 0x04, /*  0 ts_ms */
        0x14, 0x13, 0x12, 0x11, /*  4 WiFi frames received */
        0x24, 0x23, 0x22, 0x21, /*  8 WiFi frames dropped */
        0x34, 0x33, 0x32, 0x31, /* 12 BLE advertisements received */
        0x44, 0x43, 0x42, 0x41, /* 16 BLE advertisements dropped */
        0x54, 0x53, 0x52, 0x51, /* 20 other records dropped */
        0x85, 0x09,             /* 24 2437 MHz */
        0xA0,                   /* 26 noise floor -96 */
        0x00,                   /* 27 reserved */
        0x8E, 0x00,             /* 28 free heap 142 kB */
    };
    CHECK_EQ(n, sizeof(want));
    CHECK_EQ(n, 30);
    CHECK_MEM(out, want, sizeof(want));
}

static void layout_ack_hello(void)
{
    uint8_t out[200];
    size_t n = sp_rec_ack(out, SP_T_START, SP_ST_BAD_ARG, "dwell_ms");
    CHECK_EQ(n, 10);
    CHECK_MEM(out, "\x81\x01" "dwell_ms", 10);
    n = sp_rec_ack(out, SP_T_PING, SP_ST_OK, NULL);
    CHECK_EQ(n, 2);
    CHECK_MEM(out, "\x83\x00", 2);

    const char *full = "proto=1 fw=0.1.0 chip=esp32c5 bands=2g,5g caps=wifi,ble,ble_ext,ieee154,subghz,nrf24 tx=0";
    n = sp_rec_hello_rsp(out, "0.1.0", "esp32c5", true,
                         SP_CAP_WIFI | SP_CAP_BLE | SP_CAP_BLE_EXT | SP_CAP_IEEE154 | SP_CAP_SUBGHZ | SP_CAP_NRF24);
    CHECK_EQ(n, strlen(full));
    CHECK_MEM(out, full, n);
    const char *small = "proto=1 fw=0.1.0 chip=esp32 bands=2g caps=wifi,ble tx=0";
    n = sp_rec_hello_rsp(out, "0.1.0", "esp32", false, SP_CAP_WIFI | SP_CAP_BLE);
    CHECK_EQ(n, strlen(small));
    CHECK_MEM(out, small, n);
}

/* 802.11 frame control byte 0: subtype << 4 | type << 2. */
#define FC(type, subtype) ((uint8_t)(((subtype) << 4) | ((type) << 2)))

static void dot11_decisions(void)
{
    uint8_t f[600];
    sp_w_verdict_t v, v2;
    memset(f, 0x11, sizeof(f));

    /* Beacon: kept to snaplen, thinned by BSSID (address 3). */
    f[0] = FC(0, 8);
    f[1] = 0;
    sp_dot11_classify(f, 300, 256, &v);
    CHECK_EQ(v.kind, SP_W_BEACON);
    CHECK_EQ(v.keep_len, 256);
    CHECK(v.truncated);
    CHECK(v.has_key);
    f[30] ^= 0xFF; /* body differs, same BSSID: same key */
    sp_dot11_classify(f, 300, 256, &v2);
    CHECK(v2.thin_key == v.thin_key);
    f[16] ^= 0x01; /* other BSSID: other key */
    sp_dot11_classify(f, 300, 256, &v2);
    CHECK(v2.thin_key != v.thin_key);
    sp_dot11_classify(f, 100, 256, &v);
    CHECK_EQ(v.keep_len, 100);
    CHECK(!v.truncated);

    /* Deauthentication and disassociation: priority, never thinned. */
    f[0] = FC(0, 12);
    sp_dot11_classify(f, 26, 256, &v);
    CHECK_EQ(v.kind, SP_W_PRIORITY);
    CHECK_EQ(v.keep_len, 26);
    CHECK(!v.has_key);
    f[0] = FC(0, 10);
    sp_dot11_classify(f, 26, 256, &v);
    CHECK_EQ(v.kind, SP_W_PRIORITY);

    /* Other management (probe request, probe response, action): forwarded, not thinned. */
    f[0] = FC(0, 4);
    sp_dot11_classify(f, 80, 64, &v);
    CHECK_EQ(v.kind, SP_W_MGMT);
    CHECK_EQ(v.keep_len, 64);
    CHECK(!v.has_key);
    f[0] = FC(0, 5);
    sp_dot11_classify(f, 80, 256, &v);
    CHECK_EQ(v.kind, SP_W_MGMT);

    /* Control: RTS (16 bytes) and CTS (10 bytes) only. */
    f[0] = FC(1, 11);
    sp_dot11_classify(f, 16, 256, &v);
    CHECK_EQ(v.kind, SP_W_CTRL);
    CHECK_EQ(v.keep_len, 16);
    f[0] = FC(1, 12);
    sp_dot11_classify(f, 10, 256, &v);
    CHECK_EQ(v.kind, SP_W_CTRL);
    CHECK_EQ(v.keep_len, 10);
    f[0] = FC(1, 13); /* ACK */
    sp_dot11_classify(f, 10, 256, &v);
    CHECK_EQ(v.kind, SP_W_DROP);
    f[0] = FC(1, 9); /* Block Ack */
    sp_dot11_classify(f, 28, 256, &v);
    CHECK_EQ(v.kind, SP_W_DROP);

    /* Data: header only. */
    f[0] = FC(2, 0);
    f[1] = 0x01; /* ToDS */
    sp_dot11_classify(f, 500, 256, &v);
    CHECK_EQ(v.kind, SP_W_DATA);
    CHECK_EQ(v.keep_len, 24);
    CHECK(v.truncated);
    CHECK(v.has_key);
    f[0] = FC(2, 8); /* QoS data */
    sp_dot11_classify(f, 500, 256, &v2);
    CHECK_EQ(v2.keep_len, 26);
    CHECK(v2.thin_key == v.thin_key); /* same transmitter and receiver */
    f[1] = 0x03; /* four addresses */
    sp_dot11_classify(f, 500, 256, &v2);
    CHECK_EQ(v2.keep_len, 32);
    f[1] = 0x83; /* + HT Control */
    sp_dot11_classify(f, 500, 256, &v2);
    CHECK_EQ(v2.keep_len, 36);
    f[0] = FC(2, 0);
    f[1] = 0x80; /* Order bit without QoS: no HT Control */
    sp_dot11_classify(f, 500, 256, &v2);
    CHECK_EQ(v2.keep_len, 24);
    f[0] = FC(2, 4); /* null data, exactly a header: not truncated */
    f[1] = 0x01;
    sp_dot11_classify(f, 24, 256, &v2);
    CHECK_EQ(v2.keep_len, 24);
    CHECK(!v2.truncated);
    f[10] ^= 0x01; /* other transmitter: other key */
    sp_dot11_classify(f, 24, 256, &v2);
    CHECK(v2.thin_key != v.thin_key);
    f[10] ^= 0x01;
    /* swapping transmitter and receiver is a different pair */
    uint8_t g[24];
    memcpy(g, f, 24);
    memset(g + 4, 0x22, 6);
    memset(g + 10, 0x33, 6);
    sp_dot11_classify(g, 24, 256, &v);
    memset(g + 4, 0x33, 6);
    memset(g + 10, 0x22, 6);
    sp_dot11_classify(g, 24, 256, &v2);
    CHECK(v.thin_key != v2.thin_key);

    /* Malformed: too short, wrong protocol version, extension type. */
    f[0] = FC(0, 8);
    sp_dot11_classify(f, 9, 256, &v);
    CHECK_EQ(v.kind, SP_W_DROP);
    f[0] = FC(0, 8) | 0x01;
    sp_dot11_classify(f, 100, 256, &v);
    CHECK_EQ(v.kind, SP_W_DROP);
    f[0] = FC(3, 0);
    sp_dot11_classify(f, 100, 256, &v);
    CHECK_EQ(v.kind, SP_W_DROP);
    /* A beacon too short to hold a BSSID is forwarded unthinned. */
    f[0] = FC(0, 8);
    sp_dot11_classify(f, 20, 256, &v);
    CHECK_EQ(v.kind, SP_W_BEACON);
    CHECK(!v.has_key);
}

static void cc1101_maths(void)
{
    CHECK(sp_cc1101_freq_ok(433920000));
    CHECK(sp_cc1101_freq_ok(315000000));
    CHECK(sp_cc1101_freq_ok(868350000));
    CHECK(sp_cc1101_freq_ok(915000000));
    CHECK(!sp_cc1101_freq_ok(299999999));
    CHECK(!sp_cc1101_freq_ok(350000000));
    CHECK(!sp_cc1101_freq_ok(500000000));
    CHECK(!sp_cc1101_freq_ok(2400000000u));
    /* FREQ = f * 2^16 / 26 MHz, rounded. 312 MHz = 12 x 26 MHz exactly. */
    CHECK_EQ(sp_cc1101_freq_word(312000000), 12u << 16);
    CHECK_EQ(sp_cc1101_freq_word(433920000), 1093745); /* 1093745.43 */
    CHECK_EQ(sp_cc1101_freq_word(868300000), 2188650); /* 2188650.34 */
    /* RSSI register: two's complement half-dB steps, minus 74. */
    CHECK_EQ(sp_cc1101_rssi_dbm(0), -74);
    CHECK_EQ(sp_cc1101_rssi_dbm(100), -24);
    CHECK_EQ(sp_cc1101_rssi_dbm(128), -128); /* -138 dBm, clamped to int8 */
    CHECK_EQ(sp_cc1101_rssi_dbm(200), -102);
    CHECK_EQ(sp_cc1101_rssi_dbm(255), -74);
}

void run_record_tests(void)
{
    RUN(layout_wifi);
    RUN(layout_ble);
    RUN(layout_154);
    RUN(layout_subghz_nrf24);
    RUN(layout_stats);
    RUN(layout_ack_hello);
    RUN(dot11_decisions);
    RUN(cc1101_maths);
}
