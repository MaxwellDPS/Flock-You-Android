/*
 * Flock-You ESP32 USB sniffer: receive-only firmware.
 * Protocol: docs/ESP32_SNIFFER_PROTOCOL.md.
 *
 * Nothing in this firmware transmits. WiFi runs in promiscuous mode with no
 * station or access point interface, BLE scans passively, 802.15.4 runs in
 * promiscuous mode (which switches automatic acknowledgements off), and the
 * CC1101 and nRF24 are only ever put into receive. tools/check_rx_only.py
 * fails the build if transmit calls appear.
 */
#include "esp_event.h"
#include "nvs_flash.h"
#include "sniffer.h"

void app_main(void)
{
    /* The radio calibration data is kept in NVS. Nothing else is stored. */
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        nvs_flash_erase();
        nvs_flash_init();
    }
    esp_event_loop_create_default();

    transport_init();
    txq_init();
    txq_install_log_hook();

    wifi_cap_init();
    ble_cap_init();
    spi_mods_init();

    control_start();
}
