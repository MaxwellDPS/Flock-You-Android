/*
 * WiFi capture: promiscuous mode and channel hopping. Receive only.
 *
 * The WiFi driver is started with no interface at all (WIFI_MODE_NULL): there
 * is no station and no access point, so it never associates, probes or
 * answers. Frames come from the promiscuous callback and are filtered, cut
 * and thinned as the protocol document says.
 *
 * What ESP-IDF delivers (esp_wifi_types_native.h, esp_wifi_he_types.h and the
 * simple_sniffer example): `sig_len` is the frame length on air including the
 * 4-byte FCS, and the payload buffer has that many bytes. Frames with a bad
 * FCS are not delivered unless WIFI_PROMIS_FILTER_MASK_FCSFAIL is set, which
 * this firmware does not do. The FCS bytes are not forwarded, so WIFI_FRAME
 * flags bit 0 and bit 1 are always 0 and "length on air" is sig_len.
 */
#include "sniffer.h"

#include <string.h>

#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sp_dot11.h"
#include "sp_records.h"
#include "sp_thin.h"

#define FCS_LEN 4
#define MAX_SNAPLEN 512

/* Channels the chip can tune to. 2.4 GHz: 1..13 everywhere, 14 if the driver
 * accepts it. 5 GHz: the list in wifi_5g_channel_bit_t (esp_wifi_types_generic.h). */
static const uint8_t k_chan_2g[] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13};
#if CONFIG_SOC_WIFI_SUPPORT_5G
static const uint8_t k_chan_5g[] = {36,  40,  44,  48,  52,  56,  60,  64,  100, 104,
                                    108, 112, 116, 120, 124, 128, 132, 136, 140, 144,
                                    149, 153, 157, 161, 165, 169, 173, 177};
#endif

typedef struct {
    uint8_t chan;
    uint16_t freq;
} hop_t;

static hop_t s_hops[SP_MAX_CHANNELS];
static int s_n_hops;
static uint16_t s_dwell_ms;
static uint16_t s_snaplen;
static uint32_t s_beacon_thin_ms;
static uint32_t s_data_thin_ms;
static volatile bool s_running;
static volatile uint16_t s_cur_freq;
static TaskHandle_t s_hop_task;

#define BEACON_SETS 64 /* x4 = 256 BSSIDs */
#define DATA_SETS 128  /* x4 = 512 (transmitter, receiver) pairs */
static sp_thin_slot_t s_beacon_slots[BEACON_SETS * SP_THIN_WAYS];
static sp_thin_slot_t s_data_slots[DATA_SETS * SP_THIN_WAYS];
static sp_thin_t s_beacon_thin, s_data_thin;

bool wifi_cap_has_5g(void)
{
#if CONFIG_SOC_WIFI_SUPPORT_5G
    return true;
#else
    return false;
#endif
}

static bool chan_supported(uint16_t freq)
{
    uint8_t ch = sp_wifi_freq_to_chan(freq);
    if (ch == 0) {
        return false;
    }
    if (freq < 3000) {
        return true; /* 1..14; the driver has the last word on 14 */
    }
#if CONFIG_SOC_WIFI_SUPPORT_5G
    for (size_t i = 0; i < sizeof(k_chan_5g); i++) {
        if (k_chan_5g[i] == ch) {
            return true;
        }
    }
#endif
    return false;
}

int wifi_cap_check(const sp_start_cfg_t *cfg)
{
    for (int i = 0; i < cfg->n_channels; i++) {
        if (!chan_supported(cfg->channels[i])) {
            return SP_ST_UNSUPPORTED;
        }
    }
    return SP_ST_OK;
}

static void promisc_cb(void *buf, wifi_promiscuous_pkt_type_t type)
{
    static uint8_t rec[SP_WIFI_HDR + MAX_SNAPLEN]; /* only the WiFi task runs this */
    const wifi_promiscuous_pkt_t *pkt = buf;

    if (!s_running || type == WIFI_PKT_MISC) {
        return;
    }
    g_cap.wifi_rx = g_cap.wifi_rx + 1;

    uint32_t sig_len = pkt->rx_ctrl.sig_len;
    if (pkt->rx_ctrl.rx_state != 0 || sig_len < FCS_LEN + 10) {
        return;
    }
    size_t len = sig_len - FCS_LEN;
#if CONFIG_SOC_WIFI_HE_SUPPORT
    /* WiFi 6 chips also report the length without the FCS; never read past it. */
    if (pkt->rx_ctrl.dump_len != 0 && pkt->rx_ctrl.dump_len < len) {
        len = pkt->rx_ctrl.dump_len;
    }
#endif

    int8_t noise = (int8_t)pkt->rx_ctrl.noise_floor;
    g_cap.noise = noise;

    sp_w_verdict_t v;
    sp_dot11_classify(pkt->payload, len, s_snaplen, &v);
    if (v.kind == SP_W_DROP) {
        return;
    }
    uint8_t held = 0;
    uint32_t ts = now_ms();
    if (v.kind == SP_W_BEACON && v.has_key &&
        !sp_thin_check(&s_beacon_thin, v.thin_key, ts, s_beacon_thin_ms, &held)) {
        return;
    }
    if (v.kind == SP_W_DATA && v.has_key &&
        !sp_thin_check(&s_data_thin, v.thin_key, ts, s_data_thin_ms, &held)) {
        return;
    }

    /* The frame's own channel if the driver reports one, else where we are. */
    uint16_t freq = s_cur_freq;
    uint8_t ch = (uint8_t)pkt->rx_ctrl.channel;
    if (ch != 0) {
        uint16_t f = sp_wifi_chan_to_freq(ch, ch > 14);
        if (f != 0) {
            freq = f;
        }
    }

    size_t n = sp_rec_wifi(rec, ts, freq, (int8_t)pkt->rx_ctrl.rssi, noise,
                           v.truncated ? SP_WF_TRUNCATED : 0, held, (uint16_t)sig_len,
                           pkt->payload, v.keep_len);
    txq_push(SP_T_WIFI_FRAME, SP_CLS_WIFI, v.kind == SP_W_PRIORITY, rec, n);
}

static void hop_task(void *arg)
{
    int idx = 0;
    uint64_t warned = 0;
    (void)arg;

    for (;;) {
        if (!s_running) {
            idx = 0;
            warned = 0;
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            continue;
        }
        if (idx >= s_n_hops) {
            idx = 0;
        }
        const hop_t *h = &s_hops[idx];
        esp_err_t err = esp_wifi_set_channel(h->chan, WIFI_SECOND_CHAN_NONE);
        if (err == ESP_OK) {
            s_cur_freq = h->freq;
            g_cap.noise = 0; /* unknown until a frame arrives on this channel */
            g_cap.wifi_freq_mhz = h->freq;
            ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(s_dwell_ms));
        } else if (s_running && idx < 64 && !(warned & (1ull << idx))) {
            warned |= 1ull << idx;
            txq_log("wifi: cannot tune to %u MHz (err 0x%x), skipped", h->freq, err);
            vTaskDelay(1);
        } else {
            vTaskDelay(1);
        }
        idx++;
    }
}

void wifi_cap_init(void)
{
    wifi_init_config_t cfg = WIFI_INIT_CONFIG_DEFAULT();
    cfg.nvs_enable = 0;
    ESP_ERROR_CHECK(esp_wifi_init(&cfg));
    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
    /* No interface: the radio only listens. */
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_NULL));

    sp_thin_init(&s_beacon_thin, s_beacon_slots, BEACON_SETS);
    sp_thin_init(&s_data_thin, s_data_slots, DATA_SETS);
    xTaskCreate(hop_task, "wifi_hop", 3072, NULL, 4, &s_hop_task);
}

int wifi_cap_start(const sp_start_cfg_t *cfg)
{
    s_n_hops = 0;
    if (cfg->n_channels) {
        for (int i = 0; i < cfg->n_channels; i++) {
            s_hops[s_n_hops].freq = cfg->channels[i];
            s_hops[s_n_hops].chan = sp_wifi_freq_to_chan(cfg->channels[i]);
            s_n_hops++;
        }
    } else {
        for (size_t i = 0; i < sizeof(k_chan_2g); i++) {
            s_hops[s_n_hops].chan = k_chan_2g[i];
            s_hops[s_n_hops++].freq = sp_wifi_chan_to_freq(k_chan_2g[i], false);
        }
#if CONFIG_SOC_WIFI_SUPPORT_5G
        for (size_t i = 0; i < sizeof(k_chan_5g); i++) {
            s_hops[s_n_hops].chan = k_chan_5g[i];
            s_hops[s_n_hops++].freq = sp_wifi_chan_to_freq(k_chan_5g[i], true);
        }
#endif
    }
    s_dwell_ms = cfg->dwell_ms;
    s_snaplen = cfg->snaplen;
    s_beacon_thin_ms = cfg->beacon_thin_ms;
    s_data_thin_ms = cfg->data_thin_ms;
    sp_thin_clear(&s_beacon_thin);
    sp_thin_clear(&s_data_thin);

    if (esp_wifi_start() != ESP_OK) {
        return SP_ST_INTERNAL;
    }
    /* Listening needs no regulatory limit, so allow tuning to every 2.4 GHz
     * channel. (This sets which channels may be tuned; nothing is sent.) */
    wifi_country_t country = {.cc = "01", .schan = 1, .nchan = 14, .policy = WIFI_COUNTRY_POLICY_MANUAL};
    if (esp_wifi_set_country(&country) != ESP_OK) {
        txq_log("wifi: country setting refused; channels 12-14 may be skipped");
    }
#if CONFIG_SOC_WIFI_SUPPORT_5G
    if (esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO) != ESP_OK) {
        txq_log("wifi: dual-band mode refused; 5 GHz channels may be skipped");
    }
#endif

    const wifi_promiscuous_filter_t filter = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT | WIFI_PROMIS_FILTER_MASK_CTRL |
                       WIFI_PROMIS_FILTER_MASK_DATA | WIFI_PROMIS_FILTER_MASK_DATA_MPDU |
                       WIFI_PROMIS_FILTER_MASK_DATA_AMPDU,
    };
    const wifi_promiscuous_filter_t ctrl_filter = {
        .filter_mask = WIFI_PROMIS_CTRL_FILTER_MASK_RTS | WIFI_PROMIS_CTRL_FILTER_MASK_CTS,
    };
    esp_wifi_set_promiscuous_filter(&filter);
    esp_wifi_set_promiscuous_ctrl_filter(&ctrl_filter);
    esp_wifi_set_promiscuous_rx_cb(promisc_cb);
    if (esp_wifi_set_promiscuous(true) != ESP_OK) {
        esp_wifi_stop();
        return SP_ST_INTERNAL;
    }
    s_running = true;
    xTaskNotifyGive(s_hop_task);
    return SP_ST_OK;
}

void wifi_cap_stop(void)
{
    if (!s_running) {
        return;
    }
    s_running = false;
    xTaskNotifyGive(s_hop_task);
    esp_wifi_set_promiscuous(false);
    esp_wifi_stop();
    g_cap.wifi_freq_mhz = 0;
}
