/* Builders for device-to-host payloads. Each writes into `out` and returns the
 * payload length. Layouts follow the tables in docs/ESP32_SNIFFER_PROTOCOL.md.
 * No ESP-IDF dependencies. */
#ifndef SP_RECORDS_H
#define SP_RECORDS_H

#include "sp_proto.h"

/* `out` needs SP_WIFI_HDR + n bytes. */
size_t sp_rec_wifi(uint8_t *out, uint32_t ts_ms, uint16_t freq_mhz, int8_t rssi, int8_t noise,
                   uint8_t flags, uint8_t held, uint16_t air_len, const uint8_t *frame, size_t n);

/* `addr` is in written order (AA:BB:.. first byte first). `out` needs
 * SP_BLE_HDR + n bytes; n is cut to SP_MAX_PAYLOAD - SP_BLE_HDR. */
size_t sp_rec_ble(uint8_t *out, uint32_t ts_ms, const uint8_t addr[6], uint8_t addr_type,
                  uint8_t props, int8_t rssi, int8_t tx_power, uint8_t prim_phy, uint8_t sec_phy,
                  uint8_t sid, uint8_t held, const uint8_t *data, size_t n);

/* `frame` is the MAC frame without the FCS, n <= 127. */
size_t sp_rec_154(uint8_t *out, uint32_t ts_ms, uint8_t channel, int8_t rssi, uint8_t lqi,
                  const uint8_t *frame, uint8_t n);

size_t sp_rec_subghz(uint8_t *out, uint32_t ts_ms, uint32_t freq_hz, int8_t rssi_max,
                     int8_t rssi_avg, uint16_t dwell_ms);

size_t sp_rec_nrf24(uint8_t *out, uint32_t ts_ms, uint8_t first_chan, uint8_t n_chan,
                    uint8_t sweeps, const uint8_t *counts);

typedef struct {
    uint32_t ts_ms;
    uint32_t wifi_rx;
    uint32_t wifi_dropped;
    uint32_t ble_rx;
    uint32_t ble_dropped;
    uint32_t other_dropped;
    uint16_t wifi_freq_mhz; /* 0 = WiFi off */
    int8_t noise;           /* 0 = unknown */
    uint16_t free_heap_kb;
} sp_stats_t;

size_t sp_rec_stats(uint8_t *out, const sp_stats_t *s);

/* `detail` may be NULL. `out` needs 2 + strlen(detail) bytes (cut to 64). */
size_t sp_rec_ack(uint8_t *out, uint8_t answered_type, uint8_t status, const char *detail);

/* "proto=1 fw=<fw> chip=<chip> bands=2g[,5g] caps=<list> tx=0". `out` needs
 * 160 bytes. */
size_t sp_rec_hello_rsp(uint8_t *out, const char *fw, const char *chip, bool has_5g, uint32_t caps);

#endif
