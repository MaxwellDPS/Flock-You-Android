/*
 * Per-board pin configuration for the optional SPI modules (CC1101, nRF24L01+).
 *
 * Both modules share one SPI bus and each has its own chip-select. The nRF24
 * also needs its CE pin. Interrupt pins (CC1101 GDO0/GDO2, nRF24 IRQ) are not
 * used and can stay unconnected.
 *
 * To change a pin, edit the block for your chip or pass it on the build
 * command line, e.g. in platformio.ini:
 *     build_flags = -DPIN_CC1101_CS=21
 * Set PIN_CC1101_CS or PIN_NRF24_CS to -1 to disable that module.
 *
 * The defaults avoid each chip's flash, USB, UART0 and boot-strapping pins on
 * Espressif's own dev boards. They have not been tried on hardware: check them
 * against your board's pinout before wiring.
 */
#ifndef BOARD_PINS_H
#define BOARD_PINS_H

#include "sdkconfig.h"

#if CONFIG_IDF_TARGET_ESP32C5
/* ESP32-C5-DevKitC-1. USB is GPIO13/14, UART0 is GPIO11/12.
 * Not the same map as the Flipper multi-board firmware on the C5
 * (flipper_app/esp32_firmware/flock_multiboard.ino: SPI MOSI 8 / MISO 9 / SCK 10,
 * CC1101 CS 6, nRF24 CS 23 / CE 24, Flipper UART RX 4 / TX 5). There GPIO 4/5
 * are the Flipper UART; here they are nRF24 CS / CE, and SCK and CC1101 CS are
 * swapped (6/10). A C5 wired for one firmware needs rewiring, or these
 * defaults overridden (see above), for the other. Neither map has been run
 * with modules attached. */
#define DEF_SPI_SCK 6
#define DEF_SPI_MISO 9
#define DEF_SPI_MOSI 8
#define DEF_CC1101_CS 10
#define DEF_NRF24_CS 4
#define DEF_NRF24_CE 5
#elif CONFIG_IDF_TARGET_ESP32C6
/* ESP32-C6-DevKitC-1. USB is GPIO12/13, UART0 is GPIO16/17. */
#define DEF_SPI_SCK 6
#define DEF_SPI_MISO 2
#define DEF_SPI_MOSI 7
#define DEF_CC1101_CS 18
#define DEF_NRF24_CS 19
#define DEF_NRF24_CE 20
#elif CONFIG_IDF_TARGET_ESP32S3
/* ESP32-S3-DevKitC-1. USB is GPIO19/20, UART0 is GPIO43/44. */
#define DEF_SPI_SCK 12
#define DEF_SPI_MISO 13
#define DEF_SPI_MOSI 11
#define DEF_CC1101_CS 10
#define DEF_NRF24_CS 9
#define DEF_NRF24_CE 14
#elif CONFIG_IDF_TARGET_ESP32C3
/* ESP32-C3-DevKitM-1. USB is GPIO18/19, UART0 is GPIO20/21. */
#define DEF_SPI_SCK 4
#define DEF_SPI_MISO 5
#define DEF_SPI_MOSI 6
#define DEF_CC1101_CS 7
#define DEF_NRF24_CS 10
#define DEF_NRF24_CE 3
#else
/* Original ESP32: the same pins as the older Flipper multi-board firmware
 * (flipper_app/esp32_firmware/flock_multiboard.ino), so those boards work. */
#define DEF_SPI_SCK 18
#define DEF_SPI_MISO 19
#define DEF_SPI_MOSI 23
#define DEF_CC1101_CS 5
#define DEF_NRF24_CS 15
#define DEF_NRF24_CE 22
#endif

#ifndef PIN_SPI_SCK
#define PIN_SPI_SCK DEF_SPI_SCK
#endif
#ifndef PIN_SPI_MISO
#define PIN_SPI_MISO DEF_SPI_MISO
#endif
#ifndef PIN_SPI_MOSI
#define PIN_SPI_MOSI DEF_SPI_MOSI
#endif
#ifndef PIN_CC1101_CS
#define PIN_CC1101_CS DEF_CC1101_CS
#endif
#ifndef PIN_NRF24_CS
#define PIN_NRF24_CS DEF_NRF24_CS
#endif
#ifndef PIN_NRF24_CE
#define PIN_NRF24_CE DEF_NRF24_CE
#endif

#endif
