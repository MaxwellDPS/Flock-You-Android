/*
 * nRF24L01+ module: 2.4 GHz channel energy. Receive only.
 *
 * The chip sits in receive mode with automatic acknowledgement and all
 * receive pipes off, so it neither answers nor stores anything. For each
 * channel 0..125 (2400 + n MHz) the "received power detector" bit says
 * whether a carrier above about -64 dBm was present. A series of sweeps
 * gives, per channel, the number of sweeps in which one was seen.
 *
 * Registers: Nordic nRF24L01+ product specification v1.0, section 9.1
 * (register map) and 6.4 (RPD); cross-checked against the RF24 library's
 * nRF24L01.h.
 */
#include <string.h>

#include "board_pins.h"
#include "driver/gpio.h"
#include "esp_rom_sys.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sniffer.h"
#include "sp_records.h"
#include "spi_mods.h"

#define NRF_W_REGISTER 0x20 /* OR with the register address; reading is the bare address */

#define NRF_CONFIG 0x00
#define NRF_EN_AA 0x01
#define NRF_EN_RXADDR 0x02
#define NRF_SETUP_AW 0x03
#define NRF_SETUP_RETR 0x04
#define NRF_RF_CH 0x05
#define NRF_RF_SETUP 0x06
#define NRF_RPD 0x09

/* CONFIG: all three interrupt sources masked (bits 6..4), PWR_UP (bit 1),
 * PRIM_RX (bit 0). PRIM_RX = 1 selects receive; it is never cleared. */
#define NRF_CONFIG_RX 0x73
#define NRF_CONFIG_OFF 0x71 /* same, powered down */

#define NRF_CHANNELS 126

static spi_device_handle_t s_dev;

static void write_reg(uint8_t reg, uint8_t value)
{
    const uint8_t tx[2] = {(uint8_t)(NRF_W_REGISTER | reg), value};
    spi_mods_xfer(s_dev, tx, NULL, 2);
}

static uint8_t read_reg(uint8_t reg)
{
    const uint8_t tx[2] = {reg, 0xFF};
    uint8_t rx[2];
    spi_mods_xfer(s_dev, tx, rx, 2);
    return rx[1];
}

bool nrf24_probe(void)
{
    if (PIN_NRF24_CS < 0 || PIN_NRF24_CE < 0) {
        return false;
    }
    gpio_reset_pin(PIN_NRF24_CE);
    gpio_set_direction(PIN_NRF24_CE, GPIO_MODE_OUTPUT);
    gpio_set_level(PIN_NRF24_CE, 0);

    s_dev = spi_mods_add_device(PIN_NRF24_CS);
    if (s_dev == NULL) {
        return false;
    }
    /* A register that reads back two different values we wrote is a chip. */
    write_reg(NRF_RF_CH, 0x4C);
    uint8_t a = read_reg(NRF_RF_CH);
    write_reg(NRF_RF_CH, 0x25);
    uint8_t b = read_reg(NRF_RF_CH);
    if (a != 0x4C || b != 0x25) {
        return false;
    }
    write_reg(NRF_CONFIG, NRF_CONFIG_OFF);
    write_reg(NRF_EN_AA, 0x00);      /* no automatic acknowledgement on any pipe */
    write_reg(NRF_EN_RXADDR, 0x00);  /* no receive pipes: nothing is stored */
    write_reg(NRF_SETUP_RETR, 0x00); /* no retransmissions */
    write_reg(NRF_RF_SETUP, 0x09);   /* 2 Mbit/s (widest receive filter), lowest output power setting */
    txq_log("nrf24: found");
    return true;
}

void nrf24_power_down(void)
{
    gpio_set_level(PIN_NRF24_CE, 0);
    write_reg(NRF_CONFIG, NRF_CONFIG_OFF);
}

void nrf24_sweep_series(const volatile bool *stop)
{
    static uint8_t counts[NRF_CHANNELS];
    uint8_t rec[SP_NRF24_HDR + NRF_CHANNELS];
    uint8_t sweeps = 0;

    memset(counts, 0, sizeof(counts));
    write_reg(NRF_CONFIG, NRF_CONFIG_RX);
    vTaskDelay(pdMS_TO_TICKS(5)); /* power-up to standby: 1.5 ms minimum */

    while (sweeps < SNIFFER_NRF24_SWEEPS && !*stop) {
        for (int ch = 0; ch < NRF_CHANNELS; ch++) {
            write_reg(NRF_RF_CH, (uint8_t)ch);
            gpio_set_level(PIN_NRF24_CE, 1);
            /* 130 us to settle in receive, then RPD needs 40 us of signal. */
            esp_rom_delay_us(260);
            uint8_t rpd = read_reg(NRF_RPD);
            gpio_set_level(PIN_NRF24_CE, 0);
            if (rpd & 0x01) {
                counts[ch]++;
            }
        }
        sweeps++;
        vTaskDelay(1); /* let other tasks run between sweeps */
    }
    if (sweeps == 0) {
        return;
    }
    size_t n = sp_rec_nrf24(rec, now_ms(), 0, NRF_CHANNELS, sweeps, counts);
    txq_push(SP_T_NRF24_ENERGY, SP_CLS_OTHER, false, rec, n);
}
