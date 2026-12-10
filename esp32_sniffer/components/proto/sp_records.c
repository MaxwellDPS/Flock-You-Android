#include "sp_records.h"

#include <stdio.h>
#include <string.h>

#include "sp_codec.h"

size_t sp_rec_wifi(uint8_t *out, uint32_t ts_ms, uint16_t freq_mhz, int8_t rssi, int8_t noise,
                   uint8_t flags, uint8_t held, uint16_t air_len, const uint8_t *frame, size_t n)
{
    sp_put_u32(out + 0, ts_ms);
    sp_put_u16(out + 4, freq_mhz);
    out[6] = (uint8_t)rssi;
    out[7] = (uint8_t)noise;
    out[8] = flags;
    out[9] = held;
    sp_put_u16(out + 10, air_len);
    memcpy(out + SP_WIFI_HDR, frame, n);
    return SP_WIFI_HDR + n;
}

size_t sp_rec_ble(uint8_t *out, uint32_t ts_ms, const uint8_t addr[6], uint8_t addr_type,
                  uint8_t props, int8_t rssi, int8_t tx_power, uint8_t prim_phy, uint8_t sec_phy,
                  uint8_t sid, uint8_t held, const uint8_t *data, size_t n)
{
    if (n > SP_MAX_PAYLOAD - SP_BLE_HDR) {
        n = SP_MAX_PAYLOAD - SP_BLE_HDR;
    }
    sp_put_u32(out + 0, ts_ms);
    memcpy(out + 4, addr, 6);
    out[10] = addr_type;
    out[11] = props;
    out[12] = (uint8_t)rssi;
    out[13] = (uint8_t)tx_power;
    out[14] = prim_phy;
    out[15] = sec_phy;
    out[16] = sid;
    sp_put_u16(out + 17, (uint16_t)n);
    out[19] = held;
    if (n) {
        memcpy(out + SP_BLE_HDR, data, n);
    }
    return SP_BLE_HDR + n;
}

size_t sp_rec_154(uint8_t *out, uint32_t ts_ms, uint8_t channel, int8_t rssi, uint8_t lqi,
                  const uint8_t *frame, uint8_t n)
{
    sp_put_u32(out + 0, ts_ms);
    out[4] = channel;
    out[5] = (uint8_t)rssi;
    out[6] = lqi;
    out[7] = n;
    if (n) {
        memcpy(out + SP_154_HDR, frame, n);
    }
    return (size_t)SP_154_HDR + n;
}

size_t sp_rec_subghz(uint8_t *out, uint32_t ts_ms, uint32_t freq_hz, int8_t rssi_max,
                     int8_t rssi_avg, uint16_t dwell_ms)
{
    sp_put_u32(out + 0, ts_ms);
    sp_put_u32(out + 4, freq_hz);
    out[8] = (uint8_t)rssi_max;
    out[9] = (uint8_t)rssi_avg;
    sp_put_u16(out + 10, dwell_ms);
    return SP_SUBGHZ_LEN;
}

size_t sp_rec_nrf24(uint8_t *out, uint32_t ts_ms, uint8_t first_chan, uint8_t n_chan,
                    uint8_t sweeps, const uint8_t *counts)
{
    sp_put_u32(out + 0, ts_ms);
    out[4] = first_chan;
    out[5] = n_chan;
    out[6] = sweeps;
    memcpy(out + SP_NRF24_HDR, counts, n_chan);
    return (size_t)SP_NRF24_HDR + n_chan;
}

size_t sp_rec_stats(uint8_t *out, const sp_stats_t *s)
{
    sp_put_u32(out + 0, s->ts_ms);
    sp_put_u32(out + 4, s->wifi_rx);
    sp_put_u32(out + 8, s->wifi_dropped);
    sp_put_u32(out + 12, s->ble_rx);
    sp_put_u32(out + 16, s->ble_dropped);
    sp_put_u32(out + 20, s->other_dropped);
    sp_put_u16(out + 24, s->wifi_freq_mhz);
    out[26] = (uint8_t)s->noise;
    out[27] = 0;
    sp_put_u16(out + 28, s->free_heap_kb);
    return SP_STATS_LEN;
}

size_t sp_rec_ack(uint8_t *out, uint8_t answered_type, uint8_t status, const char *detail)
{
    size_t n = detail ? strlen(detail) : 0;
    if (n > 64) {
        n = 64;
    }
    out[0] = answered_type;
    out[1] = status;
    if (n) {
        memcpy(out + 2, detail, n);
    }
    return 2 + n;
}

size_t sp_rec_hello_rsp(uint8_t *out, const char *fw, const char *chip, bool has_5g, uint32_t caps)
{
    static const char *const names[] = {"wifi", "ble", "ble_ext", "ieee154", "subghz", "nrf24"};
    char list[48];
    size_t l = 0;

    list[0] = '\0';
    for (unsigned i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        if (caps & (1u << i)) {
            l += (size_t)snprintf(list + l, sizeof(list) - l, "%s%s", l ? "," : "", names[i]);
        }
    }
    int n = snprintf((char *)out, 160, "proto=%d fw=%.24s chip=%.16s bands=%s caps=%s tx=0",
                     SP_PROTO_VERSION, fw, chip, has_5g ? "2g,5g" : "2g", list);
    return (size_t)n;
}
