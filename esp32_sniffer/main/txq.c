/*
 * Record queue and the task that writes packets to the phone.
 *
 * Radio callbacks (WiFi task, BLE host task, the 802.15.4 interrupt) push
 * finished payloads here. One writer task takes them out, priority records
 * first, frames each as COBS(type | payload | CRC) + 0x00 and writes it to
 * the serial port. Dropping happens here and nowhere else, so the STATS
 * counters are complete.
 */
#include "sniffer.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>

#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sp_codec.h"

static uint8_t s_norm_buf[SNIFFER_QUEUE_BYTES];
static uint8_t s_prio_buf[SNIFFER_PRIO_QUEUE_BYTES];
static sp_recq_t s_q;
static portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
static TaskHandle_t s_task;
/* Records taken from the queue that the port then refused (host not reading). */
static uint32_t s_write_drops[SP_CLS_COUNT];

bool txq_push(uint8_t type, uint8_t cls, bool priority, const uint8_t *payload, size_t len)
{
    portENTER_CRITICAL_SAFE(&s_mux);
    bool ok = sp_recq_push(&s_q, type, cls, priority, payload, len);
    portEXIT_CRITICAL_SAFE(&s_mux);

    if (ok && s_task) {
        if (xPortInIsrContext()) {
            BaseType_t woken = pdFALSE;
            vTaskNotifyGiveFromISR(s_task, &woken);
            portYIELD_FROM_ISR(woken);
        } else {
            xTaskNotifyGive(s_task);
        }
    }
    return ok;
}

void txq_get_drops(uint32_t out[SP_CLS_COUNT])
{
    portENTER_CRITICAL_SAFE(&s_mux);
    for (int i = 0; i < SP_CLS_COUNT; i++) {
        out[i] = s_q.dropped[i] + s_write_drops[i];
    }
    portEXIT_CRITICAL_SAFE(&s_mux);
}

void txq_reset_drops(void)
{
    portENTER_CRITICAL_SAFE(&s_mux);
    sp_recq_reset_counters(&s_q);
    memset(s_write_drops, 0, sizeof(s_write_drops));
    portEXIT_CRITICAL_SAFE(&s_mux);
}

static void tx_task(void *arg)
{
    static uint8_t payload[SP_MAX_PAYLOAD];
    static uint8_t wire[1 + SP_MAX_ENCODED];
    /* After boot or a failed write the host may be in the middle of garbage
     * (boot loader text, half a packet). A leading 0x00 ends that garbage so
     * that the packet after it is not lost with it. */
    bool resync = true;
    (void)arg;

    for (;;) {
        uint8_t type = 0, cls = 0;
        portENTER_CRITICAL_SAFE(&s_mux);
        int n = sp_recq_pop(&s_q, &type, &cls, payload);
        portEXIT_CRITICAL_SAFE(&s_mux);
        if (n < 0) {
            ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(50));
            continue;
        }
        size_t off = 0;
        if (resync) {
            wire[off++] = 0x00;
        }
        off += sp_packet_encode(type, payload, (size_t)n, wire + off);
        if (transport_write(wire, off)) {
            resync = false;
        } else {
            resync = true;
            portENTER_CRITICAL_SAFE(&s_mux);
            s_write_drops[cls]++;
            portEXIT_CRITICAL_SAFE(&s_mux);
        }
    }
}

void txq_init(void)
{
    sp_recq_init(&s_q, s_norm_buf, sizeof(s_norm_buf), s_prio_buf, sizeof(s_prio_buf));
    xTaskCreate(tx_task, "sniff_tx", 4096, NULL, 6, &s_task);
}

static void log_send(const char *fmt, va_list ap)
{
    char text[160];
    int n = vsnprintf(text, sizeof(text), fmt, ap);
    if (n <= 0) {
        return;
    }
    if (n >= (int)sizeof(text)) {
        n = sizeof(text) - 1;
    }
    while (n > 0 && (text[n - 1] == '\n' || text[n - 1] == '\r')) {
        n--;
    }
    if (n > 0) {
        txq_push(SP_T_LOG, SP_CLS_NONE, false, (const uint8_t *)text, (size_t)n);
    }
}

void txq_log(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    log_send(fmt, ap);
    va_end(ap);
}

static int log_vprintf(const char *fmt, va_list ap)
{
    log_send(fmt, ap);
    return 0;
}

void txq_install_log_hook(void)
{
    esp_log_set_vprintf(log_vprintf);
}
