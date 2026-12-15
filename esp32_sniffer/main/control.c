/*
 * Host commands, the host watchdog and the once-a-second STATS record.
 *
 * One task reads the serial port, decodes packets and answers each with ACK.
 * The same task stops capture when the host has been silent for 15 seconds or
 * the USB cable is unplugged. The ACK of a PING carries the detail "idle" while
 * nothing is being captured, so a host that expects capture learns that the
 * board stopped (it then sends START again) instead of only missing STATS.
 */
#include "sniffer.h"

#include <string.h>

#include "esp_heap_caps.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sp_codec.h"
#include "sp_radio.h"
#include "sp_records.h"

cap_stats_t g_cap;

static bool s_capturing;
static uint32_t s_last_host_ms;
static uint32_t s_last_stats_ms;

uint32_t now_ms(void)
{
    return (uint32_t)(esp_timer_get_time() / 1000);
}

uint32_t control_caps(void)
{
    uint32_t caps = SP_CAP_WIFI;
    if (ble_cap_supported()) {
        caps |= SP_CAP_BLE;
        if (ble_cap_has_ext()) {
            caps |= SP_CAP_BLE_EXT;
        }
    }
    if (ieee154_cap_supported()) {
        caps |= SP_CAP_IEEE154;
    }
    if (cc1101_present()) {
        caps |= SP_CAP_SUBGHZ;
    }
    if (nrf24_present()) {
        caps |= SP_CAP_NRF24;
    }
    return caps;
}

static void send_ack(uint8_t type, uint8_t status, const char *detail)
{
    uint8_t buf[2 + 64];
    size_t n = sp_rec_ack(buf, type, status, detail);
    txq_push(SP_T_ACK, SP_CLS_OTHER, true, buf, n);
}

static void capture_stop(void)
{
    wifi_cap_stop();
    ble_cap_stop();
    ieee154_cap_stop();
    spi_mods_stop();
    g_cap.wifi_freq_mhz = 0;
    g_cap.noise = 0;
    s_capturing = false;
}

/* Checks the request against what this board can do, then replaces the
 * running configuration. A request that is refused (bad argument, unsupported,
 * busy) changes nothing: a capture that was running keeps running as it was.
 * If a radio then fails to start (internal error), everything is stopped. */
static uint8_t capture_start(const sp_start_cfg_t *cfg, const char **detail)
{
    uint32_t caps = control_caps();

    if (cfg->ble && !(caps & SP_CAP_BLE)) {
        *detail = "ble";
        return SP_ST_UNSUPPORTED;
    }
    if (cfg->ieee154 && !(caps & SP_CAP_IEEE154)) {
        *detail = "ieee154";
        return SP_ST_UNSUPPORTED;
    }
    if (cfg->n_subghz && !(caps & SP_CAP_SUBGHZ)) {
        *detail = "subghz";
        return SP_ST_UNSUPPORTED;
    }
    if (cfg->nrf24 && !(caps & SP_CAP_NRF24)) {
        *detail = "nrf24";
        return SP_ST_UNSUPPORTED;
    }
    for (int i = 0; i < cfg->n_subghz; i++) {
        if (!sp_cc1101_freq_ok(cfg->subghz[i])) {
            *detail = "subghz";
            return SP_ST_BAD_ARG;
        }
    }
    if (cfg->wifi && wifi_cap_check(cfg) != SP_ST_OK) {
        *detail = "channels";
        return SP_ST_UNSUPPORTED;
    }
    if (cfg->ble && !ble_cap_ready()) {
        *detail = "ble starting";
        return SP_ST_BUSY;
    }

    capture_stop();
    txq_reset_drops();
    g_cap.wifi_rx = 0;
    g_cap.ble_rx = 0;

    int rc = SP_ST_OK;
    if (cfg->wifi && (rc = wifi_cap_start(cfg)) != SP_ST_OK) {
        *detail = "wifi";
    } else if (cfg->ble && (rc = ble_cap_start(cfg)) != SP_ST_OK) {
        *detail = "ble";
    } else if (cfg->ieee154 && (rc = ieee154_cap_start(cfg)) != SP_ST_OK) {
        *detail = "ieee154";
    } else if ((cfg->n_subghz || cfg->nrf24) && (rc = spi_mods_start(cfg)) != SP_ST_OK) {
        *detail = "spi";
    }
    if (rc != SP_ST_OK) {
        capture_stop();
        return (uint8_t)rc;
    }
    s_capturing = true;
    s_last_stats_ms = now_ms();
    return SP_ST_OK;
}

static void send_stats(void)
{
    uint8_t buf[SP_STATS_LEN];
    uint32_t drops[SP_CLS_COUNT];
    txq_get_drops(drops);
    sp_stats_t s = {
        .ts_ms = now_ms(),
        .wifi_rx = g_cap.wifi_rx,
        .wifi_dropped = drops[SP_CLS_WIFI],
        .ble_rx = g_cap.ble_rx,
        .ble_dropped = drops[SP_CLS_BLE],
        .other_dropped = drops[SP_CLS_OTHER],
        .wifi_freq_mhz = g_cap.wifi_freq_mhz,
        .noise = g_cap.noise,
    };
    size_t heap_kb = heap_caps_get_free_size(MALLOC_CAP_DEFAULT) / 1024;
    s.free_heap_kb = heap_kb > 0xFFFF ? 0xFFFF : (uint16_t)heap_kb;
    txq_push(SP_T_STATS, SP_CLS_OTHER, true, buf, sp_rec_stats(buf, &s));
}

static void handle_packet(uint8_t type, const uint8_t *payload, size_t len)
{
    switch (type) {
    case SP_T_HELLO: {
        if (len < 1) {
            return; /* short payload: dropped silently */
        }
        if (payload[0] != SP_PROTO_VERSION) {
            send_ack(type, SP_ST_UNSUPPORTED, "proto=1");
            break;
        }
        uint8_t buf[160];
        size_t n = sp_rec_hello_rsp(buf, SNIFFER_FW_VERSION, CONFIG_IDF_TARGET, wifi_cap_has_5g(),
                                    control_caps());
        txq_push(SP_T_HELLO_RSP, SP_CLS_OTHER, true, buf, n);
        send_ack(type, SP_ST_OK, NULL);
        break;
    }
    case SP_T_START: {
        static sp_start_cfg_t cfg; /* too big for this task's stack */
        const char *detail = NULL;
        uint8_t st = (uint8_t)sp_start_parse(payload, len, &cfg, &detail);
        if (st == SP_ST_OK) {
            st = capture_start(&cfg, &detail);
        }
        send_ack(type, st, detail);
        break;
    }
    case SP_T_STOP:
        capture_stop();
        send_ack(type, SP_ST_OK, NULL);
        break;
    case SP_T_PING:
        send_ack(type, SP_ST_OK, s_capturing ? NULL : "idle");
        break;
    default:
        return; /* unknown type: dropped silently, and it does not feed the watchdog */
    }
    s_last_host_ms = now_ms();
}

static void control_task(void *arg)
{
    static sp_decoder_t dec;
    static uint8_t rx[256];
    (void)arg;

    sp_decoder_init(&dec);
    s_last_host_ms = now_ms();

    for (;;) {
        int n = transport_read(rx, sizeof(rx), 100);
        for (int i = 0; i < n; i++) {
            if (sp_decoder_feed(&dec, rx[i])) {
                handle_packet(dec.type, dec.payload, dec.payload_len);
            }
        }
        if (!s_capturing) {
            continue;
        }
        uint32_t now = now_ms();
        if (!transport_connected()) {
            capture_stop();
            txq_log("USB host gone: capture stopped");
        } else if ((uint32_t)(now - s_last_host_ms) >= SNIFFER_HOST_TIMEOUT_MS) {
            capture_stop();
            txq_log("host silent for 15 s: capture stopped");
        } else if ((uint32_t)(now - s_last_stats_ms) >= 1000) {
            s_last_stats_ms = now;
            send_stats();
        }
    }
}

void control_start(void)
{
    xTaskCreate(control_task, "sniff_ctl", 4096, NULL, 5, NULL);
}
