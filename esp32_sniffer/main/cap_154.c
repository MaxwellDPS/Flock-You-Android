/*
 * IEEE 802.15.4 capture (ESP32-C5 / C6): promiscuous receive, hopping over
 * channels 11..26. Receive only.
 *
 * esp_ieee802154_set_promiscuous(true) also switches the driver's automatic
 * acknowledgements off (see esp_ieee802154.c in ESP-IDF), so the radio does
 * not answer frames that ask for an ACK.
 */
#include "sniffer.h"

#if CONFIG_IEEE802154_ENABLED

#include "esp_ieee802154.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sp_records.h"

#if CONFIG_ESP_COEX_SW_COEXIST_ENABLE
#include "esp_coexist.h"
#endif

static volatile bool s_running;
static uint16_t s_dwell_ms;
static TaskHandle_t s_hop_task;

bool ieee154_cap_supported(void)
{
    return true;
}

/* Called by the driver from its interrupt handler for every received frame.
 * frame[0] is the PHY length (MAC frame + 2-byte FCS); the MAC frame follows.
 * The driver has already checked the FCS and replaced it with RSSI and LQI. */
void esp_ieee802154_receive_done(uint8_t *frame, esp_ieee802154_frame_info_t *info)
{
    static uint8_t rec[SP_154_HDR + 127];

    if (s_running && frame[0] >= 2 && frame[0] <= 127) {
        uint8_t n = (uint8_t)(frame[0] - 2);
        size_t len = sp_rec_154(rec, now_ms(), info->channel, info->rssi, info->lqi, frame + 1, n);
        txq_push(SP_T_IEEE154_FRAME, SP_CLS_OTHER, false, rec, len);
    }
    esp_ieee802154_receive_handle_done(frame);
}

static void hop_task(void *arg)
{
    uint8_t ch = 11;
    (void)arg;
    for (;;) {
        if (!s_running) {
            ch = 11;
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            continue;
        }
        esp_ieee802154_set_channel(ch);
        esp_ieee802154_receive();
        ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(s_dwell_ms));
        ch = ch >= 26 ? 11 : (uint8_t)(ch + 1);
    }
}

int ieee154_cap_start(const sp_start_cfg_t *cfg)
{
    if (s_hop_task == NULL) {
        xTaskCreate(hop_task, "i154_hop", 3072, NULL, 4, &s_hop_task);
    }
    /* The contract has no dwell time of its own for 802.15.4: dwell_ms is used. */
    s_dwell_ms = cfg->dwell_ms;
    if (esp_ieee802154_enable() != ESP_OK) {
        return SP_ST_INTERNAL;
    }
#if CONFIG_ESP_COEX_SW_COEXIST_ENABLE
    esp_coex_wifi_i154_enable();
#endif
    esp_ieee802154_set_promiscuous(true); /* also: no automatic ACKs */
    esp_ieee802154_set_coordinator(false);
    esp_ieee802154_set_rx_when_idle(true);
    s_running = true;
    xTaskNotifyGive(s_hop_task);
    return SP_ST_OK;
}

void ieee154_cap_stop(void)
{
    if (!s_running) {
        return;
    }
    s_running = false;
    xTaskNotifyGive(s_hop_task);
    vTaskDelay(pdMS_TO_TICKS(5)); /* let the hop task park before the radio goes away */
    esp_ieee802154_sleep();
    esp_ieee802154_disable();
}

#else /* this chip has no 802.15.4 radio */

bool ieee154_cap_supported(void)
{
    return false;
}

int ieee154_cap_start(const sp_start_cfg_t *cfg)
{
    (void)cfg;
    return SP_ST_UNSUPPORTED;
}

void ieee154_cap_stop(void)
{
}

#endif
