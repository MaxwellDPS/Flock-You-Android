/* Shared SPI bus for the optional CC1101 and nRF24L01+ modules. */
#ifndef SPI_MODS_H
#define SPI_MODS_H

#include <stddef.h>
#include <stdint.h>

#include "driver/spi_master.h"

/* Adds a device on the shared bus; NULL if the bus is not available. */
spi_device_handle_t spi_mods_add_device(int cs_pin);
/* Full-duplex transfer of up to 4 bytes. */
void spi_mods_xfer(spi_device_handle_t dev, const uint8_t *tx, uint8_t *rx, size_t len);

#endif
