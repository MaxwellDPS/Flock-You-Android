/*
 * Flock You: open an RTL-SDR stick from an Android USB file descriptor.
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * An app without root cannot list USB devices: Android hands it one device at a time, as a
 * file descriptor from UsbManager.openDevice(). librtlsdr's rtlsdr_open() finds its stick by
 * listing devices, so on its own it finds nothing.
 *
 * Instead of patching the vendored librtlsdr.c, this file includes it whole and points the
 * five libusb calls rtlsdr_open() makes for the listing at small replacements (macros defined
 * between the libusb header and the include below):
 *
 *   libusb_init             -> a context with LIBUSB_OPTION_NO_DEVICE_DISCOVERY (no scan of
 *                              /dev/bus/usb, which an app may not read)
 *   libusb_get_device_list  -> a list holding only the device wrapped from the fd
 *                              (libusb_wrap_sys_device), when it is in librtlsdr's own table
 *                              of known sticks; otherwise an empty list
 *   libusb_open             -> hands over the handle opened by the wrap
 *   libusb_free_device_list -> frees the list array only (the handle owns the device)
 *
 * Everything else in rtlsdr_open() (claim, baseband init, tuner probe, tuner init) and in the
 * rest of librtlsdr runs exactly as upstream wrote it. The other functions that list devices
 * (rtlsdr_get_device_count and friends) see an empty list, as they would on any unrooted
 * Android device.
 */

#include <stdint.h>
#include <stdlib.h>
#include <libusb.h>

/* The fd rtlsdr_open() should use: set only around the call in flockyou_rtlsdr_open_fd. */
static __thread int fy_fd = -1;
/* Handle opened by the wrap, until libusb_open() takes it. */
static __thread libusb_device_handle *fy_wrapped = NULL;

/* Defined after librtlsdr.c (needs its known-device table). */
static int fy_is_known_stick(uint16_t vid, uint16_t pid);

static int fy_libusb_init(libusb_context **ctx)
{
	struct libusb_init_option option = { .option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY };
	return libusb_init_context(ctx, &option, 1);
}

static ssize_t fy_libusb_get_device_list(libusb_context *ctx, libusb_device ***list)
{
	libusb_device **out = calloc(2, sizeof(libusb_device *));
	struct libusb_device_descriptor dd;
	libusb_device_handle *handle = NULL;
	int r;

	if (!out)
		return LIBUSB_ERROR_NO_MEM;
	*list = out;
	if (fy_fd < 0)
		return 0;
	r = libusb_wrap_sys_device(ctx, (intptr_t)fy_fd, &handle);
	if (r < 0 || !handle) {
		free(out);
		*list = NULL;
		return r < 0 ? r : LIBUSB_ERROR_OTHER;
	}
	if (libusb_get_device_descriptor(libusb_get_device(handle), &dd) < 0 ||
	    !fy_is_known_stick(dd.idVendor, dd.idProduct)) {
		/* Not ours to drive: close it now, so nothing is left open when the context goes */
		libusb_close(handle);
		return 0;
	}
	fy_wrapped = handle;
	out[0] = libusb_get_device(handle);
	return 1;
}

static int fy_libusb_open(libusb_device *dev, libusb_device_handle **handle)
{
	if (!fy_wrapped || libusb_get_device(fy_wrapped) != dev)
		return LIBUSB_ERROR_NOT_FOUND;
	*handle = fy_wrapped;
	fy_wrapped = NULL;
	return 0;
}

static void fy_libusb_free_device_list(libusb_device **list, int unref_devices)
{
	(void)unref_devices;
	free(list);
}

#define libusb_init(ctx) fy_libusb_init(ctx)
#define libusb_get_device_list(ctx, list) fy_libusb_get_device_list(ctx, list)
#define libusb_open(dev, handle) fy_libusb_open(dev, handle)
#define libusb_free_device_list(list, unref) fy_libusb_free_device_list(list, unref)

#include "librtlsdr.c"

#undef libusb_init
#undef libusb_get_device_list
#undef libusb_open
#undef libusb_free_device_list

static int fy_is_known_stick(uint16_t vid, uint16_t pid)
{
	return find_known_device(vid, pid) != NULL;
}

int flockyou_rtlsdr_open_fd(rtlsdr_dev_t **out_dev, int fd)
{
	int r;

	if (!out_dev || fd < 0)
		return -1;
	*out_dev = NULL;
	fy_fd = fd;
	fy_wrapped = NULL;
	r = rtlsdr_open(out_dev, 0);
	fy_fd = -1;
	/* rtlsdr_open() takes the wrapped handle before anything can fail after the wrap */
	fy_wrapped = NULL;
	if (r < 0)
		*out_dev = NULL;
	return r;
}

int flockyou_rtlsdr_read_timeout(rtlsdr_dev_t *dev, void *buf, int len, int *n_read, unsigned int timeout_ms)
{
	if (!dev || !dev->devh)
		return -1;
	return libusb_bulk_transfer(dev->devh, 0x81, buf, len, n_read, timeout_ms);
}

int flockyou_rtlsdr_tuner_type(rtlsdr_dev_t *dev)
{
	return dev ? (int)dev->tuner_type : 0;
}
