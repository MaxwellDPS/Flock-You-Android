/* Shared declarations of the firmware's ESP-IDF side. */
#ifndef SNIFFER_H
#define SNIFFER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "sdkconfig.h"
#include "sp_proto.h"
#include "sp_recq.h"
#include "sp_start.h"

#define SNIFFER_FW_VERSION "0.1.1"

/* Queue memory between the radios and the USB writer. */
#define SNIFFER_QUEUE_BYTES 32768
#define SNIFFER_PRIO_QUEUE_BYTES 8192

/* The host must send something at least this often or capture stops. */
#define SNIFFER_HOST_TIMEOUT_MS 15000

/* Fixed timings the contract leaves to the firmware. */
#define SNIFFER_SUBGHZ_DWELL_MS 50
#define SNIFFER_NRF24_SWEEPS 16
#define SNIFFER_BLE_SCAN_ITVL_MS 100

/* ---- transport.c: the serial port to the phone ---- */
void transport_init(void);
/* Returns the number of bytes read (0 on timeout). */
int transport_read(uint8_t *buf, size_t cap, uint32_t timeout_ms);
/* Writes all of it or gives up after about a second; false if it gave up. */
bool transport_write(const uint8_t *buf, size_t len);
/* False when the USB cable is known to be unplugged. A UART cannot tell. */
bool transport_connected(void);

/* ---- txq.c: record queue and writer task ---- */
void txq_init(void);
/* Safe from tasks and from interrupt handlers. Returns false if dropped. */
bool txq_push(uint8_t type, uint8_t cls, bool priority, const uint8_t *payload, size_t len);
/* Sends a LOG packet (printf style). Not for interrupt handlers. */
void txq_log(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
/* Routes ESP-IDF log output into LOG packets. */
void txq_install_log_hook(void);
/* Records dropped since the last reset, per SP_CLS_*. */
void txq_get_drops(uint32_t out[SP_CLS_COUNT]);
void txq_reset_drops(void);

/* ---- capture state shared with STATS ---- */
typedef struct {
    volatile uint32_t wifi_rx;
    volatile uint32_t ble_rx;
    volatile uint16_t wifi_freq_mhz; /* 0 = WiFi off */
    volatile int8_t noise;           /* 0 = unknown */
} cap_stats_t;

extern cap_stats_t g_cap;

uint32_t now_ms(void);

/* ---- cap_wifi.c ---- */
void wifi_cap_init(void);
bool wifi_cap_has_5g(void);
/* SP_ST_OK, or SP_ST_UNSUPPORTED if a requested channel is not on this chip. */
int wifi_cap_check(const sp_start_cfg_t *cfg);
int wifi_cap_start(const sp_start_cfg_t *cfg);
void wifi_cap_stop(void);

/* ---- cap_ble.c ---- */
void ble_cap_init(void);
/* False if the Bluetooth controller did not start: BLE is not offered. */
bool ble_cap_supported(void);
bool ble_cap_ready(void);
bool ble_cap_has_ext(void);
int ble_cap_start(const sp_start_cfg_t *cfg);
void ble_cap_stop(void);

/* ---- cap_154.c ---- */
bool ieee154_cap_supported(void);
int ieee154_cap_start(const sp_start_cfg_t *cfg);
void ieee154_cap_stop(void);

/* ---- spi_mods.c, cap_cc1101.c, cap_nrf24.c ---- */
void spi_mods_init(void); /* probes both modules */
bool cc1101_present(void);
bool nrf24_present(void);
int spi_mods_start(const sp_start_cfg_t *cfg);
void spi_mods_stop(void);

bool cc1101_probe(void);
/* Measures one frequency for SNIFFER_SUBGHZ_DWELL_MS and queues the record. */
void cc1101_measure(uint32_t freq_hz);
void cc1101_idle(void);

bool nrf24_probe(void);
/* Runs one series of sweeps over channels 0..125 and queues the record.
 * Returns early if *stop becomes true. */
void nrf24_sweep_series(const volatile bool *stop);
void nrf24_power_down(void);

/* ---- control.c: host commands, watchdog, STATS ---- */
void control_start(void);
uint32_t control_caps(void);

#endif
