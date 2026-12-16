/**
 * CC1101 register tables - see flock_subghz_presets.h for sources and limits.
 */

#include "flock_subghz_presets.h"

#include <lib/drivers/cc1101_regs.h>

const uint8_t flock_subghz_preset_pocsag[] = {
    CC1101_IOCFG0,   0x0D, // GD0 = asynchronous serial data output
    CC1101_FSCTRL1,  0x06, // IF 152 kHz
    CC1101_PKTCTRL0, 0x32, // Asynchronous serial mode, no whitening
    CC1101_PKTCTRL1, 0x04,
    CC1101_MDMCFG0,  0x00,
    CC1101_MDMCFG1,  0x02,
    CC1101_MDMCFG2,  0x04, // 2-FSK, no preamble / sync word detection
    CC1101_MDMCFG3,  0x83, // Data rate 4.8 kBaud
    CC1101_MDMCFG4,  0x67, // RX filter bandwidth 270 kHz
    CC1101_DEVIATN,  0x24, // Deviation 9.5 kHz
    CC1101_MCSM0,    0x18, // Calibrate when going from idle to RX
    CC1101_FOCCFG,   0x16,
    CC1101_AGCCTRL0, 0x91,
    CC1101_AGCCTRL1, 0x00,
    CC1101_AGCCTRL2, 0x07,
    CC1101_WORCTRL,  0xFB,
    CC1101_FREND0,   0x10,
    CC1101_FREND1,   0x56,
    0,               0, // End of registers
    0x00,            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, // PATABLE: listen only
};

const uint8_t flock_subghz_preset_ert_scm[] = {
    CC1101_IOCFG0,   0x0D, // GD0 = asynchronous serial data output
    CC1101_FIFOTHR,  0x07,
    CC1101_PKTCTRL0, 0x32, // Asynchronous serial mode, no whitening
    CC1101_FSCTRL1,  0x06, // IF 152 kHz
    CC1101_MDMCFG0,  0x00,
    CC1101_MDMCFG1,  0x00,
    CC1101_MDMCFG2,  0x30, // ASK/OOK, no preamble / sync word detection
    CC1101_MDMCFG3,  0x4A, // Data rate 32.73 kBaud (stock preset: 0x32)
    CC1101_MDMCFG4,  0x1A, // RX filter bandwidth 650 kHz (stock preset: 0x17)
    CC1101_MCSM0,    0x18, // Calibrate when going from idle to RX
    CC1101_FOCCFG,   0x18,
    CC1101_AGCCTRL0, 0x91,
    CC1101_AGCCTRL1, 0x00,
    CC1101_AGCCTRL2, 0x07,
    CC1101_WORCTRL,  0xFB,
    CC1101_FREND0,   0x11,
    CC1101_FREND1,   0xB6,
    0,               0, // End of registers
    0x00,            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, // PATABLE: listen only
};

// EXPERIMENTAL - never tried on hardware. Arithmetic: flock_subghz_presets.h
const uint8_t flock_subghz_preset_tpms[] = {
    CC1101_IOCFG0,   0x0D, // GD0 = asynchronous serial data output
    CC1101_FSCTRL1,  0x06, // IF 152 kHz
    CC1101_PKTCTRL0, 0x32, // Asynchronous serial mode, no whitening
    CC1101_PKTCTRL1, 0x04,
    CC1101_MDMCFG0,  0x00,
    CC1101_MDMCFG1,  0x02,
    CC1101_MDMCFG2,  0x04, // 2-FSK, no preamble / sync word detection
    CC1101_MDMCFG3,  0x83, // Data rate 19.19 kBaud with DRATE_E = 9
    CC1101_MDMCFG4,  0x69, // RX filter bandwidth 270 kHz, DRATE_E = 9 (stock preset: 0x67)
    CC1101_DEVIATN,  0x44, // Deviation 38.1 kHz (stock preset: 0x47)
    CC1101_MCSM0,    0x18, // Calibrate when going from idle to RX
    CC1101_FOCCFG,   0x16,
    CC1101_AGCCTRL0, 0x91,
    CC1101_AGCCTRL1, 0x00,
    CC1101_AGCCTRL2, 0x07,
    CC1101_WORCTRL,  0xFB,
    CC1101_FREND0,   0x10,
    CC1101_FREND1,   0x56,
    0,               0, // End of registers
    0x00,            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, // PATABLE: listen only
};
