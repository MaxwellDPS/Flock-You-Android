/*
 * Flock You: JNI bridge to librtlsdr for the aircraft receiver (docs/ADSB_RECEIVER.md).
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Kotlin side: com.flockyou.adsb.source.RtlSdrNative. Every call returns a status code and
 * never throws or aborts: a stick that is pulled out mid-read is an ordinary event. A handle
 * is used from one thread at a time (the reader coroutine); open and close are not called
 * while a read is in progress (RtlSdrDevice).
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include <libusb.h>

#include "rtlsdr_fd_open.h"

#define TAG "RtlSdrNative"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

/* Largest single read; bulk transfers must be a multiple of 512 bytes. */
#define MAX_READ_BYTES (1024 * 1024)

typedef struct {
	rtlsdr_dev_t *dev;
	unsigned char *buf;
	int buf_len;
} fy_handle;

static fy_handle *from_long(jlong h)
{
	return (fy_handle *)(intptr_t)h;
}

#define JNI_FN(name) Java_com_flockyou_adsb_source_RtlSdrNative_##name

JNIEXPORT jlong JNICALL JNI_FN(nativeOpen)(JNIEnv *env, jclass clazz, jint fd, jintArray error_out)
{
	(void)clazz;
	rtlsdr_dev_t *dev = NULL;
	int r = flockyou_rtlsdr_open_fd(&dev, fd);
	if (r < 0 || !dev) {
		jint code = r < 0 ? r : -1;
		if (error_out && (*env)->GetArrayLength(env, error_out) > 0)
			(*env)->SetIntArrayRegion(env, error_out, 0, 1, &code);
		LOGW("open failed: %d", r);
		return 0;
	}
	fy_handle *h = calloc(1, sizeof(fy_handle));
	if (!h) {
		rtlsdr_close(dev);
		jint code = LIBUSB_ERROR_NO_MEM;
		if (error_out && (*env)->GetArrayLength(env, error_out) > 0)
			(*env)->SetIntArrayRegion(env, error_out, 0, 1, &code);
		return 0;
	}
	h->dev = dev;
	return (jlong)(intptr_t)h;
}

JNIEXPORT jint JNICALL JNI_FN(nativeClose)(JNIEnv *env, jclass clazz, jlong handle)
{
	(void)env; (void)clazz;
	fy_handle *h = from_long(handle);
	if (!h)
		return -1;
	int r = h->dev ? rtlsdr_close(h->dev) : 0;
	free(h->buf);
	free(h);
	return r;
}

JNIEXPORT jint JNICALL JNI_FN(nativeTunerType)(JNIEnv *env, jclass clazz, jlong handle)
{
	(void)env; (void)clazz;
	fy_handle *h = from_long(handle);
	return h ? flockyou_rtlsdr_tuner_type(h->dev) : 0;
}

JNIEXPORT jint JNICALL JNI_FN(nativeSetCenterFreq)(JNIEnv *env, jclass clazz, jlong handle, jint hz)
{
	(void)env; (void)clazz;
	fy_handle *h = from_long(handle);
	if (!h || hz <= 0)
		return -1;
	return rtlsdr_set_center_freq(h->dev, (uint32_t)hz);
}

JNIEXPORT jint JNICALL JNI_FN(nativeSetSampleRate)(JNIEnv *env, jclass clazz, jlong handle, jint hz)
{
	(void)env; (void)clazz;
	fy_handle *h = from_long(handle);
	if (!h || hz <= 0)
		return -1;
	return rtlsdr_set_sample_rate(h->dev, (uint32_t)hz);
}

JNIEXPORT jintArray JNICALL JNI_FN(nativeTunerGains)(JNIEnv *env, jclass clazz, jlong handle)
{
	(void)clazz;
	fy_handle *h = from_long(handle);
	if (!h)
		return NULL;
	int count = rtlsdr_get_tuner_gains(h->dev, NULL);
	if (count <= 0)
		return (*env)->NewIntArray(env, 0);
	int *gains = calloc((size_t)count, sizeof(int));
	if (!gains)
		return NULL;
	count = rtlsdr_get_tuner_gains(h->dev, gains);
	jintArray out = (*env)->NewIntArray(env, count > 0 ? count : 0);
	if (out && count > 0)
		(*env)->SetIntArrayRegion(env, out, 0, count, (const jint *)gains);
	free(gains);
	return out;
}

/* Manual tuner gain in tenths of a dB, with the RTL2832's own AGC off. */
JNIEXPORT jint JNICALL JNI_FN(nativeSetManualGain)(JNIEnv *env, jclass clazz, jlong handle, jint tenth_db)
{
	(void)env; (void)clazz;
	fy_handle *h = from_long(handle);
	if (!h)
		return -1;
	int r = rtlsdr_set_agc_mode(h->dev, 0);
	if (r < 0)
		return r;
	r = rtlsdr_set_tuner_gain_mode(h->dev, 1);
	if (r < 0)
		return r;
	return rtlsdr_set_tuner_gain(h->dev, tenth_db);
}

JNIEXPORT jint JNICALL JNI_FN(nativeResetBuffer)(JNIEnv *env, jclass clazz, jlong handle)
{
	(void)env; (void)clazz;
	fy_handle *h = from_long(handle);
	return h ? rtlsdr_reset_buffer(h->dev) : -1;
}

/*
 * Reads up to [length] bytes of 8-bit I/Q into [buffer]. Returns the bytes read (0 when the
 * timeout passed with nothing), or a negative libusb error (LIBUSB_ERROR_NO_DEVICE when the
 * stick was pulled out).
 */
JNIEXPORT jint JNICALL JNI_FN(nativeReadSync)(JNIEnv *env, jclass clazz, jlong handle, jbyteArray buffer,
					      jint length, jint timeout_ms)
{
	(void)clazz;
	fy_handle *h = from_long(handle);
	if (!h || !buffer)
		return -1;
	jsize capacity = (*env)->GetArrayLength(env, buffer);
	int len = length < capacity ? length : capacity;
	if (len > MAX_READ_BYTES)
		len = MAX_READ_BYTES;
	len -= len % 512;
	if (len <= 0)
		return LIBUSB_ERROR_INVALID_PARAM;
	if (h->buf_len < len) {
		unsigned char *grown = realloc(h->buf, (size_t)len);
		if (!grown)
			return LIBUSB_ERROR_NO_MEM;
		h->buf = grown;
		h->buf_len = len;
	}
	int n = 0;
	int r = flockyou_rtlsdr_read_timeout(h->dev, h->buf, len, &n,
					     timeout_ms > 0 ? (unsigned int)timeout_ms : 1000u);
	if (n > 0)
		(*env)->SetByteArrayRegion(env, buffer, 0, n, (const jbyte *)h->buf);
	if (r == LIBUSB_ERROR_TIMEOUT || r == 0)
		return n;
	/* Overflow and other errors after a partial read: hand over what arrived first */
	return n > 0 ? n : r;
}
