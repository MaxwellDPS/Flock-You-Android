/*
 * Flock You: open an RTL-SDR stick from an Android USB file descriptor.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#ifndef FLOCKYOU_RTLSDR_FD_OPEN_H
#define FLOCKYOU_RTLSDR_FD_OPEN_H

#include <rtl-sdr.h>

/*
 * Opens the stick behind [fd] (from UsbDeviceConnection.getFileDescriptor()). The fd stays
 * owned by the caller: rtlsdr_close() does not close it. Returns 0 or a negative error
 * (libusb error codes, -1 when the device is not a known RTL2832U stick).
 */
int flockyou_rtlsdr_open_fd(rtlsdr_dev_t **out_dev, int fd);

/* rtlsdr_read_sync with a timeout in ms (librtlsdr's own waits forever). */
int flockyou_rtlsdr_read_timeout(rtlsdr_dev_t *dev, void *buf, int len, int *n_read, unsigned int timeout_ms);

/* Tuner type as enum rtlsdr_tuner (0 = unknown). */
int flockyou_rtlsdr_tuner_type(rtlsdr_dev_t *dev);

#endif
