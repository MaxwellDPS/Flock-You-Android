/*
 * CC1101 sub-GHz module: signal level only. Receive only.
 *
 * The chip is tuned to each requested frequency, put into receive, and its
 * RSSI register is read for the dwell time. The transmit strobe is never
 * sent and no packet is ever loaded. As a second guard the power table is
 * zeroed and the radio is told to return to idle, not transmit, after any
 * state change.
 *
 * Register addresses and values: TI CC1101 datasheet SWRS061I (tables 42-45,
 * sections 10.4, 17.3, 21); cross-checked against RadioLib's CC1101.h.
 */
#include "board_pins.h"
#include "esp_rom_sys.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sniffer.h"
#include "sp_radio.h"
#include "sp_records.h"
#include "spi_mods.h"

/* Header byte flags */
#define CC_READ 0x80
#define CC_BURST 0x40 /* with a status register address: "read status register" */

/* Command strobes used. (The transmit strobe is deliberately not defined.) */
#define CC_SRES 0x30
#define CC_SRX 0x34
#define CC_SIDLE 0x36

/* Configuration registers */
#define CC_IOCFG2 0x00
#define CC_IOCFG0 0x02
#define CC_PKTCTRL0 0x08
#define CC_FREQ2 0x0D
#define CC_FREQ1 0x0E
#define CC_FREQ0 0x0F
#define CC_MDMCFG4 0x10
#define CC_MDMCFG2 0x12
#define CC_MCSM1 0x17
#define CC_MCSM0 0x18
#define CC_PATABLE 0x3E

/* Status registers */
#define CC_PARTNUM 0x30
#define CC_VERSION 0x31
#define CC_RSSI 0x34
#define CC_MARCSTATE 0x35
#define CC_MARC_RX 0x0D

static spi_device_handle_t s_dev;

static void strobe(uint8_t cmd)
{
    spi_mods_xfer(s_dev, &cmd, NULL, 1);
}

static void write_reg(uint8_t addr, uint8_t value)
{
    const uint8_t tx[2] = {addr, value};
    spi_mods_xfer(s_dev, tx, NULL, 2);
}

static uint8_t read_status(uint8_t addr)
{
    const uint8_t tx[2] = {(uint8_t)(addr | CC_READ | CC_BURST), 0};
    uint8_t rx[2];
    spi_mods_xfer(s_dev, tx, rx, 2);
    return rx[1];
}

bool cc1101_probe(void)
{
    s_dev = spi_mods_add_device(PIN_CC1101_CS);
    if (s_dev == NULL) {
        return false;
    }
    strobe(CC_SRES);
    vTaskDelay(pdMS_TO_TICKS(5));

    uint8_t part = read_status(CC_PARTNUM);
    uint8_t version = read_status(CC_VERSION);
    /* PARTNUM is 0x00. VERSION is 0x14 on current parts, 0x04 on old ones;
     * 0x17 and 0x03 are common clones. 0x00 / 0xFF = nothing there. */
    if (part != 0x00 || version == 0x00 || version == 0xFF) {
        return false;
    }

    write_reg(CC_IOCFG2, 0x2E);   /* GDO2 high impedance */
    write_reg(CC_IOCFG0, 0x2E);   /* GDO0 high impedance */
    write_reg(CC_PKTCTRL0, 0x32); /* asynchronous serial mode, infinite length: no packet handling, FIFO unused */
    write_reg(CC_MDMCFG4, 0x5C);  /* receive filter about 325 kHz wide */
    write_reg(CC_MDMCFG2, 0x30);  /* ASK/OOK, no sync word */
    write_reg(CC_MCSM1, 0x0C);    /* stay in receive; after "transmit" go to idle */
    write_reg(CC_MCSM0, 0x18);    /* calibrate when going from idle to receive */
    write_reg(CC_PATABLE, 0x00);  /* lowest output power setting; never used */
    strobe(CC_SIDLE);
    txq_log("cc1101: found (version 0x%02x)", version);
    return true;
}

void cc1101_idle(void)
{
    strobe(CC_SIDLE);
}

void cc1101_measure(uint32_t freq_hz)
{
    uint8_t rec[SP_SUBGHZ_LEN];
    uint32_t word = sp_cc1101_freq_word(freq_hz);

    strobe(CC_SIDLE);
    write_reg(CC_FREQ2, (uint8_t)(word >> 16));
    write_reg(CC_FREQ1, (uint8_t)(word >> 8));
    write_reg(CC_FREQ0, (uint8_t)word);
    strobe(CC_SRX);

    /* Calibration and settling take under a millisecond; allow 5. */
    for (int i = 0; i < 5 && (read_status(CC_MARCSTATE) & 0x1F) != CC_MARC_RX; i++) {
        vTaskDelay(1);
    }
    vTaskDelay(pdMS_TO_TICKS(2)); /* first RSSI value */

    uint32_t start = now_ms();
    int max = -128, sum = 0, count = 0;
    do {
        int dbm = sp_cc1101_rssi_dbm(read_status(CC_RSSI));
        if (dbm > max) {
            max = dbm;
        }
        sum += dbm;
        count++;
        vTaskDelay(1);
    } while ((uint32_t)(now_ms() - start) < SNIFFER_SUBGHZ_DWELL_MS);
    strobe(CC_SIDLE);

    size_t n = sp_rec_subghz(rec, now_ms(), freq_hz, (int8_t)max, (int8_t)(sum / count),
                             SNIFFER_SUBGHZ_DWELL_MS);
    txq_push(SP_T_SUBGHZ_LEVEL, SP_CLS_OTHER, false, rec, n);
}
