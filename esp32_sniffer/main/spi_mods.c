/*
 * Optional SPI modules: bus set-up, detection at boot, and the task that
 * takes the measurements. A module that does not answer at boot is simply
 * not reported in HELLO.
 */
#include "spi_mods.h"

#include <string.h>

#include "board_pins.h"
#include "driver/gpio.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sniffer.h"

static bool s_bus_ok;
static bool s_cc1101;
static bool s_nrf24;
static TaskHandle_t s_task;
static volatile bool s_stop = true;
static volatile bool s_idle = true; /* the task is parked and off the bus */

static uint32_t s_freqs[SP_MAX_SUBGHZ];
static uint8_t s_n_freqs;
static bool s_want_nrf24;

spi_device_handle_t spi_mods_add_device(int cs_pin)
{
    spi_device_handle_t dev = NULL;
    const spi_device_interface_config_t cfg = {
        .mode = 0,
        .clock_speed_hz = 2 * 1000 * 1000,
        .spics_io_num = cs_pin,
        .queue_size = 1,
    };
    if (!s_bus_ok || cs_pin < 0 || spi_bus_add_device(SPI2_HOST, &cfg, &dev) != ESP_OK) {
        return NULL;
    }
    return dev;
}

void spi_mods_xfer(spi_device_handle_t dev, const uint8_t *tx, uint8_t *rx, size_t len)
{
    spi_transaction_t t = {
        .flags = SPI_TRANS_USE_TXDATA | SPI_TRANS_USE_RXDATA,
        .length = len * 8,
    };
    memcpy(t.tx_data, tx, len);
    if (spi_device_polling_transmit(dev, &t) == ESP_OK && rx) {
        memcpy(rx, t.rx_data, len);
    } else if (rx) {
        memset(rx, 0xFF, len);
    }
}

static void spi_task(void *arg)
{
    (void)arg;
    for (;;) {
        if (s_stop) {
            if (s_cc1101) {
                cc1101_idle();
            }
            if (s_nrf24) {
                nrf24_power_down();
            }
            s_idle = true;
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            continue;
        }
        s_idle = false;
        for (int i = 0; i < s_n_freqs && !s_stop; i++) {
            cc1101_measure(s_freqs[i]);
        }
        if (s_want_nrf24 && !s_stop) {
            nrf24_sweep_series(&s_stop);
        }
        vTaskDelay(1);
    }
}

void spi_mods_init(void)
{
    if (PIN_CC1101_CS < 0 && PIN_NRF24_CS < 0) {
        return;
    }
    const spi_bus_config_t bus = {
        .sclk_io_num = PIN_SPI_SCK,
        .miso_io_num = PIN_SPI_MISO,
        .mosi_io_num = PIN_SPI_MOSI,
        .quadwp_io_num = -1,
        .quadhd_io_num = -1,
    };
    if (spi_bus_initialize(SPI2_HOST, &bus, SPI_DMA_DISABLED) != ESP_OK) {
        txq_log("spi: bus not available, no add-on modules");
        return;
    }
    /* With nothing wired, MISO would float; pull it up so reads are 0xFF and
     * the probes fail cleanly. */
    gpio_set_pull_mode(PIN_SPI_MISO, GPIO_PULLUP_ONLY);
    s_bus_ok = true;

    s_cc1101 = cc1101_probe();
    s_nrf24 = nrf24_probe();
    if (s_cc1101 || s_nrf24) {
        xTaskCreate(spi_task, "sniff_spi", 3072, NULL, 3, &s_task);
    }
}

bool cc1101_present(void)
{
    return s_cc1101;
}

bool nrf24_present(void)
{
    return s_nrf24;
}

int spi_mods_start(const sp_start_cfg_t *cfg)
{
    if (s_task == NULL) {
        return SP_ST_UNSUPPORTED;
    }
    memcpy(s_freqs, cfg->subghz, sizeof(s_freqs));
    s_n_freqs = s_cc1101 ? cfg->n_subghz : 0;
    s_want_nrf24 = s_nrf24 && cfg->nrf24;
    s_stop = false;
    xTaskNotifyGive(s_task);
    return SP_ST_OK;
}

void spi_mods_stop(void)
{
    if (s_task == NULL || s_stop) {
        return;
    }
    s_stop = true;
    /* Wait for the task to finish the measurement it is in (at most one
     * dwell or one sweep), so a following START can change its settings. */
    for (int i = 0; i < 200 && !s_idle; i++) {
        vTaskDelay(pdMS_TO_TICKS(2));
    }
}
